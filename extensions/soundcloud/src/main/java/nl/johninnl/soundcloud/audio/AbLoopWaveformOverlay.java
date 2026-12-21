package nl.johninnl.soundcloud.audio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import java.util.Locale;
import java.util.WeakHashMap;

/**
 * Interactive A-B Loop markers & range highlight attached directly inside SoundCloud's WaveformView.
 * Also provides static clipping & grayscale layer helpers called by WaveformView.drawChild().
 */
public final class AbLoopWaveformOverlay extends View {

    private static final String TAG = "morphe_ab_waveform_overlay";
    private static final int ACCENT = 0xFFFF6214;

    private static final WeakHashMap<View, AbLoopWaveformOverlay> OVERLAYS = new WeakHashMap<>();
    private static final WeakHashMap<View, Long> PAGE_DURATIONS = new WeakHashMap<>();

    private static final Paint GRAY_LAYER_PAINT = new Paint();
    private static volatile int idWaveformProgress;
    private static volatile int idDragViewHolder;
    private static volatile int idDragView;
    private static volatile int idTrackPageWaveform;
    private static volatile boolean idsResolved;

    static {
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(0f);
        // Slightly dim desaturated waveform bars outside [A, B] in A-B Only mode.
        float[] m = cm.getArray();
        for (int i = 0; i < 15; i++) m[i] *= 0.62f;
        GRAY_LAYER_PAINT.setColorFilter(new ColorMatrixColorFilter(cm));
        GRAY_LAYER_PAINT.setAlpha(155);
    }

    private final View waveformView;
    private final float density;
    private final Paint bandFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgeLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tipBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF badgeRect = new RectF();
    private final RectF tipRect = new RectF();

    private boolean isCurrentPage;
    private long pageDurationMs;
    private int draggingHandle; // 0 = none, 1 = A, 2 = B
    private float lastScrollKey = Float.NaN;
    private long lastDrawnA = Long.MIN_VALUE;
    private long lastDrawnB = Long.MIN_VALUE;
    private boolean lastLoopOnly;
    private boolean lastEnabled;

    private final ViewTreeObserver.OnPreDrawListener scrollTracker = () -> {
        syncIfScrollChanged();
        return true;
    };

    private AbLoopWaveformOverlay(View waveformView) {
        super(waveformView.getContext());
        this.waveformView = waveformView;
        this.density = waveformView.getResources().getDisplayMetrics().density;
        setTag(TAG);

        bandFillPaint.setStyle(Paint.Style.FILL);
        bandFillPaint.setColor(0x24FF6214);

        edgeLinePaint.setStyle(Paint.Style.STROKE);
        edgeLinePaint.setStrokeWidth(2.0f * density);
        edgeLinePaint.setColor(ACCENT);

        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setColor(ACCENT);

        badgeTextPaint.setColor(0xFFFFFFFF);
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
        badgeTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
        badgeTextPaint.setTextSize(10.5f * density);

        tipBgPaint.setStyle(Paint.Style.FILL);
        tipBgPaint.setColor(0xEE141418);

        setHapticFeedbackEnabled(true);
    }

    private static void ensureIds(Context ctx) {
        if (idsResolved || ctx == null) return;
        String pkg = ctx.getPackageName();
        idTrackPageWaveform = ctx.getResources().getIdentifier("track_page_waveform", "id", pkg);
        idWaveformProgress = ctx.getResources().getIdentifier("waveform_progress", "id", pkg);
        idDragViewHolder = ctx.getResources().getIdentifier("drag_view_holder", "id", pkg);
        idDragView = ctx.getResources().getIdentifier("drag_view", "id", pkg);
        idsResolved = true;
    }

    // ------------------------------------------------------------ Attachment from TrackPagePresenter

    public static void attachToPage(View pageView, boolean isCurrent, long durationMs) {
        if (pageView == null) return;
        ensureIds(pageView.getContext());
        if (idTrackPageWaveform == 0) return;

        if (durationMs > 0L) {
            PAGE_DURATIONS.put(pageView, durationMs);
            if (isCurrent) AbLoopController.onTrackDurationKnown(durationMs);
        }

        View wf = pageView.findViewById(idTrackPageWaveform);
        if (!(wf instanceof ViewGroup)) return;

        AbLoopWaveformOverlay overlay = OVERLAYS.get(wf);
        if (overlay == null) {
            View existing = wf.findViewWithTag(TAG);
            if (existing instanceof AbLoopWaveformOverlay) {
                overlay = (AbLoopWaveformOverlay) existing;
            } else {
                overlay = new AbLoopWaveformOverlay(wf);
                ((ViewGroup) wf).addView(overlay, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            OVERLAYS.put(wf, overlay);
        }
        overlay.isCurrentPage = isCurrent;
        if (durationMs > 0L) overlay.pageDurationMs = durationMs;
        overlay.invalidate();
        wf.invalidate();
    }

    public static void onPageSelected(View pageView) {
        if (pageView == null) return;
        ensureIds(pageView.getContext());
        Long dur = PAGE_DURATIONS.get(pageView);
        if (dur != null && dur > 0L) {
            AbLoopController.onTrackDurationKnown(dur);
        }
        View wf = idTrackPageWaveform != 0 ? pageView.findViewById(idTrackPageWaveform) : null;
        for (AbLoopWaveformOverlay ov : OVERLAYS.values()) {
            if (ov != null) {
                ov.isCurrentPage = (ov.waveformView == wf);
                ov.invalidate();
                ov.waveformView.invalidate();
            }
        }
    }

    public static void onPageDeselected(View pageView) {
        if (pageView == null || idTrackPageWaveform == 0) return;
        View wf = pageView.findViewById(idTrackPageWaveform);
        AbLoopWaveformOverlay ov = wf != null ? OVERLAYS.get(wf) : null;
        if (ov != null) {
            ov.isCurrentPage = false;
            ov.invalidate();
            wf.invalidate();
        }
    }

    public static void refreshAll() {
        for (AbLoopWaveformOverlay ov : OVERLAYS.values()) {
            if (ov != null) {
                ov.invalidate();
                ov.waveformView.invalidate();
            }
        }
    }

    // ------------------------------------------------------------ Grayscale masking helpers (called by WaveformView.drawChild)

    public static boolean shouldGrayMaskChild(View wfView, Canvas canvas, View child) {
        if (wfView == null || canvas == null || child == null) return false;
        ensureIds(wfView.getContext());
        if (idWaveformProgress == 0 || child.getId() != idWaveformProgress) return false;
        AbLoopWaveformOverlay ov = OVERLAYS.get(wfView);
        if (ov == null || !ov.isCurrentPage) return false;
        AudioSettingsSnapshot s = AudioProfileStore.getActiveSettings();
        return s.isAbLoopActive() && s.abLoopOnly && ov.resolveDurationMs() > 0L && ov.resolvePlayableWidth() > 0f;
    }

    public static void clipInsideRange(View wfView, Canvas canvas) {
        AbLoopWaveformOverlay ov = OVERLAYS.get(wfView);
        if (ov == null) return;
        AudioSettingsSnapshot s = AudioProfileStore.getActiveSettings();
        float xA = ov.timeToX(s.abPointAMs);
        float xB = ov.timeToX(s.abPointBMs);
        float left = Math.max(0f, Math.min(xA, xB));
        float right = Math.min(wfView.getWidth(), Math.max(xA, xB));
        canvas.clipRect(left, 0f, right, wfView.getHeight());
    }

    public static int saveGrayLayer(View wfView, Canvas canvas, boolean leftSide) {
        AbLoopWaveformOverlay ov = OVERLAYS.get(wfView);
        if (ov == null) return -1;
        AudioSettingsSnapshot s = AudioProfileStore.getActiveSettings();
        float w = wfView.getWidth();
        float h = wfView.getHeight();
        float xA = ov.timeToX(s.abPointAMs);
        float xB = ov.timeToX(s.abPointBMs);
        float left = leftSide ? 0f : Math.max(0f, Math.min(w, xB));
        float right = leftSide ? Math.max(0f, Math.min(w, xA)) : w;
        if (right - left <= 0.5f) return -1;
        return canvas.saveLayer(left, 0f, right, h, GRAY_LAYER_PAINT);
    }

    // ------------------------------------------------------------ Lifecycle & Drawing

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnPreDrawListener(scrollTracker);
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(scrollTracker);
        super.onDetachedFromWindow();
    }

    private void syncIfScrollChanged() {
        if (!isCurrentPage) return;
        AudioSettingsSnapshot s = AudioProfileStore.getActiveSettings();
        boolean show = s.abPointAMs >= 0L || s.abPointBMs >= 0L;
        float scrollKey = show ? readEffectiveScrollX() : Float.NaN;
        if (Float.compare(scrollKey, lastScrollKey) != 0
                || lastDrawnA != s.abPointAMs
                || lastDrawnB != s.abPointBMs
                || lastLoopOnly != s.abLoopOnly
                || lastEnabled != s.abLoopEnabled) {
            lastScrollKey = scrollKey;
            lastDrawnA = s.abPointAMs;
            lastDrawnB = s.abPointBMs;
            lastLoopOnly = s.abLoopOnly;
            lastEnabled = s.abLoopEnabled;
            invalidate();
            if (s.abLoopOnly && s.isAbLoopActive()) {
                waveformView.invalidate();
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!isCurrentPage) return;
        AudioSettingsSnapshot s = AudioProfileStore.getActiveSettings();
        if (s.abPointAMs < 0L && s.abPointBMs < 0L) return;
        if (resolveDurationMs() <= 0L || resolvePlayableWidth() <= 0f) return;

        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        boolean hasA = s.abPointAMs >= 0L;
        boolean hasB = s.abPointBMs >= 0L;
        float xA = hasA ? timeToX(s.abPointAMs) : -1f;
        float xB = hasB ? timeToX(s.abPointBMs) : -1f;

        if (hasA && hasB) {
            float l = Math.max(0f, Math.min(xA, xB));
            float r = Math.min(w, Math.max(xA, xB));
            if (r > l) {
                bandFillPaint.setColor(s.abLoopEnabled ? 0x26FF6214 : 0x14FFFFFF);
                canvas.drawRect(l, 0f, r, h, bandFillPaint);
                edgeLinePaint.setColor(s.abLoopEnabled ? ACCENT : 0x88FFFFFF);
                edgeLinePaint.setStrokeWidth(1.5f * density);
                canvas.drawLine(l, 1f * density, r, 1f * density, edgeLinePaint);
                canvas.drawLine(l, h - 1f * density, r, h - 1f * density, edgeLinePaint);
            }
        }

        int markerColor = s.abLoopEnabled ? ACCENT : 0xAAFFFFFF;
        edgeLinePaint.setColor(markerColor);
        edgeLinePaint.setStrokeWidth(2.0f * density);
        badgeBgPaint.setColor(markerColor);

        if (hasA) drawMarker(canvas, xA, h, "A", s.abPointAMs, draggingHandle == 1);
        if (hasB) drawMarker(canvas, xB, h, "B", s.abPointBMs, draggingHandle == 2);
    }

    private void drawMarker(Canvas canvas, float x, int h, String label, long ms, boolean showTip) {
        if (x < -24f * density || x > getWidth() + 24f * density) return;
        canvas.drawLine(x, 0f, x, h, edgeLinePaint);

        float bw = 18f * density;
        float bh = 16f * density;
        float left = Math.max(1f * density, Math.min(getWidth() - bw - 1f * density, x - bw * 0.5f));
        badgeRect.set(left, 2f * density, left + bw, 2f * density + bh);
        canvas.drawRoundRect(badgeRect, 5f * density, 5f * density, badgeBgPaint);

        Paint.FontMetrics fm = badgeTextPaint.getFontMetrics();
        float textY = badgeRect.centerY() - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(label, badgeRect.centerX(), textY, badgeTextPaint);

        if (showTip) {
            String txt = formatTimeCompact(ms);
            float tw = badgeTextPaint.measureText(txt) + 10f * density;
            float th = 18f * density;
            float tx = Math.max(2f * density, Math.min(getWidth() - tw - 2f * density, x - tw * 0.5f));
            float ty = badgeRect.bottom + 4f * density;
            tipRect.set(tx, ty, tx + tw, ty + th);
            canvas.drawRoundRect(tipRect, 6f * density, 6f * density, tipBgPaint);
            canvas.drawText(txt, tipRect.centerX(),
                    tipRect.centerY() - (fm.ascent + fm.descent) * 0.5f, badgeTextPaint);
        }
    }

    // ------------------------------------------------------------ Handle dragging

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!isCurrentPage) return false;
        AudioSettingsSnapshot s = AudioProfileStore.getActiveSettings();
        if (s.abPointAMs < 0L && s.abPointBMs < 0L) return false;
        long dur = resolveDurationMs();
        if (dur <= 0L || resolvePlayableWidth() <= 0f) return false;

        int action = ev.getActionMasked();
        float x = ev.getX();

        if (action == MotionEvent.ACTION_DOWN) {
            float hitSlop = 22f * density;
            float dA = s.abPointAMs >= 0L ? Math.abs(x - timeToX(s.abPointAMs)) : Float.MAX_VALUE;
            float dB = s.abPointBMs >= 0L ? Math.abs(x - timeToX(s.abPointBMs)) : Float.MAX_VALUE;
            if (Math.min(dA, dB) > hitSlop) {
                return false;
            }
            draggingHandle = dA <= dB ? 1 : 2;
            disallowAllParents(true);
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            invalidate();
            return true;
        }

        if (draggingHandle == 0) return false;

        if (action == MotionEvent.ACTION_MOVE) {
            long newMs = xToTime(x);
            AudioSettingsSnapshot cur = AudioProfileStore.getActiveSettings();
            if (draggingHandle == 1) {
                if (cur.abPointBMs >= 0L && newMs > cur.abPointBMs) {
                    // Swap A <-> B cleanly while keeping finger attached to the crossed handle.
                    draggingHandle = 2;
                    AbLoopController.setPoints(cur.abPointBMs, newMs);
                } else {
                    AbLoopController.setPointA(newMs);
                }
            } else {
                if (cur.abPointAMs >= 0L && newMs < cur.abPointAMs) {
                    draggingHandle = 1;
                    AbLoopController.setPoints(newMs, cur.abPointAMs);
                } else {
                    AbLoopController.setPointB(newMs);
                }
            }
            invalidate();
            waveformView.invalidate();
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            draggingHandle = 0;
            disallowAllParents(false);
            invalidate();
            return true;
        }
        return false;
    }

    private void disallowAllParents(boolean disallow) {
        ViewParent p = getParent();
        int hops = 0;
        while (p != null && hops++ < 8) {
            p.requestDisallowInterceptTouchEvent(disallow);
            p = p.getParent();
        }
    }

    // ------------------------------------------------------------ Coordinate math

    private long resolveDurationMs() {
        long d = AbLoopController.getDurationMs();
        return d > 0L ? d : pageDurationMs;
    }

    private float readEffectiveScrollX() {
        if (idDragViewHolder == 0) return 0f;
        View sv = waveformView.findViewById(idDragViewHolder);
        if (sv == null) return 0f;
        return sv.getScrollX() - sv.getTranslationX();
    }

    private float resolvePlayableWidth() {
        if (idDragView == 0) return 0f;
        View dv = waveformView.findViewById(idDragView);
        if (dv == null) return 0f;
        return Math.max(0f, dv.getWidth() - waveformView.getWidth());
    }

    private float timeToX(long ms) {
        long dur = resolveDurationMs();
        float playable = resolvePlayableWidth();
        if (dur <= 0L || playable <= 0f) return 0f;
        float wfCenter = waveformView.getWidth() * 0.5f;
        float originX = wfCenter - readEffectiveScrollX();
        return (float) (originX + (ms / (double) dur) * playable);
    }

    private long xToTime(float x) {
        long dur = resolveDurationMs();
        float playable = resolvePlayableWidth();
        if (dur <= 0L || playable <= 0f) return 0L;
        float wfCenter = waveformView.getWidth() * 0.5f;
        float originX = wfCenter - readEffectiveScrollX();
        double frac = (x - originX) / playable;
        if (frac < 0.0) frac = 0.0;
        else if (frac > 1.0) frac = 1.0;
        return Math.round(frac * dur);
    }

    private static String formatTimeCompact(long ms) {
        long mins = ms / 60_000L;
        long secs = (ms % 60_000L) / 1000L;
        long cs = (ms % 1000L) / 10L;
        return String.format(Locale.US, "%d:%02d.%02d", mins, secs, cs);
    }
}
