package nl.johninnl.soundcloud.lyrics;

import android.animation.Animator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.util.FloatProperty;
import android.util.Property;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.util.WeakHashMap;

/**
 * Smoothly glides PlayerTrackArtworkView's artworkHolder on seek/jump while preserving
 * 1:1 finger tracking during real continuous scrubbing, exact logical values in ProgressAnimator,
 * and playback-speed-scaled durations in ProgressController.
 */
@SuppressWarnings("unused")
public final class ArtworkSmoothHelper {

    private static final long PAUSED_GLIDE_MS = 380L;
    private static final long PLAYING_GLIDE_MS = 400L;
    private static final long SCRUB_RAPID_MS = 85L;
    private static final float MIN_GLIDE_PX = 10f;

    private static final class CallState {
        long lastMs;
        float lastTarget;
        int rapidDragCount;
        ValueAnimator pausedGlide;
        float pausedTarget;
    }

    private static final class SmoothPanState {
        final float oldX;
        float delta;
        long startMs;
        boolean initialized;
        boolean done;

        SmoothPanState(float oldX) {
            this.oldX = oldX;
        }
    }

    private static final WeakHashMap<View, CallState> CALL_STATES = new WeakHashMap<>();
    private static final WeakHashMap<View, SmoothPanState> ACTIVE_PANS = new WeakHashMap<>();
    private static final DecelerateInterpolator EASE_OUT = new DecelerateInterpolator(2.2f);

    private static final Property<View, Float> SMOOTH_TX =
            new FloatProperty<View>("smoothTranslationX") {
                @Override
                public Float get(View v) {
                    return v.getTranslationX();
                }

                @Override
                public void setValue(View v, float logicalX) {
                    SmoothPanState st = ACTIVE_PANS.get(v);
                    if (st == null || st.done) {
                        v.setTranslationX(logicalX);
                        return;
                    }
                    long now = SystemClock.uptimeMillis();
                    if (!st.initialized) {
                        st.initialized = true;
                        float d = st.oldX - logicalX;
                        float maxAllowed = Math.max(1200f, v.getWidth() * 2.0f);
                        if (Math.abs(d) < MIN_GLIDE_PX || Math.abs(d) > maxAllowed) {
                            st.done = true;
                            ACTIVE_PANS.remove(v);
                            v.setTranslationX(logicalX);
                            return;
                        }
                        st.delta = d;
                        st.startMs = now;
                        v.setTranslationX(logicalX + d);
                        return;
                    }
                    long elapsed = now - st.startMs;
                    if (elapsed >= PLAYING_GLIDE_MS) {
                        st.done = true;
                        ACTIVE_PANS.remove(v);
                        v.setTranslationX(logicalX);
                        return;
                    }
                    float t = Math.max(0f, elapsed / (float) PLAYING_GLIDE_MS);
                    float inv = 1f - t;
                    float ease = inv * inv * inv; // cubic ease-out: 1 -> 0
                    v.setTranslationX(logicalX + st.delta * ease);
                }
            };

    private ArtworkSmoothHelper() {}

    /** Replaces TranslateXHelper.c(View, float) -> View.setTranslationX(float). */
    public static void setTranslationX(View view, float targetX) {
        if (view == null) return;
        CallState cs = CALL_STATES.get(view);
        if (cs == null) {
            cs = new CallState();
            CALL_STATES.put(view, cs);
        }

        long now = SystemClock.uptimeMillis();
        long dt = cs.lastMs > 0L ? (now - cs.lastMs) : Long.MAX_VALUE;
        float stepDelta = cs.lastMs > 0L ? Math.abs(targetX - cs.lastTarget) : 0f;
        cs.lastMs = now;
        cs.lastTarget = targetX;

        // If a glide is already heading to this exact target, let it finish!
        if (cs.pausedGlide != null && cs.pausedGlide.isRunning()
                && Math.abs(targetX - cs.pausedTarget) < 2f) {
            return;
        }

        float density = view.getResources().getDisplayMetrics().density;
        if (dt < SCRUB_RAPID_MS && stepDelta > 0.5f && stepDelta < 34f * density) {
            cs.rapidDragCount++;
        } else if (dt >= SCRUB_RAPID_MS || stepDelta >= 34f * density) {
            cs.rapidDragCount = 0;
        }

        // Only snap 1:1 after genuine consecutive drag frames (never on a tap's duplicate call)
        if (cs.rapidDragCount >= 2) {
            cancelPausedGlide(cs);
            view.setTranslationX(targetX);
            return;
        }

        float curX = view.getTranslationX();
        float delta = Math.abs(targetX - curX);
        if (delta < MIN_GLIDE_PX || view.getWidth() <= 0) {
            cancelPausedGlide(cs);
            view.setTranslationX(targetX);
            return;
        }

        cancelPausedGlide(cs);
        cs.pausedTarget = targetX;
        final CallState stateRef = cs;
        ValueAnimator va = ValueAnimator.ofFloat(curX, targetX);
        va.setDuration(PAUSED_GLIDE_MS);
        va.setInterpolator(EASE_OUT);
        va.addUpdateListener(a -> {
            Object val = a.getAnimatedValue();
            if (val instanceof Float) {
                view.setTranslationX((Float) val);
            }
        });
        va.addListener(new Animator.AnimatorListener() {
            @Override public void onAnimationStart(Animator animation) {}
            @Override public void onAnimationRepeat(Animator animation) {}
            @Override public void onAnimationCancel(Animator animation) {
                if (stateRef.pausedGlide == va) stateRef.pausedGlide = null;
            }
            @Override public void onAnimationEnd(Animator animation) {
                if (stateRef.pausedGlide == va) stateRef.pausedGlide = null;
            }
        });
        cs.pausedGlide = va;
        va.start();
    }

    /** Called right before returning ObjectAnimator from TranslateXAnimator.a(float, float). */
    public static void attachSmoothPan(ObjectAnimator anim) {
        if (anim == null) return;
        Object target = anim.getTarget();
        if (!(target instanceof View)) return;
        final View view = (View) target;
        CallState cs = CALL_STATES.get(view);
        if (cs != null) cancelPausedGlide(cs);
        if (view.getWidth() <= 0) return;

        final SmoothPanState state = new SmoothPanState(view.getTranslationX());
        ACTIVE_PANS.put(view, state);
        anim.setProperty(SMOOTH_TX);
        anim.addListener(new Animator.AnimatorListener() {
            @Override public void onAnimationStart(Animator animation) {}
            @Override public void onAnimationRepeat(Animator animation) {}
            @Override public void onAnimationCancel(Animator animation) {
                if (ACTIVE_PANS.get(view) == state) ACTIVE_PANS.remove(view);
            }
            @Override public void onAnimationEnd(Animator animation) {
                if (ACTIVE_PANS.get(view) == state) ACTIVE_PANS.remove(view);
            }
        });
    }

    /** Replaces ObjectAnimator.setDuration(long) in ProgressController.f(JJJ)V for speed sync. */
    public static ObjectAnimator setScaledDuration(ObjectAnimator anim, long remainingMs) {
        float sp = LyricsBridge.getPlaybackSpeed();
        long clamped = Math.max(0L, remainingMs);
        long scaled = (sp > 0.1f && sp < 4.0f && Math.abs(sp - 1.0f) > 0.01f)
                ? Math.max(0L, Math.round(clamped / sp))
                : clamped;
        return anim.setDuration(scaled);
    }

    private static void cancelPausedGlide(CallState cs) {
        if (cs.pausedGlide != null) {
            ValueAnimator prev = cs.pausedGlide;
            cs.pausedGlide = null;
            prev.cancel();
        }
    }
}