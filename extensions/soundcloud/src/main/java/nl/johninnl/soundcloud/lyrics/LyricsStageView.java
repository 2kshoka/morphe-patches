package nl.johninnl.soundcloud.lyrics;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hardware-accelerated lyrics stage with:
 * - syllable soft-edge karaoke sweep & IsPartOfWord joining
 * - word lift & sustained-note glow
 * - 3-dot waiting indicator for intro / instrumental breaks
 * - dynamic iOS-like active focus scaling & breathing vertical spacing
 * - staggered spring cascade scroll
 * - duets (OppositeAligned) & background vocals
 * - isolated API 31+ per-row depth blur
 * - brief attribution footer at end of scroll
 */
final class LyricsStageView extends View {

    interface Listener {
        void onSeekRequested(long rawTargetMs);
        void onManualScrollStateChanged(boolean manualScrolling, boolean isFingerDown);
        void onScrollSeekCandidate(int lineIndex, long displayMs);
        void onEmptyTap();
        boolean onTopPullCloseEvent(MotionEvent ev);
    }

    private static final int OPTICAL_CENTER_NUM = 39; // ~39% from top of stage
    private static final int OPTICAL_CENTER_DEN = 100;

    private final Listener listener;
    private final float density;
    private final float scaledDensity;
    private final int touchSlop;
    private final int minFlingVel;
    private final int maxFlingVel;
    private final OverScroller scroller;

    private final Paint leadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgVocalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint creditPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgeFadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final PorterDuffXfermode dstOutMode = new PorterDuffXfermode(PorterDuff.Mode.DST_OUT);

    // Reusable shaders & matrices (zero allocations in onDraw)
    private final LinearGradient sweepGradient;
    private final Matrix sweepMatrix = new Matrix();
    private LinearGradient shimmerGradient;
    private int lastShimmerAccent = 0;
    private final LinearGradient topFadeShader;
    private final LinearGradient botFadeShader;
    private final Matrix fadeMatrix = new Matrix();

    private LyricsModels.LyricsData data;
    private List<String> romanizedLines;
    private boolean useRomanized;
    private LyricsRomanizer.ScriptType scriptType = LyricsRomanizer.ScriptType.LATIN;
    private float playbackSpeed = 1.0f;
    private int syncOffsetMs;
    private int accentColor = 0xFFFF5500;
    private int lastGlowKey = -1;

    private final List<Row> rows = new ArrayList<>();
    private int lastLayoutWidth = -1;
    private float lastBuiltFontSp = -1f;
    private boolean lastBuiltCenter;
    private boolean lastBuiltShowDuets = true;
    private boolean lastBuiltShowCredits = true;
    private boolean lastBuiltAnimSyllable = true;

    private int activeRowIdx = -1;
    private int activeLineIdx = -1;
    private long currentPosMs;
    private long targetPosMs;
    private double smoothPosMs;
    private boolean smoothClockInit;
    private long lastClockNs;
    private float trackMedianMsPerUnit = 165f;
    private boolean isPlaying;

    // Scroll & gesture state
    private float scrollY;
    private float targetScrollY;
    private float maxScrollY;
    private boolean userScrolling;
    private boolean fingerDown;
    private boolean draggingScroll;
    private boolean handingOffClose;
    private boolean startedInSideMargin;
    private boolean wasFlinging;
    private final float sideCloseMarginPx;
    private float downRawX, downRawY, lastRawY;
    private MotionEvent savedDownEvent;
    private VelocityTracker vt;
    private long lastFrameNs;

    private final float fadePx;

    private static final class WordSeg {
        final String text;
        final float x;
        final float width;
        final long startMs;
        final long endMs;
        final boolean isSyllableTimed;

        WordSeg(String text, float x, float width, long startMs, long endMs, boolean isSyllableTimed) {
            this.text = text;
            this.x = x;
            this.width = width;
            this.startMs = startMs;
            this.endMs = endMs;
            this.isSyllableTimed = isSyllableTimed;
        }
    }

    private static final class VisualLine {
        final List<WordSeg> segs = new ArrayList<>();
        String fullText = "";
        float width;
        float offsetX;
        float baselineY;
    }

    private static final class Row {
        final boolean isInterlude;
        final boolean isBackground;
        final boolean isCredits;
        final int lineIndex; // -1 for interlude/credits
        final boolean oppositeAligned;
        final long startMs;
        final long endMs;
        final String creditUrl;
        final List<VisualLine> lines = new ArrayList<>();
        float contentHeight;
        float curHeight;

        float curTopY;
        float velY;
        float targetTopY;
        float curScale = 0.90f;
        float curAlpha = 0.35f;
        float curBlur = 0f;
        boolean layoutInitialized;

        // Isolated API 31+ RenderNode blur wrapper
        Object blurHolder;
        boolean soloBackground;
        long activeDurMs; // cache for the plain-line animation

        Row(boolean isInterlude, boolean isBackground, boolean isCredits,
            int lineIndex, boolean oppositeAligned, long startMs, long endMs, String creditUrl) {
            this.isInterlude = isInterlude;
            this.isBackground = isBackground;
            this.isCredits = isCredits;
            this.lineIndex = lineIndex;
            this.oppositeAligned = oppositeAligned;
            this.startMs = startMs;
            this.endMs = endMs;
            this.creditUrl = creditUrl == null ? "" : creditUrl;
        }
    }

    private static final class Api31RowBlur {
        final RenderNode node;
        float appliedRadius = -1f;
        int appliedW = -1;
        int appliedH = -1;

        Api31RowBlur() {
            node = new RenderNode("lyr_row");
        }

        Canvas begin(int w, int h, float radius) {
            if (Math.abs(radius - appliedRadius) >= 0.35f) {
                appliedRadius = radius;
                if (radius >= 0.35f) {
                    node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
                } else {
                    node.setRenderEffect(null);
                }
            }
            if (w != appliedW || h != appliedH) {
                appliedW = w;
                appliedH = h;
                node.setPosition(0, 0, w, h);
            }
            return node.beginRecording(w, h);
        }

        void endAndDraw(Canvas target, float tx, float ty) {
            node.endRecording();
            int s = target.save();
            target.translate(tx, ty);
            target.drawRenderNode(node);
            target.restoreToCount(s);
        }
    }

    LyricsStageView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        this.density = context.getResources().getDisplayMetrics().density;
        this.scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
        ViewConfiguration vc = ViewConfiguration.get(context);
        this.touchSlop = vc.getScaledTouchSlop();
        this.minFlingVel = vc.getScaledMinimumFlingVelocity();
        this.maxFlingVel = vc.getScaledMaximumFlingVelocity();
        this.scroller = new OverScroller(context);
        this.fadePx = dp(28f);
        this.sideCloseMarginPx = dp(32f);

        leadPaint.setTypeface(Typeface.DEFAULT_BOLD);
        leadPaint.setColor(0xFFFFFFFF);
        bgVocalPaint.setTypeface(Typeface.DEFAULT_BOLD);
        bgVocalPaint.setColor(0xCCFFFFFF);
        glowPaint.setTypeface(Typeface.DEFAULT_BOLD);
        creditPaint.setTypeface(Typeface.DEFAULT);
        creditPaint.setTextSize(11.5f * scaledDensity);
        creditPaint.setColor(0x78FFFFFF);
        dotPaint.setStyle(Paint.Style.FILL);
        edgeFadePaint.setColor(0xFF000000);

        sweepGradient = new LinearGradient(
                0f, 0f, 1f, 0f,
                new int[]{0xFFFFFFFF, 0x62FFFFFF},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP);
        topFadeShader = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xFF000000, 0x00000000},
                null, Shader.TileMode.CLAMP);
        botFadeShader = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0x00000000, 0xFF000000},
                null, Shader.TileMode.CLAMP);

        setWillNotDraw(false);
        setClickable(true);
    }

    void setData(LyricsModels.LyricsData data, List<String> romanized, boolean useRomanized,
                 LyricsRomanizer.ScriptType scriptType, float playbackSpeed, int syncOffsetMs) {
        smoothClockInit = false;
        lastClockNs = 0L;
        this.data = data;
        this.romanizedLines = romanized;
        this.useRomanized = useRomanized;
        this.scriptType = scriptType != null ? scriptType : LyricsRomanizer.ScriptType.LATIN;
        this.playbackSpeed = (playbackSpeed > 0.1f && playbackSpeed < 4f) ? playbackSpeed : 1.0f;
        this.syncOffsetMs = syncOffsetMs;
        this.activeLineIdx = -1;
        this.activeRowIdx = -1;
        this.scrollY = 0f;
        this.targetScrollY = 0f;
        this.userScrolling = false;
        this.lastFrameNs = 0L;
        scroller.forceFinished(true);
        rebuildLayoutsIfNeeded(true);
        invalidate();
    }

    void clearData() {
        smoothClockInit = false;
        lastClockNs = 0L;
        this.data = null;
        this.romanizedLines = null;
        this.rows.clear();
        this.activeLineIdx = -1;
        this.activeRowIdx = -1;
        this.scrollY = 0f;
        this.targetScrollY = 0f;
        this.userScrolling = false;
        scroller.forceFinished(true);
        invalidate();
    }

    void setTimingParams(float playbackSpeed, int syncOffsetMs) {
        this.playbackSpeed = (playbackSpeed > 0.1f && playbackSpeed < 4f) ? playbackSpeed : 1.0f;
        this.syncOffsetMs = syncOffsetMs;
        invalidate();
    }

    void setAccentColor(int color) {
        int opaque = color | 0xFF000000;
        if (this.accentColor != opaque) {
            this.accentColor = opaque;
            this.lastGlowKey = -1;
            this.lastShimmerAccent = 0;
            invalidate();
        }
    }

    void setPlaybackState(long posMs, boolean playing) {
        this.targetPosMs = posMs;
        this.currentPosMs = posMs;
        this.isPlaying = playing;
        if (!smoothClockInit || !playing || Math.abs(posMs - smoothPosMs) > 650.0) {
            smoothPosMs = posMs;
            smoothClockInit = true;
            lastClockNs = SystemClock.elapsedRealtimeNanos();
        }
    }

    void resumeAutoScroll() {
        userScrolling = false;
        scroller.forceFinished(true);
        invalidate();
    }

    void onConfigChanged() {
        LyricsConfig.Snapshot cfg = LyricsConfig.get();
        if (!cfg.animBlurInactive) {
            for (int i = 0; i < rows.size(); i++) {
                rows.get(i).blurHolder = null;
            }
        }
        rebuildLayoutsIfNeeded(false);
        invalidate();
    }

    void wake() {
        lastFrameNs = 0L;
        postInvalidateOnAnimation();
    }

    int getOpticalCenterY() {
        int h = getHeight();
        return h > 0 ? Math.round(h * (OPTICAL_CENTER_NUM / (float) OPTICAL_CENTER_DEN)) : 0;
    }

    boolean isActiveLineAboveView() {
        if (activeRowIdx < 0 || activeRowIdx >= rows.size()) return false;
        Row r = rows.get(activeRowIdx);
        float mid = r.curTopY + r.curHeight * 0.5f;
        return mid < getOpticalCenterY() - dp(12f);
    }

    boolean isFlinging() {
        return !scroller.isFinished();
    }

    boolean isUserScrolling() {
        return userScrolling;
    }

    private long effectiveMs(long rawMs) {
        if (rawMs < 0L) return -1L;
        if (Math.abs(playbackSpeed - 1.0f) < 0.005f) return rawMs;
        return Math.round(rawMs / playbackSpeed);
    }

    private static final Pattern PAREN_BG = Pattern.compile("\\(([^()]+)\\)|\\uFF08([^\\uFF08\\uFF09]+)\\uFF09");
    private static final class LinePart {
        final String text;
        final boolean isBg;

        LinePart(String text, boolean isBg) {
            this.text = text;
            this.isBg = isBg;
        }
    }

    private static List<LinePart> splitParenParts(String text) {
        if (text == null || (text.indexOf('(') < 0 && text.indexOf('\uFF08') < 0)) {
            return null;
        }
        Matcher m = PAREN_BG.matcher(text);
        List<LinePart> parts = new ArrayList<>();
        int cursor = 0;
        boolean foundBg = false;
        while (m.find()) {
            if (m.start() > cursor) {
                String before = text.substring(cursor, m.start())
                        .replaceFirst("^[,;]+\\s*", "").trim();
                if (!before.isEmpty()) parts.add(new LinePart(before, false));
            }
            String inner = m.group(1) != null ? m.group(1) : m.group(2);
            if (inner != null) {
                String cleaned = inner.trim();
                if (!cleaned.isEmpty()) {
                    parts.add(new LinePart(cleaned, true));
                    foundBg = true;
                }
            }
            cursor = m.end();
        }
        if (!foundBg) return null;
        if (cursor < text.length()) {
            String after = text.substring(cursor)
                    .replaceFirst("^[,;]+\\s*", "").trim();
            if (!after.isEmpty()) parts.add(new LinePart(after, false));
        }
        return parts.isEmpty() ? null : parts;
    }

    private void rebuildLayoutsIfNeeded(boolean force) {
        int w = getWidth();
        if (w <= 0) return;
        LyricsConfig.Snapshot cfg = LyricsConfig.get();
        if (!force
                && w == lastLayoutWidth
                && Math.abs(cfg.fontSizeSp - lastBuiltFontSp) < 0.05f
                && cfg.centerAlign == lastBuiltCenter
                && cfg.showDuetsBg == lastBuiltShowDuets
                && cfg.showCredits == lastBuiltShowCredits
                && cfg.animSyllable == lastBuiltAnimSyllable) {
            return;
        }
        lastLayoutWidth = w;
        lastBuiltFontSp = cfg.fontSizeSp;
        lastBuiltCenter = cfg.centerAlign;
        lastBuiltShowDuets = cfg.showDuetsBg;
        lastBuiltShowCredits = cfg.showCredits;
        lastBuiltAnimSyllable = cfg.animSyllable;

        rows.clear();
        if (data == null || !data.hasContent()) return;

        float sidePad = dp(28f);
        float maxTextW = Math.max(dp(120f), w - sidePad * 2f);
        float leadSizePx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, cfg.fontSizeSp, getResources().getDisplayMetrics());
        float bgSizePx = leadSizePx * 0.74f;
        leadPaint.setTextSize(leadSizePx);
        bgVocalPaint.setTextSize(bgSizePx);
        glowPaint.setTextSize(leadSizePx);

        float leadLineH = leadSizePx * 1.24f;
        float bgLineH = bgSizePx * 1.22f;

        if (!data.isSynced()) {
            String plain = buildPlainDisplayBlock();
            String[] paras = plain.split("\\r?\\n");
            for (String para : paras) {
                Row r = new Row(false, false, false, -1, false, -1L, -1L, "");
                if (para.trim().isEmpty()) {
                    r.contentHeight = leadLineH * 0.55f;
                } else {
                    wrapPlainParagraph(r, para.trim(), leadPaint, maxTextW, leadLineH, cfg.centerAlign);
                }
                r.curHeight = r.contentHeight;
                r.curAlpha = 0.90f;
                r.curScale = 1.0f;
                rows.add(r);
            }
            appendCreditsRow(maxTextW, cfg);
            return;
        }

        List<LyricsModels.Line> srcLines = data.syncedLines;
        trackMedianMsPerUnit = computeMedianMsPerUnit(srcLines);
        float bgMaxW = cfg.centerAlign ? maxTextW : (maxTextW * 0.90f);
        boolean isSyllable = data.isSyllableSynced();
        long interludeThreshold = isSyllable ? 2800L : 4800L;

        // Intro waiting dots if vocals start after >= 3.0s
        if (!srcLines.isEmpty() && srcLines.get(0).timeMs >= 3000L) {
            Row intro = new Row(true, false, false, -1, false, 0L, srcLines.get(0).timeMs, "");
            intro.contentHeight = dp(38f);
            intro.curHeight = 0f;
            rows.add(intro);
        }

        for (int i = 0; i < srcLines.size(); i++) {
            LyricsModels.Line ln = srcLines.get(i);
            if (i > 0) {
                LyricsModels.Line prev = srcLines.get(i - 1);
                long prevEnd = prev.endTimeMs >= prev.timeMs ? prev.endTimeMs : (prev.timeMs + 2200L);
                for (int bi = 0; bi < prev.backgroundVocals.size(); bi++) {
                    LyricsModels.BackgroundVocal bv = prev.backgroundVocals.get(bi);
                    if (bv.endMs > prevEnd) prevEnd = bv.endMs;
                }
                long gap = ln.timeMs - prevEnd;
                if (prev.endTimeMs >= 0L && gap >= interludeThreshold) {
                    Row waitRow = new Row(true, false, false, -1, false, prevEnd, ln.timeMs, "");
                    waitRow.contentHeight = dp(38f);
                    waitRow.curHeight = 0f;
                    rows.add(waitRow);
                } else if (!isSyllable) {
                    long lineGap = ln.timeMs - prev.timeMs;
                    long estSingMs = estimateLineSingDurationMs(prev.text);
                    long waitStart = prev.timeMs + estSingMs;
                    if (lineGap >= estSingMs + 3000L && (ln.timeMs - waitStart) >= 2600L) {
                        Row waitRow = new Row(true, false, false, -1, false, waitStart, ln.timeMs, "");
                        waitRow.contentHeight = dp(38f);
                        waitRow.curHeight = 0f;
                        rows.add(waitRow);
                    }
                }
            }

            boolean opp = cfg.showDuetsBg && ln.oppositeAligned;
            boolean useSyllableRow = !useRomanized && ln.hasSyllables() && cfg.animSyllable;
            boolean lineHasNativeTr = useRomanized && !ln.transliteratedText.isEmpty();

            List<LinePart> parenParts = (cfg.showDuetsBg && ln.backgroundVocals.isEmpty() && !useSyllableRow)
                    ? splitParenParts(lineHasNativeTr ? ln.transliteratedText : resolveLineDisplay(i, ln))
                    : null;

            if (parenParts != null) {
                boolean hasAnyLead = false;
                for (int pi = 0; pi < parenParts.size(); pi++) {
                    if (!parenParts.get(pi).isBg) { hasAnyLead = true; break; }
                }
                for (int pi = 0; pi < parenParts.size(); pi++) {
                    LinePart part = parenParts.get(pi);
                    Row pr = new Row(false, part.isBg, false, i, opp, ln.timeMs, ln.endTimeMs, "");
                    if (part.isBg && !hasAnyLead && pi == 0) pr.soloBackground = true;
                    Paint targetP = part.isBg ? bgVocalPaint : leadPaint;
                    float targetW = part.isBg ? bgMaxW : maxTextW;
                    float targetH = part.isBg ? bgLineH : leadLineH;
                    wrapPlainParagraph(pr, part.text, targetP, targetW, targetH, cfg.centerAlign);
                    if (opp && !cfg.centerAlign) alignRight(pr, maxTextW);
                    pr.curHeight = pr.contentHeight;
                    rows.add(pr);
                }
            } else {
                Row r = new Row(false, false, false, i, opp, ln.timeMs, ln.endTimeMs, "");
                if (lineHasNativeTr) {
                    wrapPlainParagraph(r, ln.transliteratedText, leadPaint, maxTextW, leadLineH, cfg.centerAlign);
                    if (opp && !cfg.centerAlign) alignRight(r, maxTextW);
                } else if (useSyllableRow) {
                    wrapSyllables(r, ln.syllables, leadPaint, maxTextW, leadLineH, cfg.centerAlign, opp);
                } else {
                    wrapPlainParagraph(r, resolveLineDisplay(i, ln), leadPaint, maxTextW, leadLineH, cfg.centerAlign);
                    if (opp && !cfg.centerAlign) alignRight(r, maxTextW);
                }
                r.curHeight = r.contentHeight;
                rows.add(r);
            }

            if (cfg.showDuetsBg && !ln.backgroundVocals.isEmpty()) {
                for (int bi = 0; bi < ln.backgroundVocals.size(); bi++) {
                    LyricsModels.BackgroundVocal bv = ln.backgroundVocals.get(bi);
                    Row br = new Row(false, true, false, i, opp, bv.startMs, bv.endMs, "");
                    if (!useRomanized && !bv.syllables.isEmpty() && cfg.animSyllable) {
                        wrapSyllables(br, bv.syllables, bgVocalPaint, bgMaxW, bgLineH, cfg.centerAlign, opp);
                    } else {
                        String bTxt = useRomanized ? LyricsRomanizer.romanizeLineLocal(bv.text, scriptType) : bv.text;
                        wrapPlainParagraph(br, bTxt, bgVocalPaint, bgMaxW, bgLineH, cfg.centerAlign);
                        if (opp && !cfg.centerAlign) alignRight(br, maxTextW);
                    }
                    br.curHeight = br.contentHeight;
                    rows.add(br);
                }
            }
        }

        appendCreditsRow(maxTextW, cfg);
    }

    private void appendCreditsRow(float maxTextW, LyricsConfig.Snapshot cfg) {
        if (!cfg.showCredits || data == null || data.attribution == null || data.attribution.isEmpty()) return;
        LyricsModels.Attribution a = data.attribution;
        List<String> parts = new ArrayList<>();
        String url = "";

        if ("spicy_lyrics".equalsIgnoreCase(a.providerSource)) {
            if (!a.uploaderName.isEmpty()) {
                parts.add("Synced by " + a.uploaderName);
                if (!a.uploaderUrl.isEmpty()) url = a.uploaderUrl;
            }
            if (!a.makerName.isEmpty() && !a.makerName.equalsIgnoreCase(a.uploaderName)) {
                parts.add("Maker: " + a.makerName);
                if (url.isEmpty() && !a.makerUrl.isEmpty()) url = a.makerUrl;
            }
        } else if ("apple_music".equalsIgnoreCase(a.providerSource)) {
            parts.add("Apple Music");
        }

        if (!a.songWriters.isEmpty()) {
            StringBuilder wb = new StringBuilder();
            int limit = Math.min(a.songWriters.size(), 4);
            for (int i = 0; i < limit; i++) {
                if (i > 0) wb.append(", ");
                wb.append(a.songWriters.get(i));
            }
            parts.add("Written by " + wb);
        }

        if (parts.isEmpty()) return;

        Row cr = new Row(false, false, true, -1, false, -1L, -1L, url);
        float creditLH = 16.5f * scaledDensity;
        for (int i = 0; i < parts.size(); i++) {
            wrapPlainParagraph(cr, parts.get(i), creditPaint, maxTextW, creditLH, cfg.centerAlign);
        }
        cr.contentHeight += dp(10f);
        cr.curHeight = cr.contentHeight;
        cr.curAlpha = 0.56f;
        cr.curScale = 1.0f;
        rows.add(cr);
    }

    private String resolveLineDisplay(int idx, LyricsModels.Line ln) {
        if (!useRomanized) return ln.text;
        if (romanizedLines != null && idx < romanizedLines.size()) {
            return romanizedLines.get(idx);
        }
        if (scriptType == LyricsRomanizer.ScriptType.JAPANESE || scriptType == LyricsRomanizer.ScriptType.CHINESE) {
            return ln.text;
        }
        return LyricsRomanizer.romanizeLineLocal(ln.text, scriptType);
    }

    private String buildPlainDisplayBlock() {
        if (!useRomanized) return data.plainLyrics;
        if (romanizedLines != null && !romanizedLines.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < romanizedLines.size(); i++) {
                if (i > 0) sb.append('\n');
                sb.append(romanizedLines.get(i));
            }
            return sb.toString();
        }
        if (scriptType == LyricsRomanizer.ScriptType.JAPANESE || scriptType == LyricsRomanizer.ScriptType.CHINESE) {
            return data.plainLyrics;
        }
        StringBuilder sb = new StringBuilder();
        String[] arr = data.plainLyrics.split("\\r?\\n");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(LyricsRomanizer.romanizeLineLocal(arr[i], scriptType));
        }
        return sb.toString();
    }

    private void wrapSyllables(
            Row row, List<LyricsModels.Syllable> syls, Paint p, float maxW,
            float lineH, boolean center, boolean rightAlign) {
        if (syls == null || syls.isEmpty()) return;

        // Group syllables into non-breaking words using IsPartOfWord
        List<List<LyricsModels.Syllable>> words = new ArrayList<>();
        List<LyricsModels.Syllable> curWord = new ArrayList<>();
        for (int i = 0; i < syls.size(); i++) {
            LyricsModels.Syllable s = syls.get(i);
            curWord.add(s);
            if (!s.isPartOfWord) {
                words.add(curWord);
                curWord = new ArrayList<>();
            }
        }
        if (!curWord.isEmpty()) words.add(curWord);

        float spaceW = p.measureText(" ");
        Paint.FontMetrics fm = p.getFontMetrics();
        float ascent = -fm.ascent;

        VisualLine vl = new VisualLine();
        StringBuilder lineSb = new StringBuilder();
        float curX = 0f;
        String prevWordLastText = "";

        for (int wi = 0; wi < words.size(); wi++) {
            List<LyricsModels.Syllable> word = words.get(wi);
            float wordW = 0f;
            for (int si = 0; si < word.size(); si++) {
                wordW += p.measureText(word.get(si).text);
            }
            String firstTxt = word.get(0).text;
            boolean needsSpace = curX > 0f
                    && !prevWordLastText.endsWith(" ")
                    && !firstTxt.startsWith(" ");
            float gap = needsSpace ? spaceW : 0f;

            if (curX > 0f && curX + gap + wordW > maxW) {
                finalizeVisualLine(vl, curX, lineSb.toString(), maxW, center, rightAlign, row.lines.size(), lineH, ascent);
                row.lines.add(vl);
                vl = new VisualLine();
                lineSb.setLength(0);
                curX = 0f;
                gap = 0f;
            }
            if (wordW > maxW && word.size() > 1) {
                if (curX > 0f) {
                    finalizeVisualLine(vl, curX, lineSb.toString(), maxW, center, rightAlign, row.lines.size(), lineH, ascent);
                    row.lines.add(vl);
                    vl = new VisualLine();
                    lineSb.setLength(0);
                    curX = 0f;
                }
                for (int si = 0; si < word.size(); si++) {
                    LyricsModels.Syllable s = word.get(si);
                    float sw = p.measureText(s.text);
                    if (curX > 0f && curX + sw > maxW) {
                        finalizeVisualLine(vl, curX, lineSb.toString(), maxW, center, rightAlign, row.lines.size(), lineH, ascent);
                        row.lines.add(vl);
                        vl = new VisualLine();
                        lineSb.setLength(0);
                        curX = 0f;
                    }
                    vl.segs.add(new WordSeg(s.text, curX, sw, s.startMs, s.endMs, true));
                    curX += sw;
                    lineSb.append(s.text);
                }
                prevWordLastText = word.get(word.size() - 1).text;
                continue;
            }
            if (gap > 0f) {
                curX += gap;
                lineSb.append(' ');
            }
            for (int si = 0; si < word.size(); si++) {
                LyricsModels.Syllable s = word.get(si);
                float sw = p.measureText(s.text);
                vl.segs.add(new WordSeg(s.text, curX, sw, s.startMs, s.endMs, true));
                curX += sw;
                lineSb.append(s.text);
            }
            prevWordLastText = word.get(word.size() - 1).text;
        }
        if (!vl.segs.isEmpty()) {
            finalizeVisualLine(vl, curX, lineSb.toString(), maxW, center, rightAlign, row.lines.size(), lineH, ascent);
            row.lines.add(vl);
        }
        row.contentHeight = Math.max(lineH, row.lines.size() * lineH);
    }

    private void wrapPlainParagraph(Row row, String text, Paint p, float maxW, float lineH, boolean center) {
        String[] words = text.split("\\s+");
        float spaceW = p.measureText(" ");
        Paint.FontMetrics fm = p.getFontMetrics();
        float ascent = -fm.ascent;

        VisualLine vl = new VisualLine();
        StringBuilder sb = new StringBuilder();
        float curX = 0f;

        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w.isEmpty()) continue;
            float ww = p.measureText(w);
            float gap = curX > 0f ? spaceW : 0f;

            if (ww > maxW) {
                if (curX > 0f) {
                    finalizeVisualLine(vl, curX, sb.toString(), maxW, center, false, row.lines.size(), lineH, ascent);
                    row.lines.add(vl);
                    vl = new VisualLine();
                    sb.setLength(0);
                    curX = 0f;
                }
                int pos = 0;
                int len = w.length();
                while (pos < len) {
                    int count = p.breakText(w, pos, len, true, maxW, null);
                    if (count <= 0) count = Character.charCount(w.codePointAt(pos));
                    int end = pos + count;
                    // Avoid splitting surrogate pair
                    if (end < len && Character.isHighSurrogate(w.charAt(end - 1))
                            && Character.isLowSurrogate(w.charAt(end))) {
                        end = (count > 1) ? end - 1 : Math.min(len, end + 1);
                    }
                    String chunk = w.substring(pos, end);
                    float cw = p.measureText(chunk);
                    vl.segs.add(new WordSeg(chunk, 0f, cw, -1L, -1L, false));
                    finalizeVisualLine(vl, cw, chunk, maxW, center, false, row.lines.size(), lineH, ascent);
                    row.lines.add(vl);
                    vl = new VisualLine();
                    sb.setLength(0);
                    curX = 0f;
                    pos = end;
                }
                continue;
            }

            if (curX > 0f && curX + gap + ww > maxW) {
                finalizeVisualLine(vl, curX, sb.toString(), maxW, center, false, row.lines.size(), lineH, ascent);
                row.lines.add(vl);
                vl = new VisualLine();
                sb.setLength(0);
                curX = 0f;
                gap = 0f;
            }
            if (gap > 0f) {
                curX += gap;
                sb.append(' ');
            }
            vl.segs.add(new WordSeg(w, curX, ww, -1L, -1L, false));
            curX += ww;
            sb.append(w);
        }
        if (!vl.segs.isEmpty()) {
            finalizeVisualLine(vl, curX, sb.toString(), maxW, center, false, row.lines.size(), lineH, ascent);
            row.lines.add(vl);
        }
        row.contentHeight = Math.max(lineH, row.lines.size() * lineH);
    }

    private void finalizeVisualLine(VisualLine vl, float w, String fullText, float maxW,
                                    boolean center, boolean rightAlign, int rowIdx, float lineH, float ascent) {
        vl.width = w;
        vl.fullText = fullText;
        vl.offsetX = center ? (maxW - w) * 0.5f : (rightAlign ? Math.max(0f, maxW - w) : 0f);
        vl.baselineY = rowIdx * lineH + ascent + (lineH - ascent) * 0.25f;
    }

    private float rowTotalWidth(Row r) {
        float sum = 0f;
        for (int i = 0; i < r.lines.size(); i++) sum += r.lines.get(i).width;
        return sum;
    }

    private long computeGroupDurationMs(int gStart, int gEnd) {
        Row first = rows.get(gStart);
        if (first.activeDurMs > 0L) return first.activeDurMs;
        if (first.endMs > first.startMs + 400L) {
            first.activeDurMs = first.endMs - first.startMs;
            return first.activeDurMs;
        }
        StringBuilder sb = new StringBuilder();
        for (int gi = gStart; gi <= gEnd; gi++) {
            Row rr = rows.get(gi);
            for (int li = 0; li < rr.lines.size(); li++) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(rr.lines.get(li).fullText);
            }
        }
        long est = estimateLineSingDurationMs(sb.toString());
        for (int i = gEnd + 1; i < rows.size(); i++) {
            Row next = rows.get(i);
            if (!next.isInterlude && !next.isCredits && next.startMs > first.startMs) {
                long gap = Math.max(700L, next.startMs - first.startMs);
                est = Math.min(gap, est);
                break;
            }
        }
        first.activeDurMs = est;
        return est;
    }

    private void ensureShimmerShader() {
        if (shimmerGradient != null && lastShimmerAccent == accentColor) return;
        lastShimmerAccent = accentColor;
        int tint = blendRgb(0xFFFFFFFF, accentColor, 0.34f);
        shimmerGradient = new LinearGradient(
                0f, 0f, 1f, 0f,
                new int[]{0xD8FFFFFF, 0xFFFFFFFF, tint, 0xFFFFFFFF, 0xD8FFFFFF},
                new float[]{0f, 0.30f, 0.50f, 0.70f, 1f},
                Shader.TileMode.CLAMP);
    }

    private static int blendRgb(int a, int b, float t) {
        int ar = (a >>> 16) & 0xFF, ag = (a >>> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >>> 16) & 0xFF, bg = (b >>> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000
                | (Math.round(ar + (br - ar) * t) << 16)
                | (Math.round(ag + (bg - ag) * t) << 8)
                | Math.round(ab + (bb - ab) * t);
    }

    private void drawAnimatedActiveRow(Canvas c, Row r, Paint p, int baseAlpha, float sidePad,
                                       float pivotX, float pivotY, float prog, int mode) {
        if (mode == LyricsConfig.LINE_ANIM_BREATHE) {
            float env = (float) Math.sin(prog * Math.PI);
            float pulse = (float) (0.5 - 0.5 * Math.cos(prog * Math.PI * 2.0));
            float breatheScale = 1f + 0.028f * pulse * (0.4f + 0.6f * env);
            c.save();
            c.scale(breatheScale, breatheScale, pivotX, pivotY);

            int qAlpha = (Math.round(92f * pulse) >> 4) << 4;
            if (qAlpha > 0) {
                int glowCol = (accentColor & 0x00FFFFFF) | (qAlpha << 24);
                int glowKey = glowCol ^ Math.round(p.getTextSize());
                if (glowKey != lastGlowKey) {
                    lastGlowKey = glowKey;
                    glowPaint.setTextSize(p.getTextSize());
                    glowPaint.setShadowLayer(dp(12f), 0f, 0f, glowCol);
                }
                glowPaint.setColor(glowCol);
                for (int li = 0; li < r.lines.size(); li++) {
                    VisualLine vl = r.lines.get(li);
                    c.drawText(vl.fullText, sidePad + vl.offsetX, vl.baselineY, glowPaint);
                }
            }
            p.setShader(null);
            p.setAlpha(baseAlpha);
            for (int li = 0; li < r.lines.size(); li++) {
                VisualLine vl = r.lines.get(li);
                c.drawText(vl.fullText, sidePad + vl.offsetX, vl.baselineY, p);
            }
            c.restore();
            return;
        }

        float totalW = 0f;
        for (int li = 0; li < r.lines.size(); li++) totalW += r.lines.get(li).width;
        totalW = Math.max(1f, totalW);
        float passedW = 0f;

        if (mode == LyricsConfig.LINE_ANIM_SHIMMER) {
            ensureShimmerShader();
            float bandW = Math.max(dp(56f), Math.min(dp(140f), totalW * 0.42f));
            float head = -bandW + (totalW + bandW * 2f) * prog;
            for (int li = 0; li < r.lines.size(); li++) {
                VisualLine vl = r.lines.get(li);
                float bx = sidePad + vl.offsetX;
                sweepMatrix.setScale(bandW, 1f);
                sweepMatrix.postTranslate(bx + (head - passedW) - bandW * 0.5f, 0f);
                shimmerGradient.setLocalMatrix(sweepMatrix);
                p.setAlpha(baseAlpha);
                p.setShader(shimmerGradient);
                c.drawText(vl.fullText, bx, vl.baselineY, p);
                p.setShader(null);
                passedW += vl.width;
            }
            return;
        }

        if (mode == LyricsConfig.LINE_ANIM_SWEEP) {
            float cursorW = totalW * prog;
            for (int li = 0; li < r.lines.size(); li++) {
                VisualLine vl = r.lines.get(li);
                float bx = sidePad + vl.offsetX;
                float localProg = (cursorW - passedW) / Math.max(1f, vl.width);
                if (localProg <= 0.001f) {
                    p.setShader(null);
                    p.setAlpha(Math.round(baseAlpha * 0.46f));
                    c.drawText(vl.fullText, bx, vl.baselineY, p);
                } else if (localProg >= 0.999f) {
                    p.setShader(null);
                    p.setAlpha(baseAlpha);
                    c.drawText(vl.fullText, bx, vl.baselineY, p);
                } else {
                    float edgeW = Math.max(dp(14f), Math.min(dp(36f), vl.width * 0.25f));
                    float edgeX = bx - edgeW + (vl.width + edgeW) * localProg;
                    sweepMatrix.setScale(edgeW, 1f);
                    sweepMatrix.postTranslate(edgeX, 0f);
                    sweepGradient.setLocalMatrix(sweepMatrix);
                    p.setAlpha(baseAlpha);
                    p.setShader(sweepGradient);
                    c.drawText(vl.fullText, bx, vl.baselineY, p);
                    p.setShader(null);
                }
                passedW += vl.width;
            }
            return;
        }

        // LINE_ANIM_WAVE: subtle traveling sine ripple across words (or chars for CJK)
        float env = (float) Math.sin(prog * Math.PI);
        float amp = dp(1.9f) * env;
        float phaseBase = prog * (float) (Math.PI * 2.0 * 1.35);
        p.setShader(null);
        p.setAlpha(baseAlpha);

        int globalIdx = 0;
        for (int li = 0; li < r.lines.size(); li++) {
            VisualLine vl = r.lines.get(li);
            float bx = sidePad + vl.offsetX;
            if (vl.segs.size() == 1 && vl.fullText.length() > 3) {
                String s = vl.fullText;
                float cx = bx;
                for (int pos = 0; pos < s.length(); ) {
                    int next = pos + Character.charCount(s.codePointAt(pos));
                    float cw = p.measureText(s, pos, next);
                    float dy = -(float) Math.sin(phaseBase - globalIdx * 0.45f) * amp;
                    c.drawText(s, pos, next, cx, vl.baselineY + dy, p);
                    cx += cw;
                    pos = next;
                    globalIdx++;
                }
            } else {
                for (int si = 0; si < vl.segs.size(); si++) {
                    WordSeg seg = vl.segs.get(si);
                    float dy = -(float) Math.sin(phaseBase - globalIdx * 0.65f) * amp;
                    c.drawText(seg.text, bx + seg.x, vl.baselineY + dy, p);
                    globalIdx++;
                }
            }
        }
    }

    private static float countTextUnits(String text) {
        if (text == null || text.isEmpty()) return 0f;
        float units = 0f;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                units += 0.35f;
            } else {
                Character.UnicodeScript sc = Character.UnicodeScript.of(cp);
                if (sc == Character.UnicodeScript.HAN
                        || sc == Character.UnicodeScript.HIRAGANA
                        || sc == Character.UnicodeScript.KATAKANA
                        || sc == Character.UnicodeScript.HANGUL) {
                    units += 2.3f;
                } else {
                    units += 1.0f;
                }
            }
        }
        return units;
    }

    private float computeMedianMsPerUnit(List<LyricsModels.Line> lines) {
        List<Float> rates = new ArrayList<>();
        for (int i = 0; i + 1 < lines.size(); i++) {
            LyricsModels.Line cur = lines.get(i);
            LyricsModels.Line nxt = lines.get(i + 1);
            long dt = nxt.timeMs - cur.timeMs;
            if (dt < 600L || dt > 9000L) continue;
            float u = countTextUnits(cur.text);
            if (u < 4f) continue;
            float r = dt / u;
            if (r >= 40f && r <= 520f) rates.add(r);
        }
        if (rates.size() < 4) return 165f;
        java.util.Collections.sort(rates);
        return Math.max(60f, Math.min(360f, rates.get(rates.size() / 2)));
    }

    private long estimateLineSingDurationMs(String text) {
        float units = countTextUnits(text);
        if (units <= 0.1f) return 1200L;
        long est = Math.round(units * trackMedianMsPerUnit);
        return Math.max(900L, Math.min(10_500L, est));
    }

    private void alignRight(Row row, float maxW) {
        for (int i = 0; i < row.lines.size(); i++) {
            VisualLine vl = row.lines.get(i);
            vl.offsetX = Math.max(0f, maxW - vl.width);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && w != oldw) {
            rebuildLayoutsIfNeeded(true);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (rows.isEmpty() && data != null && data.hasContent()) {
            rebuildLayoutsIfNeeded(true);
        }
        if (rows.isEmpty()) return;

        long nowNs = SystemClock.elapsedRealtimeNanos();
        float dt = lastFrameNs == 0L ? 0.016f : Math.min(0.05f, Math.max(0.001f, (nowNs - lastFrameNs) / 1e9f));
        lastFrameNs = nowNs;

        LyricsConfig.Snapshot cfg = LyricsConfig.get();
        boolean isSynced = data != null && data.isSynced();
        // Smooth monotonic visual clock (prevents resume/tick backward jitter)
        if (!smoothClockInit) {
            smoothPosMs = targetPosMs;
            smoothClockInit = true;
        } else if (isPlaying) {
            double err = targetPosMs - smoothPosMs;
            double rate = 1.0; // position is real playback time
            if (Math.abs(err) > 650.0) {
                smoothPosMs = targetPosMs;
            } else if (err < 0.0) {
                rate *= Math.max(0.65, 1.0 + err / 600.0);
                smoothPosMs += dt * 1000.0 * rate;
            } else {
                rate *= Math.min(1.35, 1.0 + err / 450.0);
                smoothPosMs += dt * 1000.0 * rate;
            }
        } else {
            smoothPosMs = targetPosMs;
        }
        long trackPosMs = Math.round(smoothPosMs) + syncOffsetMs;

        // 1. Resolve active row & line index
        int nextActiveRow = -1;
        int nextActiveLine = -1;
        if (isSynced) {
            for (int i = 0; i < rows.size(); i++) {
                Row r = rows.get(i);
                if (r.isCredits) continue;
                long effStart = effectiveMs(r.startMs);
                long effEnd = effectiveMs(r.endMs);
                if (r.isInterlude) {
                    if (cfg.animWaitingDots && effStart <= trackPosMs && trackPosMs < effEnd - 120L) {
                        nextActiveRow = i;
                    }
                    continue;
                }
                if (r.isBackground && !r.soloBackground) continue;
                if (effStart <= trackPosMs + 160L) {
                    if (r.lineIndex < 0 || r.lineIndex != nextActiveLine) nextActiveRow = i;
                    nextActiveLine = r.lineIndex;
                } else {
                    break;
                }
            }
            if (nextActiveRow < 0) {
                nextActiveRow = 0;
                Row first = rows.get(0);
                if (!first.isInterlude && !first.isCredits) nextActiveLine = first.lineIndex;
            }
        }
        activeRowIdx = nextActiveRow;
        activeLineIdx = nextActiveLine;
        // While the waiting dots are active the previous line must not stay highlighted
        boolean groupActive = isSynced && activeRowIdx >= 0 && !rows.get(activeRowIdx).isInterlude;

        // 2. Dynamic iOS-like sizing, breathing vertical gaps, opacity, and blur radius
        float baseGap = dp(cfg.lineGapDp);
        float extraFocusGap = cfg.animDynamicSpacing ? dp(11f) : 0f;
        float optCenter = getOpticalCenterY();
        boolean animMoving = false;
        boolean hardwareBlurOk = cfg.animBlurInactive && Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated();

        float cursorY = 0f;
        float activeRowCenterContentY = 0f;

        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            float tgtH = r.contentHeight;
            float tgtScale = 1.0f;
            float tgtAlpha = 0.90f;
            float tgtBlur = 0f;

            if (r.isInterlude) {
                boolean activeWait = isSynced && cfg.animWaitingDots && i == activeRowIdx;
                tgtH = activeWait ? r.contentHeight : 0f;
                tgtAlpha = activeWait ? 1f : 0f;
                tgtScale = activeWait ? 1f : 0.65f;
            } else if (r.isCredits) {
                tgtAlpha = 0.56f;
                tgtScale = 1.0f;
            } else if (isSynced) {
                int absD = activeRowIdx >= 0 ? Math.abs(i - activeRowIdx) : 0;
                boolean isBg = r.isBackground;
                boolean isAct = (i == activeRowIdx)
                        || (groupActive && r.lineIndex >= 0 && r.lineIndex == activeLineIdx);

                if (cfg.animDynamicSpacing) {
                    if (isAct) tgtScale = 1.0f;
                    else if (absD == 1) tgtScale = 0.935f;
                    else if (absD == 2) tgtScale = 0.895f;
                    else tgtScale = 0.86f;
                } else {
                    tgtScale = isAct ? 1.0f : 0.97f;
                }

                if (userScrolling) {
                    tgtAlpha = isAct ? 1.0f : (isBg ? 0.68f : 0.82f);
                    tgtBlur = 0f;
                } else if (isAct) {
                    tgtAlpha = isBg ? 0.86f : 1.0f;
                    tgtBlur = 0f;
                } else {
                    boolean passed = i < activeRowIdx;
                    if (absD == 1) tgtAlpha = passed ? 0.36f : 0.52f;
                    else if (absD == 2) tgtAlpha = passed ? 0.28f : 0.38f;
                    else tgtAlpha = 0.22f;
                    if (isBg) tgtAlpha *= 0.72f;
                    if (hardwareBlurOk && cfg.blurStrengthDp > 0.1f) {
                        float maxBlur = dp(cfg.blurStrengthDp);
                        float dirWeight = passed ? 1.25f : 0.48f; // прошлые сильнее, следующие чётче
                        tgtBlur = Math.min(dp(6.5f), maxBlur * (Math.min(absD, 3) / 3f) * dirWeight);
                    }
                }
            }

            float kFast = 1f - (float) Math.exp(-dt * 11f);
            float kSlow = 1f - (float) Math.exp(-dt * 7.5f);
            r.curHeight += (tgtH - r.curHeight) * kFast;
            r.curScale += (tgtScale - r.curScale) * kSlow;
            r.curAlpha += (tgtAlpha - r.curAlpha) * kSlow;
            r.curBlur += (tgtBlur - r.curBlur) * kFast;

            if (Math.abs(r.curHeight - tgtH) > 0.3f
                    || Math.abs(r.curScale - tgtScale) > 0.002f
                    || Math.abs(r.curAlpha - tgtAlpha) > 0.006f
                    || Math.abs(r.curBlur - tgtBlur) > 0.1f) {
                animMoving = true;
            }

            boolean sameGroupPrev = i > 0 && r.lineIndex >= 0
                    && r.lineIndex == rows.get(i - 1).lineIndex;
            boolean sameGroupNext = i + 1 < rows.size() && r.lineIndex >= 0
                    && r.lineIndex == rows.get(i + 1).lineIndex;
            boolean activeDots = i == activeRowIdx && r.isInterlude;
            boolean inGroup = groupActive && r.lineIndex >= 0 && r.lineIndex == activeLineIdx;
            boolean isGroupStart = isSynced && (activeDots || (inGroup && !sameGroupPrev));
            boolean isGroupEnd = isSynced && (activeDots || (inGroup && !sameGroupNext));

            float topGap = sameGroupPrev ? dp(1f) : baseGap;
            if (cfg.animDynamicSpacing && isGroupStart && i > 0) {
                topGap += extraFocusGap;
            }
            if (i > 0 && r.curHeight > 0.5f) {
                cursorY += topGap;
            }
            float yPos = cursorY;
            if (i == activeRowIdx) {
                activeRowCenterContentY = yPos + r.curHeight * 0.5f;
            }
            r.targetTopY = yPos;
            cursorY += r.curHeight;
            if (cfg.animDynamicSpacing && isGroupEnd && r.curHeight > 0.5f) {
                cursorY += extraFocusGap;
            }
        }

        float totalContentH = cursorY;
        float padTop = isSynced ? optCenter : dp(16f);
        float padBot = isSynced ? Math.max(dp(120f), h - optCenter) : dp(42f);
        maxScrollY = Math.max(0f, totalContentH + padTop + padBot - h);

        // 3. Smooth scroll positioning
        if (scroller.computeScrollOffset()) {
            wasFlinging = true;
            scrollY = Math.max(0f, Math.min(maxScrollY, scroller.getCurrY()));
            targetScrollY = scrollY;
            animMoving = true;
            if (userScrolling) notifyScrollSeekCandidate();
        } else {
            if (wasFlinging) {
                wasFlinging = false;
                if (userScrolling && !fingerDown) {
                    listener.onManualScrollStateChanged(true, false);
                }
            }
            if (!userScrolling && isSynced) {
                targetScrollY = Math.max(0f, Math.min(maxScrollY, (padTop + activeRowCenterContentY) - optCenter));
                float kScroll = 1f - (float) Math.exp(-dt * 8.5f);
                scrollY += (targetScrollY - scrollY) * kScroll;
                if (Math.abs(scrollY - targetScrollY) > 0.4f) {
                    animMoving = true;
                } else {
                    scrollY = targetScrollY;
                }
            } else {
                scrollY = Math.max(0f, Math.min(maxScrollY, scrollY));
            }
        }

        // 4. Staggered ripple spring Y positioning + Draw
        float sidePad = dp(28f);
        float maxTextW = Math.max(dp(120f), w - sidePad * 2f);
        boolean cascade = isSynced && cfg.animCascadeScroll && !userScrolling;

        int saveLayer = canvas.saveLayer(0f, 0f, w, h, null);

        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            float desiredScreenY = (padTop + r.targetTopY) - scrollY;
            if (!r.layoutInitialized) {
                r.curTopY = desiredScreenY;
                r.velY = 0f;
                r.layoutInitialized = true;
            } else if (cascade) {
                int absD = activeRowIdx >= 0 ? Math.abs(i - activeRowIdx) : 0;
                float stiffness = 210f / (1f + 0.19f * Math.min(absD, 6));
                float damping = 2f * (float) Math.sqrt(stiffness) * 0.92f;
                float force = -stiffness * (r.curTopY - desiredScreenY) - damping * r.velY;
                r.velY += force * dt;
                r.curTopY += r.velY * dt;
                if (Math.abs(r.curTopY - desiredScreenY) > 0.35f || Math.abs(r.velY) > 2f) {
                    animMoving = true;
                }
            } else {
                r.curTopY = desiredScreenY;
                r.velY = 0f;
            }

            if (r.curHeight < 0.8f || r.curAlpha < 0.01f) continue;
            if (r.curTopY + r.curHeight < -dp(60f) || r.curTopY > h + dp(60f)) continue;

            if (r.isInterlude) {
                drawWaitingDots(canvas, r, sidePad, maxTextW, cfg.centerAlign, trackPosMs);
                continue;
            }

            boolean isActLead = groupActive && r.lineIndex >= 0 && r.lineIndex == activeLineIdx
                    && !r.isBackground && !r.isCredits;
            float pivotX = cfg.centerAlign
                    ? (w * 0.5f)
                    : (r.oppositeAligned ? (w - sidePad) : sidePad);
            float pivotY = r.curHeight * 0.5f;

            boolean useBlur = hardwareBlurOk && r.curBlur >= 0.35f && !isActLead;
            if (useBlur) {
                int bPad = Math.round(dp(12f));
                int nw = w + bPad * 2;
                int nh = Math.max(1, Math.round(r.curHeight) + bPad * 2);
                if (r.blurHolder == null) r.blurHolder = new Api31RowBlur();
                Api31RowBlur bh = (Api31RowBlur) r.blurHolder;
                Canvas rc = bh.begin(nw, nh, r.curBlur);
                try {
                    rc.save();
                    rc.translate(bPad, bPad);
                    drawRowContent(rc, i, r, sidePad, pivotX, pivotY, isActLead, trackPosMs, cfg);
                    rc.restore();
                } finally {
                    bh.endAndDraw(canvas, -bPad, r.curTopY - bPad);
                }
            } else {
                int cs = canvas.save();
                canvas.translate(0f, r.curTopY);
                drawRowContent(canvas, i, r, sidePad, pivotX, pivotY, isActLead, trackPosMs, cfg);
                canvas.restoreToCount(cs);
            }
        }

        // Smooth top & bottom alpha edge masks (zero allocations)
        if (fadePx > 1f) {
            edgeFadePaint.setXfermode(dstOutMode);
            fadeMatrix.setScale(1f, fadePx);
            topFadeShader.setLocalMatrix(fadeMatrix);
            edgeFadePaint.setShader(topFadeShader);
            canvas.drawRect(0f, 0f, w, fadePx, edgeFadePaint);

            fadeMatrix.setScale(1f, fadePx);
            fadeMatrix.postTranslate(0f, h - fadePx);
            botFadeShader.setLocalMatrix(fadeMatrix);
            edgeFadePaint.setShader(botFadeShader);
            canvas.drawRect(0f, h - fadePx, w, h, edgeFadePaint);
            edgeFadePaint.setXfermode(null);
            edgeFadePaint.setShader(null);
        }

        canvas.restoreToCount(saveLayer);

        if ((isPlaying || animMoving) && isAttachedToWindow() && getWindowVisibility() == VISIBLE) {
            postInvalidateOnAnimation();
        }
    }

    private void drawRowContent(Canvas c, int rowIdx, Row r, float sidePad, float pivotX, float pivotY,
                                boolean isActLead, long trackPosMs, LyricsConfig.Snapshot cfg) {
        c.save();
        c.scale(r.curScale, r.curScale, pivotX, pivotY);

        Paint p = r.isCredits ? creditPaint : (r.isBackground ? bgVocalPaint : leadPaint);
        int baseAlpha = Math.round(255f * Math.max(0f, Math.min(1f, r.curAlpha)));

        boolean drawSyllables = (isActLead || (r.isBackground && r.lineIndex == activeLineIdx))
                && cfg.animSyllable && !useRomanized && data != null && data.isSyllableSynced();

        boolean isInActiveGroup = data != null && data.isSynced() && r.lineIndex >= 0
                && r.lineIndex == activeLineIdx && activeRowIdx >= 0
                && !rows.get(activeRowIdx).isInterlude;
        boolean drawLineAnim = isInActiveGroup && !drawSyllables && !r.isCredits
                && cfg.activeLineAnim != LyricsConfig.LINE_ANIM_OFF;

        if (drawLineAnim) {
            int gStart = rowIdx;
            int gEnd = rowIdx;
            while (gStart > 0 && rows.get(gStart - 1).lineIndex == r.lineIndex && !rows.get(gStart - 1).isInterlude) {
                gStart--;
            }
            while (gEnd + 1 < rows.size() && rows.get(gEnd + 1).lineIndex == r.lineIndex && !rows.get(gEnd + 1).isInterlude) {
                gEnd++;
            }
            long effStart = effectiveMs(r.startMs);
            long effDur = Math.max(700L, Math.round(computeGroupDurationMs(gStart, gEnd)
                    / (Math.abs(playbackSpeed - 1.0f) < 0.005f ? 1.0f : playbackSpeed)));
            float groupProg = Math.max(0f, Math.min(1f, (trackPosMs - effStart) / (float) effDur));

            if (cfg.activeLineAnim == LyricsConfig.LINE_ANIM_SWEEP
                    || cfg.activeLineAnim == LyricsConfig.LINE_ANIM_SHIMMER) {
                float totalUnits = 0f;
                float beforeUnits = 0f;
                float myUnits = 0f;
                for (int gi = gStart; gi <= gEnd; gi++) {
                    float u = Math.max(1f, rowTotalWidth(rows.get(gi)));
                    if (gi < rowIdx) beforeUnits += u;
                    else if (gi == rowIdx) myUnits = u;
                    totalUnits += u;
                }
                float segStart = beforeUnits / Math.max(1f, totalUnits);
                float segEnd = (beforeUnits + myUnits) / Math.max(1f, totalUnits);
                float localProg = Math.max(0f, Math.min(1f,
                        (groupProg - segStart) / Math.max(0.01f, segEnd - segStart)));
                drawAnimatedActiveRow(c, r, p, baseAlpha, sidePad, pivotX, pivotY, localProg, cfg.activeLineAnim);
            } else {
                // Wave & Breathe animate the whole group in unison
                drawAnimatedActiveRow(c, r, p, baseAlpha, sidePad, pivotX, pivotY, groupProg, cfg.activeLineAnim);
            }
            c.restore();
            return;
        }

        for (int li = 0; li < r.lines.size(); li++) {
            VisualLine vl = r.lines.get(li);
            float baseX = sidePad + vl.offsetX;

            if (!drawSyllables) {
                p.setShader(null);
                p.setAlpha(baseAlpha);
                c.drawText(vl.fullText, baseX, vl.baselineY, p);
                continue;
            }

            for (int si = 0; si < vl.segs.size(); si++) {
                WordSeg seg = vl.segs.get(si);
                float sx = baseX + seg.x;
                if (!seg.isSyllableTimed) {
                    p.setShader(null);
                    p.setAlpha(baseAlpha);
                    c.drawText(seg.text, sx, vl.baselineY, p);
                    continue;
                }

                long st = effectiveMs(seg.startMs);
                long en = Math.max(st + 60L, effectiveMs(seg.endMs));
                long dur = en - st;
                float prog;
                if (trackPosMs <= st) prog = 0f;
                else if (trackPosMs >= en) prog = 1f;
                else prog = (trackPosMs - st) / (float) dur;

                float liftY = 0f;
                float wordScale = 1f;
                if (cfg.animWordLiftGlow && prog > 0f && prog < 1f) {
                    float bell = (float) Math.sin(prog * Math.PI);
                    liftY = -dp(2.4f) * bell;
                    wordScale = 1f + 0.042f * bell;
                } else if (cfg.animWordLiftGlow && prog >= 1f && trackPosMs < en + 320L) {
                    float tail = 1f - ((trackPosMs - en) / 320f);
                    liftY = -dp(0.9f) * tail;
                    wordScale = 1f + 0.015f * tail;
                }

                boolean isHeldGlow = cfg.animWordLiftGlow && dur >= 820L && prog > 0.05f && trackPosMs < en + 280L;

                c.save();
                if (liftY != 0f || wordScale != 1f) {
                    float wx = sx + seg.width * 0.5f;
                    float wy = vl.baselineY - p.getTextSize() * 0.3f;
                    c.translate(0f, liftY);
                    c.scale(wordScale, wordScale, wx, wy);
                }

                if (isHeldGlow) {
                    float glowBell = prog < 1f
                            ? (float) Math.sin(prog * Math.PI)
                            : Math.max(0f, 1f - (trackPosMs - en) / 280f);
                    int qAlpha = (Math.round(136f * glowBell) >> 4) << 4;
                    if (qAlpha > 0) {
                        int glowCol = (accentColor & 0x00FFFFFF) | (qAlpha << 24);
                        int glowKey = glowCol ^ Math.round(p.getTextSize());
                        if (glowKey != lastGlowKey) {
                            lastGlowKey = glowKey;
                            glowPaint.setTextSize(p.getTextSize());
                            glowPaint.setShadowLayer(dp(11f), 0f, 0f, glowCol);
                        }
                        glowPaint.setColor(glowCol);
                        c.drawText(seg.text, sx, vl.baselineY, glowPaint);
                    }
                }

                if (prog <= 0.001f) {
                    p.setShader(null);
                    p.setAlpha(Math.round(baseAlpha * 0.39f));
                    c.drawText(seg.text, sx, vl.baselineY, p);
                } else if (prog >= 0.999f) {
                    p.setShader(null);
                    p.setAlpha(baseAlpha);
                    c.drawText(seg.text, sx, vl.baselineY, p);
                } else {
                    float edgeW = Math.max(dp(10f), Math.min(dp(26f), seg.width * 0.55f));
                    float edgeX = sx - edgeW + (seg.width + edgeW) * prog;
                    sweepMatrix.setScale(edgeW, 1f);
                    sweepMatrix.postTranslate(edgeX, 0f);
                    sweepGradient.setLocalMatrix(sweepMatrix);
                    p.setAlpha(baseAlpha);
                    p.setShader(sweepGradient);
                    c.drawText(seg.text, sx, vl.baselineY, p);
                    p.setShader(null);
                }

                c.restore();
            }
        }
        c.restore();
    }

    private void drawWaitingDots(Canvas c, Row r, float sidePad, float maxW, boolean center, long trackPosMs) {
        long st = effectiveMs(r.startMs);
        long en = effectiveMs(r.endMs);
        long dur = Math.max(500L, en - st);
        float p = Math.max(0f, Math.min(1f, (trackPosMs - st) / (float) dur));

        float rBase = dp(4.8f);
        float gap = dp(16f);
        float totalW = gap * 2f + rBase * 2f;
        float startX = center ? (sidePad + (maxW - totalW) * 0.5f + rBase) : (sidePad + rBase + dp(2f));
        float cy = r.curTopY + r.curHeight * 0.5f;

        float fadeEnv = p > 0.90f ? (1f - (p - 0.90f) / 0.10f) : 1f;
        float breathe = (float) (0.5 + 0.5 * Math.sin(trackPosMs / 360.0));

        for (int d = 0; d < 3; d++) {
            float segStart = d / 3f;
            float segEnd = (d + 1) / 3f;
            float fill = Math.max(0f, Math.min(1f, (p - segStart) / (segEnd - segStart)));
            float radius = rBase * (0.86f + 0.28f * fill + 0.08f * breathe) * (0.65f + 0.35f * fadeEnv);
            float bounceY = -dp(2.2f) * (float) Math.sin(fill * Math.PI);
            int alpha = Math.round(r.curAlpha * fadeEnv * (78f + 177f * fill));
            dotPaint.setColor(0xFFFFFFFF);
            dotPaint.setAlpha(Math.max(0, Math.min(255, alpha)));
            c.drawCircle(startX + d * gap, cy + bounceY, radius, dotPaint);
        }
    }

    // ---------------------------------------------------------------- Touch, Scroll & Tap Handling

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        boolean isSynced = data != null && data.isSynced();

        if (action == MotionEvent.ACTION_DOWN) {
            scroller.forceFinished(true);
            downRawX = ev.getRawX();
            downRawY = ev.getRawY();
            lastRawY = downRawY;
            startedInSideMargin = ev.getX() < sideCloseMarginPx
                    || ev.getX() > getWidth() - sideCloseMarginPx;
            fingerDown = true;
            draggingScroll = false;
            handingOffClose = false;
            recycleDownEvent();
            savedDownEvent = MotionEvent.obtain(ev);
            recycleVt();
            vt = VelocityTracker.obtain();
            vt.addMovement(ev);
            if (getParent() != null && scrollY > 1f) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            return true;
        }

        if (handingOffClose) {
            boolean handled = listener.onTopPullCloseEvent(ev);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                handingOffClose = false;
                fingerDown = false;
                recycleVt();
                recycleDownEvent();
            }
            return handled;
        }

        if (vt != null) vt.addMovement(ev);

        if (action == MotionEvent.ACTION_MOVE) {
            float dx = ev.getRawX() - downRawX;
            float dy = ev.getRawY() - downRawY;
            float stepY = ev.getRawY() - lastRawY;
            lastRawY = ev.getRawY();

            if (!draggingScroll) {
                boolean pullDown = dy > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.15f;
                if (pullDown && (startedInSideMargin || scrollY <= 1.5f)) {
                    handingOffClose = true;
                    if (savedDownEvent != null) {
                        listener.onTopPullCloseEvent(savedDownEvent);
                        recycleDownEvent();
                    }
                    return listener.onTopPullCloseEvent(ev);
                }
                if (startedInSideMargin) {
                    return true; // боковые полосы только для закрытия, без скролла
                }
                if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 0.85f) {
                    draggingScroll = true;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    if (!userScrolling && isSynced) {
                        userScrolling = true;
                        listener.onManualScrollStateChanged(true, true);
                    }
                } else {
                    return true;
                }
            }

            if (draggingScroll) {
                scrollY = Math.max(0f, Math.min(maxScrollY, scrollY - stepY));
                if (userScrolling) notifyScrollSeekCandidate();
                invalidate();
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            fingerDown = false;
            float vy = 0f;
            if (vt != null) {
                vt.computeCurrentVelocity(1000, maxFlingVel);
                vy = vt.getYVelocity();
                recycleVt();
            }
            recycleDownEvent();

            if (draggingScroll) {
                draggingScroll = false;
                if (Math.abs(vy) > minFlingVel && maxScrollY > 0f) {
                    wasFlinging = true;
                    scroller.fling(0, Math.round(scrollY), 0, -Math.round(vy),
                            0, 0, 0, Math.round(maxScrollY));
                }
                if (isSynced) {
                    listener.onManualScrollStateChanged(userScrolling, false);
                }
                invalidate();
                return true;
            }

            boolean fromMargin = startedInSideMargin;
            startedInSideMargin = false;
            if (action == MotionEvent.ACTION_UP) {
                if (fromMargin) listener.onEmptyTap();
                else handleTap(ev.getY(), isSynced);
            }
            return true;
        }

        return super.onTouchEvent(ev);
    }

    private void handleTap(float tapY, boolean isSynced) {
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (r.curHeight < 2f) continue;
            if (tapY >= r.curTopY - dp(6f) && tapY <= r.curTopY + r.curHeight + dp(6f)) {
                if (r.isCredits && !r.creditUrl.isEmpty()) {
                    openUrl(r.creditUrl);
                    return;
                }
                if (isSynced && !r.isInterlude && !r.isCredits && r.lineIndex >= 0) {
                    long seekMs = Math.max(0L, effectiveMs(r.startMs) - syncOffsetMs);
                    listener.onSeekRequested(seekMs);
                    resumeAutoScroll();
                    return;
                }
            }
        }
        listener.onEmptyTap();
    }

    private void notifyScrollSeekCandidate() {
        if (data == null || !data.isSynced()) return;
        float optCenter = getOpticalCenterY();
        int bestLine = -1;
        long bestStart = -1L;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (r.isInterlude || r.isCredits || r.isBackground || r.lineIndex < 0) continue;
            float mid = r.curTopY + r.curHeight * 0.5f;
            float d = Math.abs(mid - optCenter);
            if (d < bestDist) {
                bestDist = d;
                bestLine = r.lineIndex;
                bestStart = r.startMs;
            }
        }
        if (bestLine >= 0) {
            long displayMs = Math.max(0L, effectiveMs(bestStart) - syncOffsetMs);
            listener.onScrollSeekCandidate(bestLine, displayMs);
        }
    }

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void recycleVt() {
        if (vt != null) {
            vt.recycle();
            vt = null;
        }
    }

    private void recycleDownEvent() {
        if (savedDownEvent != null) {
            savedDownEvent.recycle();
            savedDownEvent = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        recycleVt();
        recycleDownEvent();
        super.onDetachedFromWindow();
    }

    private float dp(float v) {
        return v * density;
    }
}