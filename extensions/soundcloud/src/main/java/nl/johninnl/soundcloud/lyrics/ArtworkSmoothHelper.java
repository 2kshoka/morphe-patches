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
 * 1:1 finger tracking during rapid waveform scrubbing and exact logical values in ProgressAnimator.
 */
@SuppressWarnings("unused")
public final class ArtworkSmoothHelper {

    private static final long PAUSED_GLIDE_MS = 380L;
    private static final long PLAYING_GLIDE_MS = 400L;
    private static final long SCRUB_RAPID_MS = 85L;
    private static final float MIN_GLIDE_PX = 6f;

    private static final WeakHashMap<View, ValueAnimator> PAUSED_GLIDES = new WeakHashMap<>();
    private static final WeakHashMap<View, Long> LAST_CALL_MS = new WeakHashMap<>();
    private static final WeakHashMap<View, Float> LAST_TARGET_X = new WeakHashMap<>();
    private static final DecelerateInterpolator EASE_OUT = new DecelerateInterpolator(2.2f);

    private ArtworkSmoothHelper() {}

    /** Replaces TranslateXHelper.c(View, float) -> View.setTranslationX(float). */
    public static void setTranslationX(View view, float targetX) {
        if (view == null) return;
        long now = SystemClock.uptimeMillis();
        Long prevMsObj = LAST_CALL_MS.get(view);
        Float prevTargetObj = LAST_TARGET_X.get(view);
        long prevMs = prevMsObj != null ? prevMsObj : 0L;
        float prevTarget = prevTargetObj != null ? prevTargetObj : targetX;
        LAST_CALL_MS.put(view, now);
        LAST_TARGET_X.put(view, targetX);

        float density = view.getResources().getDisplayMetrics().density;
        float curX = view.getTranslationX();
        float delta = Math.abs(targetX - curX);
        float stepDelta = Math.abs(targetX - prevTarget);

        // Rapid continuous scrubbing: follow finger 1:1 with zero lag
        if (prevMs > 0L && (now - prevMs) < SCRUB_RAPID_MS && stepDelta < 34f * density) {
            cancelPausedGlide(view);
            view.setTranslationX(targetX);
            return;
        }

        if (delta < MIN_GLIDE_PX || view.getWidth() <= 0) {
            cancelPausedGlide(view);
            view.setTranslationX(targetX);
            return;
        }

        cancelPausedGlide(view);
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
                if (PAUSED_GLIDES.get(view) == va) PAUSED_GLIDES.remove(view);
            }
            @Override public void onAnimationEnd(Animator animation) {
                if (PAUSED_GLIDES.get(view) == va) PAUSED_GLIDES.remove(view);
            }
        });
        PAUSED_GLIDES.put(view, va);
        va.start();
    }

    private static final class SmoothPanState {
        float oldX;
        float delta;
        long startMs;
        boolean initialized;
        boolean done;

        SmoothPanState(float oldX) {
            this.oldX = oldX;
        }
    }

    private static final WeakHashMap<View, SmoothPanState> ACTIVE_PANS = new WeakHashMap<>();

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
                        // Skip tiny drift and huge cross-track resets
                        if (Math.abs(d) < MIN_GLIDE_PX || Math.abs(d) > v.getWidth() * 1.25f) {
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

    /** Called right before returning ObjectAnimator from TranslateXAnimator.a(float, float). */
    public static void attachSmoothPan(ObjectAnimator anim) {
        if (anim == null) return;
        Object target = anim.getTarget();
        if (!(target instanceof View)) return;
        final View view = (View) target;
        cancelPausedGlide(view);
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

    private static void cancelPausedGlide(View view) {
        ValueAnimator prev = PAUSED_GLIDES.remove(view);
        if (prev != null) {
            prev.cancel();
        }
    }
}
