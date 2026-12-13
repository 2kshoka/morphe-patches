package nl.johninnl.soundcloud.lyrics;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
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
    private static final long UI_SEARCH_TIMEOUT_MS = 10000L;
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
    private View footerControls;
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
    private LinearLayout headerBar;
    private LinearLayout titleCol;
    private LinearLayout toolsRow;
    private TextView headerTitleView;
    private TextView headerSubView;
    private TextView offsetCenterBtn;
    private TextView romanizeBtn;
    private View scrollSeekBtn;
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
    private LyricsRomanizer.ScriptType scriptType = LyricsRomanizer.ScriptType.LATIN;
    private boolean scrollSeekMode;
    private int syncOffsetMs;
    private int activeFetchToken;

    private final List<TextView> lineViews = new ArrayList<>();
    private int activeLineIdx = -1;
    private boolean userScrolling;
    private boolean isFingerOnScroll;
    private int pendingScrollSeekIdx = -1;

    private float openProgress;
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

    private final Runnable searchTimeoutTask = () -> {
        if (currentLyrics == null && statusTextView != null && statusTextView.getVisibility() == View.VISIBLE) {
            statusTextView.setText("Lyrics not found (search timed out).\nTap to retry.");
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
        main.removeCallbacks(searchTimeoutTask);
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
        footerControls = findByName("footer_controls");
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

        dimScrimView = new View(ctx);
        dimScrimView.setBackgroundColor(0x9908080B);
        dimScrimView.setVisibility(View.GONE);
        dimScrimView.setAlpha(0f);
        host.addView(dimScrimView, insertIdx + 1, matchParentParams(host));

        overlayRoot = new FrameLayout(ctx);
        overlayRoot.setVisibility(View.GONE);
        overlayRoot.setAlpha(0f);
        overlayRoot.setClickable(true);
        overlayRoot.setFocusable(true);
        overlayRoot.setOnTouchListener(new OverlayCloseTouchListener(true));
        host.addView(overlayRoot, insertIdx + 2, matchParentParams(host));

        LinearLayout column = new LinearLayout(ctx);
        column.setOrientation(LinearLayout.VERTICAL);
        overlayRoot.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Header: Top-left title & artist (never overlaps top-right SoundCloud buttons),
        // followed by a single compact row of offset + Aa + scroll-seek controls.
        headerBar = new LinearLayout(ctx);
        headerBar.setOrientation(LinearLayout.VERTICAL);
        headerBar.setPadding(dp(18), dp(6), dp(18), dp(6));
        headerBar.setOnTouchListener(new OverlayCloseTouchListener(true));
        column.addView(headerBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        headerBar.addView(titleCol, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        headerTitleView = new TextView(ctx);
        headerTitleView.setTextColor(0xFFFFFFFF);
        headerTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        headerTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        headerTitleView.setSingleLine(true);
        headerTitleView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(headerTitleView);

        headerSubView = new TextView(ctx);
        headerSubView.setTextColor(0xAAFFFFFF);
        headerSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        headerSubView.setSingleLine(true);
        headerSubView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(headerSubView);

        // Single row: [-50] [0ms] [+50]   [Aa] [Crosshair]
        toolsRow = new LinearLayout(ctx);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        toolsRow.setGravity(Gravity.CENTER_VERTICAL);
        toolsRow.setPadding(0, dp(8), 0, dp(2));
        toolsRow.setVisibility(View.GONE);
        headerBar.addView(toolsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        toolsRow.addView(createOffsetStepBtn("-50", -50, 0));
        offsetCenterBtn = createOffsetStepBtn("0ms", 0, dp(4));
        toolsRow.addView(offsetCenterBtn);
        toolsRow.addView(createOffsetStepBtn("+50", 50, dp(4)));

        View spacer = new View(ctx);
        toolsRow.addView(spacer, new LinearLayout.LayoutParams(0, dp(1), 1f));

        romanizeBtn = createCornerTextPill("Aa");
        romanizeBtn.setVisibility(View.GONE);
        romanizeBtn.setOnClickListener(v -> {
            romanized = !romanized;
            updateTextPillStyle(romanizeBtn, romanized);
            renderLyricsContent();
        });
        toolsRow.addView(romanizeBtn);

        scrollSeekBtn = createScrollSeekPill();
        scrollSeekBtn.setVisibility(View.GONE);
        updateViewPillStyle(scrollSeekBtn, scrollSeekMode);
        scrollSeekBtn.setOnClickListener(v -> {
            scrollSeekMode = !scrollSeekMode;
            LyricsCache.setScrollSeekEnabled(ctx, scrollSeekMode);
            updateViewPillStyle(scrollSeekBtn, scrollSeekMode);
            if (!scrollSeekMode) hideScrollSeekGuide();
            updateReturnFabVisibility();
        });
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(dp(34), dp(28));
        ssLp.leftMargin = dp(6);
        toolsRow.addView(scrollSeekBtn, ssLp);

        // Center body: ScrollView + Guide + Status + Floating Return Button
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
        linesContainer.setClipChildren(false);
        linesContainer.setClipToPadding(false);
        linesContainer.setPadding(dp(20), dp(140), dp(20), dp(160));
        scrollView.addView(linesContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statusTextView = new TextView(ctx);
        statusTextView.setTextColor(0xCCFFFFFF);
        statusTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        statusTextView.setGravity(Gravity.CENTER);
        statusTextView.setPadding(dp(28), dp(28), dp(28), dp(28));
        statusTextView.setVisibility(View.GONE);
        statusTextView.setOnTouchListener(new OverlayCloseTouchListener(true));
        statusTextView.setOnClickListener(v -> {
            if (currentLyrics == null && boundTrack != null) loadLyricsForBoundTrack();
        });
        bodyBox.addView(statusTextView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Center guide line & timestamp badge for Scroll-Seek mode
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

        // Floating crosshair jump-back button (shown ONLY during manual scroll when Scroll-Seek is OFF)
        returnFab = createReturnFab();
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(
                dp(40), dp(40), Gravity.BOTTOM | Gravity.END);
        fabLp.rightMargin = dp(18);
        fabLp.bottomMargin = dp(12);
        bodyBox.addView(returnFab, fabLp);
    }

    private TextView createCornerTextPill(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(28)));
        updateTextPillStyle(tv, false);
        return tv;
    }

    private View createScrollSeekPill() {
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setImageDrawable(new CrosshairDrawable());
        return iv;
    }

    private void updateTextPillStyle(TextView tv, boolean active) {
        updateViewPillStyle(tv, active);
        tv.setTextColor(0xFFFFFFFF);
    }

    private void updateViewPillStyle(View v, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        if (active) {
            bg.setColor(0x99FF5500);
            bg.setStroke(dp(1), 0xCCFF5500);
        } else {
            bg.setColor(0x28FFFFFF);
        }
        v.setBackground(bg);
    }

    private TextView createOffsetStepBtn(String label, int delta, int leftMarginPx) {
        TextView b = new TextView(ctx);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(0xEEFFFFFF);
        b.setPadding(dp(9), dp(5), dp(9), dp(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x28FFFFFF);
        bg.setCornerRadius(dp(12));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(28));
        lp.leftMargin = leftMarginPx;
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
        ImageView fab = new ImageView(ctx);
        fab.setScaleType(ImageView.ScaleType.CENTER);
        fab.setImageDrawable(new CrosshairDrawable());
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xAA1A1A1F);
        bg.setStroke(dp(1.2f), 0xAAFF5500);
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

    private final class CrosshairDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public void draw(Canvas canvas) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            p.setColor(0xFFFFFFFF);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.5f));
            float r = dp(6f);
            canvas.drawCircle(cx, cy, r, p);
            canvas.drawLine(cx - r - dp(2.5f), cy, cx - r + dp(1.5f), cy, p);
            canvas.drawLine(cx + r - dp(1.5f), cy, cx + r + dp(2.5f), cy, p);
            canvas.drawLine(cx, cy - r - dp(2.5f), cx, cy - r + dp(1.5f), p);
            canvas.drawLine(cx, cy + r - dp(1.5f), cx, cy + r + dp(2.5f), p);
            p.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, dp(1.8f), p);
        }

        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return dp(20); }
        @Override public int getIntrinsicHeight() { return dp(20); }
    }

    private ViewGroup.LayoutParams matchParentParams(ViewGroup host) {
        if (host instanceof RelativeLayout) {
            return new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        return new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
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

    private final class SwipeUpToOpenTouchListener implements View.OnTouchListener {
        private float downX, downY;
        private boolean tracking;
        private VelocityTracker vt;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if ((isOpen() && !isDraggingOpenClose) || isMiniPlayerShowing()) return false;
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
                    boolean shouldOpen = openProgress > 0.25f || vy < -700f;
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
        private boolean startedInFreeSpace;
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
                    startedInFreeSpace = alwaysInterceptDownDrag || isTouchInEmptyScrollArea(ev);
                    if (vt != null) vt.recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(ev);
                    return alwaysInterceptDownDrag;

                case MotionEvent.ACTION_MOVE:
                    if (vt != null) vt.addMovement(ev);
                    float dx = ev.getRawX() - downX;
                    float dy = ev.getRawY() - downY;
                    boolean canCloseNow = startedInFreeSpace || scrollView.getScrollY() <= 0;
                    if (!draggingClose && canCloseNow && dy > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.1f) {
                        draggingClose = true;
                        isDraggingOpenClose = true;
                        if (transitionAnimator != null) transitionAnimator.cancel();
                    }
                    if (draggingClose) {
                        float dragRange = Math.max(dp(200), rootView.getHeight() * 0.38f);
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
                    boolean shouldClose = openProgress < 0.75f || vy > 700f;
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

    private boolean isTouchInEmptyScrollArea(MotionEvent ev) {
        if (scrollView == null || linesContainer == null) return true;
        if (linesContainer.getChildCount() == 0) return true;
        float contentY = ev.getY() + scrollView.getScrollY();
        View first = linesContainer.getChildAt(0);
        View last = linesContainer.getChildAt(linesContainer.getChildCount() - 1);
        return contentY < first.getTop() || contentY > last.getBottom();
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

        // Top starts at status bar / topBar.getTop(), NOT topBar.getBottom(), so title sits cleanly at top-left!
        int topMargin = topBar != null && topBar.getTop() > 0
                ? topBar.getTop()
                : getStatusBarHeightFallback();

        // Keep right side clear of SoundCloud's stacked vertical top-right buttons (close + follow)
        int rightSafe = (topBar != null && topBar.getWidth() > 0)
                ? (topBar.getWidth() + dp(12))
                : dp(64);
        if (titleCol != null) {
            titleCol.setPadding(0, 0, rightSafe, 0);
        }
        if (toolsRow != null) {
            toolsRow.setPadding(0, dp(8), rightSafe, dp(2));
        }

        int bottomBase = bottomBar != null && bottomBar.getVisibility() == View.VISIBLE && bottomBar.getTop() > 0
                ? (rootView.getHeight() - bottomBar.getTop())
                : dp(68);
        int waveHeight = waveformContainer != null && waveformContainer.getHeight() > 0
                ? Math.round(waveformContainer.getHeight() * WAVEFORM_SCALE_Y)
                : dp(46);
        int bottomMargin = bottomBase + waveHeight + dp(4);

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
            bottomLimit = (barLoc[1] - rootLoc[1]) - dp(4);
        } else {
            bottomLimit = rootView.getHeight() - dp(60);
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
        final int token = ++activeFetchToken;

        headerTitleView.setText(target.title);
        headerSubView.setText(target.artist.isEmpty() ? "Searching…" : target.artist);
        toolsRow.setVisibility(View.GONE);
        romanizeBtn.setVisibility(View.GONE);
        scrollSeekBtn.setVisibility(View.GONE);
        linesContainer.removeAllViews();
        lineViews.clear();
        activeLineIdx = -1;
        statusTextView.setText("Searching lyrics…");
        statusTextView.setVisibility(View.VISIBLE);

        main.removeCallbacks(searchTimeoutTask);
        main.postDelayed(searchTimeoutTask, UI_SEARCH_TIMEOUT_MS);

        LyricsProviders.fetchAsync(ctx, target, (data, networkError) -> {
            if (token != activeFetchToken || boundTrack != target) return;
            main.removeCallbacks(searchTimeoutTask);

            if (data == null || !data.hasContent()) {
                headerSubView.setText(target.artist);
                statusTextView.setText(networkError
                        ? "Connection timed out or offline.\nTap to retry."
                        : "Lyrics not found for this track.\nTap to retry.");
                statusTextView.setVisibility(View.VISIBLE);
                return;
            }
            this.currentLyrics = data;
            LyricsRomanizer.ScriptInfo script = LyricsRomanizer.inspect(data);
            this.hasNonLatin = script.hasNonLatin;
            this.romanized = script.defaultRomanize;
            this.scriptType = script.scriptType;

            boolean showAnyTool = data.isSynced() || hasNonLatin;
            toolsRow.setVisibility(showAnyTool ? View.VISIBLE : View.GONE);
            romanizeBtn.setVisibility(hasNonLatin ? View.VISIBLE : View.GONE);
            updateTextPillStyle(romanizeBtn, romanized);

            boolean isSynced = data.isSynced();
            offsetCenterBtn.setVisibility(isSynced ? View.VISIBLE : View.GONE);
            toolsRow.getChildAt(0).setVisibility(isSynced ? View.VISIBLE : View.GONE); // -50
            toolsRow.getChildAt(2).setVisibility(isSynced ? View.VISIBLE : View.GONE); // +50
            scrollSeekBtn.setVisibility(isSynced ? View.VISIBLE : View.GONE);
            updateViewPillStyle(scrollSeekBtn, scrollSeekMode);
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

        // Center padding dynamically so first and last lines can sit neatly near the middle
        int sh = scrollView != null ? scrollView.getHeight() : 0;
        int vPad = sh > dp(160) ? (sh / 3) : dp(120);
        linesContainer.setPadding(dp(20), vPad, dp(20), vPad);

        if (currentLyrics.isSynced()) {
            for (int i = 0; i < currentLyrics.syncedLines.size(); i++) {
                LyricsModels.Line ln = currentLyrics.syncedLines.get(i);
                String display = (hasNonLatin && romanized)
                        ? LyricsRomanizer.romanizeLine(ln.text, scriptType)
                        : ln.text;

                TextView tv = new TextView(ctx);
                tv.setText(display);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
                tv.setTextColor(0x99FFFFFF);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setLineSpacing(dp(3), 1.08f);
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
                linesContainer.addView(tv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                lineViews.add(tv);
            }
            updateActiveLineFromPlayback();
            scrollView.post(() -> scrollToActiveLine(false));
        } else {
            String block = (hasNonLatin && romanized)
                    ? LyricsRomanizer.romanizePlainBlock(currentLyrics.plainLyrics, scriptType)
                    : currentLyrics.plainLyrics;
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
        String sign = syncOffsetMs > 0 ? "+" : "";
        offsetCenterBtn.setText(sign + syncOffsetMs + "ms");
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
                } else if (i < activeLineIdx) {
                    tv.setTextColor(0x66FFFFFF);
                } else {
                    tv.setTextColor(0x99FFFFFF);
                }
            }
            if (!userScrolling) {
                scrollToActiveLine(true);
            }
        }
    }

    private void scrollToActiveLine(boolean smooth) {
        if (scrollView == null || lineViews.isEmpty()) return;
        int idx = activeLineIdx >= 0 && activeLineIdx < lineViews.size() ? activeLineIdx : 0;
        TextView target = lineViews.get(idx);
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
        // Hide floating crosshair button when Scroll-Seek mode is active
        boolean show = userScrolling && !scrollSeekMode && currentLyrics != null && currentLyrics.isSynced();
        if (show) {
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