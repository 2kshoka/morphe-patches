package nl.johninnl.soundcloud.lyrics;

import android.animation.Animator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.os.SystemClock;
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

    /** Called right before returning ObjectAnimator from TranslateXAnimator.a(float, float). */
    public static void attachSmoothPan(ObjectAnimator anim) {
        if (anim == null) return;
        Object target = anim.getTarget();
        if (!(target instanceof View)) return;
        final View view = (View) target;
        cancelPausedGlide(view);

        final float oldX = view.getTranslationX();
        if (view.getWidth() <= 0) return;

        final boolean[] initialized = {false};
        final boolean[] done = {false};
        final float[] offsetDelta = {0f};
        final long[] startMs = {0L};

        anim.addUpdateListener(a -> {
            if (done[0]) return;
            Object raw = a.getAnimatedValue();
            if (!(raw instanceof Float)) {
                done[0] = true;
                return;
            }
            float logicalX = (Float) raw;
            long now = SystemClock.uptimeMillis();
            if (!initialized[0]) {
                initialized[0] = true;
                float d = oldX - logicalX;
                if (Math.abs(d) < MIN_GLIDE_PX) {
                    done[0] = true;
                    return;
                }
                offsetDelta[0] = d;
                startMs[0] = now;
                view.setTranslationX(logicalX + d);
                return;
            }
            long elapsed = now - startMs[0];
            if (elapsed >= PLAYING_GLIDE_MS) {
                done[0] = true;
                return;
            }
            float t = elapsed / (float) PLAYING_GLIDE_MS;
            float inv = 1f - t;
            float ease = inv * inv * inv; // cubic ease-out: 1 -> 0
            view.setTranslationX(logicalX + offsetDelta[0] * ease);
        });
    }

    private static void cancelPausedGlide(View view) {
        ValueAnimator prev = PAUSED_GLIDES.remove(view);
        if (prev != null) {
            prev.cancel();
        }
    }
}
