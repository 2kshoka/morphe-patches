package nl.johninnl.soundcloud.lyrics;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class LyricsOverlayController {

    private static final long AUTO_RESUME_DELAY_MS = 4500L;
    private static final long SCROLL_SEEK_IDLE_MS = 220L;
    private static final long UI_SEARCH_TIMEOUT_MS = 10000L;
    private static final float WAVEFORM_SCALE_Y = 0.56f;

    private static volatile String persistedOpenTrackKey = "";

    private final View rootView;
    private final Context ctx;
    private final float density;
    private final int touchSlop;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArgbEvaluator argbEvaluator = new ArgbEvaluator();

    // Discovered SoundCloud views
    private View artworkView;
    private View artworkOverlayDark;
    private View trackPageBackground;
    private View topBar;
    private View closeIndicatorBtn;
    private View followTopBtn;
    private View bottomBar;
    private View footerControls;
    private View waveformContainer;
    private View waveformVisibleView;
    private View trackInfo;
    private View playControls;
    private View timestampView;
    private View scrubComments;
    private View scrubReactions;
    private View quickComments;
    private View followerExclusive;

    // Injected UI
    private ImageView blurFallbackView;
    private View dimScrimView;
    private FrameLayout overlayRoot;
    private LinearLayout headerBar;
    private LinearLayout titleCol;
    private LinearLayout toolsRow;
    private TextView headerTitleView;
    private TextView headerSubView;
    private TextView offsetMinusBtn;
    private TextView offsetCenterBtn;
    private TextView offsetPlusBtn;
    private TextView romanizeBtn;
    private View scrollSeekBtn;
    private View editBtn;
    private LyricsScrollView scrollView;
    private LinearLayout linesContainer;

    private LinearLayout statusBox;
    private TextView statusTextView;
    private LinearLayout statusActionsRow;

    private View centerGuideLine;
    private TextView centerTimeBadge;
    private ImageView returnFab;

    // State
    private LyricsModels.TrackInfo boundTrack;
    private String boundTrackKey = "";
    private LyricsModels.LyricsData currentLyrics;
    private boolean romanized;
    private boolean hasNonLatin;
    private LyricsRomanizer.ScriptType scriptType = LyricsRomanizer.ScriptType.LATIN;
    private List<String> romanizedSyncedLines;
    private String romanizedPlainBlock;
    private boolean romanizeFetchInFlight;

    private boolean scrollSeekMode;
    private int syncOffsetMs;
    private int activeFetchToken;

    private final List<TextView> lineViews = new ArrayList<>();
    private final List<ValueAnimator> colorAnimators = new ArrayList<>();
    private int activeLineIdx = -1;
    private boolean userScrolling;
    private boolean isFingerOnScroll;
    private int pendingScrollSeekIdx = -1;
    private int lastScrollHeight = -1;
    private float lastFabRotation = 0f;

    private float openProgress;
    private boolean isDraggingOpenClose;
    private ValueAnimator transitionAnimator;
    private ObjectAnimator scrollAnimator;
    private float cachedWaveDeltaY = Float.NaN;

    private final Runnable resumeAutoScrollTask = () -> {
        userScrolling = false;
        updateReturnFabVisibility();
        hideScrollSeekGuide();
        scrollToActiveLine(true);
    };

    private final Runnable scrollSeekIdleTask = () -> {
        if (scrollSeekMode && !isFingerOnScroll && pendingScrollSeekIdx >= 0
                && currentLyrics != null && pendingScrollSeekIdx < currentLyrics.syncedLines.size()) {
            long targetMs = Math.max(0L, currentLyrics.syncedLines.get(pendingScrollSeekIdx).timeMs - syncOffsetMs);
            LyricsBridge.seekTo(targetMs);
            userScrolling = false;
            updateReturnFabVisibility();
            hideScrollSeekGuide();
        }
    };

    private final Runnable searchTimeoutTask = () -> {
        if ((currentLyrics == null || currentLyrics.notFound) && statusBox != null && statusBox.getVisibility() == View.VISIBLE) {
            showStatus(str("morphe_lyrics_timeout", "Lyrics not found (timed out).", "Текст не найден (таймаут)."), true);
        }
    };

    private final Runnable tickerTask = new Runnable() {
        @Override
        public void run() {
            if (openProgress > 0.05f && isShownOnScreen()) {
                updateActiveLineFromPlayback();
                main.postDelayed(this, 45L);
            }
        }
    };

    public LyricsOverlayController(View rootPageView) {
        this.rootView = rootPageView;
        this.ctx = rootPageView.getContext();
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        this.scrollSeekMode = LyricsCache.isScrollSeekEnabled(ctx);
        locateSoundCloudViews();
        buildOverlayUi();
        attachSwipeUpTriggers();
    }

    public boolean isOpen() {
        return openProgress > 0.02f;
    }

    public void bindTrack(LyricsModels.TrackInfo track) {
        if (track == null || !track.isValid()) return;
        String newKey = LyricsNormalizer.buildCacheKey(track.artist, track.title);
        boolean sameTrack = newKey.equals(boundTrackKey);
        this.boundTrack = track;
        this.boundTrackKey = newKey;
        this.syncOffsetMs = LyricsCache.getOffsetMs(ctx, newKey);

        if (!sameTrack) {
            this.currentLyrics = null;
            this.romanizedSyncedLines = null;
            this.romanizedPlainBlock = null;
            this.romanizeFetchInFlight = false;
            this.activeLineIdx = -1;
            this.userScrolling = false;
        }

        if (newKey.equals(persistedOpenTrackKey)) {
            restoreOpenSync();
        } else if (isOpen() && !sameTrack) {
            loadLyricsForBoundTrack(false);
        }
    }

    public void onPageSelected() {
        if (!boundTrackKey.isEmpty() && boundTrackKey.equals(persistedOpenTrackKey)) {
            restoreOpenSync();
        } else if (isOpen() && currentLyrics == null && boundTrack != null) {
            loadLyricsForBoundTrack(false);
        }
    }

    public void onPageDeselected() {
        hideVisualOverlayOnly();
    }

    public void onPlayerSlide(float slideOffset) {
        if (slideOffset < 0.96f) {
            if (boundTrackKey.equals(persistedOpenTrackKey)) {
                float fade = Math.max(0f, Math.min(1f, (slideOffset - 0.72f) / 0.24f));
                applyTransitionProgress(fade);
            } else if (isOpen()) {
                hideVisualOverlayOnly();
            }
        } else {
            if (!boundTrackKey.isEmpty() && boundTrackKey.equals(persistedOpenTrackKey)) {
                restoreOpenSync();
            }
        }
    }

    /** Runs synchronously (called right before TrackPagePresenter.a/l return) so there is zero 1-frame flash. */
    private void restoreOpenSync() {
        if (boundTrackKey.isEmpty() || !boundTrackKey.equals(persistedOpenTrackKey)) return;
        if (isMiniPlayerShowing()) return;
        if (!isOpen()) {
            prepareOverlayForOpen();
            applyTransitionProgress(1f);
            main.removeCallbacks(tickerTask);
            main.post(tickerTask);
        } else {
            if (currentLyrics == null) loadLyricsForBoundTrack(false);
            applyTransitionProgress(1f);
        }
        if (overlayRoot != null) overlayRoot.post(this::updateOverlayMargins);
    }

    public void closeImmediate() {
        persistedOpenTrackKey = "";
        hideVisualOverlayOnly();
    }

    private void hideVisualOverlayOnly() {
        if (transitionAnimator != null) {
            transitionAnimator.cancel();
            transitionAnimator = null;
        }
        if (scrollAnimator != null) {
            scrollAnimator.cancel();
            scrollAnimator = null;
        }
        main.removeCallbacks(tickerTask);
        main.removeCallbacks(resumeAutoScrollTask);
        main.removeCallbacks(scrollSeekIdleTask);
        main.removeCallbacks(searchTimeoutTask);
        userScrolling = false;
        isFingerOnScroll = false;
        applyTransitionProgress(0f);
    }

    public void destroy() {
        hideVisualOverlayOnly();
    }

    // ---------------------------------------------------------------- Localization (strings.xml + ru auto-fallback)

    private String str(String resName, String enFallback, String ruFallback) {
        int id = ctx.getResources().getIdentifier(resName, "string", ctx.getPackageName());
        if (id != 0) {
            try {
                String v = ctx.getResources().getString(id);
                if (v != null && !v.isEmpty()) return v;
            } catch (Throwable ignored) {}
        }
        return isRussianLocale() ? ruFallback : enFallback;
    }

    private boolean isRussianLocale() {
        try {
            Locale loc = ctx.getResources().getConfiguration().getLocales().get(0);
            if (loc != null && "ru".equalsIgnoreCase(loc.getLanguage())) return true;
        } catch (Throwable ignored) {}
        return "ru".equalsIgnoreCase(Locale.getDefault().getLanguage());
    }

    // ---------------------------------------------------------------- View Discovery & UI Construction

    private View findByName(String idName) {
        int id = ctx.getResources().getIdentifier(idName, "id", ctx.getPackageName());
        return id != 0 ? rootView.findViewById(id) : null;
    }

    private void locateSoundCloudViews() {
        artworkView = findByName("track_page_artwork");
        artworkOverlayDark = findByName("artwork_overlay_dark");
        trackPageBackground = findByName("track_page_background");
        topBar = findByName("player_expanded_top_bar");
        closeIndicatorBtn = findByName("player_close_indicator");
        followTopBtn = findByName("player_toggle_btn_follow");
        bottomBar = findByName("player_bottom_bar");
        footerControls = findByName("footer_controls");
        waveformVisibleView = findByName("track_page_waveform");
        waveformContainer = findByName("waveform_container");
        if (waveformContainer == null) waveformContainer = waveformVisibleView;
        trackInfo = findByName("track_info");
        playControls = findByName("play_controls");
        timestampView = findByName("timestamp");
        scrubComments = findByName("scrub_comment_holder");
        scrubReactions = findByName("scrub_reactions_holder");
        quickComments = findByName("quick_comments_compose_view");
        followerExclusive = findByName("track_page_follower_exclusive");
    }

    private ViewGroup findPageContainer() {
        if (artworkView != null && artworkView.getParent() instanceof ViewGroup) {
            return (ViewGroup) artworkView.getParent();
        }
        if (rootView instanceof ViewGroup) return (ViewGroup) rootView;
        return null;
    }

    private void buildOverlayUi() {
        ViewGroup host = findPageContainer();
        if (host == null) return;

        host.setClipChildren(false);

        int insertIdx = artworkOverlayDark != null
                ? host.indexOfChild(artworkOverlayDark) + 1
                : (artworkView != null ? host.indexOfChild(artworkView) + 1 : 0);
        if (insertIdx < 0) insertIdx = 0;

        blurFallbackView = new ImageView(ctx);
        blurFallbackView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        blurFallbackView.setVisibility(View.GONE);
        blurFallbackView.setAlpha(0f);
        host.addView(blurFallbackView, insertIdx, matchParentParams(host));

        // dimScrimView sits behind waveform & bottomBar; high drag threshold prevents accidental close when tapping under waveform
        dimScrimView = new View(ctx);
        dimScrimView.setBackgroundColor(0x9908080B);
        dimScrimView.setVisibility(View.GONE);
        dimScrimView.setAlpha(0f);
        dimScrimView.setClickable(true);
        dimScrimView.setOnTouchListener(new OverlayCloseTouchListener(true, true));
        host.addView(dimScrimView, insertIdx + 1, matchParentParams(host));

        overlayRoot = new FrameLayout(ctx);
        overlayRoot.setVisibility(View.GONE);
        overlayRoot.setAlpha(0f);
        overlayRoot.setClickable(true);
        overlayRoot.setFocusable(true);
        overlayRoot.setOnTouchListener(new OverlayCloseTouchListener(true, false));
        host.addView(overlayRoot, insertIdx + 2, matchParentParams(host));

        LinearLayout column = new LinearLayout(ctx);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setClipChildren(false);
        overlayRoot.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        headerBar = new LinearLayout(ctx);
        headerBar.setOrientation(LinearLayout.VERTICAL);
        headerBar.setClipChildren(false);
        headerBar.setClipToPadding(false);
        headerBar.setPadding(dp(16), 0, dp(16), dp(4));
        headerBar.setClickable(true);
        headerBar.setOnTouchListener(new OverlayCloseTouchListener(true, false));
        column.addView(headerBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setGravity(Gravity.CENTER_VERTICAL);
        headerBar.addView(titleCol, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        headerTitleView = new TextView(ctx);
        headerTitleView.setTextColor(0xFFFFFFFF);
        headerTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        headerTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        headerTitleView.setSingleLine(true);
        headerTitleView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(headerTitleView);

        headerSubView = new TextView(ctx);
        headerSubView.setTextColor(0xAAFFFFFF);
        headerSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        headerSubView.setSingleLine(true);
        headerSubView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(headerSubView);

        toolsRow = new LinearLayout(ctx);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        toolsRow.setGravity(Gravity.CENTER_VERTICAL);
        toolsRow.setClipChildren(false);
        toolsRow.setClipToPadding(false);
        toolsRow.setVisibility(View.GONE);
        headerBar.addView(toolsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        offsetMinusBtn = createOffsetStepBtn("-0.1s", -100, 0);
        toolsRow.addView(offsetMinusBtn);
        offsetCenterBtn = createOffsetStepBtn("0.0s", 0, dp(3));
        toolsRow.addView(offsetCenterBtn);
        offsetPlusBtn = createOffsetStepBtn("+0.1s", 100, dp(3));
        toolsRow.addView(offsetPlusBtn);

        View spacer = new View(ctx);
        toolsRow.addView(spacer, new LinearLayout.LayoutParams(0, dp(1), 1f));

        romanizeBtn = createCornerTextPill("Aa");
        romanizeBtn.setVisibility(View.GONE);
        romanizeBtn.setOnClickListener(v -> {
            romanized = !romanized;
            updateTextPillStyle(romanizeBtn, romanized);
            if (romanized) ensureOnlineRomanizationIfNeeded();
            renderLyricsContent();
        });
        toolsRow.addView(romanizeBtn);

        scrollSeekBtn = createIconPill(new ThreeBarsArrowDrawable());
        scrollSeekBtn.setVisibility(View.GONE);
        updateViewPillStyle(scrollSeekBtn, scrollSeekMode);
        scrollSeekBtn.setOnClickListener(v -> {
            scrollSeekMode = !scrollSeekMode;
            LyricsCache.setScrollSeekEnabled(ctx, scrollSeekMode);
            updateViewPillStyle(scrollSeekBtn, scrollSeekMode);
            if (!scrollSeekMode) hideScrollSeekGuide();
            updateReturnFabVisibility();
        });
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        ssLp.leftMargin = dp(4);
        toolsRow.addView(scrollSeekBtn, ssLp);

        editBtn = createIconPill(new EditPencilDrawable());
        editBtn.setVisibility(View.GONE);
        updateViewPillStyle(editBtn, false);
        editBtn.setOnClickListener(v -> openEditLyricsDialog());
        LinearLayout.LayoutParams edLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        edLp.leftMargin = dp(4);
        toolsRow.addView(editBtn, edLp);

        FrameLayout bodyBox = new FrameLayout(ctx);
        column.addView(bodyBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        scrollView = new LyricsScrollView(ctx);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setVerticalFadingEdgeEnabled(true);
        scrollView.setFadingEdgeLength(dp(26));
        scrollView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        scrollView.setFillViewport(true);
        scrollView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = b - t;
            if (h > 0 && h != lastScrollHeight) {
                lastScrollHeight = h;
                applyDynamicCenterPadding(h);
                scrollView.post(() -> scrollToActiveLine(false));
            }
        });
        bodyBox.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        linesContainer = new LinearLayout(ctx);
        linesContainer.setOrientation(LinearLayout.VERTICAL);
        linesContainer.setClipChildren(false);
        linesContainer.setClipToPadding(false);
        linesContainer.setPadding(dp(20), dp(110), dp(20), dp(110));
        scrollView.addView(linesContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statusBox = new LinearLayout(ctx);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setGravity(Gravity.CENTER);
        statusBox.setPadding(dp(24), dp(24), dp(24), dp(24));
        statusBox.setVisibility(View.GONE);
        statusBox.setOnTouchListener(new OverlayCloseTouchListener(true, false));

        statusTextView = new TextView(ctx);
        statusTextView.setTextColor(0xDDFFFFFF);
        statusTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        statusTextView.setGravity(Gravity.CENTER);
        statusBox.addView(statusTextView);

        statusActionsRow = new LinearLayout(ctx);
        statusActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        statusActionsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(14);
        statusBox.addView(statusActionsRow, rowLp);

        statusActionsRow.addView(createStatusActionBtn(
                str("morphe_lyrics_btn_search_manual", "Search manually", "Найти вручную"),
                v -> openManualSearchDialog(), 0));
        statusActionsRow.addView(createStatusActionBtn(
                str("morphe_lyrics_btn_enter", "Enter lyrics", "Ввести текст"),
                v -> openEditLyricsDialog(), dp(8)));
        statusActionsRow.addView(createStatusActionBtn(
                str("morphe_lyrics_btn_retry", "Retry", "Повторить"),
                v -> retryFreshSearch(), dp(8)));

        bodyBox.addView(statusBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        centerGuideLine = new View(ctx);
        centerGuideLine.setBackgroundColor(0x66FF5500);
        centerGuideLine.setVisibility(View.GONE);
        FrameLayout.LayoutParams guideLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1), Gravity.CENTER_VERTICAL);
        guideLp.leftMargin = dp(18);
        guideLp.rightMargin = dp(80);
        bodyBox.addView(centerGuideLine, guideLp);

        centerTimeBadge = new TextView(ctx);
        centerTimeBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        centerTimeBadge.setTypeface(Typeface.DEFAULT_BOLD);
        centerTimeBadge.setTextColor(0xFFFFFFFF);
        centerTimeBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0xAAFF5500);
        badgeBg.setStroke(dp(1), 0xCCFF5500);
        badgeBg.setCornerRadius(dp(12));
        centerTimeBadge.setBackground(badgeBg);
        centerTimeBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL | Gravity.END);
        badgeLp.rightMargin = dp(16);
        bodyBox.addView(centerTimeBadge, badgeLp);

        returnFab = createReturnFab();
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(
                dp(38), dp(38), Gravity.BOTTOM | Gravity.END);
        fabLp.rightMargin = dp(18);
        fabLp.bottomMargin = dp(10);
        bodyBox.addView(returnFab, fabLp);
    }

    private TextView createStatusActionBtn(String label, View.OnClickListener listener, int leftMarginPx) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x33FFFFFF);
        bg.setCornerRadius(dp(16));
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = leftMarginPx;
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private TextView createCornerTextPill(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(32), dp(32)));
        updateTextPillStyle(tv, false);
        return tv;
    }

    private View createIconPill(Drawable icon) {
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setImageDrawable(icon);
        return iv;
    }

    private void updateTextPillStyle(TextView tv, boolean active) {
        updateViewPillStyle(tv, active);
        tv.setTextColor(0xFFFFFFFF);
    }

    private void updateViewPillStyle(View v, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (active) {
            bg.setColor(0x99FF5500);
            bg.setStroke(dp(1), 0xCCFF5500);
        } else {
            bg.setColor(0x28FFFFFF);
        }
        v.setBackground(bg);
    }

    private TextView createOffsetStepBtn(String label, int deltaMs, int leftMarginPx) {
        TextView b = new TextView(ctx);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(0xEEFFFFFF);
        b.setPadding(dp(8), dp(4), dp(8), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x28FFFFFF);
        bg.setCornerRadius(dp(16));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        lp.leftMargin = leftMarginPx;
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> {
            if (boundTrack == null) return;
            syncOffsetMs = (deltaMs == 0) ? 0 : Math.max(-15000, Math.min(15000, syncOffsetMs + deltaMs));
            LyricsCache.setOffsetMs(ctx, boundTrackKey, syncOffsetMs);
            refreshOffsetLabel();
            updateActiveLineFromPlayback();
        });
        return b;
    }

    private ImageView createReturnFab() {
        ImageView fab = new ImageView(ctx);
        fab.setScaleType(ImageView.ScaleType.CENTER);
        fab.setImageDrawable(new DownArrowDrawable());
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x38FFFFFF);
        fab.setBackground(bg);
        fab.setVisibility(View.GONE);
        fab.setAlpha(0f);
        fab.setClickable(true);
        fab.setOnClickListener(v -> {
            main.removeCallbacks(resumeAutoScrollTask);
            userScrolling = false;
            hideScrollSeekGuide();
            updateReturnFabVisibility();
            scrollToActiveLine(true);
        });
        return fab;
    }

    private final class DownArrowDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        DownArrowDrawable() {
            p.setColor(0xFFFFFFFF);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(dp(2f));
        }

        @Override
        public void draw(Canvas canvas) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float halfStem = dp(5.5f);
            float head = dp(4.5f);
            canvas.drawLine(cx, cy - halfStem, cx, cy + halfStem, p);
            path.reset();
            path.moveTo(cx - head, cy + halfStem - head);
            path.lineTo(cx, cy + halfStem);
            path.lineTo(cx + head, cy + halfStem - head);
            canvas.drawPath(path, p);
        }

        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return dp(20); }
        @Override public int getIntrinsicHeight() { return dp(20); }
    }

    private final class ThreeBarsArrowDrawable extends Drawable {
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tri = new Path();

        ThreeBarsArrowDrawable() {
            barPaint.setColor(0xFFFFFFFF);
            barPaint.setStyle(Paint.Style.STROKE);
            barPaint.setStrokeCap(Paint.Cap.ROUND);
            barPaint.setStrokeWidth(dp(1.7f));
            arrowPaint.setColor(0xFFFFFFFF);
            arrowPaint.setStyle(Paint.Style.FILL);
        }

        @Override
        public void draw(Canvas canvas) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float left = cx - dp(6.5f);
            float right = cx + dp(6.5f);
            float gap = dp(4.2f);

            barPaint.setAlpha(170);
            canvas.drawLine(left, cy - gap, right, cy - gap, barPaint);
            canvas.drawLine(left, cy + gap, right, cy + gap, barPaint);

            barPaint.setAlpha(255);
            float arrowTipX = cx + dp(7.0f);
            float arrowBaseX = cx + dp(2.2f);
            canvas.drawLine(left, cy, arrowBaseX, cy, barPaint);

            tri.reset();
            tri.moveTo(arrowTipX, cy);
            tri.lineTo(arrowBaseX - dp(0.5f), cy - dp(2.8f));
            tri.lineTo(arrowBaseX - dp(0.5f), cy + dp(2.8f));
            tri.close();
            canvas.drawPath(tri, arrowPaint);
        }

        @Override public void setAlpha(int alpha) { barPaint.setAlpha(alpha); arrowPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { barPaint.setColorFilter(cf); arrowPaint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return dp(20); }
        @Override public int getIntrinsicHeight() { return dp(20); }
    }

    private final class EditPencilDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        EditPencilDrawable() {
            p.setColor(0xFFFFFFFF);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(dp(1.6f));
        }

        @Override
        public void draw(Canvas canvas) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float s = dp(5.0f);
            path.reset();
            path.moveTo(cx - s, cy + s);
            path.lineTo(cx - s + dp(1.4f), cy + s - dp(3.8f));
            path.lineTo(cx + s - dp(2.0f), cy - s);
            path.lineTo(cx + s, cy - s + dp(2.0f));
            path.lineTo(cx - s + dp(3.8f), cy + s - dp(1.4f));
            path.close();
            canvas.drawPath(path, p);
        }

        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return dp(18); }
        @Override public int getIntrinsicHeight() { return dp(18); }
    }

    private ViewGroup.LayoutParams matchParentParams(ViewGroup host) {
        if (host instanceof RelativeLayout) {
            return new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        return new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    // ---------------------------------------------------------------- Dialogs

    private void applyWhiteDialogButtons(AlertDialog dlg) {
        dlg.setOnShowListener(d -> {
            int[] ids = {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL};
            for (int id : ids) {
                Button b = dlg.getButton(id);
                if (b != null) b.setTextColor(0xFFFFFFFF);
            }
        });
    }

    private void openManualSearchDialog() {
        if (boundTrack == null) return;
        final EditText input = new EditText(ctx);
        input.setSingleLine(true);
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0x88FFFFFF);
        input.setHint(str("morphe_lyrics_dialog_search_hint", "Artist - Track title", "Исполнитель - Название трека"));
        input.setText(LyricsNormalizer.buildEditableSearchQuery(boundTrack.artist, boundTrack.title));
        input.setSelection(input.getText().length());

        FrameLayout box = new FrameLayout(ctx);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        box.addView(input);

        AlertDialog dlg = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(str("morphe_lyrics_dialog_search_title", "Search lyrics manually", "Ручной поиск текста"))
                .setView(box)
                .setPositiveButton(str("morphe_lyrics_btn_search", "Search", "Найти"), (d, w) -> {
                    String q = input.getText().toString().trim();
                    if (q.isEmpty()) return;
                    showStatus(String.format(
                            str("morphe_lyrics_searching_query", "Searching \"%s\"…", "Поиск «%s»…"), q), false);
                    final String targetKey = boundTrackKey;
                    final long dur = boundTrack.durationMs;
                    LyricsProviders.searchManualAsync(ctx, targetKey, q, dur, (data, err) -> {
                        if (!targetKey.equals(boundTrackKey)) return;
                        if (data == null || !data.hasContent()) {
                            showStatus(err
                                    ? str("morphe_lyrics_manual_network_err",
                                        "Connection failed. Try again or enter lyrics.",
                                        "Ошибка сети. Попробуйте снова или введите текст.")
                                    : String.format(str("morphe_lyrics_no_match",
                                        "No match for \"%s\".", "Ничего не найдено по запросу «%s»."), q), true);
                            return;
                        }
                        applyLoadedLyrics(data);
                    });
                })
                .setNegativeButton(str("morphe_lyrics_btn_cancel", "Cancel", "Отмена"), null)
                .create();
        applyWhiteDialogButtons(dlg);
        dlg.show();
    }

    private void openEditLyricsDialog() {
        if (boundTrack == null) return;
        final EditText editor = new EditText(ctx);
        editor.setTextColor(0xFFFFFFFF);
        editor.setHintTextColor(0x88FFFFFF);
        editor.setHint(str("morphe_lyrics_dialog_edit_hint",
                "Paste plain lyrics or LRC ([00:12.34] line)...",
                "Вставьте обычный текст или LRC ([00:12.34] строка)…"));
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setMinLines(8);
        editor.setMaxLines(14);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        if (currentLyrics != null && currentLyrics.hasContent()) {
            editor.setText(currentLyrics.toEditableText());
        }

        FrameLayout box = new FrameLayout(ctx);
        box.setPadding(dp(18), dp(10), dp(18), dp(4));
        box.addView(editor);

        String title = (currentLyrics != null && currentLyrics.hasContent())
                ? str("morphe_lyrics_dialog_edit_title", "Edit lyrics", "Редактировать текст")
                : str("morphe_lyrics_dialog_enter_title", "Enter lyrics", "Ввести текст");

        AlertDialog dlg = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(str("morphe_lyrics_btn_save", "Save", "Сохранить"), (d, w) -> {
                    String raw = editor.getText().toString().trim();
                    if (raw.isEmpty()) return;
                    List<LyricsModels.Line> synced = LyricsProviders.parseLrc(raw);
                    LyricsModels.LyricsData custom = new LyricsModels.LyricsData(
                            synced,
                            synced.isEmpty() ? raw : "",
                            boundTrack.title,
                            boundTrack.artist,
                            LyricsModels.Source.MANUAL.label);
                    LyricsCache.put(ctx, boundTrackKey, custom);
                    applyLoadedLyrics(custom);
                })
                .setNeutralButton(str("morphe_lyrics_btn_search_online", "Search online", "Искать онлайн"),
                        (d, w) -> openManualSearchDialog())
                .setNegativeButton(str("morphe_lyrics_btn_cancel", "Cancel", "Отмена"), null)
                .create();
        applyWhiteDialogButtons(dlg);
        dlg.show();
    }

    private void retryFreshSearch() {
        if (boundTrack == null) return;
        LyricsCache.clearLyricsEntry(ctx, boundTrackKey);
        currentLyrics = null;
        loadLyricsForBoundTrack(true);
    }

    // ---------------------------------------------------------------- Gestures

    private void attachSwipeUpTriggers() {
        View.OnTouchListener swipeUp = new SwipeUpToOpenTouchListener();
        if (artworkView != null) artworkView.setOnTouchListener(swipeUp);
        if (artworkOverlayDark != null) artworkOverlayDark.setOnTouchListener(swipeUp);
        if (trackPageBackground != null) trackPageBackground.setOnTouchListener(swipeUp);
        if (trackInfo != null) trackInfo.setOnTouchListener(swipeUp);
    }

    private boolean isMiniPlayerShowing() {
        return footerControls != null && footerControls.getVisibility() == View.VISIBLE;
    }

    private void togglePlayPauseViaArtwork() {
        if (artworkView != null) {
            artworkView.performClick();
        }
    }

    private final class SwipeUpToOpenTouchListener implements View.OnTouchListener {
        private float downX, downY;
        private boolean tracking;
        private VelocityTracker vt;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if ((isOpen() && !isDraggingOpenClose) || isMiniPlayerShowing()) return false;
            int openSlop = Math.max(touchSlop * 2, dp(16));
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    tracking = false;
                    if (vt != null) vt.recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(ev);
                    return false;

                case MotionEvent.ACTION_MOVE:
                    if (vt != null) vt.addMovement(ev);
                    float dx = ev.getRawX() - downX;
                    float dy = ev.getRawY() - downY;
                    if (!tracking) {
                        if (-dy > openSlop && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                            tracking = true;
                            isDraggingOpenClose = true;
                            if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                            prepareOverlayForOpen();
                            if (transitionAnimator != null) transitionAnimator.cancel();
                        } else {
                            return false;
                        }
                    }
                    float dragRange = Math.max(dp(220), rootView.getHeight() * 0.42f);
                    float progress = Math.max(0f, Math.min(1f, (-dy) / dragRange));
                    applyTransitionProgress(progress);
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!tracking) {
                        recycleVt();
                        return false;
                    }
                    float vy = 0f;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        vy = vt.getYVelocity();
                    }
                    recycleVt();
                    tracking = false;
                    isDraggingOpenClose = false;
                    boolean shouldOpen = openProgress > 0.22f || vy < -600f;
                    persistedOpenTrackKey = shouldOpen ? boundTrackKey : "";
                    animateTo(shouldOpen ? 1f : 0f);
                    return true;
            }
            return false;
        }

        private void recycleVt() {
            if (vt != null) {
                vt.recycle();
                vt = null;
            }
        }
    }

    private final class OverlayCloseTouchListener implements View.OnTouchListener {
        private final boolean alwaysInterceptDownDrag;
        private final boolean highDragThreshold;
        private float downX, downY;
        private boolean movedBeyondSlop;
        private boolean draggingClose;
        private VelocityTracker vt;

        OverlayCloseTouchListener(boolean alwaysInterceptDownDrag, boolean highDragThreshold) {
            this.alwaysInterceptDownDrag = alwaysInterceptDownDrag;
            this.highDragThreshold = highDragThreshold;
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            int dragThreshold = highDragThreshold ? Math.max(touchSlop * 2, dp(18)) : touchSlop;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    movedBeyondSlop = false;
                    draggingClose = false;
                    if (vt != null) vt.recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(ev);
                    return alwaysInterceptDownDrag;

                case MotionEvent.ACTION_MOVE:
                    if (vt != null) vt.addMovement(ev);
                    float dx = ev.getRawX() - downX;
                    float dy = ev.getRawY() - downY;
                    if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                        movedBeyondSlop = true;
                    }
                    boolean atTop = scrollView == null || !scrollView.canScrollVertically(-1) || scrollView.getScrollY() <= 0;
                    boolean canCloseNow = alwaysInterceptDownDrag || atTop;
                    if (!draggingClose && canCloseNow && dy > dragThreshold && Math.abs(dy) > Math.abs(dx) * 1.25f) {
                        draggingClose = true;
                        isDraggingOpenClose = true;
                        if (transitionAnimator != null) transitionAnimator.cancel();
                    }
                    if (draggingClose) {
                        float dragRange = Math.max(dp(180), rootView.getHeight() * 0.35f);
                        float p = Math.max(0f, Math.min(1f, 1f - (dy / dragRange)));
                        applyTransitionProgress(p);
                        return true;
                    }
                    return false;

                case MotionEvent.ACTION_UP:
                    if (!draggingClose) {
                        if (alwaysInterceptDownDrag && !movedBeyondSlop && isOpen()) {
                            togglePlayPauseViaArtwork();
                        }
                        recycleVt();
                        return alwaysInterceptDownDrag;
                    }
                    float vy = 0f;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        vy = vt.getYVelocity();
                    }
                    recycleVt();
                    draggingClose = false;
                    isDraggingOpenClose = false;
                    boolean shouldClose = openProgress < 0.82f || vy > 450f;
                    if (shouldClose) {
                        persistedOpenTrackKey = "";
                    }
                    animateTo(shouldClose ? 0f : 1f);
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    if (!draggingClose) {
                        recycleVt();
                        return false;
                    }
                    recycleVt();
                    draggingClose = false;
                    isDraggingOpenClose = false;
                    animateTo(openProgress < 0.82f ? 0f : 1f);
                    return true;
            }
            return false;
        }

        private void recycleVt() {
            if (vt != null) {
                vt.recycle();
                vt = null;
            }
        }
    }

    private final class LyricsScrollView extends ScrollView {
        private final OverlayCloseTouchListener closeDetector = new OverlayCloseTouchListener(false, false);

        LyricsScrollView(Context context) {
            super(context);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && getParent() != null) {
                // Keep vertical scroll inside lyrics when not at very top
                if (canScrollVertically(-1)) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
            if (closeDetector.onTouch(this, ev)) return true;
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (closeDetector.draggingClose || closeDetector.onTouch(this, ev)) return true;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                isFingerOnScroll = true;
                if (scrollAnimator != null) {
                    scrollAnimator.cancel();
                    scrollAnimator = null;
                }
                if (getParent() != null && canScrollVertically(-1)) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                isFingerOnScroll = true;
                if (currentLyrics != null && currentLyrics.isSynced()) {
                    markManualScrolling();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                isFingerOnScroll = false;
                if (action == MotionEvent.ACTION_UP && !closeDetector.movedBeyondSlop && isOpen()) {
                    togglePlayPauseViaArtwork();
                }
                if (scrollSeekMode && userScrolling) {
                    main.removeCallbacks(scrollSeekIdleTask);
                    main.postDelayed(scrollSeekIdleTask, SCROLL_SEEK_IDLE_MS);
                }
            }
            return super.onTouchEvent(ev);
        }

        @Override
        protected void onScrollChanged(int l, int t, int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            if (userScrolling) {
                updateFabDirectionArrow();
                if (scrollSeekMode && currentLyrics != null && currentLyrics.isSynced()) {
                    updateScrollSeekPreview();
                    if (!isFingerOnScroll) {
                        main.removeCallbacks(scrollSeekIdleTask);
                        main.postDelayed(scrollSeekIdleTask, SCROLL_SEEK_IDLE_MS);
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- Animations & Layout Alignment

    private void prepareOverlayForOpen() {
        updateOverlayMargins();
        cachedWaveDeltaY = computeWaveformDownDeltaY();
        if (currentLyrics == null && boundTrack != null) {
            loadLyricsForBoundTrack(false);
        }
    }

    private void updateOverlayMargins() {
        if (overlayRoot == null || rootView.getHeight() <= 0) return;

        int[] rootLoc = new int[2];
        rootView.getLocationInWindow(rootLoc);

        int topPadding = getStatusBarHeightFallback();
        int rightSafe = (topBar != null && topBar.getWidth() > 0)
                ? (topBar.getWidth() + dp(12))
                : dp(64);

        if (closeIndicatorBtn != null && closeIndicatorBtn.getHeight() > 0) {
            int[] closeLoc = new int[2];
            closeIndicatorBtn.getLocationInWindow(closeLoc);
            int closeCenterY = (closeLoc[1] - rootLoc[1]) + closeIndicatorBtn.getHeight() / 2;
            int titleH = titleCol.getHeight() > 0 ? titleCol.getHeight() : dp(44);
            topPadding = Math.max(dp(12), closeCenterY - titleH / 2);

            int closeLeft = closeLoc[0] - rootLoc[0];
            if (closeLeft > 0) {
                rightSafe = Math.max(rightSafe, rootView.getWidth() - closeLeft + dp(10));
            }
        }

        if (headerBar != null) {
            headerBar.setPadding(dp(16), topPadding, dp(16), dp(4));
        }
        if (titleCol != null) {
            titleCol.setPadding(0, 0, rightSafe, 0);
        }

        int toolsTopMargin = dp(8);
        if (followTopBtn != null && followTopBtn.getVisibility() == View.VISIBLE && followTopBtn.getHeight() > 0) {
            int[] followLoc = new int[2];
            followTopBtn.getLocationInWindow(followLoc);
            int followCenterY = (followLoc[1] - rootLoc[1]) + followTopBtn.getHeight() / 2;
            int titleH = titleCol.getHeight() > 0 ? titleCol.getHeight() : dp(44);
            int toolsH = toolsRow.getHeight() > 0 ? toolsRow.getHeight() : dp(32);
            toolsTopMargin = Math.max(dp(4), (followCenterY - toolsH / 2) - (topPadding + titleH));
        }
        if (toolsRow != null) {
            LinearLayout.LayoutParams tlp = (LinearLayout.LayoutParams) toolsRow.getLayoutParams();
            if (tlp.topMargin != toolsTopMargin) {
                tlp.topMargin = toolsTopMargin;
                toolsRow.setLayoutParams(tlp);
            }
            toolsRow.setPadding(0, 0, rightSafe, dp(2));
        }

        // Exact shrunken waveform visual top (no underestimation -> lyrics never touch waveform bars)
        int bottomLimit = computeShrunkenWaveformVisualTop();
        int bottomMargin = bottomLimit > 0
                ? Math.max(dp(90), rootView.getHeight() - bottomLimit + dp(14))
                : dp(155);

        ViewGroup.LayoutParams lp = overlayRoot.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            if (mlp.topMargin != 0 || mlp.bottomMargin != bottomMargin) {
                mlp.topMargin = 0;
                mlp.bottomMargin = bottomMargin;
                overlayRoot.setLayoutParams(mlp);
            }
        }
    }

    private int computeShrunkenWaveformVisualTop() {
        if (rootView.getHeight() <= 0) return 0;
        int[] rootLoc = new int[2];
        rootView.getLocationInWindow(rootLoc);

        int bottomBarTop;
        if (bottomBar != null && bottomBar.getVisibility() == View.VISIBLE && bottomBar.getHeight() > 0) {
            int[] barLoc = new int[2];
            bottomBar.getLocationInWindow(barLoc);
            bottomBarTop = (barLoc[1] - rootLoc[1]) - dp(10);
        } else {
            bottomBarTop = rootView.getHeight() - dp(68);
        }

        int waveH = waveformVisibleView != null && waveformVisibleView.getHeight() > 0
                ? Math.round(waveformVisibleView.getHeight() * WAVEFORM_SCALE_Y)
                : 0;
        int contH = waveformContainer != null && waveformContainer.getHeight() > 0
                ? Math.round(waveformContainer.getHeight() * WAVEFORM_SCALE_Y)
                : 0;
        int visH = Math.max(waveH, contH);
        if (visH <= 0) visH = dp(76);
        return bottomBarTop - visH;
    }

    private int getStatusBarHeightFallback() {
        int resId = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) {
            return ctx.getResources().getDimensionPixelSize(resId) + dp(4);
        }
        return dp(32);
    }

    private float computeWaveformDownDeltaY() {
        if (waveformContainer == null || rootView.getHeight() <= 0) return 0f;
        int[] waveLoc = new int[2];
        int[] rootLoc = new int[2];
        waveformContainer.getLocationInWindow(waveLoc);
        rootView.getLocationInWindow(rootLoc);

        float origCenterY = (waveLoc[1] - waveformContainer.getTranslationY() - rootLoc[1])
                + waveformContainer.getHeight() * 0.5f;

        float bottomLimit;
        if (bottomBar != null && bottomBar.getVisibility() == View.VISIBLE && bottomBar.getHeight() > 0) {
            int[] barLoc = new int[2];
            bottomBar.getLocationInWindow(barLoc);
            bottomLimit = (barLoc[1] - rootLoc[1]) - dp(10);
        } else {
            bottomLimit = rootView.getHeight() - dp(68);
        }

        float scaledHalf = (waveformContainer.getHeight() * WAVEFORM_SCALE_Y) * 0.5f;
        float targetCenterY = bottomLimit - scaledHalf;
        return Math.max(0f, targetCenterY - origCenterY);
    }

    private void animateTo(float target) {
        if (transitionAnimator != null) transitionAnimator.cancel();
        if (target > 0f && openProgress == 0f) {
            prepareOverlayForOpen();
        }
        transitionAnimator = ValueAnimator.ofFloat(openProgress, target);
        transitionAnimator.setDuration(260L);
        transitionAnimator.setInterpolator(new DecelerateInterpolator(1.7f));
        transitionAnimator.addUpdateListener(anim -> applyTransitionProgress((Float) anim.getAnimatedValue()));
        transitionAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                transitionAnimator = null;
                if (openProgress >= 0.99f) {
                    persistedOpenTrackKey = boundTrackKey;
                    overlayRoot.post(() -> updateOverlayMargins());
                    main.removeCallbacks(tickerTask);
                    main.post(tickerTask);
                } else if (openProgress <= 0.01f) {
                    main.removeCallbacks(tickerTask);
                }
            }
        });
        transitionAnimator.start();
    }

    private void applyTransitionProgress(float p) {
        this.openProgress = Math.max(0f, Math.min(1f, p));
        boolean visible = openProgress > 0.01f;

        LyricsBlurHelper.applyArtworkBlur(artworkView, blurFallbackView, openProgress);
        if (dimScrimView != null) {
            dimScrimView.setVisibility(visible ? View.VISIBLE : View.GONE);
            dimScrimView.setAlpha(openProgress);
        }

        if (overlayRoot != null) {
            overlayRoot.setVisibility(visible ? View.VISIBLE : View.GONE);
            overlayRoot.setAlpha(openProgress);
            overlayRoot.setTranslationY((1f - openProgress) * dp(28));
        }

        if (waveformContainer != null) {
            if (Float.isNaN(cachedWaveDeltaY) && visible) {
                cachedWaveDeltaY = computeWaveformDownDeltaY();
            }
            float deltaY = Float.isNaN(cachedWaveDeltaY) ? 0f : cachedWaveDeltaY;
            float scaleY = 1f - (1f - WAVEFORM_SCALE_Y) * openProgress;
            waveformContainer.setPivotX(waveformContainer.getWidth() * 0.5f);
            waveformContainer.setPivotY(waveformContainer.getHeight() * 0.5f);
            waveformContainer.setScaleY(scaleY);
            waveformContainer.setTranslationY(deltaY * openProgress);
        }

        float fadeOut = Math.max(0f, 1f - openProgress * 1.4f);
        setForegroundControlState(trackInfo, fadeOut, visible);
        setForegroundControlState(playControls, fadeOut, visible);
        setForegroundControlState(timestampView, fadeOut, visible);
        setForegroundControlState(scrubComments, fadeOut, visible);
        setForegroundControlState(scrubReactions, fadeOut, visible);
        setForegroundControlState(quickComments, fadeOut, visible);
        setForegroundControlState(followerExclusive, fadeOut, visible);

        if (!visible) {
            cachedWaveDeltaY = Float.NaN;
            LyricsBlurHelper.resetOverlay(artworkView, blurFallbackView);
        }
    }

    private static void setForegroundControlState(View v, float alpha, boolean lyricsVisible) {
        if (v == null) return;
        if (!lyricsVisible) {
            if (v.getVisibility() == View.INVISIBLE) v.setVisibility(View.VISIBLE);
            v.setAlpha(1f);
            v.setEnabled(true);
        } else {
            v.setAlpha(alpha);
            if (alpha <= 0.05f && v.getVisibility() == View.VISIBLE) {
                v.setVisibility(View.INVISIBLE);
            }
        }
    }

    // ---------------------------------------------------------------- Lyrics Loading & Rendering

    private void loadLyricsForBoundTrack(boolean forceRefresh) {
        if (boundTrack == null || !boundTrack.isValid()) return;
        final LyricsModels.TrackInfo target = boundTrack;
        final String targetKey = boundTrackKey;
        final int token = ++activeFetchToken;

        headerTitleView.setText(target.title);
        headerSubView.setText(target.artist.isEmpty()
                ? str("morphe_lyrics_searching_short", "Searching…", "Поиск…")
                : target.artist);
        toolsRow.setVisibility(View.GONE);
        romanizeBtn.setVisibility(View.GONE);
        scrollSeekBtn.setVisibility(View.GONE);
        editBtn.setVisibility(View.GONE);
        romanizedSyncedLines = null;
        romanizedPlainBlock = null;
        romanizeFetchInFlight = false;
        linesContainer.removeAllViews();
        lineViews.clear();
        activeLineIdx = -1;
        showStatus(str("morphe_lyrics_searching", "Searching lyrics…", "Поиск текста…"), false);

        if (forceRefresh) {
            LyricsCache.clearLyricsEntry(ctx, targetKey);
        }

        main.removeCallbacks(searchTimeoutTask);
        main.postDelayed(searchTimeoutTask, UI_SEARCH_TIMEOUT_MS);

        LyricsProviders.fetchAsync(ctx, target, (data, networkError) -> {
            if (token != activeFetchToken || !targetKey.equals(boundTrackKey)) return;
            main.removeCallbacks(searchTimeoutTask);

            if (data == null || data.notFound || !data.hasContent()) {
                headerSubView.setText(target.artist);
                showStatus(networkError
                        ? str("morphe_lyrics_network_error",
                            "Connection timed out or offline.", "Ошибка сети или нет подключения.")
                        : str("morphe_lyrics_not_found",
                            "Lyrics not found for this track.", "Текст для этого трека не найден."), true);
                return;
            }
            applyLoadedLyrics(data);
        });
    }

    private void applyLoadedLyrics(LyricsModels.LyricsData data) {
        this.currentLyrics = data;
        this.romanizedSyncedLines = null;
        this.romanizedPlainBlock = null;
        this.romanizeFetchInFlight = false;

        LyricsRomanizer.ScriptInfo script = LyricsRomanizer.inspect(data);
        this.hasNonLatin = script.hasNonLatin;
        this.romanized = script.defaultRomanize;
        this.scriptType = script.scriptType;

        toolsRow.setVisibility(View.VISIBLE);
        editBtn.setVisibility(View.VISIBLE);
        romanizeBtn.setVisibility(hasNonLatin ? View.VISIBLE : View.GONE);
        updateTextPillStyle(romanizeBtn, romanized);

        boolean isSynced = data.isSynced();
        offsetMinusBtn.setVisibility(isSynced ? View.VISIBLE : View.GONE);
        offsetCenterBtn.setVisibility(isSynced ? View.VISIBLE : View.GONE);
        offsetPlusBtn.setVisibility(isSynced ? View.VISIBLE : View.GONE);
        scrollSeekBtn.setVisibility(isSynced ? View.VISIBLE : View.GONE);
        updateViewPillStyle(scrollSeekBtn, scrollSeekMode);
        refreshOffsetLabel();

        String[] resolved = LyricsNormalizer.resolveEffectiveArtistAndTitle(
                boundTrack != null ? boundTrack.artist : "",
                boundTrack != null ? boundTrack.title : "");
        String sub = !data.matchedArtist.isEmpty() ? data.matchedArtist : resolved[0];
        if (!data.sourceLabel.isEmpty()) {
            sub = sub.isEmpty() ? data.sourceLabel : (sub + " · " + data.sourceLabel);
        }
        headerSubView.setText(sub);
        statusBox.setVisibility(View.GONE);

        overlayRoot.post(this::updateOverlayMargins);

        if (hasNonLatin && romanized) {
            ensureOnlineRomanizationIfNeeded();
        }
        renderLyricsContent();
        if (isOpen()) {
            main.removeCallbacks(tickerTask);
            main.post(tickerTask);
        }
    }

    private void showStatus(String msg, boolean showActionButtons) {
        if (statusBox == null) return;
        statusTextView.setText(msg);
        statusActionsRow.setVisibility(showActionButtons ? View.VISIBLE : View.GONE);
        statusBox.setVisibility(View.VISIBLE);
    }

    private void ensureOnlineRomanizationIfNeeded() {
        if (currentLyrics == null || boundTrack == null || romanizeFetchInFlight) return;
        if (scriptType != LyricsRomanizer.ScriptType.JAPANESE && scriptType != LyricsRomanizer.ScriptType.CHINESE) {
            return;
        }
        if ((currentLyrics.isSynced() && romanizedSyncedLines != null)
                || (!currentLyrics.isSynced() && romanizedPlainBlock != null)) {
            return;
        }

        final LyricsModels.LyricsData targetData = currentLyrics;
        final String key = boundTrackKey;
        List<String> inputLines = new ArrayList<>();
        if (targetData.isSynced()) {
            for (LyricsModels.Line ln : targetData.syncedLines) inputLines.add(ln.text);
        } else {
            Collections.addAll(inputLines, targetData.plainLyrics.split("\\r?\\n"));
        }

        romanizeFetchInFlight = true;
        LyricsRomanizer.romanizeTrackAsync(ctx, key, inputLines, scriptType, result -> {
            romanizeFetchInFlight = false;
            if (currentLyrics != targetData) return;
            if (targetData.isSynced()) {
                romanizedSyncedLines = result;
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < result.size(); i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(result.get(i));
                }
                romanizedPlainBlock = sb.toString();
            }
            if (romanized) {
                renderLyricsContent();
            }
        });
    }

    private void applyDynamicCenterPadding(int scrollHeight) {
        if (linesContainer == null) return;
        int vPad = scrollHeight > dp(120) ? Math.max(dp(72), scrollHeight / 2 - dp(24)) : dp(110);
        linesContainer.setPadding(dp(20), vPad, dp(20), vPad);
    }

    private void renderLyricsContent() {
        cancelColorAnimators();
        linesContainer.removeAllViews();
        lineViews.clear();
        activeLineIdx = -1;
        if (currentLyrics == null || !currentLyrics.hasContent()) return;

        int sh = scrollView != null ? scrollView.getHeight() : 0;
        applyDynamicCenterPadding(sh);

        if (currentLyrics.isSynced()) {
            for (int i = 0; i < currentLyrics.syncedLines.size(); i++) {
                LyricsModels.Line ln = currentLyrics.syncedLines.get(i);
                String display;
                if (hasNonLatin && romanized) {
                    if (romanizedSyncedLines != null && i < romanizedSyncedLines.size()) {
                        display = romanizedSyncedLines.get(i);
                    } else {
                        display = LyricsRomanizer.romanizeLineLocal(ln.text, scriptType);
                    }
                } else {
                    display = ln.text;
                }

                TextView tv = new TextView(ctx);
                tv.setText(display);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
                tv.setTextColor(0x99FFFFFF);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setLineSpacing(dp(3), 1.08f);
                tv.setPadding(0, dp(8), 0, dp(8));
                tv.setClickable(true);
                final long targetTimeMs = ln.timeMs;
                tv.setOnClickListener(v -> {
                    long seekPos = Math.max(0L, targetTimeMs - syncOffsetMs);
                    LyricsBridge.seekTo(seekPos);
                    userScrolling = false;
                    hideScrollSeekGuide();
                    updateReturnFabVisibility();
                });
                linesContainer.addView(tv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                lineViews.add(tv);
            }
            updateActiveLineFromPlayback();
            scrollView.post(() -> scrollToActiveLine(false));
        } else {
            String block;
            if (hasNonLatin && romanized) {
                if (romanizedPlainBlock != null) {
                    block = romanizedPlainBlock;
                } else {
                    StringBuilder sb = new StringBuilder();
                    String[] rows = currentLyrics.plainLyrics.split("\\r?\\n");
                    for (int i = 0; i < rows.length; i++) {
                        if (i > 0) sb.append('\n');
                        sb.append(LyricsRomanizer.romanizeLineLocal(rows[i], scriptType));
                    }
                    block = sb.toString();
                }
            } else {
                block = currentLyrics.plainLyrics;
            }
            TextView tv = new TextView(ctx);
            tv.setText(block);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
            tv.setTextColor(0xEEFFFFFF);
            tv.setLineSpacing(dp(6), 1.15f);
            tv.setTextIsSelectable(true);
            linesContainer.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void refreshOffsetLabel() {
        if (syncOffsetMs == 0) {
            offsetCenterBtn.setText("0.0s");
        } else {
            offsetCenterBtn.setText(String.format(Locale.US, "%+.1fs", syncOffsetMs / 1000.0));
        }
    }

    // ---------------------------------------------------------------- Live Sync & Smooth 60+ FPS Animations

    private void updateActiveLineFromPlayback() {
        if (currentLyrics == null || !currentLyrics.isSynced() || lineViews.isEmpty()) return;
        long pos = LyricsBridge.getCurrentPositionMs() + syncOffsetMs;
        List<LyricsModels.Line> lines = currentLyrics.syncedLines;

        int found = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).timeMs <= pos + 180L) {
                found = i;
            } else {
                break;
            }
        }

        if (found != activeLineIdx) {
            int prevIdx = activeLineIdx;
            activeLineIdx = found;

            cancelColorAnimators();
            for (int i = 0; i < lineViews.size(); i++) {
                TextView tv = lineViews.get(i);
                int targetColor = (i == activeLineIdx) ? 0xFFFFFFFF : (i < activeLineIdx ? 0x66FFFFFF : 0x99FFFFFF);
                if (i == activeLineIdx || i == prevIdx) {
                    animateLineColor(tv, tv.getCurrentTextColor(), targetColor);
                } else {
                    tv.setTextColor(targetColor);
                }
            }
            if (!userScrolling) {
                scrollToActiveLine(true);
            } else {
                updateFabDirectionArrow();
            }
        }
    }

    private void animateLineColor(TextView tv, int fromColor, int toColor) {
        if (fromColor == toColor) return;
        ValueAnimator va = ValueAnimator.ofObject(argbEvaluator, fromColor, toColor);
        va.setDuration(220L);
        va.addUpdateListener(a -> tv.setTextColor((Integer) a.getAnimatedValue()));
        va.start();
        colorAnimators.add(va);
    }

    private void cancelColorAnimators() {
        for (int i = 0; i < colorAnimators.size(); i++) {
            colorAnimators.get(i).cancel();
        }
        colorAnimators.clear();
    }

    private void scrollToActiveLine(boolean smooth) {
        if (scrollView == null || lineViews.isEmpty()) return;
        int idx = activeLineIdx >= 0 && activeLineIdx < lineViews.size() ? activeLineIdx : 0;
        TextView target = lineViews.get(idx);
        int sh = scrollView.getHeight();
        if (sh <= 0) return;
        int lineCenter = target.getTop() + target.getHeight() / 2;
        int targetY = Math.max(0, lineCenter - sh / 2);

        if (scrollAnimator != null) {
            scrollAnimator.cancel();
            scrollAnimator = null;
        }
        if (smooth) {
            scrollAnimator = ObjectAnimator.ofInt(scrollView, "scrollY", targetY);
            scrollAnimator.setDuration(360L);
            scrollAnimator.setInterpolator(new DecelerateInterpolator(1.8f));
            scrollAnimator.start();
        } else {
            scrollView.scrollTo(0, targetY);
        }
    }

    private void markManualScrolling() {
        if (!userScrolling) {
            userScrolling = true;
            updateReturnFabVisibility();
        }
        updateFabDirectionArrow();
        main.removeCallbacks(resumeAutoScrollTask);
        main.postDelayed(resumeAutoScrollTask, AUTO_RESUME_DELAY_MS);
        if (scrollSeekMode) {
            updateScrollSeekPreview();
        }
    }

    private void updateFabDirectionArrow() {
        if (returnFab == null || scrollView == null || lineViews.isEmpty()) return;
        int idx = activeLineIdx >= 0 && activeLineIdx < lineViews.size() ? activeLineIdx : 0;
        TextView target = lineViews.get(idx);
        int lineCenter = target.getTop() + target.getHeight() / 2;
        int viewCenter = scrollView.getScrollY() + scrollView.getHeight() / 2;
        float desired = (lineCenter < viewCenter - dp(8)) ? 180f : 0f;
        if (desired != lastFabRotation) {
            lastFabRotation = desired;
            returnFab.animate().rotation(desired).setDuration(200L).start();
        }
    }

    private void updateScrollSeekPreview() {
        if (lineViews.isEmpty() || scrollView == null || currentLyrics == null) return;
        int centerY = scrollView.getScrollY() + scrollView.getHeight() / 2;
        int bestIdx = -1;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < lineViews.size(); i++) {
            TextView tv = lineViews.get(i);
            int mid = (tv.getTop() + tv.getBottom()) / 2;
            int d = Math.abs(mid - centerY);
            if (d < bestDist) {
                bestDist = d;
                bestIdx = i;
            }
        }
        if (bestIdx >= 0 && bestIdx < currentLyrics.syncedLines.size()) {
            pendingScrollSeekIdx = bestIdx;
            long ms = Math.max(0L, currentLyrics.syncedLines.get(bestIdx).timeMs - syncOffsetMs);
            centerGuideLine.setVisibility(View.VISIBLE);
            centerTimeBadge.setText(formatTime(ms));
            centerTimeBadge.setVisibility(View.VISIBLE);
        }
    }

    private void hideScrollSeekGuide() {
        pendingScrollSeekIdx = -1;
        if (centerGuideLine != null) centerGuideLine.setVisibility(View.GONE);
        if (centerTimeBadge != null) centerTimeBadge.setVisibility(View.GONE);
    }

    private void updateReturnFabVisibility() {
        if (returnFab == null) return;
        boolean show = userScrolling && !scrollSeekMode && currentLyrics != null && currentLyrics.isSynced();
        if (show) {
            updateFabDirectionArrow();
            returnFab.setVisibility(View.VISIBLE);
            returnFab.animate().alpha(1f).setDuration(180L).start();
        } else {
            returnFab.animate().alpha(0f).setDuration(180L).withEndAction(() -> {
                if (!userScrolling || scrollSeekMode) returnFab.setVisibility(View.GONE);
            }).start();
        }
    }

    private boolean isShownOnScreen() {
        return rootView.isAttachedToWindow() && rootView.getWindowVisibility() == View.VISIBLE;
    }

    private static String formatTime(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
