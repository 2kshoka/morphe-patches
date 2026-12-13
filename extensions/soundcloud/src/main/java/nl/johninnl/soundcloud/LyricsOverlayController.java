package nl.johninnl.soundcloud.lyrics;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class LyricsOverlayController {

    private static final long AUTO_RESUME_DELAY_MS = 4500L;
    private static final long SCROLL_SEEK_IDLE_MS = 220L;
    private static final float WAVEFORM_SCALE_Y = 0.56f;

    private final View rootView;
    private final Context ctx;
    private final float density;
    private final int touchSlop;
    private final Handler main = new Handler(Looper.getMainLooper());

    // Discovered SoundCloud views inside player_track_page
    private View artworkView;
    private View artworkOverlayDark;
    private View trackPageBackground;
    private View topBar;
    private View bottomBar;
    private View waveformContainer;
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
    private View dragHandlePill;
    private TextView headerTitleView;
    private TextView headerSubView;
    private TextView romanizeBtn;
    private TextView scrollSeekBtn;
    private TextView offsetLabel;
    private LinearLayout offsetStrip;
    private LyricsScrollView scrollView;
    private LinearLayout linesContainer;
    private TextView statusTextView;
    private View centerGuideLine;
    private TextView centerTimeBadge;
    private View returnFab;

    // State
    private LyricsModels.TrackInfo boundTrack;
    private LyricsModels.LyricsData currentLyrics;
    private boolean romanized;
    private boolean hasNonLatin;
    private boolean scrollSeekMode;
    private int syncOffsetMs;

    private final List<TextView> lineViews = new ArrayList<>();
    private int activeLineIdx = -1;
    private boolean userScrolling;
    private boolean isFingerOnScroll;
    private int pendingScrollSeekIdx = -1;

    private float openProgress; // 0f = closed, 1f = open
    private boolean isDraggingOpenClose;
    private ValueAnimator transitionAnimator;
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

    private final Runnable tickerTask = new Runnable() {
        @Override
        public void run() {
            if (openProgress > 0.05f && isShownOnScreen()) {
                updateActiveLineFromPlayback();
                main.postDelayed(this, 90L);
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
        boolean sameTrack = boundTrack != null
                && LyricsNormalizer.buildCacheKey(boundTrack.artist, boundTrack.title)
                        .equals(LyricsNormalizer.buildCacheKey(track.artist, track.title));
        this.boundTrack = track;
        if (!sameTrack) {
            this.currentLyrics = null;
            this.activeLineIdx = -1;
            this.userScrolling = false;
            this.syncOffsetMs = LyricsCache.getOffsetMs(
                    ctx, LyricsNormalizer.buildCacheKey(track.artist, track.title));
            if (isOpen()) {
                loadLyricsForBoundTrack();
            }
        }
    }

    public void onPageSelected() {
        if (isOpen() && currentLyrics == null && boundTrack != null) {
            loadLyricsForBoundTrack();
        }
    }

    public void onPageDeselected() {
        closeImmediate();
    }

    public void onPlayerSlide(float slideOffset) {
        if (slideOffset < 0.96f && isOpen()) {
            closeImmediate();
        }
    }

    public void closeImmediate() {
        if (transitionAnimator != null) {
            transitionAnimator.cancel();
            transitionAnimator = null;
        }
        main.removeCallbacks(tickerTask);
        main.removeCallbacks(resumeAutoScrollTask);
        main.removeCallbacks(scrollSeekIdleTask);
        userScrolling = false;
        isFingerOnScroll = false;
        applyTransitionProgress(0f);
    }

    public void destroy() {
        closeImmediate();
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
        bottomBar = findByName("player_bottom_bar");
        waveformContainer = findByName("waveform_container");
        if (waveformContainer == null) waveformContainer = findByName("track_page_waveform");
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

        // Allow waveform_container to translate smoothly without clipping artifacts where possible
        if (host instanceof ViewGroup) {
            host.setClipChildren(false);
        }

        // Insert blur & dark scrim right above artworkView (below controls and waveform)
        int insertIdx = artworkOverlayDark != null
                ? host.indexOfChild(artworkOverlayDark) + 1
                : (artworkView != null ? host.indexOfChild(artworkView) + 1 : 0);
        if (insertIdx < 0) insertIdx = 0;

        blurFallbackView = new ImageView(ctx);
        blurFallbackView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        blurFallbackView.setVisibility(View.GONE);
        blurFallbackView.setAlpha(0f);
        host.addView(blurFallbackView, insertIdx, matchParentParams(host));

        dimScrimView = new View(ctx);
        dimScrimView.setBackgroundColor(0x9908080B);
        dimScrimView.setVisibility(View.GONE);
        dimScrimView.setAlpha(0f);
        host.addView(dimScrimView, insertIdx + 1, matchParentParams(host));

        // Main Lyrics Overlay placed right below waveform/topBar/bottomBar or just above dimScrimView
        overlayRoot = new FrameLayout(ctx);
        overlayRoot.setVisibility(View.GONE);
        overlayRoot.setAlpha(0f);
        overlayRoot.setClickable(true);
        overlayRoot.setFocusable(true);
        host.addView(overlayRoot, insertIdx + 2, matchParentParams(host));

        LinearLayout column = new LinearLayout(ctx);
        column.setOrientation(LinearLayout.VERTICAL);
        overlayRoot.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top drag header + corner controls ("Aa", Scroll-Seek, Sync Offset)
        LinearLayout headerBar = new LinearLayout(ctx);
        headerBar.setOrientation(LinearLayout.VERTICAL);
        headerBar.setPadding(dp(18), dp(10), dp(18), dp(6));
        headerBar.setOnTouchListener(new OverlayCloseTouchListener(true));
        column.addView(headerBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dragHandlePill = new View(ctx);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0x66FFFFFF);
        pillBg.setCornerRadius(dp(3));
        dragHandlePill.setBackground(pillBg);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(dp(40), dp(4));
        pillLp.gravity = Gravity.CENTER_HORIZONTAL;
        pillLp.bottomMargin = dp(10);
        headerBar.addView(dragHandlePill, pillLp);

        LinearLayout titleAndTools = new LinearLayout(ctx);
        titleAndTools.setOrientation(LinearLayout.HORIZONTAL);
        titleAndTools.setGravity(Gravity.CENTER_VERTICAL);
        headerBar.addView(titleAndTools, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleAndTools.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        headerTitleView = new TextView(ctx);
        headerTitleView.setTextColor(0xFFFFFFFF);
        headerTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        headerTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        headerTitleView.setSingleLine(true);
        titleCol.addView(headerTitleView);

        headerSubView = new TextView(ctx);
        headerSubView.setTextColor(0xAAFFFFFF);
        headerSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        headerSubView.setSingleLine(true);
        titleCol.addView(headerSubView);

        // Corner icon-only "Aa" romanization toggle
        romanizeBtn = createCornerPillButton("Aa");
        romanizeBtn.setVisibility(View.GONE);
        romanizeBtn.setOnClickListener(v -> {
            romanized = !romanized;
            updateToolPillStyle(romanizeBtn, romanized);
            renderLyricsContent();
        });
        titleAndTools.addView(romanizeBtn);

        // Corner scroll-seek toggle ("⇄" / scrub icon)
        scrollSeekBtn = createCornerPillButton("⌖");
        scrollSeekBtn.setVisibility(View.GONE);
        updateToolPillStyle(scrollSeekBtn, scrollSeekMode);
        scrollSeekBtn.setOnClickListener(v -> {
            scrollSeekMode = !scrollSeekMode;
            LyricsCache.setScrollSeekEnabled(ctx, scrollSeekMode);
            updateToolPillStyle(scrollSeekBtn, scrollSeekMode);
            if (!scrollSeekMode) hideScrollSeekGuide();
        });
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(dp(34), dp(30));
        ssLp.leftMargin = dp(6);
        titleAndTools.addView(scrollSeekBtn, ssLp);

        // Compact 50ms sync offset strip
        offsetStrip = new LinearLayout(ctx);
        offsetStrip.setOrientation(LinearLayout.HORIZONTAL);
        offsetStrip.setGravity(Gravity.CENTER_VERTICAL);
        offsetStrip.setPadding(0, dp(6), 0, dp(2));
        offsetStrip.setVisibility(View.GONE);

        offsetLabel = new TextView(ctx);
        offsetLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        offsetLabel.setTextColor(0x99FFFFFF);
        offsetStrip.addView(offsetLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        offsetStrip.addView(createOffsetStepBtn("-50ms", -50));
        offsetStrip.addView(createOffsetStepBtn("0", 0));
        offsetStrip.addView(createOffsetStepBtn("+50ms", 50));
        headerBar.addView(offsetStrip);

        // Center area: ScrollView + Center Scroll-Seek Crosshair + Status text + Floating Return Button
        FrameLayout bodyBox = new FrameLayout(ctx);
        column.addView(bodyBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        scrollView = new LyricsScrollView(ctx);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        scrollView.setFillViewport(true);
        bodyBox.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        linesContainer = new LinearLayout(ctx);
        linesContainer.setOrientation(LinearLayout.VERTICAL);
        linesContainer.setPadding(dp(22), dp(90), dp(22), dp(140));
        scrollView.addView(linesContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statusTextView = new TextView(ctx);
        statusTextView.setTextColor(0xCCFFFFFF);
        statusTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        statusTextView.setGravity(Gravity.CENTER);
        statusTextView.setPadding(dp(28), dp(28), dp(28), dp(28));
        statusTextView.setVisibility(View.GONE);
        statusTextView.setOnClickListener(v -> {
            if (currentLyrics == null && boundTrack != null) loadLyricsForBoundTrack();
        });
        bodyBox.addView(statusTextView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Center guide line & timestamp pill for Scroll-Seek mode
        centerGuideLine = new View(ctx);
        centerGuideLine.setBackgroundColor(0x55FF5500);
        centerGuideLine.setVisibility(View.GONE);
        FrameLayout.LayoutParams guideLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1), Gravity.CENTER_VERTICAL);
        guideLp.leftMargin = dp(18);
        guideLp.rightMargin = dp(82);
        bodyBox.addView(centerGuideLine, guideLp);

        centerTimeBadge = new TextView(ctx);
        centerTimeBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        centerTimeBadge.setTypeface(Typeface.DEFAULT_BOLD);
        centerTimeBadge.setTextColor(0xFFFFFFFF);
        centerTimeBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0xDDFF5500);
        badgeBg.setCornerRadius(dp(12));
        centerTimeBadge.setBackground(badgeBg);
        centerTimeBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL | Gravity.END);
        badgeLp.rightMargin = dp(16);
        bodyBox.addView(centerTimeBadge, badgeLp);

        // Floating crosshair / jump-back button during manual scroll
        returnFab = createReturnFab();
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(
                dp(42), dp(42), Gravity.BOTTOM | Gravity.END);
        fabLp.rightMargin = dp(18);
        fabLp.bottomMargin = dp(14);
        bodyBox.addView(returnFab, fabLp);
    }

    private TextView createCornerPillButton(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(30)));
        updateToolPillStyle(tv, false);
        return tv;
    }

    private void updateToolPillStyle(TextView tv, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(15));
        bg.setColor(active ? 0xFFFF5500 : 0x33FFFFFF);
        tv.setBackground(bg);
        tv.setTextColor(0xFFFFFFFF);
    }

    private TextView createOffsetStepBtn(String label, int delta) {
        TextView b = new TextView(ctx);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(0xFFFFFFFF);
        b.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x28FFFFFF);
        bg.setCornerRadius(dp(10));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> {
            if (boundTrack == null) return;
            syncOffsetMs = (delta == 0) ? 0 : Math.max(-10000, Math.min(10000, syncOffsetMs + delta));
            String key = LyricsNormalizer.buildCacheKey(boundTrack.artist, boundTrack.title);
            LyricsCache.setOffsetMs(ctx, key, syncOffsetMs);
            refreshOffsetLabel();
            updateActiveLineFromPlayback();
        });
        return b;
    }

    private View createReturnFab() {
        View fab = new View(ctx) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path arrow = new Path();

            @Override
            protected void onDraw(Canvas canvas) {
                float cx = getWidth() * 0.5f;
                float cy = getHeight() * 0.5f;
                float r = Math.min(cx, cy) - dp(1);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xDD1A1A1F);
                canvas.drawCircle(cx, cy, r, p);

                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.5f));
                p.setColor(0xFFFF5500);
                canvas.drawCircle(cx, cy, r - dp(1), p);

                // Crosshair ring + centered dot
                p.setColor(0xFFFFFFFF);
                p.setStrokeWidth(dp(1.6f));
                float cr = dp(6.5f);
                canvas.drawCircle(cx, cy, cr, p);
                canvas.drawLine(cx - cr - dp(3), cy, cx - cr + dp(2), cy, p);
                canvas.drawLine(cx + cr - dp(2), cy, cx + cr + dp(3), cy, p);
                canvas.drawLine(cx, cy - cr - dp(3), cx, cy - cr + dp(2), p);
                canvas.drawLine(cx, cy + cr - dp(2), cx, cy + cr + dp(3), p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFF5500);
                canvas.drawCircle(cx, cy, dp(2.2f), p);
            }
        };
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

    private ViewGroup.LayoutParams matchParentParams(ViewGroup host) {
        if (host instanceof RelativeLayout) {
            return new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        return new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    // ---------------------------------------------------------------- Gestures (Swipe Up Open / Swipe Down Close)

    private void attachSwipeUpTriggers() {
        View.OnTouchListener swipeUp = new SwipeUpToOpenTouchListener();
        if (artworkView != null) artworkView.setOnTouchListener(swipeUp);
        if (artworkOverlayDark != null) artworkOverlayDark.setOnTouchListener(swipeUp);
        if (trackPageBackground != null) trackPageBackground.setOnTouchListener(swipeUp);
        if (trackInfo != null) trackInfo.setOnTouchListener(swipeUp);
    }

    private final class SwipeUpToOpenTouchListener implements View.OnTouchListener {
        private float downX, downY, lastY;
        private boolean tracking;
        private VelocityTracker vt;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if (isOpen() && !isDraggingOpenClose) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    lastY = downY;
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
                        if (-dy > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.15f) {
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
                    lastY = ev.getRawY();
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
                    boolean shouldOpen = openProgress > 0.28f || vy < -750f;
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
        private float downX, downY;
        private boolean draggingClose;
        private VelocityTracker vt;

        OverlayCloseTouchListener(boolean alwaysInterceptDownDrag) {
            this.alwaysInterceptDownDrag = alwaysInterceptDownDrag;
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    draggingClose = false;
                    if (vt != null) vt.recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(ev);
                    return alwaysInterceptDownDrag;

                case MotionEvent.ACTION_MOVE:
                    if (vt != null) vt.addMovement(ev);
                    float dx = ev.getRawX() - downX;
                    float dy = ev.getRawY() - downY;
                    boolean canCloseNow = alwaysInterceptDownDrag || scrollView.getScrollY() <= 0;
                    if (!draggingClose && canCloseNow && dy > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.15f) {
                        draggingClose = true;
                        isDraggingOpenClose = true;
                        if (transitionAnimator != null) transitionAnimator.cancel();
                    }
                    if (draggingClose) {
                        float dragRange = Math.max(dp(220), rootView.getHeight() * 0.42f);
                        float p = Math.max(0f, Math.min(1f, 1f - (dy / dragRange)));
                        applyTransitionProgress(p);
                        return true;
                    }
                    return false;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!draggingClose) {
                        recycleVt();
                        return false;
                    }
                    float vy = 0f;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        vy = vt.getYVelocity();
                    }
                    recycleVt();
                    draggingClose = false;
                    isDraggingOpenClose = false;
                    boolean shouldClose = openProgress < 0.72f || vy > 750f;
                    animateTo(shouldClose ? 0f : 1f);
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
        private final OverlayCloseTouchListener closeDetector = new OverlayCloseTouchListener(false);

        LyricsScrollView(Context context) {
            super(context);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (closeDetector.onTouch(this, ev)) {
                return true;
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (closeDetector.draggingClose || closeDetector.onTouch(this, ev)) {
                return true;
            }
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                isFingerOnScroll = true;
                if (action == MotionEvent.ACTION_MOVE && currentLyrics != null && currentLyrics.isSynced()) {
                    markManualScrolling();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                isFingerOnScroll = false;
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
            if (userScrolling && scrollSeekMode && currentLyrics != null && currentLyrics.isSynced()) {
                updateScrollSeekPreview();
                if (!isFingerOnScroll) {
                    main.removeCallbacks(scrollSeekIdleTask);
                    main.postDelayed(scrollSeekIdleTask, SCROLL_SEEK_IDLE_MS);
                }
            }
        }
    }

    // ---------------------------------------------------------------- Animations & Layout Alignment

    private void prepareOverlayForOpen() {
        updateOverlayMargins();
        cachedWaveDeltaY = computeWaveformDownDeltaY();
        if (currentLyrics == null && boundTrack != null) {
            loadLyricsForBoundTrack();
        }
    }

    private void updateOverlayMargins() {
        if (overlayRoot == null) return;
        int topMargin = topBar != null && topBar.getBottom() > 0 ? topBar.getBottom() : dp(56);
        int bottomBase = bottomBar != null && bottomBar.getVisibility() == View.VISIBLE && bottomBar.getTop() > 0
                ? (rootView.getHeight() - bottomBar.getTop())
                : dp(72);
        int waveHeight = waveformContainer != null && waveformContainer.getHeight() > 0
                ? Math.round(waveformContainer.getHeight() * WAVEFORM_SCALE_Y)
                : dp(48);
        int bottomMargin = bottomBase + waveHeight + dp(12);

        ViewGroup.LayoutParams lp = overlayRoot.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            if (mlp.topMargin != topMargin || mlp.bottomMargin != bottomMargin) {
                mlp.topMargin = topMargin;
                mlp.bottomMargin = bottomMargin;
                overlayRoot.setLayoutParams(mlp);
            }
        }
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
            bottomLimit = (barLoc[1] - rootLoc[1]) - dp(6);
        } else {
            bottomLimit = rootView.getHeight() - dp(64);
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
        transitionAnimator.setDuration(280L);
        transitionAnimator.setInterpolator(new DecelerateInterpolator(1.7f));
        transitionAnimator.addUpdateListener(anim -> applyTransitionProgress((Float) anim.getAnimatedValue()));
        transitionAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                transitionAnimator = null;
                if (openProgress >= 0.99f) {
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

        // 1. Cover blur + dim scrim
        LyricsBlurHelper.applyArtworkBlur(artworkView, blurFallbackView, openProgress);
        if (dimScrimView != null) {
            dimScrimView.setVisibility(visible ? View.VISIBLE : View.GONE);
            dimScrimView.setAlpha(openProgress);
        }

        // 2. Lyrics overlay visibility & vertical entrance slide
        if (overlayRoot != null) {
            overlayRoot.setVisibility(visible ? View.VISIBLE : View.GONE);
            overlayRoot.setAlpha(openProgress);
            overlayRoot.setTranslationY((1f - openProgress) * dp(32));
        }

        // 3. Waveform vertical shrink + smooth slide downward while keeping its horizontal form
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

        // 4. Fade out interfering foreground controls while lyrics are open
        float fadeOut = Math.max(0f, 1f - openProgress * 1.4f);
        setFaded(trackInfo, fadeOut, visible);
        setFaded(playControls, fadeOut, visible);
        setFaded(timestampView, fadeOut, visible);
        setFaded(scrubComments, fadeOut, visible);
        setFaded(scrubReactions, fadeOut, visible);
        setFaded(quickComments, fadeOut, visible);
        setFaded(followerExclusive, fadeOut, visible);

        if (!visible) {
            cachedWaveDeltaY = Float.NaN;
            LyricsBlurHelper.resetOverlay(artworkView, blurFallbackView);
        }
    }

    private static void setFaded(View v, float alpha, boolean lyricsVisible) {
        if (v == null) return;
        v.setAlpha(alpha);
        v.setEnabled(!lyricsVisible || alpha > 0.5f);
    }

    // ---------------------------------------------------------------- Lyrics Loading & Rendering

    private void loadLyricsForBoundTrack() {
        if (boundTrack == null || !boundTrack.isValid()) return;
        final LyricsModels.TrackInfo target = boundTrack;

        headerTitleView.setText(target.title);
        headerSubView.setText(target.artist.isEmpty() ? "Searching lyrics…" : target.artist);
        romanizeBtn.setVisibility(View.GONE);
        scrollSeekBtn.setVisibility(View.GONE);
        offsetStrip.setVisibility(View.GONE);
        linesContainer.removeAllViews();
        lineViews.clear();
        activeLineIdx = -1;
        statusTextView.setText("Searching lyrics (LRCLIB · Lyrically)…");
        statusTextView.setVisibility(View.VISIBLE);

        LyricsProviders.fetchAsync(ctx, target, (data, networkError) -> {
            if (boundTrack != target) return;
            if (data == null || !data.hasContent()) {
                headerSubView.setText(target.artist);
                statusTextView.setText(networkError
                        ? "Network error while fetching lyrics.\nTap to retry."
                        : "Lyrics not found for this track.\nTap to retry.");
                statusTextView.setVisibility(View.VISIBLE);
                return;
            }
            this.currentLyrics = data;
            LyricsRomanizer.ScriptInfo script = LyricsRomanizer.inspect(data);
            this.hasNonLatin = script.hasNonLatin;
            this.romanized = script.defaultRomanize;

            romanizeBtn.setVisibility(hasNonLatin ? View.VISIBLE : View.GONE);
            updateToolPillStyle(romanizeBtn, romanized);
            scrollSeekBtn.setVisibility(data.isSynced() ? View.VISIBLE : View.GONE);
            updateToolPillStyle(scrollSeekBtn, scrollSeekMode);
            offsetStrip.setVisibility(data.isSynced() ? View.VISIBLE : View.GONE);
            refreshOffsetLabel();

            String sub = target.artist;
            if (!data.sourceLabel.isEmpty()) {
                sub = sub.isEmpty() ? data.sourceLabel : (sub + " · " + data.sourceLabel);
            }
            headerSubView.setText(sub);
            statusTextView.setVisibility(View.GONE);
            renderLyricsContent();
            if (isOpen()) {
                main.removeCallbacks(tickerTask);
                main.post(tickerTask);
            }
        });
    }

    private void renderLyricsContent() {
        linesContainer.removeAllViews();
        lineViews.clear();
        activeLineIdx = -1;
        if (currentLyrics == null) return;

        if (currentLyrics.isSynced()) {
            for (int i = 0; i < currentLyrics.syncedLines.size(); i++) {
                LyricsModels.Line ln = currentLyrics.syncedLines.get(i);
                String display = (hasNonLatin && romanized) ? LyricsRomanizer.romanizeLine(ln.text) : ln.text;

                TextView tv = new TextView(ctx);
                tv.setText(display);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
                tv.setTextColor(0x99FFFFFF);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setLineSpacing(dp(3), 1.05f);
                tv.setPadding(0, dp(10), 0, dp(10));
                tv.setClickable(true);
                final long targetTimeMs = ln.timeMs;
                tv.setOnClickListener(v -> {
                    long seekPos = Math.max(0L, targetTimeMs - syncOffsetMs);
                    LyricsBridge.seekTo(seekPos);
                    userScrolling = false;
                    hideScrollSeekGuide();
                    updateReturnFabVisibility();
                });
                linesContainer.addView(tv);
                lineViews.add(tv);
            }
            updateActiveLineFromPlayback();
        } else {
            String block = (hasNonLatin && romanized)
                    ? LyricsRomanizer.romanizePlainBlock(currentLyrics.plainLyrics)
                    : currentLyrics.plainLyrics;
            TextView tv = new TextView(ctx);
            tv.setText(block);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
            tv.setTextColor(0xEEFFFFFF);
            tv.setLineSpacing(dp(6), 1.15f);
            tv.setTextIsSelectable(true);
            linesContainer.addView(tv);
        }
    }

    private void refreshOffsetLabel() {
        String sign = syncOffsetMs >= 0 ? "+" : "";
        offsetLabel.setText("Sync: " + sign + syncOffsetMs + " ms");
    }

    // ---------------------------------------------------------------- Live Sync & Manual Scroll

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
            activeLineIdx = found;
            for (int i = 0; i < lineViews.size(); i++) {
                TextView tv = lineViews.get(i);
                if (i == activeLineIdx) {
                    tv.setTextColor(0xFFFFFFFF);
                    tv.setScaleX(1.04f);
                    tv.setScaleY(1.04f);
                } else if (i < activeLineIdx) {
                    tv.setTextColor(0x66FFFFFF);
                    tv.setScaleX(1.0f);
                    tv.setScaleY(1.0f);
                } else {
                    tv.setTextColor(0xAAFFFFFF);
                    tv.setScaleX(1.0f);
                    tv.setScaleY(1.0f);
                }
            }
            if (!userScrolling) {
                scrollToActiveLine(true);
            }
        }
    }

    private void scrollToActiveLine(boolean smooth) {
        if (activeLineIdx < 0 || activeLineIdx >= lineViews.size() || scrollView == null) return;
        TextView target = lineViews.get(activeLineIdx);
        int sh = scrollView.getHeight();
        if (sh <= 0) return;
        int lineCenter = target.getTop() + target.getHeight() / 2;
        int targetY = Math.max(0, lineCenter - sh / 2);
        if (smooth) scrollView.smoothScrollTo(0, targetY);
        else scrollView.scrollTo(0, targetY);
    }

    private void markManualScrolling() {
        if (!userScrolling) {
            userScrolling = true;
            updateReturnFabVisibility();
        }
        main.removeCallbacks(resumeAutoScrollTask);
        main.postDelayed(resumeAutoScrollTask, AUTO_RESUME_DELAY_MS);
        if (scrollSeekMode) {
            updateScrollSeekPreview();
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
        boolean show = userScrolling && currentLyrics != null && currentLyrics.isSynced();
        if (show) {
            returnFab.setVisibility(View.VISIBLE);
            returnFab.animate().alpha(1f).setDuration(180L).start();
        } else {
            returnFab.animate().alpha(0f).setDuration(180L).withEndAction(() -> {
                if (!userScrolling) returnFab.setVisibility(View.GONE);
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
