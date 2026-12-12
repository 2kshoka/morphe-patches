package nl.johninnl.soundcloud;

import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;

/**
 * Real-time Mel-spectrum & bass analyzer adapted from AudioVisualizer's RealtimeAnalyzer.
 * Hardcoded parameters: numBars=40, sensitivity=1.1, preemphasis=0.85, tiltMax=10.0.
 */
@SuppressWarnings("unused")
public final class RealtimeAudioAnalyzer {

    // Hardcoded AudioVisualizer config
    public static final int NUM_BARS = 40;
    private static final float SENSITIVITY = 1.1f;
    private static final float PREEMPHASIS = 0.85f;
    private static final float TILT_MAX = 10.0f;

    private static final int ENCODING_PCM_16BIT = 2;
    private static final int ENCODING_PCM_FLOAT = 4;
    private static final int N_FFT = 2048;
    private static final double TARGET_SR = 22050.0;
    private static final float HEADROOM = 1.8f;
    private static final float MIN_DB = -30.0f;
    private static final float RUNNING_MAX_FLOOR = 3.0f;
    private static final double RUNNING_MAX_FALL_DB_PER_SEC = 0.6;
    private static final double SMOOTH_TAU_SEC = 0.045;
    private static final double BASS_TAU_SEC = 0.015;

    private static final int RING_SIZE = 0x40000; // 262,144 mono samples
    private static final int RING_MASK = RING_SIZE - 1;
    private static final int STATE_READY = 3;

    private static final float[] HANN_WINDOW = new float[N_FFT];
    private static final float[] RING = new float[RING_SIZE];
    private static final Object RING_LOCK = new Object();

    // Audio-thread scratch (only accessed inside RING_LOCK)
    private static short[] shortScratch = new short[4096];
    private static float[] floatScratch = new float[4096];

    // Ring & sync state (guarded by RING_LOCK)
    private static Object currentSink;
    private static int sampleRate = 48000;
    private static int channels = 2;
    private static int encoding = ENCODING_PCM_16BIT;
    private static long written;
    private static long segmentStart;
    private static long baseMs = -1L;
    private static long lastFeedElapsedMs;

    // Playback timing anchors (volatile for lock-free UI checks)
    private static volatile boolean playing;
    private static volatile long anchorPosMs = -1L;
    private static volatile long anchorElapsedMs;

    // UI-thread FFT & smoothing state (only accessed from UI draw thread)
    private static final float[] UI_RE = new float[N_FFT];
    private static final float[] UI_IM = new float[N_FFT];
    private static final float[] UI_RAW_BANDS = new float[NUM_BARS];
    private static final float[] UI_SMOOTHED = new float[NUM_BARS];
    private static float runningMax = RUNNING_MAX_FLOOR;
    private static float bassLevel = 0f;
    private static long lastAnalyzeNanos;

    // Cached Mel filterbank
    private static int fbSampleRate;
    private static int step = 1;
    private static float[][] melFb;
    private static int[] fLeft;
    private static int[] fRight;
    private static final float[] TILT = new float[NUM_BARS];

    static {
        for (int i = 0; i < N_FFT; i++) {
            HANN_WINDOW[i] = (float) (0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (N_FFT - 1))));
        }
        for (int b = 0; b < NUM_BARS; b++) {
            float frac = NUM_BARS > 1 ? (float) b / (NUM_BARS - 1) : 1f;
            TILT[b] = (float) Math.pow(10.0, (TILT_MAX / 10.0) * frac);
        }
    }

    private RealtimeAudioAnalyzer() {
    }

    // ---- Hooks from ExoPlayer / LocalPlayback ----

    public static void onPlayerStateChanged(boolean playWhenReady, int playbackState) {
        boolean nowPlaying = playWhenReady && playbackState == STATE_READY;
        if (nowPlaying != playing) {
            long now = SystemClock.elapsedRealtime();
            if (anchorPosMs >= 0L && playing) {
                anchorPosMs = anchorPosMs + Math.max(0L, now - anchorElapsedMs);
            }
            anchorElapsedMs = now;
            playing = nowPlaying;
            if (nowPlaying) {
                LiquidGlassTabBar.wakeMiniPlayerVisualizer();
            }
        }
    }

    public static void onProgressMs(long posMs) {
        if (posMs < 0L) return;
        long now = SystemClock.elapsedRealtime();
        long prev = anchorPosMs;
        anchorPosMs = posMs;
        anchorElapsedMs = now;

        // Detect seek or initial sync
        synchronized (RING_LOCK) {
            if (baseMs < 0L && written > segmentStart) {
                setBaseLocked(posMs);
            } else if (prev >= 0L && Math.abs(posMs - prev) > 750L && written > segmentStart) {
                setBaseLocked(posMs);
            }
        }
    }

    // ---- Hooks from AudioTapProcessor ----

    public static void onFlush(Object sink, int sr, int ch, int enc) {
        synchronized (RING_LOCK) {
            if (sink != currentSink) {
                currentSink = sink;
                resetRingLocked();
            }
            if (sr > 0) sampleRate = sr;
            if (ch > 0) channels = ch;
            encoding = enc;
            segmentStart = written;
            baseMs = -1L;
        }
    }

    public static void onReset(Object sink) {
        synchronized (RING_LOCK) {
            if (sink == currentSink) {
                currentSink = null;
                resetRingLocked();
            }
        }
    }

    public static void feed(Object sink, ByteBuffer dup, int sr, int ch, int enc) {
        if (dup == null || !dup.hasRemaining()) return;
        ByteOrder order = dup.order();
        if (order == null) dup.order(ByteOrder.nativeOrder());

        synchronized (RING_LOCK) {
            if (sink != currentSink) {
                currentSink = sink;
                resetRingLocked();
                if (sr > 0) sampleRate = sr;
                if (ch > 0) channels = ch;
                encoding = enc;
                segmentStart = written;
            }
            int chCount = Math.max(1, channels);
            if (encoding == ENCODING_PCM_16BIT) {
                ShortBuffer sb = dup.asShortBuffer();
                int total = sb.remaining();
                if (shortScratch.length < total) shortScratch = new short[total];
                sb.get(shortScratch, 0, total);
                int frames = total / chCount;
                for (int i = 0; i < frames; i++) {
                    int base = i * chCount;
                    float sum = 0f;
                    for (int c = 0; c < chCount; c++) {
                        sum += shortScratch[base + c];
                    }
                    RING[(int) (written & RING_MASK)] = sum / (32768f * chCount);
                    written++;
                }
            } else if (encoding == ENCODING_PCM_FLOAT) {
                FloatBuffer fb = dup.asFloatBuffer();
                int total = fb.remaining();
                if (floatScratch.length < total) floatScratch = new float[total];
                fb.get(floatScratch, 0, total);
                int frames = total / chCount;
                for (int i = 0; i < frames; i++) {
                    int base = i * chCount;
                    float sum = 0f;
                    for (int c = 0; c < chCount; c++) {
                        sum += floatScratch[base + c];
                    }
                    RING[(int) (written & RING_MASK)] = sum / chCount;
                    written++;
                }
            }
            lastFeedElapsedMs = SystemClock.elapsedRealtime();
            if (baseMs < 0L && anchorPosMs >= 0L) {
                long curPos = currentPositionMs();
                if (curPos >= 0L) setBaseLocked(curPos);
            }
        }
    }

    public static boolean isPlaying() {
        return playing;
    }

    public static float getBassLevel() {
        return bassLevel;
    }

    /**
     * Fills {@code outBars} (length 40) with smoothed [0..1] spectral levels synchronized to current playback.
     * Returns true if live audio data was produced. Must be called on the UI thread.
     */
    public static boolean sampleBands(float[] outBars) {
        if (outBars == null || outBars.length < NUM_BARS) return false;
        if (!playing) return false;

        long posMs = currentPositionMs();
        if (posMs < 0L) return false;

        int localSr;
        int localStep;
        long sampleIdx;
        boolean copied = false;

        synchronized (RING_LOCK) {
            if (written <= segmentStart || sampleRate <= 0) return false;
            if (baseMs < 0L) setBaseLocked(posMs);

            localSr = sampleRate;
            localStep = Math.max(1, (int) Math.round(localSr / TARGET_SR));
            sampleIdx = segmentStart + Math.round(((double) (posMs - baseMs) * localSr) / 1000.0);

            // Prevent reading ahead of buffered audio (e.g. slight clock/latency mismatch)
            if (sampleIdx > written) {
                long overshootMs = Math.round(((double) (sampleIdx - written) * 1000.0) / localSr) + 20L;
                baseMs += overshootMs;
                sampleIdx = segmentStart + Math.round(((double) (posMs - baseMs) * localSr) / 1000.0);
            }
            if (sampleIdx < segmentStart || sampleIdx > written) return false;

            long minValid = Math.max(segmentStart, written - RING_SIZE);
            if (sampleIdx < minValid) return false;

            long halfSpan = ((long) localStep * N_FFT) / 2L;
            long startSample = sampleIdx - halfSpan;

            float prev = 0f;
            for (int i = 0; i < N_FFT; i++) {
                long idx = startSample + (long) i * localStep;
                float s = (idx >= minValid && idx < written) ? RING[(int) (idx & RING_MASK)] : 0f;
                float emphasized = s - PREEMPHASIS * prev;
                prev = s;
                UI_RE[i] = emphasized * HANN_WINDOW[i];
                UI_IM[i] = 0f;
            }
            copied = true;
        }

        if (!copied) return false;

        ensureFilterbank(localSr, localStep);
        fft(UI_RE, UI_IM);

        float frameMax = 1e-10f;
        for (int b = 0; b < NUM_BARS; b++) {
            float[] weights = melFb[b];
            int left = fLeft[b];
            int right = fRight[b];
            float sum = 0f;
            for (int k = left; k < right; k++) {
                float w = weights[k];
                if (w > 0f) {
                    float mag2 = UI_RE[k] * UI_RE[k] + UI_IM[k] * UI_IM[k];
                    sum += mag2 * w;
                }
            }
            sum *= TILT[b];
            if (sum > frameMax) frameMax = sum;
            UI_RAW_BANDS[b] = sum;
        }

        long nowNanos = System.nanoTime();
        double dtSec = lastAnalyzeNanos == 0L ? 0.016 : Math.min(1.0, Math.max(0.0, (nowNanos - lastAnalyzeNanos) / 1e9));
        lastAnalyzeNanos = nowNanos;

        float decay = (float) Math.pow(10.0, (-RUNNING_MAX_FALL_DB_PER_SEC * dtSec) / 10.0);
        runningMax = Math.max(RUNNING_MAX_FLOOR, Math.max(frameMax, runningMax * decay));

        int bassBins = Math.max(1, Math.min(NUM_BARS, Math.max(2, NUM_BARS / 6)));
        float bassSum = 0f;
        float denom = runningMax * HEADROOM;

        for (int b = 0; b < NUM_BARS; b++) {
            float db = (float) (10.0 * Math.log10(Math.max(1e-12, UI_RAW_BANDS[b] / denom)));
            float norm = (db - MIN_DB) / 30.0f;
            if (norm < 0f) norm = 0f;
            else if (norm > 1f) norm = 1f;

            if (b < bassBins) bassSum += norm;

            float scaled = norm * SENSITIVITY;
            if (scaled > 1f) scaled = 1f;
            UI_RAW_BANDS[b] = scaled;
        }

        float rawBass = bassSum / bassBins;
        if (dtSec > 0.25) {
            bassLevel = rawBass;
            System.arraycopy(UI_RAW_BANDS, 0, UI_SMOOTHED, 0, NUM_BARS);
        } else {
            float bassAlpha = (float) (1.0 - Math.exp(-dtSec / BASS_TAU_SEC));
            bassLevel += (rawBass - bassLevel) * bassAlpha;

            float smoothAlpha = (float) (1.0 - Math.exp(-dtSec / SMOOTH_TAU_SEC));
            for (int b = 0; b < NUM_BARS; b++) {
                UI_SMOOTHED[b] += (UI_RAW_BANDS[b] - UI_SMOOTHED[b]) * smoothAlpha;
            }
        }

        System.arraycopy(UI_SMOOTHED, 0, outBars, 0, NUM_BARS);
        return true;
    }

    private static long currentPositionMs() {
        long base = anchorPosMs;
        if (base < 0L) return -1L;
        if (!playing) return base;
        return base + Math.max(0L, SystemClock.elapsedRealtime() - anchorElapsedMs);
    }

    private static void setBaseLocked(long posMs) {
        long latencySamples = Math.round(sampleRate * 0.18);
        long buffered = Math.max(0L, (written - segmentStart) - latencySamples);
        long bufferedMs = Math.round((buffered * 1000.0) / Math.max(1, sampleRate));
        baseMs = posMs - bufferedMs;
    }

    private static void resetRingLocked() {
        written = 0L;
        segmentStart = 0L;
        baseMs = -1L;
        lastFeedElapsedMs = 0L;
        runningMax = RUNNING_MAX_FLOOR;
        bassLevel = 0f;
        Arrays.fill(UI_SMOOTHED, 0f);
    }

    private static void ensureFilterbank(int sr, int newStep) {
        if (fbSampleRate == sr && step == newStep && melFb != null) return;
        fbSampleRate = sr;
        step = newStep;
        double effSr = (double) sr / step;
        double fMax = effSr * 0.5;
        double melLow = hzToMel(0.0);
        double melHigh = hzToMel(fMax);

        int nPoints = NUM_BARS + 2;
        double[] hz = new double[nPoints];
        int[] bins = new int[nPoints];
        for (int i = 0; i < nPoints; i++) {
            double m = melLow + i * (melHigh - melLow) / (NUM_BARS + 1);
            hz[i] = melToHz(m);
            bins[i] = (int) Math.floor((N_FFT + 1) * hz[i] / effSr);
        }

        int nBins = N_FFT / 2 + 1;
        melFb = new float[NUM_BARS][nBins];
        fLeft = new int[NUM_BARS];
        fRight = new int[NUM_BARS];

        for (int m = 1; m <= NUM_BARS; m++) {
            int idx = m - 1;
            int left = bins[m - 1];
            int center = bins[m];
            int right = Math.min(bins[m + 1], nBins);
            fLeft[idx] = left;
            fRight[idx] = right;

            double norm = 2.0 / Math.max(1e-9, hz[m + 1] - hz[m - 1]);
            for (int k = left; k < center && k < nBins; k++) {
                if (center != left) {
                    melFb[idx][k] = (float) (((double) (k - left) / (center - left)) * norm);
                }
            }
            for (int k = center; k < right; k++) {
                if (bins[m + 1] != center) {
                    melFb[idx][k] = (float) (((double) (bins[m + 1] - k) / (bins[m + 1] - center)) * norm);
                }
            }
        }
    }

    private static double hzToMel(double f) {
        if (f >= 1000.0) {
            double logStep = Math.log(6.4) / 27.0;
            return 15.0 + Math.log(f / 1000.0) / logStep;
        }
        return f / 66.66666666666667;
    }

    private static double melToHz(double m) {
        if (m >= 15.0) {
            double logStep = Math.log(6.4) / 27.0;
            return 1000.0 * Math.exp((m - 15.0) * logStep);
        }
        return m * 66.66666666666667;
    }

    private static void fft(float[] re, float[] im) {
        int n = re.length;
        int j = 0;
        for (int i = 1; i < n; i++) {
            int bit = n >> 1;
            while (j >= bit) {
                j -= bit;
                bit >>= 1;
            }
            j += bit;
            if (i < j) {
                float tr = re[i];
                float ti = im[i];
                re[i] = re[j];
                im[i] = im[j];
                re[j] = tr;
                im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            int half = len >> 1;
            double ang = -2.0 * Math.PI / len;
            float wStepR = (float) Math.cos(ang);
            float wStepI = (float) Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                float wR = 1f;
                float wI = 0f;
                for (int k = 0; k < half; k++) {
                    int even = i + k;
                    int odd = even + half;
                    float oR = re[odd] * wR - im[odd] * wI;
                    float oI = re[odd] * wI + im[odd] * wR;
                    re[odd] = re[even] - oR;
                    im[odd] = im[even] - oI;
                    re[even] += oR;
                    im[even] += oI;
                    float nextWR = wR * wStepR - wI * wStepI;
                    wI = wR * wStepI + wI * wStepR;
                    wR = nextWR;
                }
            }
        }
    }
}