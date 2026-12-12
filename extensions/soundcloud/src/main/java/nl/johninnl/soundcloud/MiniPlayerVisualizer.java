package nl.johninnl.soundcloud;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Renders the real-time filled-wave visualizer inside Liquid Glass mini-player capsules.
 * Zero per-frame heap allocations during steady playback.
 */
final class MiniPlayerVisualizer {

    private static final int NUM_BARS = RealtimeAudioAnalyzer.NUM_BARS; // 40
    private static final float MAX_HEIGHT_DP = 48.0f;
    private static final float MIN_HEIGHT_DP = 2.0f;
    private static final float PEAK_DROP_SPEED = 0.015f;
    private static final float BLOOM_RADIUS_DP = 8.0f;
    private static final int BLOOM_ALPHA = 120;
    private static final float BEAT_STRENGTH = 0.5f;

    // BeatDetector constants for SRC_BASS (source = 0)
    private static final double BEAT_LAG_TAU_SEC = 0.07;
    private static final double BEAT_AVG_TAU_SEC = 0.6;
    private static final float BEAT_MIN_RISE = 0.035f;
    private static final float BEAT_DEV_RISE = 0.7f;
    private static final long BEAT_MIN_INTERVAL_NANOS = 140_000_000L; // 140ms

    private final float[] bars = new float[NUM_BARS];
    private final float[] peaks = new float[NUM_BARS];
    private final int[] gradColors = new int[3];

    private final Path wavePath = new Path();
    private final Path peakPath = new Path();
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint peakPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pulseRect = new RectF();

    private Shader cachedShader;
    private float shaderLeft;
    private float shaderBottom;
    private float shaderMaxH;
    private int shaderColorHash;

    // Beat detector state
    private boolean beatPrimed;
    private boolean beatArmed;
    private float beatLag;
    private float beatAvg;
    private float beatDev = 0.05f;
    private long lastBeatNanos;
    private float pulse;
    private long lastDrawNanos;

    MiniPlayerVisualizer() {
        wavePaint.setStyle(Paint.Style.FILL);
        peakPaint.setStyle(Paint.Style.STROKE);
        pulsePaint.setStyle(Paint.Style.STROKE);
    }

    /**
     * Draws the visualizer inside the clipped capsule {@code rect}.
     * Returns true if another animation frame is required.
     */
    boolean draw(Canvas canvas, View page, RectF rect, float radius, float density) {
        if (!RealtimeAudioAnalyzer.isEnabled()) return false;
        if (rect.width() <= 0f || rect.height() <= 0f) return false;

        long nowNanos = System.nanoTime();
        float dtSec = lastDrawNanos == 0L
                ? (1f / 60f)
                : Math.min(0.25f, Math.max(0.0001f, (nowNanos - lastDrawNanos) / 1_000_000_000f));
        lastDrawNanos = nowNanos;

        boolean hasAudio = RealtimeAudioAnalyzer.sampleBands(bars);
        boolean activeMotion = hasAudio;

        if (!hasAudio) {
            // Smoothly decay bars to zero when paused / stopped
            float decay = (float) Math.exp(-dtSec / 0.08);
            for (int i = 0; i < NUM_BARS; i++) {
                bars[i] *= decay;
                if (bars[i] > 0.002f) activeMotion = true;
                else bars[i] = 0f;
            }
            beatPrimed = false;
        } else {
            float bass = RealtimeAudioAnalyzer.getBassLevel();
            if (updateBassBeat(bass, dtSec, nowNanos)) {
                pulse = 1.0f;
            }
        }

        // Decay beat pulse
        pulse *= (float) Math.exp(-dtSec / 0.16);
        if (pulse > 0.01f) activeMotion = true;
        else pulse = 0f;

        // Update peak-hold envelope
        float drop = PEAK_DROP_SPEED * dtSec * 60.0f;
        boolean hasPeaks = false;
        for (int i = 0; i < NUM_BARS; i++) {
            float clamped = Math.max(0f, Math.min(1f, bars[i]));
            bars[i] = clamped;
            peaks[i] = Math.max(0f, Math.max(clamped, peaks[i] - drop));
            if (peaks[i] > 0.002f) hasPeaks = true;
        }
        if (hasPeaks) activeMotion = true;

        WidgetPaletteExtractor.PaletteColors palette = CoverPaletteTracker.resolveForPage(page);
        if (CoverPaletteTracker.isFading()) activeMotion = true;

        // Nothing visible -> skip draw work
        if (!hasAudio && !hasPeaks && pulse <= 0.01f) {
            return RealtimeAudioAnalyzer.isPlaying();
        }

        float maxHPx = Math.min(rect.height(), MAX_HEIGHT_DP * density);
        float minHPx = Math.min(maxHPx, MIN_HEIGHT_DP * density);
        float spanHPx = Math.max(0f, maxHPx - minHPx);
        float baseY = rect.bottom;

        // Vertical gradient by volume ("по громкости") using cover colors
        updateGradientShader(rect, maxHPx, palette);
        wavePaint.setShader(cachedShader);

        // Colored bloom ("цвет полос", radius=8.0dp scaled subtly by pulse, alpha=120)
        float glowR = (BLOOM_RADIUS_DP * (1.0f + 0.8f * pulse * BEAT_STRENGTH)) * density;
        int bloomColor = WidgetPaletteExtractor.withAlpha(palette.primaryAccent, BLOOM_ALPHA);
        wavePaint.setShadowLayer(glowR, 0f, 0f, bloomColor);

        // Build quadratic Bezier paths for filled wave & peak-hold envelope
        buildWavePaths(rect.left, rect.width(), baseY, minHPx, spanHPx);

        // 1. Filled wave
        canvas.drawPath(wavePath, wavePaint);

        // 2. Peak-hold glowing envelope above wave
        if (hasPeaks) {
            peakPaint.setStrokeWidth(Math.max(1f, 1.3f * density));
            int peakColor = WidgetPaletteExtractor.withAlpha(palette.likedTint, 185);
            peakPaint.setColor(peakColor);
            peakPaint.setShadowLayer(glowR * 0.6f, 0f, 0f,
                    WidgetPaletteExtractor.withAlpha(palette.primaryAccent, 100));
            canvas.drawPath(peakPath, peakPaint);
        }

        // 3. Bass beat pulse around the inside of the glass capsule
        if (pulse > 0.01f) {
            float p = Math.min(1f, pulse * BEAT_STRENGTH);
            int pAlpha = Math.round(p * 255f);
            int pColor = WidgetPaletteExtractor.withAlpha(palette.primaryAccent, pAlpha);
            float strokeW = (1.5f + 1.5f * p) * density;
            pulsePaint.setStrokeWidth(strokeW);
            pulsePaint.setColor(pColor);
            pulsePaint.setShadowLayer(10f * density * p, 0f, 0f, pColor);
            float inset = strokeW * 0.5f;
            pulseRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset);
            float r = Math.max(0f, radius - inset);
            canvas.drawRoundRect(pulseRect, r, r, pulsePaint);
        }

        return activeMotion || RealtimeAudioAnalyzer.isPlaying();
    }

    private void updateGradientShader(RectF rect, float maxHPx, WidgetPaletteExtractor.PaletteColors pal) {
        int hash = pal.cacheHash();
        if (cachedShader == null
                || shaderColorHash != hash
                || shaderLeft != rect.left
                || shaderBottom != rect.bottom
                || shaderMaxH != maxHPx) {
            gradColors[0] = WidgetPaletteExtractor.withAlpha(pal.secondaryAccent, 190);
            gradColors[1] = WidgetPaletteExtractor.withAlpha(pal.primaryAccent, 225);
            gradColors[2] = WidgetPaletteExtractor.withAlpha(pal.likedTint, 245);
            float cx = rect.centerX();
            cachedShader = new LinearGradient(
                    cx, rect.bottom, cx, rect.bottom - maxHPx,
                    gradColors, null, Shader.TileMode.CLAMP);
            shaderColorHash = hash;
            shaderLeft = rect.left;
            shaderBottom = rect.bottom;
            shaderMaxH = maxHPx;
        }
    }

    private void buildWavePaths(float left, float width, float baseY, float minHPx, float spanHPx) {
        wavePath.reset();
        peakPath.reset();

        float stepX = width / NUM_BARS;
        float halfStep = stepX * 0.5f;

        float prevX = 0f;
        float prevY = baseY;
        float prevPeakY = baseY;
        float firstX = 0f;
        float lastX = left + width;

        for (int i = 0; i < NUM_BARS; i++) {
            float x = left + i * stepX + halfStep;
            float y = baseY - (minHPx + bars[i] * spanHPx);
            float py = baseY - (minHPx + peaks[i] * spanHPx);

            if (i == 0) {
                firstX = x;
                wavePath.moveTo(left, baseY);
                wavePath.lineTo(x, y);
                peakPath.moveTo(x, py);
            } else {
                wavePath.quadTo(prevX, prevY, (prevX + x) * 0.5f, (prevY + y) * 0.5f);
                peakPath.quadTo(prevX, prevPeakY, (prevX + x) * 0.5f, (prevPeakY + py) * 0.5f);
                if (i == NUM_BARS - 1) {
                    wavePath.lineTo(x, y);
                    peakPath.lineTo(x, py);
                }
            }
            prevX = x;
            prevY = y;
            prevPeakY = py;
        }

        wavePath.lineTo(lastX, baseY);
        wavePath.lineTo(firstX, baseY);
        wavePath.close();
    }

    private boolean updateBassBeat(float level, float dtSec, long nowNanos) {
        if (!beatPrimed) {
            beatLag = level;
            beatAvg = level;
            beatDev = 0.05f;
            beatPrimed = true;
            beatArmed = false;
            lastBeatNanos = nowNanos;
            return false;
        }
        float thresh = Math.max(BEAT_MIN_RISE, BEAT_DEV_RISE * beatDev);
        float rise = level - beatLag;
        boolean triggered = false;
        if (beatArmed && rise > thresh && level > beatAvg && (nowNanos - lastBeatNanos) > BEAT_MIN_INTERVAL_NANOS) {
            beatArmed = false;
            lastBeatNanos = nowNanos;
            triggered = true;
        } else if (!beatArmed && rise < thresh * 0.5f) {
            beatArmed = true;
        }
        float avgAlpha = (float) (1.0 - Math.exp(-dtSec / BEAT_AVG_TAU_SEC));
        float lagAlpha = (float) (1.0 - Math.exp(-dtSec / BEAT_LAG_TAU_SEC));
        beatLag += (level - beatLag) * lagAlpha;
        beatAvg += (level - beatAvg) * avgAlpha;
        beatDev += (Math.abs(level - beatAvg) - beatDev) * avgAlpha;
        return triggered;
    }
}
