package nl.johninnl.soundcloud;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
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
 * Replaces SoundCloud's player bottom-bar Share button with a single crisp white
 * animated button cycling strictly through 3 modes:
 *   Repeat Queue (All) -> Repeat Track (One) -> Shuffle -> Repeat Queue (All)
 *
 * Automatically enables Repeat One when a queue contains a single track.
 * Pure Android SDK (no androidx imports).
 */
@SuppressWarnings("unused")
public final class QueueControlsManager {

    private static final int REPEAT_NONE = 0;
    private static final int REPEAT_ONE = 1;
    private static final int REPEAT_ALL = 2;

    private static final int MODE_REPEAT_ALL = 0;
    private static final int MODE_REPEAT_ONE = 1;
    private static final int MODE_SHUFFLE = 2;

    private static final int ICON_WHITE = 0xFFFFFFFF;
    private static final float BASE_ICON_SCALE = 1.20f;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final PathInterpolator EASE_OUT = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final PathInterpolator EASE_IN_OUT = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
    private static final OvershootInterpolator OVERSHOOT = new OvershootInterpolator(2.4f);

    private static volatile WeakReference<Object> playQueueManagerRef;
    private static volatile WeakReference<Object> castHelperRef;

    private static final WeakHashMap<View, QueueCycleButton> BY_SHARE_VIEW = new WeakHashMap<>();
    private static final WeakHashMap<View, QueueCycleButton> BY_ROOT_VIEW = new WeakHashMap<>();

    private static boolean idsResolved;
    private static int idPlayerBottomBar;
    private static int idActionHolder;
    private static int idShare;
    private static int idUpload;

    private static int lastMode = MODE_REPEAT_ALL;
    private static boolean hasLastState;

    private static boolean autoModePosted;
    private static boolean applyingAutoMode;

    private static final Runnable AUTO_MODE_CHECK = () -> {
        autoModePosted = false;
        checkAutoQueueMode();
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
        scheduleAutoModeCheck();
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

        int rippleRes = resolveBorderlessRipple(rootView.getContext());

        QueueCycleButton button = new QueueCycleButton(
                rootView.getContext(),
                barRoot,
                shareParent,
                shareView,
                isVertical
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

        scheduleAutoModeCheck();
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
            scheduleAutoModeCheck();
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

    // ---- Auto queue mode sync (single track -> Repeat One; multi-track NONE -> Repeat All) ----

    private static void scheduleAutoModeCheck() {
        if (applyingAutoMode || autoModePosted) return;
        autoModePosted = true;
        MAIN.post(AUTO_MODE_CHECK);
    }

    private static void checkAutoQueueMode() {
        if (applyingAutoMode) return;
        Object pqm = getPqm();
        if (pqm == null || getQueueSize(pqm) <= 0) return;

        boolean casting = readIsCasting();
        boolean single = isSingleTrackQueue(pqm);
        int repeat = getRepeatModeOrdinal(pqm);
        boolean shuffled = isQueueShuffled(pqm);

        if (single && !casting) {
            if (autoRepeatSingleTrack() && repeat != REPEAT_ONE) {
                applyingAutoMode = true;
                try {
                    if (shuffled) disableShuffle(pqm, REPEAT_ONE);
                    else setRepeatModeByOrdinal(pqm, REPEAT_ONE);
                } finally {
                    applyingAutoMode = false;
                }
                syncAll(true);
            }
        } else if (!casting && !shuffled && repeat == REPEAT_NONE) {
            applyingAutoMode = true;
            try {
                setRepeatModeByOrdinal(pqm, REPEAT_ALL);
            } finally {
                applyingAutoMode = false;
            }
            syncAll(false);
        }
    }

    // ---- User click cycling (strictly 3 states) ----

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

        if (single && !casting) {
            if (autoRepeatSingleTrack()) {
                // Keep Repeat One locked for a single-track queue; give tactile wiggle feedback.
                source.triggerLockedWiggle();
                if (getRepeatModeOrdinal(pqm) != REPEAT_ONE) {
                    setRepeatModeByOrdinal(pqm, REPEAT_ONE);
                }
                return;
            }
        }

        int curMode = readCurrentMode();
        int nextMode;
        if (casting) {
            // While casting, SoundCloud disables repeat modes; allow toggling Shuffle.
            nextMode = (curMode == MODE_SHUFFLE) ? MODE_REPEAT_ALL : MODE_SHUFFLE;
        } else if (single) {
            nextMode = (curMode == MODE_REPEAT_ONE) ? MODE_REPEAT_ALL : MODE_REPEAT_ONE;
        } else {
            switch (curMode) {
                case MODE_REPEAT_ALL:
                    nextMode = MODE_REPEAT_ONE;
                    break;
                case MODE_REPEAT_ONE:
                    nextMode = MODE_SHUFFLE;
                    break;
                case MODE_SHUFFLE:
                default:
                    nextMode = MODE_REPEAT_ALL;
                    break;
            }
        }

        // Start animation immediately on the tapped button before queue callbacks run.
        lastMode = nextMode;
        hasLastState = true;
        source.setMode(nextMode, true);

        applyModeToQueue(pqm, nextMode);
        syncAll(true);
    }

    private static void applyModeToQueue(Object pqm, int targetMode) {
        boolean shuffled = isQueueShuffled(pqm);
        applyingAutoMode = true;
        try {
            switch (targetMode) {
                case MODE_REPEAT_ONE:
                    if (shuffled) disableShuffle(pqm, REPEAT_ONE);
                    else setRepeatModeByOrdinal(pqm, REPEAT_ONE);
                    break;
                case MODE_SHUFFLE:
                    setRepeatModeByOrdinal(pqm, REPEAT_ALL);
                    enableShuffle(pqm);
                    break;
                case MODE_REPEAT_ALL:
                default:
                    if (shuffled) disableShuffle(pqm, REPEAT_ALL);
                    else setRepeatModeByOrdinal(pqm, REPEAT_ALL);
                    break;
            }
        } finally {
            applyingAutoMode = false;
        }
    }

    private static int readCurrentMode() {
        Object pqm = getPqm();
        if (pqm == null) return MODE_REPEAT_ALL;
        if (isQueueShuffled(pqm)) return MODE_SHUFFLE;
        if (getRepeatModeOrdinal(pqm) == REPEAT_ONE) return MODE_REPEAT_ONE;
        return MODE_REPEAT_ALL;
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
        idsResolved = true;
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

    private static int withAlpha(int color, int alpha) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0x00FFFFFF);
    }
// ---- Crisp white iOS-style morphing vector button (zero allocation in onDraw) ----

    private static final class QueueCycleButton extends View {
        private static final float BASE_ICON_SCALE = 1.20f;
        private static final PathInterpolator IOS_EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
        private static final PathInterpolator IOS_BADGE_EASE = new PathInterpolator(0.25f, 0.1f, 0.25f, 1.0f);

        final ViewGroup barRoot;
        final ViewGroup shareParent;
        final View shareView;
        final boolean isVertical;
        boolean isQueueEmpty;

        private final float d;

        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final Path repeatLoop = new Path();
        private final Path repeatArrow = new Path();
        private final Path shuffleMain = new Path();
        private final Path shuffleCrossLeft = new Path();
        private final Path shuffleCrossRight = new Path();

        private int mode = MODE_REPEAT_ALL;
        private int outgoingMode = MODE_REPEAT_ALL;
        private boolean crossFading;
        private float transitionT = 1f;   // 0..1 for cross-fade transitions
        private float oneBadgeProgress;   // 0..1 for ALL <-> ONE center badge
        private float pressScale = 1f;    // subtle tactile pulse (no overshoot)

        private ValueAnimator transitionAnim;
        private ValueAnimator pulseAnim;

        QueueCycleButton(
                Context context,
                ViewGroup barRoot,
                ViewGroup shareParent,
                View shareView,
                boolean isVertical
        ) {
            super(context);
            this.barRoot = barRoot;
            this.shareParent = shareParent;
            this.shareView = shareView;
            this.isVertical = isVertical;
            this.d = context.getResources().getDisplayMetrics().density;

            setClickable(true);
            setFocusable(true);
            setClipToOutline(false);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1.9f * d / BASE_ICON_SCALE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);

            badgePaint.setStyle(Paint.Style.FILL);
            badgePaint.setTextAlign(Paint.Align.CENTER);
            badgePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            badgePaint.setTextSize(8.2f * d);

            buildPaths();
            updateAccessibility();
        }

        private void buildPaths() {
            float s = d;

            // Repeat stadium loop (optically centered at 0,0).
            float r = 5.4f * s;
            float cxOffset = 3.2f * s;
            float yShift = -0.9f * s;
            float top = yShift - r;
            float bottom = yShift + r;

            RectF leftArc = new RectF(-cxOffset - r, top, -cxOffset + r, bottom);
            RectF rightArc = new RectF(cxOffset - r, top, cxOffset + r, bottom);

            repeatLoop.arcTo(leftArc, 162f, 108f, true);
            repeatLoop.lineTo(cxOffset, top);
            repeatLoop.arcTo(rightArc, 270f, 180f, false);
            repeatLoop.lineTo(-4.2f * s, bottom);

            repeatArrow.moveTo(-1.7f * s, bottom - 2.6f * s);
            repeatArrow.lineTo(-4.3f * s, bottom);
            repeatArrow.lineTo(-1.7f * s, bottom + 2.6f * s);

            // Shuffle smooth Bezier S-curves (centered at 0,0).
            shuffleMain.moveTo((-8.4f + 0.45f) * s, -4.5f * s);
            shuffleMain.lineTo((-4.4f + 0.45f) * s, -4.5f * s);
            shuffleMain.cubicTo(
                    (-1.1f + 0.45f) * s, -4.5f * s,
                    (1.1f + 0.45f) * s, 4.5f * s,
                    (4.4f + 0.45f) * s, 4.5f * s
            );
            shuffleMain.lineTo((7.4f + 0.45f) * s, 4.5f * s);
            shuffleMain.moveTo((4.8f + 0.45f) * s, 1.9f * s);
            shuffleMain.lineTo((7.5f + 0.45f) * s, 4.5f * s);
            shuffleMain.lineTo((4.8f + 0.45f) * s, 7.1f * s);

            Path curve = new Path();
            curve.moveTo((-4.4f + 0.45f) * s, 4.5f * s);
            curve.cubicTo(
                    (-1.1f + 0.45f) * s, 4.5f * s,
                    (1.1f + 0.45f) * s, -4.5f * s,
                    (4.4f + 0.45f) * s, -4.5f * s
            );
            PathMeasure pm = new PathMeasure(curve, false);
            float len = pm.getLength();

            shuffleCrossLeft.moveTo((-8.4f + 0.45f) * s, 4.5f * s);
            shuffleCrossLeft.lineTo((-4.4f + 0.45f) * s, 4.5f * s);
            pm.getSegment(0f, len * 0.29f, shuffleCrossLeft, false);

            pm.getSegment(len * 0.71f, len, shuffleCrossRight, true);
            shuffleCrossRight.lineTo((7.4f + 0.45f) * s, -4.5f * s);
            shuffleCrossRight.moveTo((4.8f + 0.45f) * s, -7.1f * s);
            shuffleCrossRight.lineTo((7.5f + 0.45f) * s, -4.5f * s);
            shuffleCrossRight.lineTo((4.8f + 0.45f) * s, -1.9f * s);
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
            if (prev == nextMode) {
                return;
            }
            this.mode = nextMode;
            updateAccessibility();

            float targetOne = (nextMode == MODE_REPEAT_ONE) ? 1f : 0f;

            if (!animate || !isAttachedToWindow()) {
                cancelAnimators();
                crossFading = false;
                transitionT = 1f;
                oneBadgeProgress = targetOne;
                pressScale = 1f;
                invalidate();
                return;
            }

            boolean repeatToRepeat = (prev != MODE_SHUFFLE && nextMode != MODE_SHUFFLE);

            if (transitionAnim != null) transitionAnim.cancel();
            if (pulseAnim != null) pulseAnim.cancel();

            if (repeatToRepeat) {
                // Outer loop stays completely steady; only "1" smoothly fades/scales in or out.
                crossFading = false;
                transitionT = 1f;
                final float startOne = oneBadgeProgress;

                transitionAnim = ValueAnimator.ofFloat(0f, 1f);
                transitionAnim.setDuration(220L);
                transitionAnim.setInterpolator(IOS_BADGE_EASE);
                transitionAnim.addUpdateListener(anim -> {
                    float f = (Float) anim.getAnimatedValue();
                    oneBadgeProgress = startOne + (targetOne - startOne) * f;
                    invalidate();
                });
                transitionAnim.start();

                triggerSoftPulse(0.92f, 240L);
            } else {
                // Calm SF Symbols Replace transition: subtle shrink+fade out -> expand+fade in.
                outgoingMode = prev;
                crossFading = true;
                transitionT = 0f;
                oneBadgeProgress = targetOne;

                transitionAnim = ValueAnimator.ofFloat(0f, 1f);
                transitionAnim.setDuration(260L);
                transitionAnim.setInterpolator(IOS_EASE);
                transitionAnim.addUpdateListener(anim -> {
                    transitionT = (Float) anim.getAnimatedValue();
                    invalidate();
                });
                transitionAnim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        crossFading = false;
                        transitionT = 1f;
                        invalidate();
                    }
                });
                transitionAnim.start();
                pressScale = 1f;
            }
        }

        void triggerLockedWiggle() {
            // Restrained single-track tap feedback: gentle tactile detent, no shaking.
            if (pulseAnim != null) pulseAnim.cancel();
            triggerSoftPulse(0.88f, 220L);
        }

        private void triggerSoftPulse(float minScale, long durationMs) {
            pulseAnim = ValueAnimator.ofFloat(0f, 1f);
            pulseAnim.setDuration(durationMs);
            pulseAnim.setInterpolator(IOS_EASE);
            pulseAnim.addUpdateListener(anim -> {
                float t = (Float) anim.getAnimatedValue();
                if (t < 0.38f) {
                    float u = t / 0.38f;
                    pressScale = 1f - (1f - minScale) * u;
                } else {
                    float u = (t - 0.38f) / 0.62f;
                    pressScale = minScale + (1f - minScale) * u;
                }
                invalidate();
            });
            pulseAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    pressScale = 1f;
                    invalidate();
                }
            });
            pulseAnim.start();
        }

        private void updateAccessibility() {
            String desc;
            switch (mode) {
                case MODE_REPEAT_ONE:
                    desc = "Repeat track";
                    break;
                case MODE_SHUFFLE:
                    desc = "Shuffle";
                    break;
                case MODE_REPEAT_ALL:
                default:
                    desc = "Repeat queue";
                    break;
            }
            setContentDescription(desc);
            setTooltipText(desc);
        }

        void cancelAnimators() {
            if (transitionAnim != null) { transitionAnim.cancel(); transitionAnim = null; }
            if (pulseAnim != null) { pulseAnim.cancel(); pulseAnim = null; }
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

        private static float clamp01(float v) {
            return v < 0f ? 0f : (v > 1f ? 1f : v);
        }

        private void drawGlyph(Canvas canvas, int glyphMode, float alpha, float scale, float oneFactor) {
            if (alpha <= 0.01f) return;
            int a = Math.round(clamp01(alpha) * 255f);
            strokePaint.setColor(withAlpha(ICON_WHITE, a));

            canvas.save();
            canvas.scale(scale, scale);

            if (glyphMode == MODE_SHUFFLE) {
                canvas.drawPath(shuffleMain, strokePaint);
                canvas.drawPath(shuffleCrossLeft, strokePaint);
                canvas.drawPath(shuffleCrossRight, strokePaint);
            } else {
                canvas.drawPath(repeatLoop, strokePaint);
                canvas.drawPath(repeatArrow, strokePaint);

                if (oneFactor > 0.01f) {
                    float bs = 0.62f + 0.38f * oneFactor;
                    int ba = Math.round(a * clamp01(oneFactor));
                    badgePaint.setColor(withAlpha(ICON_WHITE, ba));
                    canvas.save();
                    canvas.translate(0f, -0.9f * d);
                    canvas.scale(bs, bs);
                    float baseline = -(badgePaint.descent() + badgePaint.ascent()) * 0.5f;
                    canvas.drawText("1", 0f, baseline, badgePaint);
                    canvas.restore();
                }
            }

            canvas.restore();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;

            canvas.save();
            canvas.translate(cx, cy);
            float base = BASE_ICON_SCALE * pressScale;
            canvas.scale(base, base);

            if (crossFading && transitionT < 1f) {
                // Outgoing glyph shrinks gently and clears out before midpoint.
                float outU = clamp01(transitionT / 0.55f);
                float outAlpha = 1f - outU;
                float outScale = 1f - 0.20f * clamp01(transitionT / 0.60f);
                float outOne = (outgoingMode == MODE_REPEAT_ONE) ? 1f : 0f;
                drawGlyph(canvas, outgoingMode, outAlpha, outScale, outOne);

                // Incoming glyph gently expands and fades into full sharpness.
                float inU = clamp01((transitionT - 0.18f) / 0.82f);
                float inAlpha = inU;
                float inScale = 0.80f + 0.20f * inU;
                float inOne = (mode == MODE_REPEAT_ONE) ? 1f : 0f;
                drawGlyph(canvas, mode, inAlpha, inScale, inOne);
            } else {
                drawGlyph(canvas, mode, 1f, 1f, oneBadgeProgress);
            }

            canvas.restore();
        }
    }
}