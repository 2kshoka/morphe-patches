package nl.johninnl.soundcloud.lyrics;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import nl.johninnl.soundcloud.CoverPaletteTracker;
import nl.johninnl.soundcloud.MorphePrefs;
import nl.johninnl.soundcloud.MorpheSettingsMenu;
import nl.johninnl.soundcloud.PatchStrings;

public final class LyricsOverlayController {

    private static final long AUTO_RESUME_DELAY_MS = 4500L;
    private static final long SCROLL_SEEK_IDLE_MS = 580L;
    private static final long UI_SEARCH_TIMEOUT_MS = 12_000L;
    private static final float WAVEFORM_SCALE_Y = 0.56f;

    private static final float SPEED_SLIDER_MIN = 0.50f;
    private static final float SPEED_SLIDER_MAX = 1.80f;
    private static final float SPEED_HARD_MIN = 0.40f;
    private static final float SPEED_HARD_MAX = 2.20f;
    private static final int SPEED_SLIDER_STEPS = 130; // 0.01x per step

    private static final Pattern LINE_TS_PREFIX = Pattern.compile("^\\s*\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?]");
    private static final Pattern ANY_TS_TAG = Pattern.compile("\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?] ?");

    private static volatile String persistedOpenTrackKey = "";

    private final View rootView;
    private final Context ctx;
    private final float density;
    private final int touchSlop;
    private final Handler main = new Handler(Looper.getMainLooper());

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
    private FrameLayout bodyBox;
    private int lastRootW = -1;
    private int lastRootH = -1;
    private int lastBottomBarTop = -1;
    private final int[] tmpLoc = new int[2];
    private final int[] sideDockBounds = new int[4];

    private LinearLayout headerBar;
    private LinearLayout titleCol;
    private LinearLayout toolsRow;
    private TextView headerTitleView;
    private TextView headerSubView;
    private LinearLayout offsetPill;
    private View toolsSpacer;
    private TextView offsetMinusBtn;
    private TextView offsetCenterBtn;
    private TextView offsetPlusBtn;
    private TextView romanizeBtn;
    private View scrollSeekBtn;
    private View editBtn;
    private LyricsStageView stageView;

    private LinearLayout statusBox;
    private TextView statusTextView;
    private SearchingDotsView searchingDots;
    private LinearLayout waveTimeRow;
    private TextView waveTimeCurTv;
    private TextView waveTimeTotalTv;
    private long lastWaveCurSec = -1L;
    private long lastWaveDurSec = -1L;
    private LinearLayout statusActionsRow;
    private TextView statusBackBtn;

    private View centerGuideLine;
    private TextView centerTimeBadge;
    private ImageView returnFab;

    // Dynamic accent
    private int activeAccent = 0xFFFF5500;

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
    private float playbackSpeed = 1.0f; // 0.80 = slowed, 1.25 = speed up, 1.0 = normal
    private int activeFetchToken;

    private int pendingScrollSeekIdx = -1;
    private float lastFabRotation = 0f;
    private float openProgress;
    private boolean isDraggingOpenClose;
    private ValueAnimator transitionAnimator;
    private float cachedWaveDeltaY = Float.NaN;
    private boolean tickerRunning;

    private final OverlayCloseTouchListener closeDetector;
    private final ViewTreeObserver.OnWindowFocusChangeListener windowFocusListener;

    private int holdDeltaMs;
    private final Runnable offsetHoldRunnable = new Runnable() {
        @Override
        public void run() {
            if (holdDeltaMs == 0) return;
            stepOffset(holdDeltaMs);
            main.postDelayed(this, 75L);
        }
    };

    private float holdSpeedStep;
    private Runnable speedHoldCallback;
    private final Runnable speedHoldRunnable = new Runnable() {
        @Override
        public void run() {
            if (holdSpeedStep == 0f || speedHoldCallback == null) return;
            speedHoldCallback.run();
            main.postDelayed(this, 70L);
        }
    };

    private final Runnable resumeAutoScrollTask = () -> {
        hideScrollSeekGuide();
        if (stageView != null) stageView.resumeAutoScroll();
        updateReturnFabVisibility();
    };

    private final Runnable scrollSeekIdleTask = new Runnable() {
        @Override
        public void run() {
            if (scrollSeekMode && pendingScrollSeekIdx >= 0
                    && currentLyrics != null && pendingScrollSeekIdx < currentLyrics.syncedLines.size()) {
                if (stageView != null && stageView.isFlinging()) {
                    main.postDelayed(this, 180L);
                    return;
                }
                long rawMs = currentLyrics.syncedLines.get(pendingScrollSeekIdx).timeMs;
                long targetMs = Math.max(0L, effectiveTimeMs(rawMs) - syncOffsetMs);
                LyricsBridge.seekTo(targetMs);
                if (stageView != null) {
                    stageView.setPlaybackState(targetMs, LyricsBridge.isPlaying());
                    stageView.resumeAutoScroll();
                }
                hideScrollSeekGuide();
                updateReturnFabVisibility();
            }
        }
    };

    private final Runnable searchTimeoutTask = () -> {
        if ((currentLyrics == null || currentLyrics.notFound)
                && statusBox != null && statusBox.getVisibility() == View.VISIBLE) {
            showStatus(str("morphe_lyrics_timeout", "Lyrics not found (timed out)."), true);
        }
    };

    private final Runnable frameTicker = new Runnable() {
        @Override
        public void run() {
            if (!tickerRunning || openProgress <= 0.05f || !isShownOnScreen()) {
                tickerRunning = false;
                return;
            }
            boolean playing = LyricsBridge.isPlaying();
            long pos = LyricsBridge.getCurrentPositionMs();
            if (LyricsConfig.get().useCoverColors && CoverPaletteTracker.isFading()) {
                refreshAccentColor();
            }
            if (stageView != null) {
                stageView.setPlaybackState(pos, playing);
                if (playing) {
                    stageView.invalidate();
                    if (stageView.isUserScrolling()) updateFabDirectionArrow();
                }
            }
            if (waveTimeRow != null && waveTimeRow.getVisibility() == View.VISIBLE) {
                updateWaveTimeTexts(pos);
            }
            if (playing) {
                if (Build.VERSION.SDK_INT >= 16) {
                    rootView.postOnAnimation(this);
                } else {
                    main.postDelayed(this, 16L);
                }
            } else {
                main.postDelayed(this, 220L);
            }
        }
    };

    private final MorphePrefs.Listener prefListener = key -> {
        if (key == null || !key.startsWith(LyricsConfig.KEY_PREFIX)) return;
        main.post(() -> {
            if (!isShownOnScreen() && !isOpen()) return;
            refreshAccentColor();
            updateDimScrimColor();
            if (isOpen()) {
                LyricsBlurHelper.applyArtworkBlur(artworkView, blurFallbackView, computeBlurProgress(openProgress));
            }
            applyToolbarButtonsVisibility();
            if (LyricsConfig.K_SHOW_TIME_UNDER_WAVE.equals(key) && isOpen() && waveTimeRow != null) {
                boolean show = LyricsConfig.get().showTimeUnderWave;
                waveTimeRow.setVisibility(show ? View.VISIBLE : View.GONE);
                waveTimeRow.setAlpha(show ? openProgress : 0f);
                if (show) updateWaveTimeTexts(LyricsBridge.getCurrentPositionMs());
                updateOverlayMargins();
            }
            if (LyricsConfig.K_CONTAINER_HEIGHT_PCT.equals(key) && isOpen()) {
                updateOverlayMargins();
            }
            if (stageView != null) {
                if (LyricsConfig.K_SHOW_DUETS_BG.equals(key)
                        || LyricsConfig.K_SHOW_CREDITS.equals(key)
                        || LyricsConfig.K_FONT_SIZE_SP.equals(key)
                        || LyricsConfig.K_CENTER_ALIGN.equals(key)
                        || LyricsConfig.K_ANIM_SYLLABLE.equals(key)) {
                    pushDataToStage();
                } else {
                    stageView.onConfigChanged();
                }
            }
            if (key.startsWith("lyr_ro_") && currentLyrics != null) {
                LyricsRomanizer.ScriptInfo info = LyricsRomanizer.inspect(currentLyrics);
                hasNonLatin = info.hasNonLatin;
                romanized = info.defaultRomanize;
                scriptType = info.scriptType;
                updateTextPillStyle(romanizeBtn, romanized);
                if (romanized) ensureOnlineRomanizationIfNeeded();
                pushDataToStage();
            }
        });
    };

    public LyricsOverlayController(View rootPageView) {
        this.rootView = rootPageView;
        this.windowFocusListener = hasFocus -> {
            if (!hasFocus) return;
            this.rootView.post(() -> {
                if (!isOpen()
                        && !boundTrackKey.isEmpty()
                        && boundTrackKey.equals(persistedOpenTrackKey)
                        && !isMiniPlayerShowing()) {
                    restoreOpenSync();
                }
            });
        };
        this.ctx = rootPageView.getContext();
        PatchStrings.init(this.ctx);
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        this.scrollSeekMode = LyricsCache.isScrollSeekEnabled(ctx);
        this.closeDetector = new OverlayCloseTouchListener(true, false);

        locateSoundCloudViews();
        this.activeAccent = resolveAccentColor();
        buildOverlayUi();
        attachSwipeUpTriggers();

        rootView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                MorphePrefs.addListener(prefListener);
                ViewTreeObserver vto = v.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    vto.addOnWindowFocusChangeListener(windowFocusListener);
                }
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                MorphePrefs.removeListener(prefListener);
                ViewTreeObserver vto = v.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    vto.removeOnWindowFocusChangeListener(windowFocusListener);
                }
                stopTicker();
                stopOffsetHold();
                stopSpeedHold();
            }
        });
        if (rootView.isAttachedToWindow()) {
            MorphePrefs.addListener(prefListener);
            ViewTreeObserver vto = rootView.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.addOnWindowFocusChangeListener(windowFocusListener);
            }
        }
    }

    public boolean isOpen() {
        return openProgress > 0.02f;
    }

    public boolean isOpenAndVisible() {
        return isOpen() && isShownOnScreen() && !isMiniPlayerShowing();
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
            recomputeSpeedSyncState();
        }
        refreshAccentColor();

        if (newKey.equals(persistedOpenTrackKey)) {
            restoreOpenSync();
        } else if (isOpen() && !sameTrack) {
            loadLyricsForBoundTrack(false);
        }
    }

    public void onPageSelected() {
        refreshAccentColor();
        if (!boundTrackKey.isEmpty() && boundTrackKey.equals(persistedOpenTrackKey)) {
            restoreOpenSync();
        } else if (isOpen() && currentLyrics == null && boundTrack != null) {
            loadLyricsForBoundTrack(false);
        }
    }

    void forceHideVisualOnly() {
        hideVisualOverlayOnly();
    }

    public void onPageDeselected() {
        android.util.Log.d("MorpheLyrics", "onPageDeselected key=" + boundTrackKey
                + " open=" + isOpen() + " mini=" + isMiniPlayerShowing() + " focus=" + rootView.hasWindowFocus());
        if (!isMiniPlayerShowing() && isShownOnScreen() && boundTrackKey.equals(persistedOpenTrackKey)) {
            return;
        }
        hideVisualOverlayOnly();
    }

    public void onPlayerSlide(float slideOffset) {
        if (slideOffset <= 0.05f || slideOffset >= 0.90f || (isOpen() && slideOffset < 0.95f)) {
            android.util.Log.d("MorpheLyrics", "SLIDE=" + slideOffset
                    + " key=" + boundTrackKey + " open=" + openProgress
                    + " mini=" + isMiniPlayerShowing() + " focus=" + rootView.hasWindowFocus());
        }
        if (slideOffset < 0.95f) {
            if (!isMiniPlayerShowing()) {
                android.util.Log.d("MorpheLyrics", "ignored bogus slide=" + slideOffset + " key=" + boundTrackKey);
                return;
            }
            if (!rootView.hasWindowFocus()) return;
            if (boundTrackKey.equals(persistedOpenTrackKey)) {
                float fade = Math.max(0f, Math.min(1f, (slideOffset - 0.70f) / 0.25f));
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

    private void restoreOpenSync() {
        android.util.Log.d("MorpheLyrics", "RESTORE key=" + boundTrackKey
                + " persisted=" + persistedOpenTrackKey + " open=" + openProgress
                + " mini=" + isMiniPlayerShowing() + " attached=" + rootView.isAttachedToWindow());
        if (boundTrackKey.isEmpty() || !boundTrackKey.equals(persistedOpenTrackKey)) return;
        if (isMiniPlayerShowing()) return;
        LyricsBridge.markActiveController(this);
        if (!isOpen()) {
            prepareOverlayForOpen();
            applyTransitionProgress(1f);
            startTicker();
        } else {
            if (currentLyrics == null) loadLyricsForBoundTrack(false);
            applyTransitionProgress(1f);
            startTicker();
        }
        if (overlayRoot != null) overlayRoot.post(this::updateOverlayMargins);
    }

    public void closeImmediate() {
        persistedOpenTrackKey = "";
        android.util.Log.d("MorpheLyrics", "PERSISTED->EMPTY close");
        hideVisualOverlayOnly();
    }

    private void hideVisualOverlayOnly() {
        android.util.Log.d("MorpheLyrics", "HIDE key=" + boundTrackKey
                + " open=" + openProgress + " mini=" + isMiniPlayerShowing()
                + " persisted=" + persistedOpenTrackKey, new Exception("who-hid"));
        if (searchingDots != null) searchingDots.setVisibility(View.GONE);
        if (transitionAnimator != null) {
            transitionAnimator.cancel();
            transitionAnimator = null;
        }
        stopTicker();
        stopOffsetHold();
        stopSpeedHold();
        main.removeCallbacks(resumeAutoScrollTask);
        main.removeCallbacks(scrollSeekIdleTask);
        main.removeCallbacks(searchTimeoutTask);
        hideScrollSeekGuide();
        applyTransitionProgress(0f);
    }

    public void destroy() {
        MorphePrefs.removeListener(prefListener);
        hideVisualOverlayOnly();
    }

    private void startTicker() {
        if (tickerRunning) return;
        tickerRunning = true;
        main.removeCallbacks(frameTicker);
        main.post(frameTicker);
    }

    private void stopTicker() {
        tickerRunning = false;
        main.removeCallbacks(frameTicker);
        rootView.removeCallbacks(frameTicker);
    }

    // ---------------------------------------------------------------- Theme & Cover Accent Color

    private int resolveAccentColor() {
        if (LyricsConfig.get().useCoverColors) {
            int coverCol = CoverPaletteTracker.resolvePrimaryAccent(rootView);
            if ((coverCol & 0x00FFFFFF) != 0) {
                coverCol |= 0xFF000000;
                if (Color.luminance(coverCol) < 0.24f) {
                    return lerpColor(coverCol, Color.WHITE, 0.30f);
                }
                return coverCol;
            }
        }
        return MorpheSettingsMenu.resolveAccentColor(ctx) | 0xFF000000;
    }

    private void refreshAccentColor() {
        int next = resolveAccentColor();
        activeAccent = next;
        if (stageView != null) stageView.setAccentColor(next);
        if (centerTimeBadge != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(withAlpha(next, 0xCC));
            bg.setStroke(dp(1), withAlpha(next, 0xEE));
            bg.setCornerRadius(dp(12));
            centerTimeBadge.setBackground(bg);
        }
        updateCenterGuideShader();
        if (romanizeBtn != null) updateTextPillStyle(romanizeBtn, romanized);
        if (scrollSeekBtn != null) updateViewPillStyle(scrollSeekBtn, scrollSeekMode);
    }

    private void updateCenterGuideShader() {
        if (centerGuideLine == null) return;
        GradientDrawable lineBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00000000, withAlpha(activeAccent, 0x66), withAlpha(activeAccent, 0xCC)});
        lineBg.setCornerRadius(dp(1));
        centerGuideLine.setBackground(lineBg);
    }

    private void updateDimScrimColor() {
        if (dimScrimView == null) return;
        float dim = LyricsConfig.get().bgDimAlpha;
        int a = Math.round(Math.max(0.10f, Math.min(0.92f, dim)) * 255f);
        dimScrimView.setBackgroundColor((a << 24) | 0x07070A);
    }

    private float computeBlurProgress(float openP) {
        if (openP <= 0.01f) return 0f;
        float cfgBlur = LyricsConfig.get().bgBlurRadiusDp;
        if (cfgBlur <= 0.5f) return 0f;
        float scale = Math.min(1f, cfgBlur / 44f);
        return Math.max(0f, Math.min(1f, openP * scale));
    }

    // ---------------------------------------------------------------- Slowed / Speed Up Math

    private long getActualTrackDurationMs() {
        if (boundTrack != null && boundTrack.durationMs > 0L) return boundTrack.durationMs;
        return LyricsBridge.getLastDurationMs();
    }

    private float computeAutoDetectedSpeed() {
        long actualMs = getActualTrackDurationMs();
        long origMs = currentLyrics != null ? currentLyrics.originalDurationMs : 0L;
        if (actualMs > 10_000L && origMs > 10_000L) {
            float speed = (float) ((double) origMs / (double) actualMs);
            if (speed >= SPEED_HARD_MIN && speed <= SPEED_HARD_MAX && Math.abs(speed - 1.0f) > 0.025f) {
                return roundToHundredth(speed);
            }
        }
        return 1.0f;
    }

    private void recomputeSpeedSyncState() {
        float override = LyricsCache.getPlaybackSpeedOverride(ctx, boundTrackKey);
        if (override > 0f) {
            this.playbackSpeed = Math.max(SPEED_HARD_MIN, Math.min(SPEED_HARD_MAX, override));
        } else {
            boolean autoDetected = boundTrack != null && LyricsNormalizer.isSpeedModifiedTitle(boundTrack.title);
            this.playbackSpeed = autoDetected ? computeAutoDetectedSpeed() : 1.0f;
        }
        if (stageView != null) {
            stageView.setTimingParams(playbackSpeed, syncOffsetMs);
        }
    }

    private long effectiveTimeMs(long rawMs) {
        if (rawMs < 0L) return -1L;
        if (Math.abs(playbackSpeed - 1.0f) < 0.005f) return rawMs;
        return Math.round(rawMs / playbackSpeed);
    }

    private static float roundToHundredth(float v) {
        return Math.round(v * 100f) / 100f;
    }

    // ---------------------------------------------------------------- Localization

    private String str(String resName, String enFallback) {
        return PatchStrings.get(ctx, resName, enFallback);
    }

    private String strFmt(String resName, String enFmt, Object... args) {
        return PatchStrings.fmt(ctx, resName, enFmt, args);
    }

    // ---------------------------------------------------------------- View Discovery & UI Build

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

        dimScrimView = new View(ctx);
        updateDimScrimColor();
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
        overlayRoot.setOnTouchListener(closeDetector);
        host.addView(overlayRoot, insertIdx + 2, matchParentParams(host));

        waveTimeRow = new LinearLayout(ctx);
        waveTimeRow.setOrientation(LinearLayout.HORIZONTAL);
        waveTimeRow.setGravity(Gravity.CENTER_VERTICAL);
        waveTimeRow.setPadding(dp(20), 0, dp(20), 0);
        waveTimeRow.setVisibility(View.GONE);
        waveTimeRow.setAlpha(0f);

        waveTimeCurTv = new TextView(ctx);
        waveTimeCurTv.setTextColor(0xE6FFFFFF);
        waveTimeCurTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        waveTimeCurTv.setTypeface(Typeface.DEFAULT_BOLD);
        waveTimeCurTv.setFontFeatureSettings("tnum");
        waveTimeCurTv.setText("0:00");
        waveTimeRow.addView(waveTimeCurTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        waveTimeTotalTv = new TextView(ctx);
        waveTimeTotalTv.setTextColor(0xA6FFFFFF);
        waveTimeTotalTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        waveTimeTotalTv.setFontFeatureSettings("tnum");
        waveTimeTotalTv.setGravity(Gravity.END);
        waveTimeTotalTv.setText("0:00");
        waveTimeRow.addView(waveTimeTotalTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ViewGroup.LayoutParams wtLp;
        if (host instanceof RelativeLayout) {
            RelativeLayout.LayoutParams rlp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
            wtLp = rlp;
        } else {
            wtLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        }
        host.addView(waveTimeRow, insertIdx + 3, wtLp);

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
        headerTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
        headerTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        headerTitleView.setSingleLine(true);
        headerTitleView.setMaxLines(1);
        headerTitleView.setEllipsize(TextUtils.TruncateAt.END);
        if (Build.VERSION.SDK_INT >= 26) {
            headerTitleView.setAutoSizeTextTypeUniformWithConfiguration(
                    15, 21, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        titleCol.addView(headerTitleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));

        headerSubView = new TextView(ctx);
        headerSubView.setTextColor(0xB3FFFFFF);
        headerSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);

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

        offsetPill = createCombinedOffsetPill();
        toolsRow.addView(offsetPill);

        toolsSpacer = new View(ctx);
        toolsRow.addView(toolsSpacer, new LinearLayout.LayoutParams(0, dp(1), 1f));

        romanizeBtn = createCornerTextPill("Aa");
        romanizeBtn.setVisibility(View.GONE);
        romanizeBtn.setOnClickListener(v -> {
            romanized = !romanized;
            updateTextPillStyle(romanizeBtn, romanized);
            if (romanized) ensureOnlineRomanizationIfNeeded();
            pushDataToStage();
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
        ssLp.leftMargin = dp(6);
        toolsRow.addView(scrollSeekBtn, ssLp);

        editBtn = createIconPill(new EditPencilDrawable());
        editBtn.setVisibility(View.GONE);
        updateViewPillStyle(editBtn, false);
        editBtn.setOnClickListener(v -> openEditLyricsDialog());
        LinearLayout.LayoutParams edLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        edLp.leftMargin = dp(6);
        toolsRow.addView(editBtn, edLp);

        bodyBox = new FrameLayout(ctx);
        column.addView(bodyBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        stageView = new LyricsStageView(ctx, new LyricsStageView.Listener() {
            @Override
            public void onSeekRequested(long rawTargetMs) {
                LyricsBridge.seekTo(rawTargetMs);
                main.removeCallbacks(resumeAutoScrollTask);
                main.removeCallbacks(scrollSeekIdleTask);
                hideScrollSeekGuide();
                updateReturnFabVisibility();
                startTicker();
            }

            @Override
            public void onManualScrollStateChanged(boolean manualScrolling, boolean isFingerDown) {
                if (manualScrolling) {
                    updateReturnFabVisibility();
                    updateFabDirectionArrow();
                    main.removeCallbacks(resumeAutoScrollTask);
                    if (!isFingerDown) {
                        if (scrollSeekMode) {
                            main.removeCallbacks(scrollSeekIdleTask);
                            if (stageView == null || !stageView.isFlinging()) {
                                main.postDelayed(scrollSeekIdleTask, SCROLL_SEEK_IDLE_MS);
                            }
                        } else {
                            main.postDelayed(resumeAutoScrollTask, AUTO_RESUME_DELAY_MS);
                        }
                    } else {
                        main.removeCallbacks(scrollSeekIdleTask);
                    }
                } else {
                    hideScrollSeekGuide();
                    updateReturnFabVisibility();
                }
            }

            @Override
            public void onScrollSeekCandidate(int lineIndex, long displayMs) {
                if (!scrollSeekMode || currentLyrics == null || !currentLyrics.isSynced()) return;
                pendingScrollSeekIdx = lineIndex;
                positionScrollSeekGuide();
                centerTimeBadge.setText(formatTime(displayMs));
                if (centerGuideLine.getVisibility() != View.VISIBLE) {
                    centerGuideLine.setAlpha(0f);
                    centerGuideLine.setVisibility(View.VISIBLE);
                    centerGuideLine.animate().alpha(1f).setDuration(140L).start();
                } else {
                    centerGuideLine.animate().cancel();
                    centerGuideLine.setAlpha(1f);
                }
                if (centerTimeBadge.getVisibility() != View.VISIBLE) {
                    centerTimeBadge.setAlpha(0f);
                    centerTimeBadge.setVisibility(View.VISIBLE);
                    centerTimeBadge.animate().alpha(1f).setDuration(140L).start();
                } else {
                    centerTimeBadge.animate().cancel();
                    centerTimeBadge.setAlpha(1f);
                }
            }

            @Override
            public void onEmptyTap() {
                togglePlayPauseViaArtwork();
            }

            @Override
            public boolean onTopPullCloseEvent(MotionEvent ev) {
                return closeDetector.onTouch(overlayRoot, ev);
            }
        });
        stageView.setAccentColor(activeAccent);
        bodyBox.addView(stageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        statusBox = new LinearLayout(ctx);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setGravity(Gravity.CENTER);
        statusBox.setPadding(dp(24), dp(24), dp(24), dp(24));
        statusBox.setVisibility(View.GONE);
        statusBox.setOnTouchListener(new OverlayCloseTouchListener(true, false));

        statusTextView = new TextView(ctx);
        statusTextView.setTextColor(0xE6FFFFFF);
        statusTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        statusTextView.setGravity(Gravity.CENTER);
        searchingDots = new SearchingDotsView(ctx);
        searchingDots.setVisibility(View.GONE);
        LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(dp(64), dp(28));
        sdLp.bottomMargin = dp(8);
        statusBox.addView(searchingDots, sdLp);
        statusBox.addView(statusTextView);

        statusActionsRow = new LinearLayout(ctx);
        statusActionsRow.setOrientation(LinearLayout.VERTICAL);
        statusActionsRow.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(14);
        statusBox.addView(statusActionsRow, rowLp);

        LinearLayout topBtns = new LinearLayout(ctx);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        topBtns.setGravity(Gravity.CENTER);
        topBtns.addView(createStatusActionBtn(
                str("morphe_lyrics_btn_search_manual", "Search manually"),
                v -> openManualSearchDialog(), 0));
        topBtns.addView(createStatusActionBtn(
                str("morphe_lyrics_btn_enter", "Enter lyrics"),
                v -> openEditLyricsDialog(), dp(8)));
        statusActionsRow.addView(topBtns, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView retryBtn = createStatusActionBtn(
                str("morphe_lyrics_btn_retry", "Retry"),
                v -> retryFreshSearch(), 0);
        LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryLp.topMargin = dp(8);
        statusActionsRow.addView(retryBtn, retryLp);

        statusBackBtn = createStatusActionBtn(
                str("morphe_lyrics_btn_back", "Back"),
                v -> {
                    if (currentLyrics != null && currentLyrics.hasContent()) {
                        applyLoadedLyrics(currentLyrics);
                    }
                }, 0);
        statusBackBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        backLp.topMargin = dp(10);
        statusBox.addView(statusBackBtn, backLp);

        bodyBox.addView(statusBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle modern scroll-seek guide aligned to stage optical center
        centerGuideLine = new View(ctx);
        updateCenterGuideShader();
        centerGuideLine.setVisibility(View.GONE);
        FrameLayout.LayoutParams guideLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(2, dp(1.2f)), Gravity.TOP);
        guideLp.leftMargin = dp(24);
        guideLp.rightMargin = dp(76);
        bodyBox.addView(centerGuideLine, guideLp);

        centerTimeBadge = new TextView(ctx);
        centerTimeBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        centerTimeBadge.setTypeface(Typeface.DEFAULT_BOLD);
        centerTimeBadge.setTextColor(0xFFFFFFFF);
        centerTimeBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        centerTimeBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        badgeLp.rightMargin = dp(16);
        bodyBox.addView(centerTimeBadge, badgeLp);
        centerTimeBadge.setOnClickListener(v -> {
            main.removeCallbacks(scrollSeekIdleTask);
            scrollSeekIdleTask.run();
        });

        returnFab = createReturnFab();
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(
                dp(38), dp(38), Gravity.BOTTOM | Gravity.END);
        fabLp.rightMargin = dp(18);
        fabLp.bottomMargin = dp(12);
        bodyBox.addView(returnFab, fabLp);

        refreshAccentColor();

        rootView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int nw = r - l;
            int nh = b - t;
            if (nw > 0 && nh > 0 && (nw != lastRootW || nh != lastRootH)) {
                lastRootW = nw;
                lastRootH = nh;
                cachedWaveDeltaY = Float.NaN;
                if (isOpen()) {
                    overlayRoot.post(this::updateOverlayMargins);
                }
            }
        });

        if (bottomBar != null) {
            bottomBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (t != lastBottomBarTop && isOpen()) {
                    lastBottomBarTop = t;
                    cachedWaveDeltaY = Float.NaN;
                    overlayRoot.post(this::updateOverlayMargins);
                }
            });
        }
    }

    private void positionScrollSeekGuide() {
        if (stageView == null || centerGuideLine == null || centerTimeBadge == null) return;
        int cy = stageView.getOpticalCenterY();
        if (cy <= 0) return;

        FrameLayout.LayoutParams glp = (FrameLayout.LayoutParams) centerGuideLine.getLayoutParams();
        int lineTop = Math.max(0, cy - glp.height / 2);
        if (glp.topMargin != lineTop) {
            glp.topMargin = lineTop;
            centerGuideLine.setLayoutParams(glp);
        }

        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) centerTimeBadge.getLayoutParams();
        int badgeH = centerTimeBadge.getHeight() > 0 ? centerTimeBadge.getHeight() : dp(24);
        int badgeTop = Math.max(0, cy - badgeH / 2);
        if (blp.topMargin != badgeTop) {
            blp.topMargin = badgeTop;
            centerTimeBadge.setLayoutParams(blp);
        }
    }

    private LinearLayout createCombinedOffsetPill() {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(makeGlassPillDrawable(false));
        pill.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));

        offsetMinusBtn = createOffsetSegment("\u2212", dp(30), 16f);
        offsetMinusBtn.setOnTouchListener(new HoldRepeatTouchListener(-100));
        pill.addView(offsetMinusBtn);

        pill.addView(createPillDivider());

        offsetCenterBtn = createOffsetSegment("0.0s", dp(46), 12f);
        offsetCenterBtn.setOnClickListener(v -> {
            if (boundTrack == null) return;
            syncOffsetMs = 0;
            LyricsCache.setOffsetMs(ctx, boundTrackKey, 0);
            refreshOffsetLabel();
            if (stageView != null) stageView.setTimingParams(playbackSpeed, 0);
        });
        pill.addView(offsetCenterBtn);

        pill.addView(createPillDivider());

        offsetPlusBtn = createOffsetSegment("+", dp(30), 16f);
        offsetPlusBtn.setOnTouchListener(new HoldRepeatTouchListener(100));
        pill.addView(offsetPlusBtn);

        return pill;
    }

    private TextView createOffsetSegment(String label, int minWidthPx, float textSp) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(0xFFFFFFFF);
        tv.setMinWidth(minWidthPx);
        tv.setPadding(dp(6), 0, dp(6), 0);
        tv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
        return tv;
    }

    private View createPillDivider() {
        View div = new View(ctx);
        div.setBackgroundColor(0x28FFFFFF);
        div.setLayoutParams(new LinearLayout.LayoutParams(dp(1), dp(16)));
        return div;
    }

    private GradientDrawable makeGlassPillDrawable(boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (active) {
            bg.setColor(withAlpha(activeAccent, 0xB8));
            bg.setStroke(Math.max(1, dp(0.9f)), withAlpha(activeAccent, 0xEE));
        } else {
            bg.setColor(0x2AFFFFFF);
            bg.setStroke(Math.max(1, dp(0.75f)), 0x26FFFFFF);
        }
        return bg;
    }

    private final class HoldRepeatTouchListener implements View.OnTouchListener {
        private final int deltaMs;

        HoldRepeatTouchListener(int deltaMs) {
            this.deltaMs = deltaMs;
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setBackgroundColor(0x28FFFFFF);
                    stepOffset(deltaMs);
                    holdDeltaMs = deltaMs;
                    main.removeCallbacks(offsetHoldRunnable);
                    main.postDelayed(offsetHoldRunnable, 340L);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (ev.getX() < 0 || ev.getX() > v.getWidth() || ev.getY() < 0 || ev.getY() > v.getHeight()) {
                        v.setBackgroundColor(0x00000000);
                        stopOffsetHold();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setBackgroundColor(0x00000000);
                    stopOffsetHold();
                    return true;
            }
            return false;
        }
    }

    private void stopOffsetHold() {
        holdDeltaMs = 0;
        main.removeCallbacks(offsetHoldRunnable);
    }

    private void stopSpeedHold() {
        holdSpeedStep = 0f;
        speedHoldCallback = null;
        main.removeCallbacks(speedHoldRunnable);
    }

    private void stepOffset(int deltaMs) {
        if (boundTrack == null) return;
        syncOffsetMs = Math.max(-15000, Math.min(15000, syncOffsetMs + deltaMs));
        LyricsCache.setOffsetMs(ctx, boundTrackKey, syncOffsetMs);
        refreshOffsetLabel();
        if (stageView != null) stageView.setTimingParams(playbackSpeed, syncOffsetMs);
    }

    private void applyToolbarButtonsVisibility() {
        if (toolsRow == null) return;
        LyricsConfig.Snapshot cfg = LyricsConfig.get();
        boolean hasLyrics = currentLyrics != null && currentLyrics.hasContent();
        boolean isSynced = hasLyrics && currentLyrics.isSynced();

        if (!hasLyrics) {
            toolsRow.setVisibility(View.GONE);
            return;
        }
        boolean showOff = isSynced && cfg.btnOffset;
        boolean showRo = hasNonLatin && cfg.btnRomanize;
        boolean showSs = isSynced && cfg.btnScrollSeek;
        boolean showEd = cfg.btnEdit;

        offsetPill.setVisibility(showOff ? View.VISIBLE : View.GONE);
        romanizeBtn.setVisibility(showRo ? View.VISIBLE : View.GONE);
        scrollSeekBtn.setVisibility(showSs ? View.VISIBLE : View.GONE);
        editBtn.setVisibility(showEd ? View.VISIBLE : View.GONE);

        if (toolsSpacer != null) {
            toolsSpacer.setVisibility(showOff ? View.VISIBLE : View.GONE);
        }
        boolean anyBefore = showRo;
        ((LinearLayout.LayoutParams) scrollSeekBtn.getLayoutParams()).leftMargin = anyBefore ? dp(6) : 0;
        anyBefore = anyBefore || showSs;
        ((LinearLayout.LayoutParams) editBtn.getLayoutParams()).leftMargin = anyBefore ? dp(6) : 0;
        toolsRow.requestLayout();
        boolean anyVisible = showOff || showRo || showSs || showEd;
        toolsRow.setVisibility(anyVisible ? View.VISIBLE : View.GONE);
    }

    private TextView createStatusActionBtn(String label, View.OnClickListener listener, int leftMarginPx) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(14), dp(9), dp(14), dp(9));
        tv.setBackground(makeGlassPillDrawable(false));
        tv.setSingleLine(true);
        tv.setMaxLines(1);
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
        v.setBackground(makeGlassPillDrawable(active));
    }

    private ImageView createReturnFab() {
        ImageView fab = new ImageView(ctx);
        fab.setScaleType(ImageView.ScaleType.CENTER);
        fab.setImageDrawable(new DownArrowDrawable());
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x3DFFFFFF);
        bg.setStroke(Math.max(1, dp(0.75f)), 0x33FFFFFF);
        fab.setBackground(bg);
        fab.setVisibility(View.GONE);
        fab.setAlpha(0f);
        fab.setClickable(true);
        fab.setOnClickListener(v -> {
            main.removeCallbacks(resumeAutoScrollTask);
            hideScrollSeekGuide();
            if (stageView != null) stageView.resumeAutoScroll();
            updateReturnFabVisibility();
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

    // ---------------------------------------------------------------- Drawables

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

    private final class SearchingDotsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SearchingDotsView(Context context) {
            super(context);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onMeasure(int ws, int hs) {
            setMeasuredDimension(dp(64), dp(28));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (getVisibility() != VISIBLE || !isAttachedToWindow()) return;
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.58f;
            float gap = dp(16);
            float r = dp(4.5f);
            double t = android.os.SystemClock.uptimeMillis() / 170.0;

            for (int i = 0; i < 3; i++) {
                float wave = (float) Math.sin(t - i * 0.85);
                float lift = Math.max(0f, wave);
                float y = cy - dp(6.5f) * lift;
                float rad = r * (0.85f + 0.22f * lift);
                int alpha = Math.round(110f + 145f * lift);
                paint.setColor(withAlpha(activeAccent, alpha));
                canvas.drawCircle(cx + (i - 1) * gap, y, rad, paint);
            }
            postInvalidateOnAnimation();
        }
    }

    /** Clean clock base with cutout copy badge in the bottom-right corner. */
    private final class ClockStampDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        ClockStampDrawable() {
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            // Main clock shifted slightly top-left for visual balance
            float ccx = cx - dp(1.6f);
            float ccy = cy - dp(1.2f);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(dialogInk(0xFFFFFFFF));
            p.setStrokeWidth(dp(1.65f));
            canvas.drawCircle(ccx, ccy, dp(6.0f), p);
            canvas.drawLine(ccx, ccy, ccx, ccy - dp(3.1f), p);
            canvas.drawLine(ccx, ccy, ccx + dp(2.3f), ccy + dp(1.2f), p);

            // Clean cutout circle in accent color so strokes never collide
            float bx = cx + dp(4.2f);
            float by = cy + dp(4.0f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(activeAccent);
            canvas.drawCircle(bx, by, dp(4.8f), p);

            // Crisp miniature copy glyph inside the badge
            p.setColor(0xFFFFFFFF);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.15f));
            canvas.drawRoundRect(bx - dp(0.9f), by - dp(1.1f), bx + dp(2.6f), by + dp(2.9f),
                    dp(0.8f), dp(0.8f), p);
            Path back = new Path();
            back.moveTo(bx - dp(2.6f), by + dp(1.2f));
            back.lineTo(bx - dp(2.6f), by - dp(2.9f));
            back.lineTo(bx + dp(1.1f), by - dp(2.9f));
            canvas.drawPath(back, p);
        }

        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return dp(22); }
        @Override public int getIntrinsicHeight() { return dp(22); }
    }

    /** Standard Material-style copy icon (zero crossing lines). */
    private final class CopyIconDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path back = new Path();

        CopyIconDrawable(int color) {
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(dp(1.6f));
        }

        @Override
        public void draw(Canvas canvas) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            // Front sheet
            canvas.drawRoundRect(cx - dp(2.0f), cy - dp(2.2f), cx + dp(4.8f), cy + dp(6.0f),
                    dp(1.4f), dp(1.4f), p);
            // Back sheet L-shape only (rounded top-left corner)
            back.reset();
            back.moveTo(cx - dp(4.8f), cy + dp(3.0f));
            back.lineTo(cx - dp(4.8f), cy - dp(4.4f));
            back.quadTo(cx - dp(4.8f), cy - dp(5.8f), cx - dp(3.4f), cy - dp(5.8f));
            back.lineTo(cx + dp(2.0f), cy - dp(5.8f));
            canvas.drawPath(back, p);
        }

        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return dp(20); }
        @Override public int getIntrinsicHeight() { return dp(20); }
    }

    /** Smoothly morphs Clipboard / Paste (0f) <-> Trash Can / Delete (1f). */
    private final class PasteClearMorphDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color;
        private float morph; // 0 = Paste clipboard, 1 = Trash can
        private ValueAnimator anim;

        PasteClearMorphDrawable(int color) {
            this.color = color;
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void setImmediate(float target) {
            if (anim != null) anim.cancel();
            morph = target;
            invalidateSelf();
        }

        void animateTo(float target) {
            if (Math.abs(morph - target) < 0.01f) return;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(morph, target);
            anim.setDuration(280L);
            anim.setInterpolator(new android.view.animation.OvershootInterpolator(0.8f));
            anim.addUpdateListener(a -> {
                morph = (Float) a.getAnimatedValue();
                invalidateSelf();
            });
            anim.start();
        }

        void cancel() {
            if (anim != null) anim.cancel();
        }

        @Override
        public void draw(Canvas canvas) {
            float m = Math.max(0f, Math.min(1f, morph));
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            p.setColor(color);
            p.setAlpha(255);
            p.setStrokeWidth(dp(1.55f));

            // Body: clipboard box drops slightly into trash bin body
            float halfW = lerp(dp(5.0f), dp(4.4f), m);
            float bodyTop = lerp(cy - dp(4.2f), cy - dp(2.2f), m);
            float bodyBot = cy + dp(6.2f);
            canvas.drawRoundRect(cx - halfW, bodyTop, cx + halfW, bodyBot,
                    dp(1.5f), dp(1.5f), p);

            // Lid bar (sweeps outward from clip tab, tilts gently mid-transition)
            float lidLift = (float) Math.sin(m * Math.PI) * dp(1.2f);
            float lidTilt = -(float) Math.sin(m * Math.PI) * 10f;
            canvas.save();
            canvas.rotate(lidTilt, cx, cy - dp(3.8f) - lidLift);

            // Top handle / clipboard clip tab
            canvas.drawRoundRect(
                    cx - lerp(dp(2.2f), dp(2.0f), m),
                    cy - dp(6.0f) - lidLift,
                    cx + lerp(dp(2.2f), dp(2.0f), m),
                    lerp(cy - dp(3.2f), cy - dp(3.8f), m) - lidLift,
                    dp(0.9f), dp(0.9f), p);

            // Trash lid line extending outward as morph -> 1
            if (m > 0.08f) {
                float lidHalf = lerp(dp(2.0f), dp(6.0f), m);
                p.setAlpha(Math.round(255f * Math.min(1f, (m - 0.08f) / 0.5f)));
                canvas.drawLine(cx - lidHalf, cy - dp(3.8f) - lidLift,
                        cx + lidHalf, cy - dp(3.8f) - lidLift, p);
                p.setAlpha(255);
            }
            canvas.restore();

            // Two inner strokes morph smoothly: horizontal clipboard lines -> vertical bin ribs
            p.setStrokeWidth(dp(1.45f));
            canvas.drawLine(
                    lerp(cx - dp(2.5f), cx - dp(1.7f), m),
                    lerp(cy - dp(0.6f), cy - dp(0.1f), m),
                    lerp(cx + dp(2.5f), cx - dp(1.7f), m),
                    lerp(cy - dp(0.6f), cy + dp(4.0f), m), p);
            canvas.drawLine(
                    lerp(cx - dp(2.5f), cx + dp(1.7f), m),
                    lerp(cy + dp(2.5f), cy - dp(0.1f), m),
                    lerp(cx + dp(1.6f), cx + dp(1.7f), m),
                    lerp(cy + dp(2.5f), cy + dp(4.0f), m), p);
        }

        private float lerp(float a, float b, float t) {
            return a + (b - a) * t;
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return dp(20); }
        @Override public int getIntrinsicHeight() { return dp(20); }
    }

    // ---------------------------------------------------------------- Editor EditText (1-Backspace Timestamp Delete)

    private final class LyricsEditorEditText extends EditText {
        private final Paint activeMarkerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint inactiveMarkerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        LyricsEditorEditText(Context context) {
            super(context);
            // Eliminate default bottom EditText underline cutting across scrolled text
            setBackground(null);
            setVerticalFadingEdgeEnabled(true);
            setFadingEdgeLength(dp(22));
            setVerticalScrollBarEnabled(false);

            activeMarkerPaint.setColor(activeAccent);
            activeMarkerPaint.setStrokeWidth(dp(2.6f));
            activeMarkerPaint.setStrokeCap(Paint.Cap.ROUND);

            inactiveMarkerPaint.setColor(dialogInk(0x55FFFFFF));
            inactiveMarkerPaint.setStrokeWidth(dp(2.0f));
            inactiveMarkerPaint.setStrokeCap(Paint.Cap.ROUND);

            if (Build.VERSION.SDK_INT >= 29) {
                Drawable cur = getTextCursorDrawable();
                if (cur != null) cur.setTint(activeAccent);
            }

            setPadding(dp(18), dp(10), dp(12), dp(10));
            addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) { invalidate(); }
            });
        }

        @Override
        protected void onSelectionChanged(int selStart, int selEnd) {
            super.onSelectionChanged(selStart, selEnd);
            invalidate();
        }

        @Override
        public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
            InputConnection ic = super.onCreateInputConnection(outAttrs);
            if (ic == null) return null;
            return new InputConnectionWrapper(ic, true) {
                @Override
                public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                    if (beforeLength == 1 && afterLength == 0 && tryDeleteWholeTimestamp()) {
                        return true;
                    }
                    return super.deleteSurroundingText(beforeLength, afterLength);
                }

                @Override
                public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
                    if (beforeLength == 1 && afterLength == 0 && tryDeleteWholeTimestamp()) {
                        return true;
                    }
                    return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength);
                }

                @Override
                public boolean sendKeyEvent(KeyEvent event) {
                    if (event != null
                            && event.getAction() == KeyEvent.ACTION_DOWN
                            && event.getKeyCode() == KeyEvent.KEYCODE_DEL
                            && tryDeleteWholeTimestamp()) {
                        return true;
                    }
                    return super.sendKeyEvent(event);
                }
            };
        }

        private boolean tryDeleteWholeTimestamp() {
            Editable ed = getText();
            if (ed == null) return false;
            int selStart = getSelectionStart();
            int selEnd = getSelectionEnd();
            if (selStart != selEnd || selStart <= 0) return false;

            String full = ed.toString();
            int lineStart = full.lastIndexOf('\n', selStart - 1);
            lineStart = lineStart < 0 ? 0 : lineStart + 1;
            int lineEnd = full.indexOf('\n', lineStart);
            if (lineEnd < 0) lineEnd = full.length();

            String line = full.substring(lineStart, lineEnd);
            Matcher m = ANY_TS_TAG.matcher(line);
            while (m.find()) {
                int tagStart = lineStart + m.start();
                int tagEnd = lineStart + m.end();
                int closeIdx = full.indexOf(']', tagStart);
                int delIdx = selStart - 1;
                if (delIdx == tagStart || (closeIdx > tagStart && delIdx == closeIdx)) {
                    beginBatchEdit();
                    ed.delete(tagStart, tagEnd);
                    setSelection(Math.max(0, Math.min(tagStart, ed.length())));
                    endBatchEdit();
                    return true;
                }
            }
            return false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Layout layout = getLayout();
            Editable ed = getText();
            if (layout == null || ed == null) return;

            String full = ed.toString();
            int len = full.length();
            int sel = Math.max(0, Math.min(len, getSelectionStart()));
            int padTop = getTotalPaddingTop();
            float markerX = dp(8);
            activeMarkerPaint.setColor(activeAccent);

            int clipTop = getScrollY() + getPaddingTop();
            int clipBot = getScrollY() + getHeight() - getPaddingBottom();
            int saved = canvas.save();
            canvas.clipRect(0, clipTop, getWidth(), Math.max(clipTop, clipBot));
            int paraStart = 0;
            while (paraStart <= len) {
                int nl = full.indexOf('\n', paraStart);
                int paraEnd = nl >= 0 ? nl : len;
                String paraText = full.substring(paraStart, paraEnd);

                if (!paraText.trim().isEmpty() && !LINE_TS_PREFIX.matcher(paraText).find()) {
                    int lineIdx = layout.getLineForOffset(Math.min(paraStart, Math.max(0, len)));
                    float top = layout.getLineTop(lineIdx) + padTop + dp(2);
                    float bottom = layout.getLineBottom(lineIdx) + padTop - dp(2);
                    if (bottom > clipTop && top < clipBot) {
                        boolean isCursorHere = sel >= paraStart && sel <= paraEnd;
                        canvas.drawLine(markerX, Math.max(top, clipTop), markerX, Math.min(bottom, clipBot),
                                isCursorHere ? activeMarkerPaint : inactiveMarkerPaint);
                    }
                }
                if (nl < 0) break;
                paraStart = nl + 1;
            }
            canvas.restoreToCount(saved);
        }
    }

    // ---------------------------------------------------------------- Modern Centered Dialogs

    /** White-on-dark colour, swapped to dark ink (same alpha) on the light theme. */
    private int dialogInk(int whiteArgb) {
        return MorpheSettingsMenu.isDarkTheme(ctx) ? whiteArgb : (whiteArgb & 0xFF000000) | 0x00141416;
    }

    private static final class DialogPalette {
        final boolean dark;
        final int dialogBg;
        final int innerBg;
        final int btnBg;
        final int stroke;
        final int ink;
        final int subInk;

        DialogPalette(boolean dark, int dialogBg, int innerBg, int btnBg,
                      int stroke, int ink, int subInk) {
            this.dark = dark;
            this.dialogBg = dialogBg;
            this.innerBg = innerBg;
            this.btnBg = btnBg;
            this.stroke = stroke;
            this.ink = ink;
            this.subInk = subInk;
        }
    }

    private DialogPalette resolveDialogPalette() {
        boolean dark = MorpheSettingsMenu.isDarkTheme(ctx);
        int surf = MorpheSettingsMenu.resolveSurfaceBg(ctx, dark) | 0xFF000000;
        if (!dark) {
            return new DialogPalette(false, Color.WHITE, 0xFFF2F2F7, 0xFFE5E5EA,
                    0x1A000000, 0xFF141416, 0xFF63636B);
        }
        // True AMOLED (#000000) stays pure black instead of dark gray!
        if (Color.luminance(surf) < 0.01f) {
            return new DialogPalette(true, 0xFF000000, 0xFF0C0C0E, 0xFF1A1A1E,
                    0x26FFFFFF, Color.WHITE, 0x8AFFFFFF);
        }
        return new DialogPalette(true, surf,
                lerpColor(surf, Color.WHITE, 0.06f),
                lerpColor(surf, Color.WHITE, 0.13f),
                0x24FFFFFF, Color.WHITE, 0x99FFFFFF);
    }

    private Dialog createModernCardDialog(String title, View body) {
        return createModernCardDialog(title, null, body);
    }

    private Dialog createModernCardDialog(String title, View headerTrail, View body) {
        final Dialog d = new Dialog(ctx);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        DialogPalette pal = resolveDialogPalette();

        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(18), dp(16), dp(18), dp(16));

        GradientDrawable card = new GradientDrawable();
        card.setColor(pal.dialogBg);
        card.setCornerRadius(dp(24));
        card.setStroke(Math.max(1, dp(0.85f)), pal.stroke);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = dp(12);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(pal.ink);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (headerTrail != null) {
            LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trLp.leftMargin = dp(8);
            header.addView(headerTrail, trLp);
        }
        container.addView(header, hLp);

        container.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        d.setContentView(container);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(card);
            int maxW = Math.round(ctx.getResources().getDisplayMetrics().widthPixels * 0.90f);
            w.setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.62f);
        }
        return d;
    }

    private void openManualSearchDialog() {
        if (boundTrack == null) return;
        DialogPalette pal = resolveDialogPalette();
        boolean dark = pal.dark;
        int inkCol = pal.ink;
        int subInkCol = pal.subInk;
        int fieldFill = pal.innerBg;
        int fieldStroke = pal.stroke;
        int cancelBg = pal.btnBg;

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout inputRow = new LinearLayout(ctx);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable icBg = new GradientDrawable();
        icBg.setColor(fieldFill);
        icBg.setCornerRadius(dp(14));
        icBg.setStroke(Math.max(1, dp(0.9f)), fieldStroke);
        inputRow.setBackground(icBg);
        inputRow.setPadding(dp(4), 0, dp(4), 0);

        final TextView clearBtn = new TextView(ctx);
        clearBtn.setText("\u2715");
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setTextColor(subInkCol);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        clearBtn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable cbBg = new GradientDrawable();
        cbBg.setShape(GradientDrawable.OVAL);
        cbBg.setColor(dark ? 0x1AFFFFFF : 0x12000000);
        clearBtn.setBackground(cbBg);
        final LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(0, dp(26));
        inputRow.addView(clearBtn, clearLp);

        final EditText input = new EditText(ctx);
        input.setSingleLine(true);
        input.setBackground(null);
        input.setTextColor(inkCol);
        input.setHintTextColor(subInkCol);
        input.setHint(str("morphe_lyrics_dialog_search_hint", "Artist - Track title"));
        input.setText(LyricsNormalizer.buildEditableSearchQuery(boundTrack.artist, boundTrack.title));
        input.setSelection(input.getText().length());
        input.setPadding(dp(10), dp(12), dp(10), dp(12));
        inputRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final ValueAnimator[] clearAnim = {null};
        final boolean[] clearShown = {input.getText().length() > 0};
        if (clearShown[0]) {
            clearLp.width = dp(26);
            clearLp.leftMargin = dp(4);
            clearBtn.setVisibility(View.VISIBLE);
            clearBtn.setAlpha(1f);
            clearBtn.setScaleX(1f);
            clearBtn.setScaleY(1f);
            clearBtn.setEnabled(true);
        } else {
            clearLp.width = 0;
            clearLp.leftMargin = 0;
            clearBtn.setVisibility(View.GONE);
            clearBtn.setAlpha(0f);
            clearBtn.setEnabled(false);
        }
        clearBtn.setLayoutParams(clearLp);

        final Runnable syncClear = () -> {
            boolean has = input.getText().length() > 0;
            if (has == clearShown[0]) return;
            clearShown[0] = has;
            if (clearAnim[0] != null) clearAnim[0].cancel();
            clearBtn.setVisibility(View.VISIBLE);
            clearBtn.setEnabled(has);
            float from = has ? 0f : 1f;
            float to = has ? 1f : 0f;
            ValueAnimator va = ValueAnimator.ofFloat(from, to);
            va.setDuration(180L);
            va.setInterpolator(new DecelerateInterpolator(2.0f));
            va.addUpdateListener(a -> {
                float f = (Float) a.getAnimatedValue();
                clearLp.width = Math.round(dp(26) * f);
                clearLp.leftMargin = Math.round(dp(4) * f);
                clearBtn.setLayoutParams(clearLp);
                clearBtn.setAlpha(f);
                float sc = 0.65f + 0.35f * f;
                clearBtn.setScaleX(sc);
                clearBtn.setScaleY(sc);
            });
            va.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (!clearShown[0]) clearBtn.setVisibility(View.GONE);
                }
            });
            clearAnim[0] = va;
            va.start();
        };

        clearBtn.setOnClickListener(v -> {
            input.setText("");
            input.requestFocus();
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { syncClear.run(); }
        });

        body.addView(inputRow);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(14);
        body.addView(btnRow, brLp);

        final Dialog dlg = createModernCardDialog(
                str("morphe_lyrics_dialog_search_title", "Search lyrics manually"), body);

        dlg.setOnDismissListener(di -> {
            if (clearAnim[0] != null) clearAnim[0].cancel();
        });

        TextView cancelBtn = createDialogInlineBtn(
                str("morphe_lyrics_btn_cancel", "Cancel"), cancelBg, v -> dlg.dismiss(), 0);
        cancelBtn.setTextColor(inkCol);
        btnRow.addView(cancelBtn);
        btnRow.addView(createDialogInlineBtn(
                str("morphe_lyrics_btn_search", "Search"), withAlpha(activeAccent, 0xD8), v -> {
                    String q = input.getText().toString().trim();
                    dlg.dismiss();
                    if (q.isEmpty()) return;
                    showStatus(strFmt("morphe_lyrics_searching_query", "Searching \"%1$s\"\u2026", q), false);
                    final String targetKey = boundTrackKey;
                    final long dur = boundTrack.durationMs;
                    LyricsProviders.searchManualAsync(ctx, targetKey, q, dur, (data, err) -> {
                        if (!targetKey.equals(boundTrackKey)) return;
                        if (data == null || !data.hasContent()) {
                            showStatus(err
                                    ? str("morphe_lyrics_manual_network_err",
                                    "Connection failed. Try again or enter lyrics.")
                                    : strFmt("morphe_lyrics_no_match", "No match for \"%1$s\".", q), true);
                            return;
                        }
                        applyLoadedLyrics(data);
                    });
                }, dp(8)));

        dlg.show();
    }

    private void openEditLyricsDialog() {
        if (boundTrack == null) return;
        refreshAccentColor();
        DialogPalette pal = resolveDialogPalette();
        int inkCol = pal.ink;
        int headerBtnBg = pal.btnBg;
        int headerBtnStroke = pal.stroke;

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        final LyricsEditorEditText editor = new LyricsEditorEditText(ctx);
        editor.setTextColor(pal.ink);
        editor.setHintTextColor(pal.subInk);
        editor.setHint(str("morphe_lyrics_dialog_edit_hint",
                "Paste plain lyrics or LRC ([00:12.34] line)..."));
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setMinLines(8);
        editor.setMaxLines(12);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        editor.setLineSpacing(dp(2), 1.08f);
        if (currentLyrics != null && currentLyrics.hasContent()) {
            editor.setText(currentLyrics.toEditableText());
        }

        FrameLayout editorFrame = new FrameLayout(ctx);
        GradientDrawable efBg = new GradientDrawable();
        efBg.setColor(pal.innerBg);
        efBg.setCornerRadius(dp(16));
        efBg.setStroke(Math.max(1, dp(0.85f)), pal.stroke);
        editorFrame.setBackground(efBg);
        editorFrame.setClipToOutline(true);
        editorFrame.addView(editor, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(editorFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ── Slowed / Speed Up Playback Speed Slider Card ──
        final float autoSpeed = computeAutoDetectedSpeed();
        final float[] liveSpeed = {roundToHundredth(playbackSpeed)};
        final boolean[] usingAuto = {LyricsCache.getPlaybackSpeedOverride(ctx, boundTrackKey) <= 0f};

        LinearLayout speedCard = new LinearLayout(ctx);
        speedCard.setOrientation(LinearLayout.VERTICAL);
        speedCard.setPadding(dp(12), dp(10), dp(12), dp(8));
        GradientDrawable scBg = new GradientDrawable();
        scBg.setColor(pal.innerBg);
        scBg.setCornerRadius(dp(14));
        scBg.setStroke(Math.max(1, dp(0.75f)), pal.stroke);
        speedCard.setBackground(scBg);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.topMargin = dp(10);
        scLp.bottomMargin = dp(12);
        root.addView(speedCard, scLp);

        LinearLayout speedTop = new LinearLayout(ctx);
        speedTop.setOrientation(LinearLayout.HORIZONTAL);
        speedTop.setGravity(Gravity.CENTER_VERTICAL);

        TextView speedTitle = new TextView(ctx);
        speedTitle.setText(str("morphe_lyrics_speed_sync", "Playback speed"));
        speedTitle.setTextColor(pal.ink);
        speedTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        speedTitle.setTypeface(Typeface.DEFAULT_BOLD);
        speedTop.addView(speedTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView speedValTv = new TextView(ctx);
        speedValTv.setTextColor(activeAccent);
        speedValTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        speedValTv.setTypeface(Typeface.DEFAULT_BOLD);
        speedValTv.setPadding(dp(8), dp(2), dp(8), dp(2));
        speedTop.addView(speedValTv);

        final TextView autoResetChip = new TextView(ctx);
        autoResetChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        autoResetChip.setTypeface(Typeface.DEFAULT_BOLD);
        autoResetChip.setPadding(dp(9), dp(3), dp(9), dp(3));
        speedTop.addView(autoResetChip);
        speedCard.addView(speedTop);

        LinearLayout speedCtrlRow = new LinearLayout(ctx);
        speedCtrlRow.setOrientation(LinearLayout.HORIZONTAL);
        speedCtrlRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams scrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrLp.topMargin = dp(6);
        speedCard.addView(speedCtrlRow, scrLp);

        TextView minusSpeedBtn = createTinyStepBtn("\u2212");
        speedCtrlRow.addView(minusSpeedBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));

        final SeekBar speedBar = createAccentSeekBar(liveSpeed[0]);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        barLp.leftMargin = dp(4);
        barLp.rightMargin = dp(4);
        speedCtrlRow.addView(speedBar, barLp);

        TextView plusSpeedBtn = createTinyStepBtn("+");
        speedCtrlRow.addView(plusSpeedBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));

        final Runnable refreshSpeedUi = () -> {
            float v = liveSpeed[0];
            boolean isOff = Math.abs(v - 1.0f) < 0.005f;
            String label = isOff
                    ? str("morphe_lyrics_speed_off", "1.00\u00D7 (Off)")
                    : String.format(Locale.US, "%.2f\u00D7", v);
            speedValTv.setText(label);

            int prog = Math.round(((Math.max(SPEED_SLIDER_MIN, Math.min(SPEED_SLIDER_MAX, v)) - SPEED_SLIDER_MIN)
                    / (SPEED_SLIDER_MAX - SPEED_SLIDER_MIN)) * SPEED_SLIDER_STEPS);
            if (speedBar.getProgress() != prog) speedBar.setProgress(prog);

            boolean hasAutoDiff = Math.abs(autoSpeed - 1.0f) > 0.025f;
            if (!isOff && (!hasAutoDiff || Math.abs(v - autoSpeed) > 0.005f)) {
                autoResetChip.setText(hasAutoDiff
                        ? String.format(Locale.US, "%s %.2f\u00D7", str("morphe_lyrics_speed_auto", "Auto"), autoSpeed)
                        : str("morphe_lyrics_speed_reset", "Off"));
            } else {
                autoResetChip.setText(str("morphe_lyrics_speed_reset", "Off"));
            }
            GradientDrawable chBg = new GradientDrawable();
            chBg.setCornerRadius(dp(9));
            chBg.setColor(pal.btnBg);
            autoResetChip.setBackground(chBg);
            autoResetChip.setTextColor(pal.ink);
        };
        refreshSpeedUi.run();

        speedBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser) return;
                float val = SPEED_SLIDER_MIN + (progress / (float) SPEED_SLIDER_STEPS)
                        * (SPEED_SLIDER_MAX - SPEED_SLIDER_MIN);
                liveSpeed[0] = roundToHundredth(val);
                usingAuto[0] = false;
                refreshSpeedUi.run();
            }

            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });

        minusSpeedBtn.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                liveSpeed[0] = roundToHundredth(Math.max(SPEED_HARD_MIN, liveSpeed[0] - 0.01f));
                usingAuto[0] = false;
                refreshSpeedUi.run();
                holdSpeedStep = -0.01f;
                speedHoldCallback = () -> {
                    liveSpeed[0] = roundToHundredth(Math.max(SPEED_HARD_MIN, liveSpeed[0] - 0.01f));
                    usingAuto[0] = false;
                    refreshSpeedUi.run();
                };
                main.removeCallbacks(speedHoldRunnable);
                main.postDelayed(speedHoldRunnable, 340L);
                return true;
            }
            if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                stopSpeedHold();
                return true;
            }
            return false;
        });

        plusSpeedBtn.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                liveSpeed[0] = roundToHundredth(Math.min(SPEED_HARD_MAX, liveSpeed[0] + 0.01f));
                usingAuto[0] = false;
                refreshSpeedUi.run();
                holdSpeedStep = 0.01f;
                speedHoldCallback = () -> {
                    liveSpeed[0] = roundToHundredth(Math.min(SPEED_HARD_MAX, liveSpeed[0] + 0.01f));
                    usingAuto[0] = false;
                    refreshSpeedUi.run();
                };
                main.removeCallbacks(speedHoldRunnable);
                main.postDelayed(speedHoldRunnable, 340L);
                return true;
            }
            if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                stopSpeedHold();
                return true;
            }
            return false;
        });

        autoResetChip.setOnClickListener(v -> {
            boolean hasAutoDiff = Math.abs(autoSpeed - 1.0f) > 0.025f;
            if (hasAutoDiff && Math.abs(liveSpeed[0] - autoSpeed) > 0.005f) {
                liveSpeed[0] = autoSpeed;
                usingAuto[0] = true;
            } else {
                liveSpeed[0] = 1.0f;
                usingAuto[0] = false;
            }
            refreshSpeedUi.run();
        });

        speedValTv.setOnClickListener(v -> openSpeedNumberDialog(liveSpeed[0], val -> {
            liveSpeed[0] = roundToHundredth(Math.max(SPEED_HARD_MIN, Math.min(SPEED_HARD_MAX, val)));
            usingAuto[0] = false;
            refreshSpeedUi.run();
        }));

        // ── Bottom Action Row ──
        LinearLayout btnBar = new LinearLayout(ctx);
        btnBar.setOrientation(LinearLayout.HORIZONTAL);
        btnBar.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(btnBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView stampBtn = new ImageView(ctx);
        stampBtn.setScaleType(ImageView.ScaleType.CENTER);
        stampBtn.setImageDrawable(new ClockStampDrawable());
        stampBtn.setBackground(makeGlassPillDrawable(true));
        stampBtn.setOnClickListener(v -> stampCurrentTimeIntoEditor(editor));
        btnBar.addView(stampBtn, new LinearLayout.LayoutParams(dp(40), dp(36)));

        View btnSpacer = new View(ctx);
        btnBar.addView(btnSpacer, new LinearLayout.LayoutParams(0, dp(1), 1f));

        String title = (currentLyrics != null && currentLyrics.hasContent())
                ? str("morphe_lyrics_dialog_edit_title", "Edit lyrics")
                : str("morphe_lyrics_dialog_enter_title", "Enter lyrics");

        FrameLayout headerActions = new FrameLayout(ctx);
        headerActions.setClipChildren(false);
        headerActions.setLayoutParams(new LinearLayout.LayoutParams(dp(74), dp(34)));

        final ImageView copyBtn = new ImageView(ctx);
        copyBtn.setScaleType(ImageView.ScaleType.CENTER);
        copyBtn.setImageDrawable(new CopyIconDrawable(inkCol));
        GradientDrawable copyBg = new GradientDrawable();
        copyBg.setShape(GradientDrawable.OVAL);
        copyBg.setColor(headerBtnBg);
        copyBg.setStroke(Math.max(1, dp(0.75f)), headerBtnStroke);
        copyBtn.setBackground(copyBg);
        FrameLayout.LayoutParams copyLp = new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.END | Gravity.CENTER_VERTICAL);
        copyLp.rightMargin = dp(40);
        headerActions.addView(copyBtn, copyLp);

        final PasteClearMorphDrawable morphIcon = new PasteClearMorphDrawable(inkCol);
        final ImageView pasteClearBtn = new ImageView(ctx);
        pasteClearBtn.setScaleType(ImageView.ScaleType.CENTER);
        pasteClearBtn.setImageDrawable(morphIcon);
        GradientDrawable pcBg = new GradientDrawable();
        pcBg.setShape(GradientDrawable.OVAL);
        pcBg.setColor(headerBtnBg);
        pcBg.setStroke(Math.max(1, dp(0.75f)), headerBtnStroke);
        pasteClearBtn.setBackground(pcBg);
        FrameLayout.LayoutParams pcLp = new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.END | Gravity.CENTER_VERTICAL);
        headerActions.addView(pasteClearBtn, pcLp);

        final boolean[] hadText = {editor.getText().length() > 0};
        if (hadText[0]) {
            morphIcon.setImmediate(1f);
            copyBtn.setVisibility(View.VISIBLE);
            copyBtn.setAlpha(1f);
            copyBtn.setTranslationX(0f);
            copyBtn.setScaleX(1f);
            copyBtn.setScaleY(1f);
            copyBtn.setEnabled(true);
        } else {
            morphIcon.setImmediate(0f);
            copyBtn.setVisibility(View.INVISIBLE);
            copyBtn.setAlpha(0f);
            copyBtn.setTranslationX(dp(40));
            copyBtn.setScaleX(0.72f);
            copyBtn.setScaleY(0.72f);
            copyBtn.setEnabled(false);
        }

        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                boolean has = s != null && s.length() > 0;
                if (has == hadText[0]) return;
                hadText[0] = has;
                morphIcon.animateTo(has ? 1f : 0f);
                copyBtn.animate().cancel();
                if (has) {
                    copyBtn.setVisibility(View.VISIBLE);
                    copyBtn.setEnabled(true);
                    copyBtn.animate()
                            .translationX(0f).alpha(1f).scaleX(1f).scaleY(1f)
                            .setDuration(260L)
                            .setInterpolator(new DecelerateInterpolator(2.2f))
                            .withEndAction(null)
                            .start();
                } else {
                    copyBtn.setEnabled(false);
                    copyBtn.animate()
                            .translationX(dp(40)).alpha(0f).scaleX(0.72f).scaleY(0.72f)
                            .setDuration(200L)
                            .setInterpolator(new DecelerateInterpolator(1.8f))
                            .withEndAction(() -> {
                                if (!hadText[0]) copyBtn.setVisibility(View.INVISIBLE);
                            })
                            .start();
                }
            }
        });

        copyBtn.setOnClickListener(v -> {
            String txt = editor.getText().toString();
            if (txt.isEmpty()) return;
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Lyrics", txt));
                Toast.makeText(ctx, str("morphe_lyrics_toast_copied", "Copied"), Toast.LENGTH_SHORT).show();
            }
        });

        pasteClearBtn.setOnClickListener(v -> {
            if (hadText[0]) {
                editor.setText("");
                editor.requestFocus();
                return;
            }
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence txt = clip.getItemAt(0).coerceToText(ctx);
                if (txt != null && txt.length() > 0) {
                    editor.setText(txt);
                    editor.setSelection(editor.getText().length());
                    return;
                }
            }
            Toast.makeText(ctx, str("morphe_lyrics_toast_clip_empty", "Clipboard is empty"), Toast.LENGTH_SHORT).show();
        });

        final Dialog dlg = createModernCardDialog(title, headerActions, root);
        dlg.setOnDismissListener(di -> {
            stopSpeedHold();
            morphIcon.cancel();
        });

        btnBar.addView(createDialogInlineBtn(
                str("morphe_lyrics_btn_search", "Search"), pal.btnBg, v -> {
                    dlg.dismiss();
                    openManualSearchDialog();
                }, 0));

        btnBar.addView(createDialogInlineBtn(
                str("morphe_lyrics_btn_cancel", "Cancel"), pal.btnBg, v -> dlg.dismiss(), dp(6)));

        btnBar.addView(createDialogInlineBtn(
                str("morphe_lyrics_btn_save", "Save"), withAlpha(activeAccent, 0xD8), v -> {
                    float saveSpeed = usingAuto[0] ? -1f : liveSpeed[0];
                    LyricsCache.setPlaybackSpeedOverride(ctx, boundTrackKey, saveSpeed);
                    playbackSpeed = liveSpeed[0];

                    String raw = editor.getText().toString().trim();
                    if (!raw.isEmpty()) {
                        List<LyricsModels.Line> synced = LyricsProviders.parseLrc(raw);
                        long keepOrigDur = currentLyrics != null ? currentLyrics.originalDurationMs : 0L;
                        LyricsModels.Attribution keepAttr = (currentLyrics != null && !synced.isEmpty())
                                ? currentLyrics.attribution : null;
                        String label = (currentLyrics != null && !currentLyrics.sourceLabel.isEmpty() && !synced.isEmpty())
                                ? currentLyrics.sourceLabel
                                : LyricsModels.Source.MANUAL.label;
                        LyricsModels.LyricsData custom = new LyricsModels.LyricsData(
                                synced,
                                synced.isEmpty() ? raw : "",
                                boundTrack.title,
                                boundTrack.artist,
                                label,
                                false,
                                keepOrigDur,
                                synced.isEmpty() ? LyricsModels.SyncType.STATIC : LyricsModels.SyncType.LINE,
                                keepAttr,
                                true, // explicit userModified flag so clearUnmodified() protects edits!
                                System.currentTimeMillis());
                        LyricsCache.put(ctx, boundTrackKey, custom);
                        applyLoadedLyrics(custom);
                    } else if (currentLyrics != null && currentLyrics.hasContent()) {
                        if (stageView != null) stageView.setTimingParams(playbackSpeed, syncOffsetMs);
                    }
                    dlg.dismiss();
                }, dp(6)));

        dlg.show();
    }

    private void openSpeedNumberDialog(float current, SpeedConsumer cb) {
        DialogPalette pal = resolveDialogPalette();
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        final EditText ed = new EditText(ctx);
        ed.setSingleLine(true);
        ed.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        ed.setText(String.format(Locale.US, "%.2f", current));
        ed.setTextColor(pal.ink);
        ed.setBackground(null);
        ed.setPadding(dp(14), dp(12), dp(14), dp(12));
        ed.selectAll();

        FrameLayout box = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pal.innerBg);
        bg.setCornerRadius(dp(12));
        bg.setStroke(Math.max(1, dp(0.9f)), pal.stroke);
        box.setBackground(bg);
        box.addView(ed);
        body.addView(box);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(12);
        body.addView(row, rlp);

        final Dialog d = createModernCardDialog(str("morphe_lyrics_speed_sync", "Playback speed"), body);
        row.addView(createDialogInlineBtn(str("morphe_lyrics_btn_cancel", "Cancel"), pal.btnBg, v -> d.dismiss(), 0));
        row.addView(createDialogInlineBtn(str("morphe_lyrics_btn_save", "Save"), withAlpha(activeAccent, 0xD8), v -> {
            try {
                float parsed = Float.parseFloat(ed.getText().toString().trim().replace(',', '.'));
                if (!Float.isNaN(parsed) && !Float.isInfinite(parsed)) {
                    cb.accept(parsed);
                }
            } catch (NumberFormatException ignored) {
            }
            d.dismiss();
        }, dp(8)));
        d.show();
    }

    private interface SpeedConsumer {
        void accept(float val);
    }

    private TextView createTinyStepBtn(String text) {
        DialogPalette pal = resolveDialogPalette();
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(pal.ink);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(pal.btnBg);
        tv.setBackground(bg);
        return tv;
    }

    private SeekBar createAccentSeekBar(float currentSpeed) {
        SeekBar bar = new SeekBar(ctx);
        bar.setMax(SPEED_SLIDER_STEPS);
        float clamped = Math.max(SPEED_SLIDER_MIN, Math.min(SPEED_SLIDER_MAX, currentSpeed));
        bar.setProgress(Math.round(((clamped - SPEED_SLIDER_MIN) / (SPEED_SLIDER_MAX - SPEED_SLIDER_MIN)) * SPEED_SLIDER_STEPS));
        bar.setSplitTrack(false);

        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(dialogInk(0x28FFFFFF));
        trackBg.setCornerRadius(dp(3));

        GradientDrawable trackFill = new GradientDrawable();
        trackFill.setColor(activeAccent);
        trackFill.setCornerRadius(dp(3));

        LayerDrawable layers = new LayerDrawable(new Drawable[]{
                trackBg,
                new ClipDrawable(trackFill, Gravity.START, ClipDrawable.HORIZONTAL)
        });
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        layers.setLayerHeight(0, dp(4));
        layers.setLayerGravity(0, Gravity.CENTER_VERTICAL);
        layers.setLayerHeight(1, dp(4));
        layers.setLayerGravity(1, Gravity.CENTER_VERTICAL);
        bar.setProgressDrawable(layers);

        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(activeAccent);
        thumb.setSize(dp(16), dp(16));
        thumb.setStroke(dp(2), resolveDialogPalette().dialogBg);
        bar.setThumb(thumb);
        bar.setPadding(dp(8), dp(4), dp(8), dp(4));
        return bar;
    }

    private TextView createDialogInlineBtn(String text, int bgColor, View.OnClickListener onClick, int leftMarginPx) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        // neutral buttons follow the palette, accent buttons keep white text
        DialogPalette pal = resolveDialogPalette();
        tv.setTextColor(bgColor == pal.btnBg ? pal.ink : 0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(13), dp(8), dp(13), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(18));
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.leftMargin = leftMarginPx;
        tv.setLayoutParams(lp);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private void stampCurrentTimeIntoEditor(LyricsEditorEditText editor) {
        Editable ed = editor.getText();
        if (ed == null) return;
        String text = ed.toString();
        int len = text.length();
        int sel = Math.max(0, Math.min(len, editor.getSelectionStart()));

        int lineStart = text.lastIndexOf('\n', Math.max(0, sel - 1));
        lineStart = lineStart < 0 ? 0 : lineStart + 1;
        int lineEnd = text.indexOf('\n', lineStart);
        if (lineEnd < 0) lineEnd = len;

        long nowMs = Math.max(0L, LyricsBridge.getCurrentPositionMs());
        long mins = nowMs / 60_000L;
        long secs = (nowMs % 60_000L) / 1000L;
        long cs = (nowMs % 1000L) / 10L;
        String tag = String.format(Locale.US, "[%02d:%02d.%02d] ", mins, secs, cs);

        String para = text.substring(lineStart, lineEnd);
        Matcher existing = LINE_TS_PREFIX.matcher(para);
        int insertedEnd;
        if (existing.find()) {
            ed.replace(lineStart, lineStart + existing.end(), tag.trim());
            insertedEnd = lineStart + tag.trim().length();
        } else {
            ed.insert(lineStart, tag);
            insertedEnd = lineEnd + tag.length();
        }

        String updated = ed.toString();
        int nextNl = updated.indexOf('\n', Math.min(insertedEnd, updated.length()));
        if (nextNl >= 0 && nextNl + 1 <= updated.length()) {
            editor.setSelection(nextNl + 1);
        }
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
                    if (shouldOpen) LyricsBridge.markActiveController(LyricsOverlayController.this);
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
                    if (!draggingClose && dy > dragThreshold && Math.abs(dy) > Math.abs(dx) * 1.25f) {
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
                        android.util.Log.d("MorpheLyrics", "PERSISTED->EMPTY touch");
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

    // ---------------------------------------------------------------- Layout Bounds (Fixed Portrait & Tablet)

    private void prepareOverlayForOpen() {
        refreshAccentColor();
        updateOverlayMargins();
        cachedWaveDeltaY = computeWaveformDownDeltaY();
        if (currentLyrics == null && boundTrack != null) {
            loadLyricsForBoundTrack(false);
        }
    }

    private boolean isLandscape() {
        return ctx.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    private void updateOverlayMargins() {
        if (overlayRoot == null || rootView.getHeight() <= 0) return;
        if (isLandscape()) {
            updateOverlayMarginsLandscape();
            return;
        }
        if (bodyBox != null && bodyBox.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams blp = (ViewGroup.MarginLayoutParams) bodyBox.getLayoutParams();
            if (blp.leftMargin != 0 || blp.rightMargin != 0) {
                blp.leftMargin = 0;
                blp.rightMargin = 0;
                bodyBox.setLayoutParams(blp);
            }
        }

        int[] rootLoc = new int[2];
        rootView.getLocationInWindow(rootLoc);

        if (waveTimeRow != null) {
            int barTopLimit = resolveBottomLimit(rootLoc, rootView.getHeight());
            int wtBottomMargin = Math.max(dp(12), rootView.getHeight() - barTopLimit + dp(10));
            ViewGroup.LayoutParams wlp = waveTimeRow.getLayoutParams();
            if (wlp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams wmlp = (ViewGroup.MarginLayoutParams) wlp;
                if (wmlp.bottomMargin != wtBottomMargin) {
                    wmlp.bottomMargin = wtBottomMargin;
                    waveTimeRow.setLayoutParams(wmlp);
                }
            }
        }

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

        int bottomLimit = computeShrunkenWaveformVisualTop(rootLoc, rootView.getHeight());
        int safeBottomMargin = bottomLimit > 0
                ? Math.max(dp(80), rootView.getHeight() - bottomLimit + dp(8))
                : dp(160);
        int headerH = (headerBar != null && headerBar.getHeight() > 0) ? headerBar.getHeight() : dp(120);
        int maxBodyH = Math.max(dp(140), bottomLimit - headerH);
        int extraBottom = Math.round(maxBodyH * (1f - LyricsConfig.get().containerHeightPct / 100f));
        int bottomMargin = safeBottomMargin + extraBottom;

        ViewGroup.LayoutParams lp = overlayRoot.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            if (mlp.topMargin != 0 || mlp.bottomMargin != bottomMargin) {
                mlp.topMargin = 0;
                mlp.bottomMargin = bottomMargin;
                overlayRoot.setLayoutParams(mlp);
            }
        }
        if (scrollSeekMode) positionScrollSeekGuide();
    }

    private void updateOverlayMarginsLandscape() {
        if (overlayRoot == null || rootView.getHeight() <= 0 || rootView.getWidth() <= 0) return;

        int rootW = rootView.getWidth();
        int rootH = rootView.getHeight();
        int[] rootLoc = new int[2];
        rootView.getLocationInWindow(rootLoc);

        if (waveTimeRow != null) {
            int barTopLimit = resolveBottomLimit(rootLoc, rootH);
            int wtBottomMargin = Math.max(dp(12), rootH - barTopLimit + dp(10));
            ViewGroup.LayoutParams wlp = waveTimeRow.getLayoutParams();
            if (wlp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams wmlp = (ViewGroup.MarginLayoutParams) wlp;
                if (wmlp.bottomMargin != wtBottomMargin) {
                    wmlp.bottomMargin = wtBottomMargin;
                    waveTimeRow.setLayoutParams(wmlp);
                }
            }
        }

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
                rightSafe = Math.max(rightSafe, rootW - closeLeft + dp(10));
            }
        }

        sideDockBounds[0] = 0;
        sideDockBounds[1] = Integer.MAX_VALUE;
        sideDockBounds[2] = rootW;
        sideDockBounds[3] = 0;

        View scanRoot = overlayRoot.getRootView();
        if (scanRoot != null) {
            scanVerticalSideDocks(scanRoot, rootLoc, rootW, rootH, sideDockBounds);
        }
        int leftDockRight = sideDockBounds[0];
        int leftDockTop = sideDockBounds[1];
        int rightDockLeft = sideDockBounds[2];
        int rightDockBottom = sideDockBounds[3];

        if (bottomBar != null && bottomBar.getVisibility() == View.VISIBLE
                && bottomBar.getHeight() > bottomBar.getWidth() * 1.5f
                && bottomBar.getWidth() > 0) {
            bottomBar.getLocationInWindow(tmpLoc);
            int l = tmpLoc[0] - rootLoc[0];
            int t = tmpLoc[1] - rootLoc[1];
            int r = l + bottomBar.getWidth();
            int b = t + bottomBar.getHeight();
            if (r <= rootW * 0.28f) {
                leftDockRight = Math.max(leftDockRight, r);
                leftDockTop = Math.min(leftDockTop, t);
            } else if (l >= rootW * 0.72f) {
                rightDockLeft = Math.min(rightDockLeft, l);
                rightDockBottom = Math.max(rightDockBottom, b);
            }
        }

        int titleH = titleCol.getHeight() > 0 ? titleCol.getHeight() : dp(44);
        int headerLeftPad = dp(16);
        if (leftDockRight > 0 && leftDockTop < topPadding + titleH) {
            headerLeftPad = Math.max(headerLeftPad, leftDockRight + dp(12));
        }
        if (headerBar != null) {
            headerBar.setPadding(headerLeftPad, topPadding, dp(16), dp(4));
        }
        if (titleCol != null) {
            titleCol.setPadding(0, 0, rightSafe, 0);
        }

        int toolsTopMargin = dp(8);
        if (followTopBtn != null && followTopBtn.getVisibility() == View.VISIBLE && followTopBtn.getHeight() > 0) {
            int[] followLoc = new int[2];
            followTopBtn.getLocationInWindow(followLoc);
            int followCenterY = (followLoc[1] - rootLoc[1]) + followTopBtn.getHeight() / 2;
            int toolsH = toolsRow.getHeight() > 0 ? toolsRow.getHeight() : dp(32);
            toolsTopMargin = Math.max(dp(4), (followCenterY - toolsH / 2) - (topPadding + titleH));
        }
        int toolsH = toolsRow != null && toolsRow.getHeight() > 0 ? toolsRow.getHeight() : dp(32);
        int toolsBottom = topPadding + titleH + toolsTopMargin + toolsH;
        if (toolsRow != null) {
            LinearLayout.LayoutParams tlp = (LinearLayout.LayoutParams) toolsRow.getLayoutParams();
            if (tlp.topMargin != toolsTopMargin) {
                tlp.topMargin = toolsTopMargin;
                toolsRow.setLayoutParams(tlp);
            }
            int toolsLeftPad = (leftDockRight > 0 && leftDockTop < toolsBottom)
                    ? Math.max(0, leftDockRight + dp(12) - headerLeftPad)
                    : 0;
            toolsRow.setPadding(toolsLeftPad, 0, rightSafe, dp(2));
        }

        if (bodyBox != null && bodyBox.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            int bodyLeftMargin = leftDockRight > 0 ? Math.max(0, leftDockRight - dp(4)) : 0;
            int bodyRightMargin = 0;
            if (rightDockLeft < rootW && rightDockBottom > toolsBottom && rootW > dp(560)) {
                bodyRightMargin = Math.max(0, (rootW - rightDockLeft) - dp(4));
            }
            ViewGroup.MarginLayoutParams blp = (ViewGroup.MarginLayoutParams) bodyBox.getLayoutParams();
            if (blp.leftMargin != bodyLeftMargin || blp.rightMargin != bodyRightMargin) {
                blp.leftMargin = bodyLeftMargin;
                blp.rightMargin = bodyRightMargin;
                bodyBox.setLayoutParams(blp);
            }
        }

        int bottomLimit = computeShrunkenWaveformVisualTop(rootLoc, rootH);
        int safeBottomMargin = bottomLimit > 0
                ? Math.max(dp(80), rootH - bottomLimit + dp(10))
                : dp(140);
        int headerH = (headerBar != null && headerBar.getHeight() > 0) ? headerBar.getHeight() : dp(120);
        int maxBodyH = Math.max(dp(140), bottomLimit - headerH);
        int extraBottom = Math.round(maxBodyH * (1f - LyricsConfig.get().containerHeightPct / 100f));
        int bottomMargin = safeBottomMargin + extraBottom;

        ViewGroup.LayoutParams lp = overlayRoot.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            if (mlp.topMargin != 0 || mlp.bottomMargin != bottomMargin) {
                mlp.topMargin = 0;
                mlp.bottomMargin = bottomMargin;
                overlayRoot.setLayoutParams(mlp);
            }
        }
        if (scrollSeekMode) positionScrollSeekGuide();
    }

    /**
     * Exact fix for both phone (player_track_page.xml) & tablet (player_track_page_tablet.xml).
     * On phone, track_page_waveform fills waveform_container (full height above player_bottom_bar)
     * while the actual drawn bars sit near the bottom ~19% after scaleY=0.56.
     */
    private int computeShrunkenWaveformVisualTop(int[] rootLoc, int rootH) {
        if (rootH <= 0) return 0;
        int bottomLimit = resolveBottomLimit(rootLoc, rootH);
        int rawWfH = (waveformVisibleView != null && waveformVisibleView.getHeight() > 0)
                ? waveformVisibleView.getHeight() : 0;

        if (!isLandscape()) {
            if (rawWfH > 0 && rawWfH <= Math.round(rootH * 0.30f)) {
                return bottomLimit - Math.round(rawWfH * WAVEFORM_SCALE_Y);
            }
            int visualOffsetFromBottom = Math.round(rootH * 0.19f);
            visualOffsetFromBottom = Math.max(dp(146), Math.min(dp(196), visualOffsetFromBottom));
            return bottomLimit - visualOffsetFromBottom;
        }

        int visualBandH = rawWfH > 0 ? Math.min(rawWfH, dp(148)) : dp(124);
        int visH = Math.round(visualBandH * WAVEFORM_SCALE_Y);
        return bottomLimit - visH;
    }

    private void scanVerticalSideDocks(View node, int[] rootLoc, int rootW, int rootH, int[] outBounds) {
        if (node == null || node.getVisibility() != View.VISIBLE || node.getAlpha() < 0.2f) return;
        if (node == blurFallbackView || node == dimScrimView || node == overlayRoot
                || node == artworkView || node == artworkOverlayDark || node == trackPageBackground
                || node == waveformContainer || node == waveformVisibleView
                || node == stageView || node == statusBox
                || node == headerBar || node == toolsRow) {
            return;
        }
        int w = node.getWidth();
        int h = node.getHeight();
        if (w <= 0 || h <= 0) return;

        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            if (vg.getChildCount() >= 2
                    && w >= dp(28) && w <= dp(130)
                    && h >= Math.round(w * 1.8f)
                    && h >= dp(120) && h < rootH * 0.85f) {
                node.getLocationInWindow(tmpLoc);
                int l = tmpLoc[0] - rootLoc[0];
                int t = tmpLoc[1] - rootLoc[1];
                int r = l + w;
                int b = t + h;
                if (b > rootH * 0.22f && t < rootH * 0.88f) {
                    if (l >= -dp(4) && r <= rootW * 0.28f) {
                        if (r > outBounds[0]) outBounds[0] = r;
                        if (t < outBounds[1]) outBounds[1] = t;
                        return;
                    } else if (l >= rootW * 0.72f && l < rootW + dp(4)) {
                        if (l < outBounds[2]) outBounds[2] = l;
                        if (b > outBounds[3]) outBounds[3] = b;
                        return;
                    }
                }
            }
            for (int i = 0; i < vg.getChildCount(); i++) {
                scanVerticalSideDocks(vg.getChildAt(i), rootLoc, rootW, rootH, outBounds);
            }
        }
    }

    private boolean isHorizontalBottomBar(View bar, int[] rootLoc, int rootH) {
        if (bar == null || bar.getVisibility() != View.VISIBLE || bar.getWidth() <= 0 || bar.getHeight() <= 0) {
            return false;
        }
        bar.getLocationInWindow(tmpLoc);
        int top = tmpLoc[1] - rootLoc[1];
        return bar.getWidth() > bar.getHeight() * 1.3f && top > rootH * 0.65f;
    }

    private int resolveBottomLimit(int[] rootLoc, int rootH) {
        if (isHorizontalBottomBar(bottomBar, rootLoc, rootH)) {
            bottomBar.getLocationInWindow(tmpLoc);
            return (tmpLoc[1] - rootLoc[1]) - dp(10);
        }
        return rootH - Math.max(dp(36), getNavigationBarHeightFallback() + dp(16));
    }

    private int getNavigationBarHeightFallback() {
        int resId = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return resId > 0 ? ctx.getResources().getDimensionPixelSize(resId) : dp(24);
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
        if (isLandscape()) return computeWaveformDownDeltaYLandscape();
        int[] waveLoc = new int[2];
        int[] rootLoc = new int[2];
        waveformContainer.getLocationInWindow(waveLoc);
        rootView.getLocationInWindow(rootLoc);

        float origCenterY = (waveLoc[1] - waveformContainer.getTranslationY() - rootLoc[1])
                + waveformContainer.getHeight() * 0.5f;
        float bottomLimit = resolveBottomLimit(rootLoc, rootView.getHeight());
        float scaledHalf = (waveformContainer.getHeight() * WAVEFORM_SCALE_Y) * 0.5f;
        float targetCenterY = bottomLimit - scaledHalf;
        return Math.max(0f, targetCenterY - origCenterY);
    }

    private float computeWaveformDownDeltaYLandscape() {
        if (waveformContainer == null || rootView.getHeight() <= 0) return 0f;
        int[] waveLoc = new int[2];
        int[] rootLoc = new int[2];
        waveformContainer.getLocationInWindow(waveLoc);
        rootView.getLocationInWindow(rootLoc);

        int waveH = waveformContainer.getHeight();
        int rootH = rootView.getHeight();
        int visualBandH = Math.min(waveH, dp(148));
        float origTop = waveLoc[1] - waveformContainer.getTranslationY() - rootLoc[1];
        float origCenterY = waveH > rootH * 0.45f
                ? (origTop + waveH - visualBandH * 0.5f)
                : (origTop + waveH * 0.5f);

        float bottomLimit = resolveBottomLimit(rootLoc, rootH);
        float scaledHalf = (visualBandH * WAVEFORM_SCALE_Y) * 0.5f;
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
                    LyricsBridge.markActiveController(LyricsOverlayController.this);
                    overlayRoot.post(() -> updateOverlayMargins());
                    startTicker();
                } else if (openProgress <= 0.01f) {
                    stopTicker();
                }
            }
        });
        transitionAnimator.start();
    }

    private void applyTransitionProgress(float p) {
        if (this.openProgress > 0.05f && p <= 0.01f) {
            android.util.Log.d("MorpheLyrics", "OPEN->0 key=" + boundTrackKey
                    + " mini=" + isMiniPlayerShowing() + " focus=" + rootView.hasWindowFocus()
                    + " persisted=" + persistedOpenTrackKey, new Exception("who-zero"));
        }
        this.openProgress = Math.max(0f, Math.min(1f, p));
        boolean visible = openProgress > 0.01f;

        LyricsBlurHelper.applyArtworkBlur(artworkView, blurFallbackView, computeBlurProgress(openProgress));
        if (dimScrimView != null) {
            updateDimScrimColor();
            dimScrimView.setVisibility(visible ? View.VISIBLE : View.GONE);
            dimScrimView.setAlpha(openProgress);
        }

        if (overlayRoot != null) {
            overlayRoot.setVisibility(visible ? View.VISIBLE : View.GONE);
            overlayRoot.setAlpha(openProgress);
            overlayRoot.setTranslationY((1f - openProgress) * dp(28));
        }

        if (waveTimeRow != null) {
            boolean showTime = visible && LyricsConfig.get().showTimeUnderWave;
            waveTimeRow.setVisibility(showTime ? View.VISIBLE : View.GONE);
            waveTimeRow.setAlpha(openProgress);
            if (showTime) updateWaveTimeTexts(LyricsBridge.getCurrentPositionMs());
        }

        if (waveformContainer != null) {
            if (Float.isNaN(cachedWaveDeltaY) && visible) {
                cachedWaveDeltaY = computeWaveformDownDeltaY();
            }
            float deltaY = Float.isNaN(cachedWaveDeltaY) ? 0f : cachedWaveDeltaY;
            float scaleY = 1f - (1f - WAVEFORM_SCALE_Y) * openProgress;
            waveformContainer.setPivotX(waveformContainer.getWidth() * 0.5f);
            int wh = waveformContainer.getHeight();
            int rh = rootView.getHeight();
            float pivotY = (isLandscape() && rh > 0 && wh > rh * 0.45f)
                    ? (wh - Math.min(wh, dp(148)) * 0.5f)
                    : (wh * 0.5f);
            waveformContainer.setPivotY(pivotY);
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
            if (alpha <= 0.05f) {
                v.setAlpha(0f);
                if (v.getVisibility() == View.VISIBLE) {
                    v.setVisibility(View.INVISIBLE);
                }
            } else {
                if (v.getVisibility() == View.INVISIBLE) {
                    v.setVisibility(View.VISIBLE);
                }
                v.setAlpha(alpha);
            }
        }
    }

    // ---------------------------------------------------------------- Lyrics Loading & Display

    private void loadLyricsForBoundTrack(boolean forceRefresh) {
        if (boundTrack == null || !boundTrack.isValid()) return;
        final LyricsModels.TrackInfo target = boundTrack;
        final String targetKey = boundTrackKey;
        final int token = ++activeFetchToken;

        headerTitleView.setText(target.title);
        headerSubView.setText(target.artist.isEmpty()
                ? str("morphe_lyrics_searching_short", "Searching\u2026")
                : target.artist);
        toolsRow.setVisibility(View.GONE);
        romanizedSyncedLines = null;
        romanizedPlainBlock = null;
        romanizeFetchInFlight = false;
        if (stageView != null) stageView.clearData();
        showStatus(str("morphe_lyrics_searching", "Searching lyrics\u2026"), false);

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
                        ? str("morphe_lyrics_network_error", "Connection timed out or offline.")
                        : str("morphe_lyrics_not_found", "Lyrics not found for this track."), true);
                return;
            }
            applyLoadedLyrics(data);
        });
    }

    private void applyLoadedLyrics(LyricsModels.LyricsData data) {
        if (searchingDots != null) searchingDots.setVisibility(View.GONE);
        this.currentLyrics = data;
        this.romanizedSyncedLines = null;
        this.romanizedPlainBlock = null;
        this.romanizeFetchInFlight = false;
        recomputeSpeedSyncState();

        LyricsRomanizer.ScriptInfo script = LyricsRomanizer.inspect(data);
        this.hasNonLatin = script.hasNonLatin;
        this.romanized = script.defaultRomanize;
        this.scriptType = script.scriptType;

        updateTextPillStyle(romanizeBtn, romanized);
        updateViewPillStyle(scrollSeekBtn, scrollSeekMode);
        refreshOffsetLabel();
        applyToolbarButtonsVisibility();

        String[] resolved = LyricsNormalizer.resolveEffectiveArtistAndTitle(
                boundTrack != null ? boundTrack.artist : "",
                boundTrack != null ? boundTrack.title : "");
        String sub = !data.matchedArtist.isEmpty() ? data.matchedArtist : resolved[0];
        if (!data.sourceLabel.isEmpty()) {
            sub = sub.isEmpty() ? data.sourceLabel : (sub + " \u00B7 " + data.sourceLabel);
        }
        headerSubView.setText(sub);
        statusBox.setVisibility(View.GONE);
        if (stageView != null) stageView.setVisibility(View.VISIBLE);

        if (overlayRoot != null) overlayRoot.post(this::updateOverlayMargins);

        if (hasNonLatin && romanized) {
            ensureOnlineRomanizationIfNeeded();
        }
        pushDataToStage();
        if (isOpen()) startTicker();
    }

    private void pushDataToStage() {
        if (stageView == null || currentLyrics == null || !currentLyrics.hasContent()) return;
        List<String> roList = null;
        if (hasNonLatin && romanized) {
            if (currentLyrics.isSynced()) {
                roList = romanizedSyncedLines;
            } else if (romanizedPlainBlock != null) {
                roList = new ArrayList<>();
                Collections.addAll(roList, romanizedPlainBlock.split("\\r?\\n"));
            }
        }
        stageView.setAccentColor(activeAccent);
        stageView.setData(currentLyrics, roList, hasNonLatin && romanized, scriptType, playbackSpeed, syncOffsetMs);
        stageView.setPlaybackState(LyricsBridge.getCurrentPositionMs(), LyricsBridge.isPlaying());
        stageView.wake();
    }

    private void showStatus(String msg, boolean showActionButtons) {
        if (statusBox == null) return;
        if (stageView != null) stageView.setVisibility(View.GONE);
        hideScrollSeekGuide();
        if (returnFab != null) returnFab.setVisibility(View.GONE);

        statusTextView.setText(msg);
        if (searchingDots != null) {
            boolean isSearching = !showActionButtons;
            searchingDots.setVisibility(isSearching ? View.VISIBLE : View.GONE);
            if (isSearching) searchingDots.invalidate();
        }
        statusActionsRow.setVisibility(showActionButtons ? View.VISIBLE : View.GONE);
        boolean canGoBack = showActionButtons && currentLyrics != null && currentLyrics.hasContent();
        statusBackBtn.setVisibility(canGoBack ? View.VISIBLE : View.GONE);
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
            if (romanized) pushDataToStage();
        });
    }

    private void refreshOffsetLabel() {
        if (offsetCenterBtn == null) return;
        if (syncOffsetMs == 0) {
            offsetCenterBtn.setText("0.0s");
        } else {
            offsetCenterBtn.setText(String.format(Locale.US, "%+.1fs", syncOffsetMs / 1000.0));
        }
    }

    private void updateFabDirectionArrow() {
        if (returnFab == null || stageView == null) return;
        float desired = stageView.isActiveLineAboveView() ? 180f : 0f;
        if (desired != lastFabRotation) {
            lastFabRotation = desired;
            returnFab.animate().rotation(desired).setDuration(200L).start();
        }
    }

    private void hideScrollSeekGuide() {
        pendingScrollSeekIdx = -1;
        if (centerGuideLine != null && centerGuideLine.getVisibility() == View.VISIBLE) {
            centerGuideLine.animate().alpha(0f).setDuration(160L)
                    .withEndAction(() -> centerGuideLine.setVisibility(View.GONE)).start();
        }
        if (centerTimeBadge != null && centerTimeBadge.getVisibility() == View.VISIBLE) {
            centerTimeBadge.animate().alpha(0f).setDuration(160L)
                    .withEndAction(() -> centerTimeBadge.setVisibility(View.GONE)).start();
        }
    }

    private void updateReturnFabVisibility() {
        if (returnFab == null || stageView == null) return;
        boolean show = stageView.isUserScrolling()
                && !scrollSeekMode
                && currentLyrics != null
                && currentLyrics.isSynced();
        if (show) {
            updateFabDirectionArrow();
            returnFab.setVisibility(View.VISIBLE);
            returnFab.animate().alpha(1f).setDuration(180L).start();
        } else {
            returnFab.animate().alpha(0f).setDuration(180L).withEndAction(() -> {
                if (stageView == null || !stageView.isUserScrolling() || scrollSeekMode) {
                    returnFab.setVisibility(View.GONE);
                }
            }).start();
        }
    }

    private boolean isShownOnScreen() {
        return rootView.isAttachedToWindow() && rootView.getWindowVisibility() == View.VISIBLE;
    }

    private void updateWaveTimeTexts(long posMs) {
        long durMs = getActualTrackDurationMs();
        long curSec = Math.max(0L, posMs / 1000L);
        long durSec = Math.max(0L, durMs / 1000L);
        if (curSec != lastWaveCurSec && waveTimeCurTv != null) {
            lastWaveCurSec = curSec;
            waveTimeCurTv.setText(formatTime(posMs));
        }
        if (durSec != lastWaveDurSec && waveTimeTotalTv != null) {
            lastWaveDurSec = durSec;
            waveTimeTotalTv.setText(durMs > 0L ? formatTime(durMs) : "--:--");
        }
    }

    private static String formatTime(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
    }

    private static int lerpColor(int a, int b, float t) {
        float c = Math.max(0f, Math.min(1f, t));
        int ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int br = Color.red(b), bg = Color.green(b), bb = Color.blue(b);
        return Color.rgb(
                Math.round(ar + (br - ar) * c),
                Math.round(ag + (bg - ag) * c),
                Math.round(ab + (bb - ab) * c));
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}