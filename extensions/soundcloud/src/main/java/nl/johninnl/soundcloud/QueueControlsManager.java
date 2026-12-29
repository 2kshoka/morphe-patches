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

    // ---- Crisp white morphing vector button (zero allocation in onDraw) ----

    private static final class QueueCycleButton extends View {
        final ViewGroup barRoot;
        final ViewGroup shareParent;
        final View shareView;
        final boolean isVertical;
        boolean isQueueEmpty;

        private final float d;

        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Repeat stadium loop + bottom-left arrow.
        private final Path repeatLoop = new Path();
        private final Path repeatArrow = new Path();

        // Shuffle smooth S-curves (bottom-left -> top-right split cleanly at center crossing).
        private final Path shuffleMain = new Path();
        private final Path shuffleCrossLeft = new Path();
        private final Path shuffleCrossRight = new Path();

        private int mode = MODE_REPEAT_ALL;

        // Animated state properties.
        private float shuffleMix;       // 0 = repeat glyph, 1 = shuffle glyph
        private float oneBadgeProgress; // 0 = hidden, 1 = visible upright "1"
        private float repeatSpinDeg;    // 0..360 full spin (repeat arrow is NOT 180-deg symmetric!)
        private float shuffleSlide;     // 0 -> 1 -> 0 smooth S-curve crossing glide
        private float iconScale = 1f;   // tactile bounce scale
        private float wiggleX;          // horizontal micro-shake when locked on single track

        private ValueAnimator morphAnim;
        private ValueAnimator bounceAnim;
        private ValueAnimator glyphAnim;
        private ValueAnimator wiggleAnim;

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
            strokePaint.setStrokeWidth(1.9f * d);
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

            // --- Repeat stadium loop (optically centered at 0,0) ---
            float r = 5.4f * s;
            float cxOffset = 3.2f * s;
            float yShift = -0.9f * s;
            float top = yShift - r;
            float bottom = yShift + r;

            RectF leftArc = new RectF(-cxOffset - r, top, -cxOffset + r, bottom);
            RectF rightArc = new RectF(cxOffset - r, top, cxOffset + r, bottom);

            // Start at lower-left (~165 deg), curl over top, around right semicircle, back to arrow tip.
            repeatLoop.arcTo(leftArc, 162f, 108f, true);
            repeatLoop.lineTo(cxOffset, top);
            repeatLoop.arcTo(rightArc, 270f, 180f, false);
            repeatLoop.lineTo(-4.2f * s, bottom);

            repeatArrow.moveTo(-1.7f * s, bottom - 2.6f * s);
            repeatArrow.lineTo(-4.3f * s, bottom);
            repeatArrow.lineTo(-1.7f * s, bottom + 2.6f * s);

            // --- Shuffle smooth Bezier S-curves (centered at 0,0) ---
            float xOff = 0.45f * s;

            // Continuous foreground curve (top-left -> bottom-right).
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

            // Split background curve (bottom-left -> top-right) with exact gap via PathMeasure.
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
                // Critical: never cancel an in-flight animation when bind/sync repeats the same mode.
                return;
            }
            this.mode = nextMode;
            updateAccessibility();

            float targetShuffle = (nextMode == MODE_SHUFFLE) ? 1f : 0f;
            float targetOne = (nextMode == MODE_REPEAT_ONE) ? 1f : 0f;

            if (!animate || !isAttachedToWindow()) {
                cancelAnimators();
                shuffleMix = targetShuffle;
                oneBadgeProgress = targetOne;
                repeatSpinDeg = 0f;
                shuffleSlide = 0f;
                iconScale = 1f;
                wiggleX = 0f;
                invalidate();
                return;
            }

            final float startShuffle = shuffleMix;
            final float startOne = oneBadgeProgress;
            final boolean enteringOne = (nextMode == MODE_REPEAT_ONE);
            final boolean enteringShuffle = (nextMode == MODE_SHUFFLE);
            final boolean leavingShuffle = (prev == MODE_SHUFFLE);

            if (morphAnim != null) morphAnim.cancel();
            morphAnim = ValueAnimator.ofFloat(0f, 1f);
            morphAnim.setDuration(enteringShuffle || leavingShuffle ? 380L : 320L);
            morphAnim.setInterpolator(EASE_OUT);
            morphAnim.addUpdateListener(anim -> {
                float f = (Float) anim.getAnimatedValue();
                shuffleMix = startShuffle + (targetShuffle - startShuffle) * f;
                float oneT = enteringOne ? OVERSHOOT.getInterpolation(f) : f;
                oneBadgeProgress = startOne + (targetOne - startOne) * oneT;
                invalidate();
            });
            morphAnim.start();

            // Tactile bounce pulse.
            if (bounceAnim != null) bounceAnim.cancel();
            bounceAnim = ValueAnimator.ofFloat(0f, 1f);
            bounceAnim.setDuration(360L);
            bounceAnim.setInterpolator(EASE_OUT);
            bounceAnim.addUpdateListener(anim -> {
                float t = (Float) anim.getAnimatedValue();
                if (t < 0.28f) {
                    iconScale = 1f - 0.20f * (t / 0.28f);
                } else if (t < 0.66f) {
                    iconScale = 0.80f + 0.34f * ((t - 0.28f) / 0.38f);
                } else {
                    iconScale = 1.14f - 0.14f * ((t - 0.66f) / 0.34f);
                }
                invalidate();
            });
            bounceAnim.start();

            // Secondary glyph motion: full 360-deg repeat spin or smooth shuffle glide.
            if (glyphAnim != null) glyphAnim.cancel();
            if (enteringShuffle) {
                glyphAnim = ValueAnimator.ofFloat(1f, 0f);
                glyphAnim.setDuration(420L);
                glyphAnim.setInterpolator(EASE_OUT);
                glyphAnim.addUpdateListener(anim -> {
                    shuffleSlide = (Float) anim.getAnimatedValue();
                    invalidate();
                });
                glyphAnim.start();
            } else if (leavingShuffle) {
                glyphAnim = ValueAnimator.ofFloat(-160f, 0f);
                glyphAnim.setDuration(440L);
                glyphAnim.setInterpolator(EASE_IN_OUT);
                glyphAnim.addUpdateListener(anim -> {
                    repeatSpinDeg = (Float) anim.getAnimatedValue();
                    invalidate();
                });
                glyphAnim.start();
            } else {
                // ALL <-> ONE: seamless full 360-degree clockwise loop spin.
                glyphAnim = ValueAnimator.ofFloat(0f, 360f);
                glyphAnim.setDuration(460L);
                glyphAnim.setInterpolator(EASE_IN_OUT);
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
            }
        }

        void triggerLockedWiggle() {
            if (wiggleAnim != null) wiggleAnim.cancel();
            wiggleAnim = ValueAnimator.ofFloat(0f, 1f);
            wiggleAnim.setDuration(300L);
            wiggleAnim.addUpdateListener(anim -> {
                float t = (Float) anim.getAnimatedValue();
                wiggleX = (float) Math.sin(t * Math.PI * 4.0) * (1f - t) * 3.0f * d;
                invalidate();
            });
            wiggleAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    wiggleX = 0f;
                    invalidate();
                }
            });
            wiggleAnim.start();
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
            if (morphAnim != null) { morphAnim.cancel(); morphAnim = null; }
            if (bounceAnim != null) { bounceAnim.cancel(); bounceAnim = null; }
            if (glyphAnim != null) { glyphAnim.cancel(); glyphAnim = null; }
            if (wiggleAnim != null) { wiggleAnim.cancel(); wiggleAnim = null; }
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
            float cx = getWidth() * 0.5f + wiggleX;
            float cy = getHeight() * 0.5f;

            canvas.save();
            canvas.translate(cx, cy);
            canvas.scale(iconScale, iconScale);

            // Repeat stadium glyph layer (smoothly twists & scales out into Shuffle).
            float repeatWeight = 1f - shuffleMix;
            if (repeatWeight > 0.01f) {
                int rAlpha = Math.round(255f * Math.min(1f, repeatWeight));
                float rScale = 0.30f + 0.70f * repeatWeight;
                float morphRot = shuffleMix * 70f;

                strokePaint.setColor(withAlpha(ICON_WHITE, rAlpha));
                canvas.save();
                canvas.scale(rScale, rScale);

                canvas.save();
                canvas.rotate(repeatSpinDeg + morphRot);
                canvas.drawPath(repeatLoop, strokePaint);
                canvas.drawPath(repeatArrow, strokePaint);
                canvas.restore();

                // Upright "1" centered inside the stadium loop.
                if (oneBadgeProgress > 0.01f) {
                    float bs = Math.max(0f, oneBadgeProgress);
                    canvas.save();
                    canvas.translate(0f, -0.9f * d);
                    canvas.scale(bs, bs);
                    int bAlpha = Math.min(255, Math.round(Math.min(1f, bs) * rAlpha));
                    badgePaint.setColor(withAlpha(ICON_WHITE, bAlpha));
                    float baseline = -(badgePaint.descent() + badgePaint.ascent()) * 0.5f;
                    canvas.drawText("1", 0f, baseline, badgePaint);
                    canvas.restore();
                }

                canvas.restore();
            }

            // Shuffle S-curve glyph layer (smoothly glides, untwists & springs in).
            if (shuffleMix > 0.01f) {
                int sAlpha = Math.round(255f * Math.min(1f, shuffleMix));
                float sScale = 0.30f + 0.70f * shuffleMix;
                float morphRot = -(1f - shuffleMix) * 70f;
                float slide = shuffleSlide * 2.2f * d;

                strokePaint.setColor(withAlpha(ICON_WHITE, sAlpha));
                canvas.save();
                canvas.scale(sScale, sScale);
                canvas.rotate(morphRot);

                canvas.save();
                canvas.translate(-slide, 0f);
                canvas.drawPath(shuffleMain, strokePaint);
                canvas.restore();

                canvas.save();
                canvas.translate(slide, 0f);
                canvas.drawPath(shuffleCrossLeft, strokePaint);
                canvas.drawPath(shuffleCrossRight, strokePaint);
                canvas.restore();

                canvas.restore();
            }

            canvas.restore();
        }
    }
}