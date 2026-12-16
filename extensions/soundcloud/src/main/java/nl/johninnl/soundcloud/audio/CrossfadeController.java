package nl.johninnl.soundcloud.audio;

import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/**
 * True overlapping Dual-ExoPlayer Crossfade controller.
 *
 * When a track approaches (duration - crossfadeSeconds * speed), it spawns a fresh
 * ExoPlayer via BaseExoPlayer.k(), moves the finishing track's ExoPlayer into a
 * fading-out deck (cos(t * pi/2) per-sample DSP + volume ramp), swaps BaseExoPlayer.m()
 * to the new ExoPlayer, and emits STATE_ENDED so SoundCloud immediately transitions
 * UI/Queue/Metadata to the next track while both tracks overlap and blend smoothly.
 */
public final class CrossfadeController {

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final WeakHashMap<Object, Object> PLAYER_OVERRIDES = new WeakHashMap<>();

    private static WeakReference<Object> activeBaseExoRef = new WeakReference<>(null);
    private static WeakReference<Object> activeItemRef = new WeakReference<>(null);
    private static String currentUrn;
    private static boolean isPlaying;
    private static boolean triggeredForCurrentItem;

    // Currently fading-out overlapping player (Track A)
    private static Object fadingOutExo;
    private static AudioDspProcessor fadingOutDsp;
    private static Runnable fadingOutTimer;
    private static long fadingStartMs;
    private static long fadingDurationMs;

    // Pending fade-in for incoming Track B
    private static volatile boolean pendingFadeIn;
    private static volatile long pendingFadeInMs;
    private static volatile AudioDspProcessor activeDsp;

    private static final Runnable MONITOR_TASK = CrossfadeController::checkTrigger;

    private CrossfadeController() {
    }

    public static Object getExoPlayerOverride(Object baseExoPlayer) {
        if (baseExoPlayer == null) return null;
        synchronized (LOCK) {
            return PLAYER_OVERRIDES.get(baseExoPlayer);
        }
    }

    public static void onPlay(Object baseExoPlayer, Object playbackItem) {
        MAIN.removeCallbacks(MONITOR_TASK);
        String urn = PlaybackBridge.extractItemUrn(playbackItem);
        synchronized (LOCK) {
            activeBaseExoRef = new WeakReference<>(baseExoPlayer);
            activeItemRef = new WeakReference<>(playbackItem);
            currentUrn = urn;
            triggeredForCurrentItem = false;
            isPlaying = true;
        }
        scheduleMonitor(180L);
    }

    public static void onAfterPlay(Object baseExoPlayer) {
        if (pendingFadeIn) {
            pendingFadeIn = false;
            AudioDspProcessor dsp = activeDsp;
            if (dsp != null && pendingFadeInMs > 0L) {
                dsp.configureFadeIn(pendingFadeInMs);
            }
        }
    }

    public static void onStateChanged(Object baseExoPlayer, boolean playWhenReady, int state) {
        synchronized (LOCK) {
            if (activeBaseExoRef.get() == baseExoPlayer || activeBaseExoRef.get() == null) {
                activeBaseExoRef = new WeakReference<>(baseExoPlayer);
                isPlaying = playWhenReady && state == 3; // Player.STATE_READY == 3
            }
        }
        if (playWhenReady && state == 3) {
            scheduleMonitor(120L);
        } else {
            MAIN.removeCallbacks(MONITOR_TASK);
            if (state == 4 || state == 1) {
                cancelFadingOutFast(100L);
            }
        }
    }

    public static void onProgress(long posMs, long durMs) {
        if (isPlaying) {
            checkAt(posMs, durMs);
        }
    }

    public static void onSeek() {
        cancelFadingOutFast(80L);
        synchronized (LOCK) {
            triggeredForCurrentItem = false;
        }
        scheduleMonitor(220L);
    }

    public static void onPause() {
        synchronized (LOCK) {
            isPlaying = false;
        }
        MAIN.removeCallbacks(MONITOR_TASK);
        cancelFadingOutFast(120L);
    }

    public static void onResume() {
        synchronized (LOCK) {
            isPlaying = true;
        }
        scheduleMonitor(120L);
    }

    public static void onStop(Object baseExoPlayer) {
        synchronized (LOCK) {
            if (activeBaseExoRef.get() == baseExoPlayer) {
                isPlaying = false;
            }
        }
        MAIN.removeCallbacks(MONITOR_TASK);
        // Do NOT cancel fadingOutExo if we just initiated a crossfade across Hls<->Progressive!
        // StreamPlayer calls stop() on the old BaseExoPlayer, whose m() already points to idle exo2.
    }

    public static void onDestroy(Object baseExoPlayer) {
        MAIN.removeCallbacks(MONITOR_TASK);
        Object override;
        synchronized (LOCK) {
            override = PLAYER_OVERRIDES.remove(baseExoPlayer);
            if (activeBaseExoRef.get() == baseExoPlayer) {
                activeBaseExoRef.clear();
                activeItemRef.clear();
                isPlaying = false;
            }
        }
        if (override != null) {
            try {
                PlaybackBridge.stopAndReleaseExo(override);
            } catch (Throwable ignored) {
            }
        }
        cancelFadingOutFast(0L);
    }

    public static void onSettingsChanged() {
        if (isPlaying) {
            scheduleMonitor(60L);
        }
    }

    public static void bindActiveDsp(AudioDspProcessor dsp) {
        activeDsp = dsp;
    }

    private static void scheduleMonitor(long delayMs) {
        MAIN.removeCallbacks(MONITOR_TASK);
        MAIN.postDelayed(MONITOR_TASK, Math.max(25L, delayMs));
    }

    private static void checkTrigger() {
        Object base;
        synchronized (LOCK) {
            if (!isPlaying || triggeredForCurrentItem) return;
            base = activeBaseExoRef.get();
        }
        if (base == null) return;
        Object exo = PlaybackBridge.getExoPlayerFromBase(base);
        if (exo == null) return;

        long pos = PlaybackBridge.getExoPosition(exo);
        long dur = PlaybackBridge.getExoDuration(exo);
        if (dur <= 0L) {
            Object item = activeItemRef.get();
            if (item != null) dur = PlaybackBridge.extractItemDuration(item);
        }
        checkAt(pos, dur);
    }

    private static void checkAt(long posMs, long durMs) {
        int sec = AudioProfileStore.getActiveSettings().crossfadeSeconds;
        if (sec <= 0) return;

        Object base;
        Object item;
        synchronized (LOCK) {
            if (!isPlaying || triggeredForCurrentItem) return;
            base = activeBaseExoRef.get();
            item = activeItemRef.get();
        }
        if (base == null || item == null || durMs <= 0L) return;

        // Skip ads, snipped preview items with SoundCloud's own fadeOut, and very short tracks
        if (PlaybackBridge.isAdItem(item) || PlaybackBridge.hasItemBuiltInFade(item)) return;

        float speed = Math.max(0.5f, AudioProfileStore.getActiveSettings().speed);
        long fadeMs = sec * 1000L;
        long wallDurationMs = (long) (durMs / speed);
        if (wallDurationMs < Math.max(10_000L, fadeMs + 4_000L)) {
            return;
        }

        long remMediaMs = Math.max(0L, durMs - posMs);
        long remWallMs = (long) (remMediaMs / speed);

        if (remWallMs > fadeMs + 40L) {
            long untilCrossfade = remWallMs - fadeMs;
            // Re-arm closer to exact crossfade point (max interval 1500ms to stay adaptive)
            scheduleMonitor(Math.min(1500L, Math.max(30L, untilCrossfade - 35L)));
            return;
        }

        // Check queue: only trigger early overlap if there IS a next track (and not Repeat-One)
        if (!PlaybackBridge.hasNextInQueue()) {
            return;
        }

        triggerOverlap(base, fadeMs);
    }

    private static void triggerOverlap(final Object base, final long fadeMs) {
        Object oldExo = PlaybackBridge.getExoPlayerFromBase(base);
        if (oldExo == null) return;

        synchronized (LOCK) {
            if (triggeredForCurrentItem) return;
            triggeredForCurrentItem = true;
        }
        MAIN.removeCallbacks(MONITOR_TASK);

        // Clean any leftover previous fading player
        cancelFadingOutFast(0L);

        // Remember current processor (Track A's sink) before constructing exo2
        AudioDspProcessor oldDsp = activeDsp;
        AudioDspProcessor.clearLastCreatedMarker();

        Object newExo = PlaybackBridge.createNewExoPlayer(base);
        AudioDspProcessor newDsp = AudioDspProcessor.takeLastCreated();

        // Check that k() produced a distinct ExoPlayer and distinct AudioSink/DSP
        if (newExo == null || newExo == oldExo || newDsp == null || newDsp == oldDsp) {
            // Safe fallback if factory returned a singleton sink/player
            if (newExo != null && newExo != oldExo) {
                try {
                    PlaybackBridge.stopAndReleaseExo(newExo);
                } catch (Throwable ignored) {
                }
            }
            return;
        }

        // Detach BaseExoPlayer's listener from Track A's ExoPlayer so its later STATE_ENDED won't interfere
        PlaybackBridge.detachBaseListener(base, oldExo);

        // Swap BaseExoPlayer.m() -> newExo (Track B will load onto newExo!)
        synchronized (LOCK) {
            PLAYER_OVERRIDES.put(base, newExo);
            fadingOutExo = oldExo;
            fadingOutDsp = oldDsp;
            fadingStartMs = android.os.SystemClock.uptimeMillis();
            fadingDurationMs = fadeMs;
        }

        activeDsp = newDsp;
        if (oldDsp != null) {
            oldDsp.configureFadeOut(fadeMs);
        }
        pendingFadeIn = true;
        pendingFadeInMs = fadeMs;

        startFadeOutWatchdog(oldExo, fadeMs);

        // Emit STATE_ENDED on BaseExoPlayer -> PlaybackManager advances queue & starts Track B on newExo!
        PlaybackBridge.emitPlaybackEnded(base);
    }

    private static void startFadeOutWatchdog(final Object exoToRelease, final long fadeMs) {
        Runnable task = new Runnable() {
            @Override
            public void run() {
                Object currentFading;
                long elapsed;
                long dur;
                synchronized (LOCK) {
                    currentFading = fadingOutExo;
                    elapsed = android.os.SystemClock.uptimeMillis() - fadingStartMs;
                    dur = fadingDurationMs;
                }
                if (currentFading != exoToRelease) return;

                double t = dur > 0 ? Math.min(1.0, (double) elapsed / dur) : 1.0;
                float vol = (float) Math.cos(t * (Math.PI * 0.5));
                try {
                    PlaybackBridge.setExoVolume(exoToRelease, Math.max(0f, vol));
                } catch (Throwable ignored) {
                }

                if (t >= 1.0) {
                    synchronized (LOCK) {
                        if (fadingOutExo == exoToRelease) {
                            fadingOutExo = null;
                            fadingOutDsp = null;
                            fadingOutTimer = null;
                        }
                    }
                    try {
                        PlaybackBridge.stopAndReleaseExo(exoToRelease);
                    } catch (Throwable ignored) {
                    }
                } else {
                    MAIN.postDelayed(this, 16L);
                }
            }
        };
        synchronized (LOCK) {
            fadingOutTimer = task;
        }
        MAIN.postDelayed(task, 16L);
    }

    private static void cancelFadingOutFast(long fastMs) {
        final Object oldExo;
        final AudioDspProcessor oldDsp;
        final Runnable oldTask;
        synchronized (LOCK) {
            oldExo = fadingOutExo;
            oldDsp = fadingOutDsp;
            oldTask = fadingOutTimer;
            fadingOutExo = null;
            fadingOutDsp = null;
            fadingOutTimer = null;
        }
        if (oldTask != null) {
            MAIN.removeCallbacks(oldTask);
        }
        if (oldExo == null) return;

        if (fastMs <= 0L) {
            try {
                PlaybackBridge.stopAndReleaseExo(oldExo);
            } catch (Throwable ignored) {
            }
            return;
        }

        if (oldDsp != null) {
            oldDsp.configureFadeOut(fastMs);
        }
        MAIN.postDelayed(() -> {
            try {
                PlaybackBridge.stopAndReleaseExo(oldExo);
            } catch (Throwable ignored) {
            }
        }, fastMs + 20L);
    }
}
