package nl.johninnl.soundcloud;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.LinearLayout;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Replaces SoundCloud's player bottom-bar Share button with a single animated
 * button cycling through:
 *   Off -> Repeat Queue (All) -> Repeat Track (One) -> Shuffle -> Off
 *
 * Automatically enables Repeat One when a queue contains a single track
 * (unless the user manually toggled it off for that track).
 *
 * Pure Android SDK (no androidx imports).
 */
@SuppressWarnings("unused")
public final class QueueControlsManager {

    private static final int REPEAT_NONE = 0;
    private static final int REPEAT_ONE = 1;
    private static final int REPEAT_ALL = 2;

    // Unified button states.
    private static final int MODE_OFF = 0;
    private static final int MODE_REPEAT_ALL = 1;
    private static final int MODE_REPEAT_ONE = 2;
    private static final int MODE_SHUFFLE = 3;

    private static final int DEFAULT_ACCENT_ORANGE = 0xFFFF5500;
    private static final int INACTIVE_WHITE = 0xCCFFFFFF;
    private static final int ACTIVE_WHITE = 0xFFFFFFFF;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final PathInterpolator EASE_OUT = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final OvershootInterpolator OVERSHOOT = new OvershootInterpolator(2.2f);

    private static volatile WeakReference<Object> playQueueManagerRef;
    private static volatile WeakReference<Object> castHelperRef;

    private static final WeakHashMap<View, QueueCycleButton> BY_SHARE_VIEW = new WeakHashMap<>();
    private static final WeakHashMap<View, QueueCycleButton> BY_ROOT_VIEW = new WeakHashMap<>();

    private static boolean idsResolved;
    private static int idPlayerBottomBar;
    private static int idActionHolder;
    private static int idShare;
    private static int idUpload;
    private static int idAccentAttr;

    private static int lastMode = MODE_OFF;
    private static boolean hasLastState;

    // Single-track auto-repeat tracking (prevents fighting manual toggles or recursion).
    private static boolean autoRepeatPosted;
    private static boolean applyingAutoRepeat;
    private static boolean lastWasSingleTrack;
    private static String lastSingleTrackKey;
    private static boolean manualSingleTrackOverride;

    private static final Runnable AUTO_REPEAT_CHECK = () -> {
        autoRepeatPosted = false;
        checkAutoRepeatSingleTrack();
    };

    private QueueControlsManager() {
    }

    // ---- Patch-time configuration stubs (non-constant bodies prevent D8/R8 folding) ----

    public static boolean isEnabled() {
        return "1".equals(System.getProperty("morphe.qc.enabled", "0"));
    }

    public static boolean autoRepeatSingleTrack() {
        return "1".equals(System.getProperty("morphe.qc.auto_repeat_one", "1"));
    }

    public static boolean useAccentColor() {
        return "1".equals(System.getProperty("morphe.qc.accent", "1"));
    }

    public static boolean showIndicatorDot() {
        return "1".equals(System.getProperty("morphe.qc.dot", "1"));
    }

    public static boolean hapticFeedback() {
        return "1".equals(System.getProperty("morphe.qc.haptic", "1"));
    }

    // ---- Patch-time APK interop stubs (rebuilt in PlayerQueueControlsPatch.kt) ----

    public static int getRepeatModeOrdinal(Object pqm) {
        return pqm != null ? pqm.hashCode() & 0 : 0;
    }

    public static void setRepeatModeByOrdinal(Object pqm, int ordinal) {
        if (pqm == null && ordinal == Integer.MIN_VALUE) {
            System.getProperty("morphe.qc.stub");
        }
    }

    public static boolean isQueueShuffled(Object pqm) {
        return pqm != null && System.nanoTime() == 0L;
    }

    public static int getQueueSize(Object pqm) {
        return pqm != null ? pqm.hashCode() & 0 : 0;
    }

    public static boolean isSingleTrackQueue(Object pqm) {
        return pqm != null && System.nanoTime() == 0L;
    }

    public static String getCurrentTrackKey(Object pqm) {
        return pqm != null ? pqm.toString() : null;
    }

    public static boolean enableShuffle(Object pqm) {
        return pqm != null && System.nanoTime() == 0L;
    }

    public static boolean disableShuffle(Object pqm, int targetRepeatOrdinal) {
        return pqm != null && targetRepeatOrdinal == Integer.MIN_VALUE;
    }

    public static boolean isCastingHelper(Object castDep) {
        return castDep != null && System.nanoTime() == 0L;
    }

    public static boolean hasTrackItem(Object playerItem) {
        return playerItem != null && System.nanoTime() != 0L;
    }

    public static View getHolderShareView(Object holder) {
        return holder instanceof View ? (View) holder : null;
    }

    // ---- Hooks called from patched APK bytecode ----

    public static void setPlayQueueManager(Object pqm) {
        if (pqm == null) return;
        playQueueManagerRef = new WeakReference<>(pqm);
        notifyStateChanged();
    }

    public static void setCastHelper(Object castDep) {
        if (castDep == null) return;
        castHelperRef = new WeakReference<>(castDep);
    }

    public static void notifyStateChanged() {
        if (!isEnabled()) return;
        scheduleAutoRepeatCheck();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            syncAll(true);
        } else {
            MAIN.post(() -> syncAll(true));
        }
    }

    public static void onTrackPageCreated(View rootView) {
        if (rootView == null || !isEnabled()) return;
        resolveIds(rootView.getContext());
        if (idShare == 0 || idPlayerBottomBar == 0) return;

        View shareView = rootView.findViewById(idShare);
        if (shareView == null) return;

        QueueCycleButton existing = BY_SHARE_VIEW.get(shareView);
        if (existing != null) {
            BY_ROOT_VIEW.put(rootView, existing);
            existing.setMode(readCurrentMode(), false);
            return;
        }

        ViewParent parent = shareView.getParent();
        if (!(parent instanceof ViewGroup)) return;
        ViewGroup shareParent = (ViewGroup) parent;

        boolean isVertical = (idActionHolder != 0 && shareParent.getId() == idActionHolder)
                || (shareParent instanceof LinearLayout
                && ((LinearLayout) shareParent).getOrientation() == LinearLayout.VERTICAL);

        ViewGroup barRoot = rootView.findViewById(idPlayerBottomBar);
        if (barRoot == null) barRoot = shareParent;

        int activeColor = resolveActiveColor(rootView.getContext());
        int rippleRes = resolveBorderlessRipple(rootView.getContext());

        QueueCycleButton button = new QueueCycleButton(
                rootView.getContext(),
                barRoot,
                shareParent,
                shareView,
                isVertical,
                activeColor,
                showIndicatorDot()
        );
        if (rippleRes != 0) {
            button.setBackgroundResource(rippleRes);
        }
        button.setOnClickListener(v -> handleButtonClick(button));

        shareParent.setClipChildren(false);
        shareParent.setClipToPadding(false);
        if (barRoot != shareParent) {
            barRoot.setClipChildren(false);
            barRoot.setClipToPadding(false);
        }

        int sizePx = dp(rootView.getContext(), 48f);
        if (isVertical) {
            // Tablet: sit directly inside vertical action_holder_container at share's index.
            int shareIdx = shareParent.indexOfChild(shareView);
            shareView.setVisibility(View.GONE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sizePx, sizePx);
            lp.topMargin = dp(rootView.getContext(), 4f);
            lp.bottomMargin = dp(rootView.getContext(), 4f);
            if (shareIdx >= 0) {
                shareParent.addView(button, shareIdx, lp);
            } else {
                shareParent.addView(button, lp);
            }
        } else {
            // Phone: keep exact 48x48dp slot reserved by INVISIBLE track_page_share.
            shareView.setVisibility(View.INVISIBLE);
            ViewGroup.LayoutParams lp = new ViewGroup.LayoutParams(sizePx, sizePx);
            shareParent.addView(button, lp);

            final QueueCycleButton fb = button;
            View.OnLayoutChangeListener layoutListener = (v, l, t, r, b, ol, ot, or, ob) -> fb.repositionPhone();
            shareParent.addOnLayoutChangeListener(layoutListener);
            shareView.addOnLayoutChangeListener(layoutListener);
            button.post(button::repositionPhone);
        }

        BY_SHARE_VIEW.put(shareView, button);
        BY_ROOT_VIEW.put(rootView, button);

        scheduleAutoRepeatCheck();
        button.setMode(readCurrentMode(), false);
    }

    public static void onBindTrackPage(View rootView, Object playerItem) {
        if (rootView == null || !isEnabled()) return;
        QueueCycleButton button = BY_ROOT_VIEW.get(rootView);
        if (button == null && idShare != 0) {
            View shareView = rootView.findViewById(idShare);
            if (shareView != null) {
                button = BY_SHARE_VIEW.get(shareView);
                if (button != null) BY_ROOT_VIEW.put(rootView, button);
            }
        }
        if (button == null) return;

        boolean hasTrack = hasTrackItem(playerItem);
        button.setQueueEmpty(!hasTrack);
        if (hasTrack) {
            button.hideOriginalShare();
            scheduleAutoRepeatCheck();
            button.setMode(readCurrentMode(), false);
            if (!button.isVertical) button.post(button::repositionPhone);
        }
    }

    public static void onHolderBound(Object holder) {
        if (holder == null || !isEnabled()) return;
        View shareView = getHolderShareView(holder);
        if (shareView == null) return;
        QueueCycleButton button = BY_SHARE_VIEW.get(shareView);
        if (button == null) return;

        button.hideOriginalShare();
        if (!button.isQueueEmpty) {
            button.setVisibility(View.VISIBLE);
        }
        button.setMode(readCurrentMode(), false);
        if (!button.isVertical) button.post(button::repositionPhone);
    }

    // ---- Auto-repeat logic for single-track queues ----

    private static void scheduleAutoRepeatCheck() {
        if (!autoRepeatSingleTrack() || applyingAutoRepeat || autoRepeatPosted) return;
        autoRepeatPosted = true;
        MAIN.post(AUTO_REPEAT_CHECK);
    }

    private static void checkAutoRepeatSingleTrack() {
        if (!autoRepeatSingleTrack() || applyingAutoRepeat) return;
        Object pqm = getPqm();
        if (pqm == null) return;

        boolean single = isSingleTrackQueue(pqm);
        if (!single) {
            lastWasSingleTrack = false;
            lastSingleTrackKey = null;
            manualSingleTrackOverride = false;
            return;
        }

        String trackKey = getCurrentTrackKey(pqm);
        boolean keyChanged = (trackKey != null && !trackKey.equals(lastSingleTrackKey))
                || (trackKey == null && lastSingleTrackKey != null);
        if (!lastWasSingleTrack || keyChanged) {
            lastWasSingleTrack = true;
            lastSingleTrackKey = trackKey;
            manualSingleTrackOverride = false;
        }

        if (manualSingleTrackOverride || readIsCasting()) return;

        if (getRepeatModeOrdinal(pqm) != REPEAT_ONE) {
            applyingAutoRepeat = true;
            try {
                setRepeatModeByOrdinal(pqm, REPEAT_ONE);
            } finally {
                applyingAutoRepeat = false;
            }
            syncAll(true);
        }
    }

    // ---- User click cycling ----

    private static void handleButtonClick(QueueCycleButton source) {
        if (hapticFeedback()) {
            source.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        Object pqm = getPqm();
        if (pqm == null) return;

        int size = getQueueSize(pqm);
        if (size <= 0) return;

        boolean casting = readIsCasting();
        boolean single = isSingleTrackQueue(pqm);
        int curMode = readCurrentMode();
        int nextMode;

        if (single && !casting) {
            // Single track in queue: allow toggling between Repeat One and Off without fighting auto-repeat.
            nextMode = (curMode == MODE_REPEAT_ONE) ? MODE_OFF : MODE_REPEAT_ONE;
            manualSingleTrackOverride = (nextMode == MODE_OFF);
        } else if (casting) {
            // While casting, SoundCloud disables repeat modes; toggle Shuffle only.
            nextMode = (curMode == MODE_SHUFFLE) ? MODE_OFF : MODE_SHUFFLE;
        } else {
            // Full cycle: Off -> Repeat Queue (All) -> Repeat Track (One) -> Shuffle -> Off.
            switch (curMode) {
                case MODE_OFF:
                    nextMode = MODE_REPEAT_ALL;
                    break;
                case MODE_REPEAT_ALL:
                    nextMode = MODE_REPEAT_ONE;
                    break;
                case MODE_REPEAT_ONE:
                    nextMode = (size > 1) ? MODE_SHUFFLE : MODE_OFF;
                    break;
                case MODE_SHUFFLE:
                default:
                    nextMode = MODE_OFF;
                    break;
            }
        }

        applyModeToQueue(pqm, nextMode);
        syncAll(true);
    }

    private static void applyModeToQueue(Object pqm, int targetMode) {
        boolean shuffled = isQueueShuffled(pqm);
        switch (targetMode) {
            case MODE_REPEAT_ALL:
                if (shuffled) disableShuffle(pqm, REPEAT_ALL);
                else setRepeatModeByOrdinal(pqm, REPEAT_ALL);
                break;
            case MODE_REPEAT_ONE:
                if (shuffled) disableShuffle(pqm, REPEAT_ONE);
                else setRepeatModeByOrdinal(pqm, REPEAT_ONE);
                break;
            case MODE_SHUFFLE:
                setRepeatModeByOrdinal(pqm, REPEAT_NONE);
                enableShuffle(pqm);
                break;
            case MODE_OFF:
            default:
                if (shuffled) disableShuffle(pqm, REPEAT_NONE);
                else setRepeatModeByOrdinal(pqm, REPEAT_NONE);
                break;
        }
    }

    private static int readCurrentMode() {
        Object pqm = getPqm();
        if (pqm == null) return MODE_OFF;
        int repeat = getRepeatModeOrdinal(pqm);
        boolean shuffled = isQueueShuffled(pqm);
        if (repeat == REPEAT_ONE) return MODE_REPEAT_ONE;
        if (shuffled) return MODE_SHUFFLE;
        if (repeat == REPEAT_ALL) return MODE_REPEAT_ALL;
        return MODE_OFF;
    }

    private static void syncAll(boolean animate) {
        int mode = readCurrentMode();
        boolean doAnimate = animate && hasLastState && mode != lastMode;
        lastMode = mode;
        hasLastState = true;

        Iterator<Map.Entry<View, QueueCycleButton>> it = BY_SHARE_VIEW.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<View, QueueCycleButton> e = it.next();
            View share = e.getKey();
            QueueCycleButton button = e.getValue();
            if (share == null || button == null) {
                it.remove();
                continue;
            }
            button.setMode(mode, doAnimate);
        }
    }

    private static Object getPqm() {
        return playQueueManagerRef != null ? playQueueManagerRef.get() : null;
    }

    private static boolean readIsCasting() {
        Object cast = castHelperRef != null ? castHelperRef.get() : null;
        return cast != null && isCastingHelper(cast);
    }

    private static void resolveIds(Context ctx) {
        if (idsResolved || ctx == null) return;
        Resources res = ctx.getResources();
        String pkg = ctx.getPackageName();
        idPlayerBottomBar = res.getIdentifier("player_bottom_bar", "id", pkg);
        idActionHolder = res.getIdentifier("action_holder_container", "id", pkg);
        idShare = res.getIdentifier("track_page_share", "id", pkg);
        idUpload = res.getIdentifier("upload_button", "id", pkg);
        idAccentAttr = res.getIdentifier("colorButtonTextActionActive", "attr", pkg);
        idsResolved = true;
    }

    private static int resolveActiveColor(Context ctx) {
        if (!useAccentColor()) return ACTIVE_WHITE;
        if (idAccentAttr != 0 && ctx != null && ctx.getTheme() != null) {
            TypedValue tv = new TypedValue();
            if (ctx.getTheme().resolveAttribute(idAccentAttr, tv, true)) {
                if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                    return tv.data;
                }
                if (tv.resourceId != 0) {
                    try {
                        return ctx.getColor(tv.resourceId);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return DEFAULT_ACCENT_ORANGE;
    }

    private static int resolveBorderlessRipple(Context ctx) {
        if (ctx == null || ctx.getTheme() == null) return 0;
        TypedValue tv = new TypedValue();
        if (ctx.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
            return tv.resourceId;
        }
        return 0;
    }

    private static int dp(Context ctx, float value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    private static int lerpColor(int from, int to, float t) {
        float c = Math.max(0f, Math.min(1f, t));
        int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * c);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * c);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * c);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * c);
        return Color.argb(a, r, g, b);
    }

    private static int withAlpha(int color, int alpha) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0x00FFFFFF);
    }

    // ---- Unified animated morphing button (zero allocation in onDraw) ----

    private static final class QueueCycleButton extends View {
        final ViewGroup barRoot;
        final ViewGroup shareParent;
        final View shareView;
        final boolean isVertical;
        boolean isQueueEmpty;

        private final int activeColor;
        private final boolean showDot;
        private final float d;

        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final Path repeatTop = new Path();
        private final Path repeatBottom = new Path();
        private final Path shuffleMain = new Path();
        private final Path shuffleCross = new Path();

        private int mode = MODE_OFF;

        // Animated visual state.
        private float activeProgress;     // 0 = inactive white, 1 = active accent + halo + dot
        private float shuffleMix;         // 0 = repeat glyph, 1 = shuffle glyph
        private float oneBadgeProgress;   // 0 = hidden, 1 = visible upright "1"
        private float repeatSpinDeg;      // 0..180 seamless symmetric spin
        private float shuffleSlide;       // 0 -> 1 -> 0 diagonal micro-nudge
        private float iconScale = 1f;     // tactile bounce pulse
        private float haloPulse = 1f;     // subtle ring expand on cross-morph

        private ValueAnimator mainAnim;
        private ValueAnimator bounceAnim;
        private ValueAnimator glyphAnim;

        QueueCycleButton(
                Context context,
                ViewGroup barRoot,
                ViewGroup shareParent,
                View shareView,
                boolean isVertical,
                int activeColor,
                boolean showDot
        ) {
            super(context);
            this.barRoot = barRoot;
            this.shareParent = shareParent;
            this.shareView = shareView;
            this.isVertical = isVertical;
            this.activeColor = activeColor;
            this.showDot = showDot;
            this.d = context.getResources().getDisplayMetrics().density;

            setClickable(true);
            setFocusable(true);
            setClipToOutline(false);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1.9f * d);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);

            fillPaint.setStyle(Paint.Style.FILL);

            badgePaint.setStyle(Paint.Style.FILL);
            badgePaint.setTextAlign(Paint.Align.CENTER);
            badgePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            badgePaint.setTextSize(9.4f * d);

            buildPaths();
            updateAccessibility();
        }

        private void buildPaths() {
            float s = d;
            // Repeat loop: 180-degree rotationally symmetric arrows.
            repeatTop.moveTo(-7.5f * s, -1.6f * s);
            repeatTop.lineTo(-7.5f * s, -4.4f * s);
            repeatTop.quadTo(-7.5f * s, -6.0f * s, -5.9f * s, -6.0f * s);
            repeatTop.lineTo(6.6f * s, -6.0f * s);
            repeatTop.moveTo(3.8f * s, -8.8f * s);
            repeatTop.lineTo(6.7f * s, -6.0f * s);
            repeatTop.lineTo(3.8f * s, -3.2f * s);

            repeatBottom.moveTo(7.5f * s, 1.6f * s);
            repeatBottom.lineTo(7.5f * s, 4.4f * s);
            repeatBottom.quadTo(7.5f * s, 6.0f * s, 5.9f * s, 6.0f * s);
            repeatBottom.lineTo(-6.6f * s, 6.0f * s);
            repeatBottom.moveTo(-3.8f * s, 8.8f * s);
            repeatBottom.lineTo(-6.7f * s, 6.0f * s);
            repeatBottom.lineTo(-3.8f * s, 3.2f * s);

            // Shuffle crossing arrows matching SoundCloud's native icon geometry.
            shuffleMain.moveTo(-7.2f * s, 6.4f * s);
            shuffleMain.lineTo(6.8f * s, -6.4f * s);
            shuffleMain.moveTo(3.0f * s, -6.4f * s);
            shuffleMain.lineTo(6.9f * s, -6.4f * s);
            shuffleMain.lineTo(6.9f * s, -2.5f * s);

            shuffleCross.moveTo(-7.2f * s, -6.4f * s);
            shuffleCross.lineTo(-2.3f * s, -2.1f * s);
            shuffleCross.moveTo(2.3f * s, 2.1f * s);
            shuffleCross.lineTo(6.8f * s, 6.4f * s);
            shuffleCross.moveTo(6.9f * s, 2.5f * s);
            shuffleCross.lineTo(6.9f * s, 6.4f * s);
            shuffleCross.lineTo(3.0f * s, 6.4f * s);
        }

        void hideOriginalShare() {
            int want = isVertical ? View.GONE : View.INVISIBLE;
            if (shareView.getVisibility() != want) {
                shareView.setVisibility(want);
            }
        }

        void setQueueEmpty(boolean empty) {
            isQueueEmpty = empty;
            setVisibility(empty ? View.GONE : View.VISIBLE);
        }

        void repositionPhone() {
            if (isVertical || isQueueEmpty) return;
            int barW = shareParent.getWidth();
            int barH = shareParent.getHeight();
            if (barW <= 0 || barH <= 0) return;

            View uploadView = idUpload != 0 ? barRoot.findViewById(idUpload) : null;
            boolean localMode = uploadView != null && uploadView.getVisibility() == View.VISIBLE && uploadView.getWidth() > 0;

            float centerX;
            float centerY;
            if (localMode) {
                centerX = uploadView.getLeft() * 0.5f;
                centerY = (uploadView.getTop() + uploadView.getBottom()) * 0.5f;
            } else {
                centerX = (shareView.getLeft() + shareView.getRight()) * 0.5f;
                centerY = (shareView.getTop() + shareView.getBottom()) * 0.5f;
            }

            int btnW = getWidth() > 0 ? getWidth() : dp(getContext(), 48f);
            int btnH = getHeight() > 0 ? getHeight() : dp(getContext(), 48f);

            if (barW < btnW) {
                setVisibility(View.INVISIBLE);
                return;
            } else if (!isQueueEmpty && getVisibility() != View.VISIBLE) {
                setVisibility(View.VISIBLE);
            }

            float targetX = Math.max(0f, Math.min(barW - btnW, centerX - btnW * 0.5f));
            float targetY = centerY - btnH * 0.5f;
            setTranslationX(targetX - getLeft());
            setTranslationY(targetY - getTop());
        }

        void setMode(int nextMode, boolean animate) {
            int prev = this.mode;
            this.mode = nextMode;
            updateAccessibility();

            float targetActive = (nextMode != MODE_OFF) ? 1f : 0f;
            float targetShuffle = (nextMode == MODE_SHUFFLE) ? 1f : 0f;
            float targetOne = (nextMode == MODE_REPEAT_ONE) ? 1f : 0f;

            if (!animate || !isAttachedToWindow()) {
                cancelAnimators();
                activeProgress = targetActive;
                shuffleMix = targetShuffle;
                oneBadgeProgress = targetOne;
                repeatSpinDeg = 0f;
                shuffleSlide = 0f;
                iconScale = 1f;
                haloPulse = 1f;
                invalidate();
                return;
            }

            if (prev == nextMode) return;

            final float startActive = activeProgress;
            final float startShuffle = shuffleMix;
            final float startOne = oneBadgeProgress;
            final boolean enteringOne = (nextMode == MODE_REPEAT_ONE);
            final boolean enteringShuffle = (nextMode == MODE_SHUFFLE);
            final boolean leavingShuffle = (prev == MODE_SHUFFLE && nextMode != MODE_SHUFFLE);
            final boolean spinRepeat = (nextMode == MODE_REPEAT_ALL || nextMode == MODE_REPEAT_ONE)
                    && prev != MODE_SHUFFLE;

            if (mainAnim != null) mainAnim.cancel();
            mainAnim = ValueAnimator.ofFloat(0f, 1f);
            mainAnim.setDuration(enteringShuffle || leavingShuffle ? 340L : 260L);
            mainAnim.setInterpolator(EASE_OUT);
            mainAnim.addUpdateListener(anim -> {
                float f = (Float) anim.getAnimatedValue();
                activeProgress = startActive + (targetActive - startActive) * f;
                shuffleMix = startShuffle + (targetShuffle - startShuffle) * f;
                float oneT = enteringOne ? OVERSHOOT.getInterpolation(f) : f;
                oneBadgeProgress = startOne + (targetOne - startOne) * oneT;
                invalidate();
            });
            mainAnim.start();

            // Tactile bounce & subtle halo pulse.
            if (bounceAnim != null) bounceAnim.cancel();
            final float dip = (nextMode == MODE_OFF) ? 0.86f : 0.78f;
            final float peak = (nextMode == MODE_OFF) ? 1.0f : 1.14f;
            bounceAnim = ValueAnimator.ofFloat(0f, 1f);
            bounceAnim.setDuration(330L);
            bounceAnim.setInterpolator(EASE_OUT);
            bounceAnim.addUpdateListener(anim -> {
                float t = (Float) anim.getAnimatedValue();
                if (t < 0.3f) {
                    float u = t / 0.3f;
                    iconScale = 1f + (dip - 1f) * u;
                    haloPulse = 1f + 0.16f * u;
                } else if (t < 0.68f) {
                    float u = (t - 0.3f) / 0.38f;
                    iconScale = dip + (peak - dip) * u;
                    haloPulse = 1.16f - 0.16f * u;
                } else {
                    float u = (t - 0.68f) / 0.32f;
                    iconScale = peak + (1f - peak) * u;
                    haloPulse = 1f;
                }
                invalidate();
            });
            bounceAnim.start();

            // Secondary glyph motion: seamless 180-deg repeat spin or diagonal shuffle nudge.
            if (glyphAnim != null) glyphAnim.cancel();
            if (spinRepeat) {
                glyphAnim = ValueAnimator.ofFloat(0f, 180f);
                glyphAnim.setDuration(380L);
                glyphAnim.setInterpolator(EASE_OUT);
                glyphAnim.addUpdateListener(anim -> {
                    repeatSpinDeg = (Float) anim.getAnimatedValue();
                    invalidate();
                });
                glyphAnim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        repeatSpinDeg = 0f;
                        invalidate();
                    }
                });
                glyphAnim.start();
            } else if (enteringShuffle) {
                glyphAnim = ValueAnimator.ofFloat(0f, 1f, 0f);
                glyphAnim.setDuration(360L);
                glyphAnim.setInterpolator(EASE_OUT);
                glyphAnim.addUpdateListener(anim -> {
                    shuffleSlide = (Float) anim.getAnimatedValue();
                    invalidate();
                });
                glyphAnim.start();
            } else {
                repeatSpinDeg = 0f;
                shuffleSlide = 0f;
            }
        }

        private void updateAccessibility() {
            String desc;
            switch (mode) {
                case MODE_REPEAT_ALL:
                    desc = "Repeat queue";
                    break;
                case MODE_REPEAT_ONE:
                    desc = "Repeat track";
                    break;
                case MODE_SHUFFLE:
                    desc = "Shuffle";
                    break;
                case MODE_OFF:
                default:
                    desc = "Queue mode off";
                    break;
            }
            setContentDescription(desc);
            setTooltipText(desc);
        }

        void cancelAnimators() {
            if (mainAnim != null) { mainAnim.cancel(); mainAnim = null; }
            if (bounceAnim != null) { bounceAnim.cancel(); bounceAnim = null; }
            if (glyphAnim != null) { glyphAnim.cancel(); glyphAnim = null; }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            setMode(readCurrentMode(), false);
            if (!isVertical) post(this::repositionPhone);
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelAnimators();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float iconCy = showDot ? (cy - 1.8f * d) : cy;

            // Soft circular active halo behind icon.
            if (activeProgress > 0.01f) {
                fillPaint.setColor(withAlpha(activeColor, Math.round(activeProgress * 40f)));
                float haloR = 17.5f * d * (0.66f + 0.34f * activeProgress) * haloPulse;
                canvas.drawCircle(cx, iconCy, haloR, fillPaint);
            }

            int baseColor = lerpColor(INACTIVE_WHITE, activeColor, activeProgress);

            canvas.save();
            canvas.translate(cx, iconCy);
            canvas.scale(iconScale, iconScale);

            // Repeat glyph layer (fades/scales/twists out as shuffleMix approaches 1).
            float repeatWeight = 1f - shuffleMix;
            if (repeatWeight > 0.01f) {
                int rAlpha = Math.round(Color.alpha(baseColor) * Math.min(1f, repeatWeight));
                float rScale = 0.42f + 0.58f * repeatWeight;
                float morphRot = shuffleMix * 60f;

                strokePaint.setColor(withAlpha(baseColor, rAlpha));
                canvas.save();
                canvas.scale(rScale, rScale);

                canvas.save();
                canvas.rotate(repeatSpinDeg + morphRot);
                canvas.drawPath(repeatTop, strokePaint);
                canvas.drawPath(repeatBottom, strokePaint);
                canvas.restore();

                // Draw "1" upright in the center loop.
                if (oneBadgeProgress > 0.01f) {
                    float bs = Math.max(0f, oneBadgeProgress);
                    canvas.save();
                    canvas.scale(bs, bs);
                    int bAlpha = Math.min(255, Math.round(Math.min(1f, bs) * rAlpha));
                    badgePaint.setColor(withAlpha(baseColor, bAlpha));
                    float baseline = -(badgePaint.descent() + badgePaint.ascent()) * 0.5f;
                    canvas.drawText("1", 0f, baseline, badgePaint);
                    canvas.restore();
                }

                canvas.restore();
            }

            // Shuffle glyph layer (fades/scales/untwists in as shuffleMix approaches 1).
            if (shuffleMix > 0.01f) {
                int sAlpha = Math.round(Color.alpha(baseColor) * Math.min(1f, shuffleMix));
                float sScale = 0.42f + 0.58f * shuffleMix;
                float morphRot = -(1f - shuffleMix) * 55f;
                float slide = shuffleSlide * 1.4f * d;

                strokePaint.setColor(withAlpha(baseColor, sAlpha));
                canvas.save();
                canvas.scale(sScale, sScale);
                canvas.rotate(morphRot);

                canvas.save();
                canvas.translate(slide, -slide * 0.65f);
                canvas.drawPath(shuffleMain, strokePaint);
                canvas.restore();

                canvas.save();
                canvas.translate(-slide, slide * 0.65f);
                canvas.drawPath(shuffleCross, strokePaint);
                canvas.restore();

                canvas.restore();
            }

            canvas.restore();

            // Crisp indicator dot beneath active icon.
            if (showDot && activeProgress > 0.01f) {
                fillPaint.setColor(withAlpha(activeColor, Math.round(activeProgress * 255f)));
                canvas.drawCircle(cx, iconCy + 13.0f * d, 1.85f * d * activeProgress, fillPaint);
            }
        }
    }
}