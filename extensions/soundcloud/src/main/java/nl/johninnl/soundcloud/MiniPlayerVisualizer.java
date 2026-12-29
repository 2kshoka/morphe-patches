package nl.johninnl.soundcloud;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Renders 6 visualizer shapes, 3 inside-capsule directions (Bottom, Top, mirrored Center),
 * 8 color schemes, animated gradients, colored/white bloom, unified peaks, multi-source
 * beat pulse, global opacity, and idle animations. Zero per-frame heap allocations.
 */
final class MiniPlayerVisualizer {

    private static final float MIN_HEIGHT_DP = 2.0f;
    private static final float SILENCE_THRESHOLD = 0.005f;
    private static final float SILENCE_HOLD_SEC = 0.35f;
    private static final double RISE_ENV_TAU_SEC = 0.095;
    private static final double FALL_ENV_TAU_SEC = 0.150;
    private static final double BAR_RELEASE_TAU_SEC = 0.090;

    // BeatDetector constants for [BASS, KICK, SNARE, HIHAT, ALL]
    private static final double BEAT_AVG_TAU_SEC = 0.6;
    private static final double[] BEAT_LAG_TAU = {0.07, 0.05, 0.07, 0.05, 0.07};
    private static final float[] BEAT_MIN_RISE = {0.035f, 0.09f, 0.15f, 0.035f, 0.06f};
    private static final float[] BEAT_DEV_RISE = {0.7f, 1.0f, 1.0f, 0.7f, 1.0f};
    private static final long BEAT_MIN_INTERVAL_NANOS = 140_000_000L;

    private final float[] rawBars = new float[RealtimeAudioAnalyzer.MAX_BARS];
    private final float[] bars = new float[RealtimeAudioAnalyzer.MAX_BARS];
    private final float[] peaks = new float[RealtimeAudioAnalyzer.MAX_BARS];
    private final float[] idleBuf = new float[RealtimeAudioAnalyzer.MAX_BARS];

    private final float[] gravXY = new float[]{0f, 0f}; // [x: -1..1, y: 0=bottom..1=top]
    private final float[] gravCornerX = new float[4];
    private final float[] gravCornerY = new float[4];
    private final float[] gravCornerD = new float[4];
    private float gravFill = 0.44f;
    private float lastGravNx = 0f;
    private float lastGravNy = 1f;
    private Shader gravUnitShader;
    private int gravUnitShaderHash;
    private boolean gravityWasActive;

    private final int[] pal2 = new int[2];
    private final int[] pal3 = new int[3];
    private final int[] waveColors3 = new int[3];

    private final Path wavePath = new Path();
    private final Path wavePathMirror = new Path();
    private final Path peakPath = new Path();
    private final Path peakPathMirror = new Path();
    private final Path clipPath = new Path();

    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint peakPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pulseRect = new RectF();
    private final RectF barRect = new RectF();
    private final Matrix gradMatrix = new Matrix();

    private Shader cachedShader;
    private int shaderHash;
    private int shaderCfgVersion = -1;
    private boolean shaderMirror;
    private float shaderX0;
    private float shaderY0;
    private float shaderX1;
    private float shaderY1;

    boolean allowIdleWithoutPlayback;

    // Envelope & beat detector state
    private float activityEnv;
    private float idleEnv;
    private float silentSec;
    private int beatSourceState = -1;
    private boolean beatPrimed;
    private boolean beatArmed;
    private float beatLag;
    private float beatAvg;
    private float beatDev = 0.05f;
    private long lastBeatNanos;
    private float pulse;
    private long lastDrawNanos;
    private int lastBarCount = -1;

    MiniPlayerVisualizer() {
        wavePaint.setStyle(Paint.Style.FILL);
        wavePaint.setStrokeCap(Paint.Cap.ROUND);
        wavePaint.setStrokeJoin(Paint.Join.ROUND);

        glowPaint.setStyle(Paint.Style.FILL);
        glowPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint.setStrokeJoin(Paint.Join.ROUND);

        peakPaint.setStyle(Paint.Style.STROKE);
        peakPaint.setStrokeCap(Paint.Cap.ROUND);
        peakPaint.setStrokeJoin(Paint.Join.ROUND);

        pulsePaint.setStyle(Paint.Style.STROKE);
    }

    /** Legacy 5-arg overload kept for LiquidGlassTabBar binary compatibility. */
    boolean draw(Canvas canvas, View page, RectF rect, float radius, float density) {
        return draw(canvas, page, rect, radius, density, null, false, false);
    }

    boolean draw(Canvas canvas, View page, RectF rect, float radius, float density,
                 float[] previewBars, boolean forceAnimate, boolean skipClip) {
        VisualizerConfig.Snapshot cfg = VisualizerConfig.get();
        boolean isPreview = (previewBars != null);

        boolean syntheticMode = cfg.signalMode != VisualizerConfig.SIGNAL_AUDIO;
        if (!isPreview && !syntheticMode && !allowIdleWithoutPlayback
                && (!RealtimeAudioAnalyzer.isEnabled() || !cfg.enabled)) {
            return false;
        }
        if (!cfg.enabled && !isPreview) {
            return false;
        }
        if (rect.width() <= 0f || rect.height() <= 0f) return false;

        int n = cfg.numBars;
        if (lastBarCount != n) {
            if (lastBarCount > 0) {
                for (int i = lastBarCount; i < n; i++) {
                    bars[i] = 0f;
                    peaks[i] = 0f;
                }
            }
            lastBarCount = n;
        }

        long nowNanos = System.nanoTime();
        float dtSec = lastDrawNanos == 0L
                ? (1f / 60f)
                : Math.min(0.15f, Math.max(0.0001f, (nowNanos - lastDrawNanos) / 1_000_000_000f));
        lastDrawNanos = nowNanos;

        boolean hasAudio;
        boolean audible;
        boolean idleActive = false;
        boolean needOnset = cfg.beatPulse && cfg.beatSource != RealtimeAudioAnalyzer.SRC_BASS;

        if (isPreview) {
            int copy = Math.min(n, previewBars.length);
            for (int i = 0; i < copy; i++) {
                rawBars[i] = clamp01(previewBars[i]);
            }
            for (int i = copy; i < n; i++) {
                rawBars[i] = 0f;
            }
            hasAudio = true;
            audible = true;
            silentSec = 0f;
            activityEnv = 1f;
            idleEnv = 0f;
        } else if (syntheticMode) {
            fillSyntheticSignal(rawBars, cfg.signalMode, n, nowNanos / 1e9,
                    cfg.idleSpeed, cfg.lineAngle, cfg.lineVolume);
            hasAudio = true;
            audible = true;
            silentSec = 0f;
            activityEnv = 1f;
            idleEnv = 0f;
        } else {
            hasAudio = RealtimeAudioAnalyzer.sampleBands(rawBars, n, needOnset);
            float maxRaw = 0f;
            if (hasAudio) {
                for (int i = 0; i < n; i++) {
                    float v = clamp01(rawBars[i]);
                    rawBars[i] = v;
                    if (v > maxRaw) maxRaw = v;
                }
                if (maxRaw < SILENCE_THRESHOLD) {
                    silentSec += dtSec;
                } else {
                    silentSec = 0f;
                }
            } else {
                silentSec += dtSec;
            }

            audible = cfg.silenceGate ? (hasAudio && silentSec < SILENCE_HOLD_SEC) : hasAudio;
            float targetEnv = audible ? 1.0f : 0.0f;
            double envTau = audible ? RISE_ENV_TAU_SEC : FALL_ENV_TAU_SEC;
            float envAlpha = (float) (1.0 - Math.exp(-dtSec / envTau));
            activityEnv += (targetEnv - activityEnv) * envAlpha;
            if (activityEnv < 0.004f && targetEnv == 0f) {
                activityEnv = 0f;
            }

            boolean wantsIdle = !audible && cfg.idleMode != 0
                    && (RealtimeAudioAnalyzer.isPlaying() || allowIdleWithoutPlayback);
            float targetIdle = wantsIdle ? 1.0f : 0.0f;
            idleEnv += (targetIdle - idleEnv) * (float) (1.0 - Math.exp(-dtSec / 0.14));
            if (idleEnv < 0.004f && targetIdle == 0f) idleEnv = 0f;
            idleActive = idleEnv > 0.004f;
        }

        // Populate bars array
        if (hasAudio && (audible || !idleActive)) {
            if (cfg.spatialSmooth && !isPreview && !syntheticMode) {
                for (int i = 0; i < n; i++) {
                    int li = i > 0 ? i - 1 : 0;
                    int ri = i < n - 1 ? i + 1 : n - 1;
                    float smoothed = 0.15f * rawBars[li] + 0.70f * rawBars[i] + 0.15f * rawBars[ri];
                    bars[i] = smoothed * activityEnv;
                }
            } else {
                for (int i = 0; i < n; i++) {
                    bars[i] = rawBars[i] * activityEnv;
                }
            }
        } else if (idleActive) {
            fillIdleBars(cfg.idleMode, n, nowNanos / 1e9, cfg.idleSpeed);
            for (int i = 0; i < n; i++) {
                bars[i] = idleBuf[i] * idleEnv;
            }
        } else {
            float decay = (float) Math.exp(-dtSec / BAR_RELEASE_TAU_SEC);
            for (int i = 0; i < n; i++) {
                bars[i] *= decay;
                if (bars[i] < 0.002f) bars[i] = 0f;
            }
        }

        // Beat detection
        if (cfg.beatPulse && !isPreview && !syntheticMode && audible) {
            float level = cfg.beatSource == RealtimeAudioAnalyzer.SRC_BASS
                    ? RealtimeAudioAnalyzer.getBassLevel()
                    : RealtimeAudioAnalyzer.getSourceLevel(cfg.beatSource);
            if (Float.isNaN(level)) {
                level = levelFromBars(bars, n, cfg.beatSource);
            }
            if (updateBeat(cfg.beatSource, level * activityEnv, dtSec, nowNanos)) {
                pulse = 1.0f;
            }
        } else if (cfg.beatPulse && isPreview && forceAnimate) {
            float level = levelFromBars(bars, n, cfg.beatSource);
            if (updateBeat(cfg.beatSource, level, dtSec, nowNanos)) {
                pulse = 1.0f;
            }
        } else {
            beatPrimed = false;
        }

        pulse *= (float) Math.exp(-dtSec / 0.16);
        if (pulse < 0.01f) pulse = 0f;

        // Peak-hold envelope
        float drop = cfg.peakDrop * dtSec * 60.0f;
        boolean hasPeaks = false;
        for (int i = 0; i < n; i++) {
            float clamped = clamp01(bars[i]);
            bars[i] = clamped;
            peaks[i] = Math.max(0f, Math.max(clamped, peaks[i] - drop));
            if (peaks[i] > 0.002f) hasPeaks = true;
        }

        float baseEnv = isPreview ? 1f : Math.max(activityEnv, idleEnv);
        if (baseEnv <= 0f && !hasPeaks && pulse <= 0f) {
            return !isPreview && RealtimeAudioAnalyzer.isPlaying();
        }

        float renderEnv = baseEnv * cfg.opacity;

        // Palette selection
        WidgetPaletteExtractor.PaletteColors coverPal = (cfg.colorMode == VisualizerConfig.COLOR_COVER)
                ? CoverPaletteTracker.resolveForPage(page)
                : null;
        int[] activePal = resolvePalette(cfg, page, coverPal);
        int palHash = hashPalette(activePal);

        int shape = cfg.shapeMode;
        int dir = cfg.renderDirection;
        boolean isWaveShape = (shape == VisualizerConfig.SHAPE_WAVE || shape == VisualizerConfig.SHAPE_FILLED_WAVE);
        boolean perBarColor = (cfg.gradOrient == VisualizerConfig.GRAD_BY_LEVEL) && !isWaveShape;
        boolean floor = (idleActive && cfg.idleMode == 3);

        // Edge-to-edge capsule width for ALL shapes (no abrupt floating cut-off inside pill)
        float maxHPx = Math.min(rect.height(), cfg.maxHDp * density);
        float minHPx = Math.min(maxHPx, MIN_HEIGHT_DP * density * baseEnv);
        float spanHPx = Math.max(0f, maxHPx - minHPx);

        float availW = Math.max(1f, rect.width());
        float rawGap = 2f * density;
        float gap = (n > 1 && rawGap * (n - 1) > availW * 0.45f)
                ? (availW * 0.45f) / (n - 1)
                : rawGap;
        float barW = Math.max(1f, (availW - gap * Math.max(0, n - 1)) / n);

        // Bloom setup
        float glowR = cfg.bloom
                ? (cfg.bloomRadius * (1.0f + 0.8f * pulse * cfg.beatStrength)) * density
                : 0f;
        int bloomAlpha = Math.round(cfg.bloomAlpha * renderEnv);
        boolean drawBloom = cfg.bloom && glowR > 0.5f && bloomAlpha > 0;
        boolean shadowPerBar = drawBloom && !cfg.bloomWhite && perBarColor;

        boolean isGravity = dir == VisualizerConfig.DIR_GRAVITY;
        if (isGravity) {
            GravityTiltHelper.sample(page != null ? page.getContext() : null,
                    cfg.gravityInvert, dtSec, gravXY);
            gravityWasActive = true;
            float dx = gravXY[0];
            float dy = 1f - 2f * gravXY[1];
            float len = (float) Math.hypot(dx, dy);
            if (len > 0.10f) {
                lastGravNx = dx / len;
                lastGravNy = dy / len;
            }
            float sum = 0f;
            for (int i = 0; i < n; i++) sum += bars[i];
            float mean = sum / Math.max(1, n);
            float targetFill = clampRange(0.32f + mean * 0.28f, 0.30f, 0.62f);
            gravFill += (targetFill - gravFill) * (float) (1.0 - Math.exp(-dtSec / 0.10));
        } else if (gravityWasActive) {
            GravityTiltHelper.unregister();
            gravityWasActive = false;
        }

        // Shader setup
        if (perBarColor) {
            wavePaint.setShader(null);
            wavePaint.clearShadowLayer();
        } else {
            if (isGravity && isWaveShape && cfg.gradOrient == VisualizerConfig.GRAD_BY_LEVEL) {
                if (gravUnitShader == null || gravUnitShaderHash != palHash) {
                    gravUnitShader = new LinearGradient(
                            0f, 0f, 0f, -1f, activePal, null, Shader.TileMode.CLAMP);
                    gravUnitShaderHash = palHash;
                }
                wavePaint.setShader(gravUnitShader);
            } else {
                updateShader(cfg, rect, dir, maxHPx, activePal, palHash, nowNanos / 1e9);
                wavePaint.setShader(cachedShader);
            }
            wavePaint.setColor(Color.WHITE);
            wavePaint.setAlpha(Math.max(0, Math.min(255, Math.round(255f * renderEnv))));
            if (drawBloom && !cfg.bloomWhite) {
                int bloomBase = (coverPal != null) ? coverPal.primaryAccent : activePal[0];
                wavePaint.setShadowLayer(glowR, 0f, 0f,
                        WidgetPaletteExtractor.withAlpha(bloomBase, bloomAlpha));
            } else {
                wavePaint.clearShadowLayer();
            }
        }

        // 1. Beat pulse ring around the capsule edge
        if (cfg.beatPulse && pulse > 0.01f && renderEnv > 0.02f) {
            float pStrength = Math.min(1f, pulse * cfg.beatStrength * renderEnv);
            if (pStrength > 0.005f) {
                int pulseBase = (coverPal != null) ? coverPal.primaryAccent : activePal[0];
                int pColor = WidgetPaletteExtractor.withAlpha(pulseBase, Math.round(pStrength * 255f));
                float strokeW = (1.5f + 1.5f * pStrength) * density;
                pulsePaint.setStrokeWidth(strokeW);
                pulsePaint.setColor(pColor);
                pulsePaint.setShadowLayer(10f * density * pStrength, 0f, 0f, pColor);
                float inset = strokeW * 0.5f;
                pulseRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset);
                float r = Math.max(0f, radius - inset);
                canvas.drawRoundRect(pulseRect, r, r, pulsePaint);
            }
        }

        // 2. Clip to capsule outline unless caller already clipped
        int save = -1;
        if (!skipClip) {
            save = canvas.save();
            clipPath.reset();
            clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.clipPath(clipPath);
        }

        // 3. White bloom under-pass
        if (drawBloom && cfg.bloomWhite) {
            glowPaint.setShader(null);
            glowPaint.setColor(0x01000000);
            glowPaint.setShadowLayer(glowR, 0f, 0f, Color.argb(bloomAlpha, 255, 255, 255));
            drawShapes(canvas, glowPaint, false, cfg, n, shape, dir, rect,
                    gap, barW, minHPx, spanHPx, activePal, false, false, floor, renderEnv, density);
        }

        // 4. Main pass
        drawShapes(canvas, wavePaint, true, cfg, n, shape, dir, rect,
                gap, barW, minHPx, spanHPx, activePal, perBarColor, shadowPerBar, floor, renderEnv, density);

        // 5. Connected glowing peak contour on Wave / Filled wave (unified peakHold switch)
        if (isWaveShape && cfg.peakHold) {
            int peakAlpha = Math.round(185f * renderEnv);
            if (peakAlpha > 1) {
                int peakColor = (coverPal != null)
                        ? coverPal.likedTint
                        : activePal[activePal.length - 1];
                peakPaint.setStrokeWidth(Math.max(1f, 1.3f * density));
                peakPaint.setColor(WidgetPaletteExtractor.withAlpha(peakColor, peakAlpha));
                int peakShadowAlpha = Math.round(100f * renderEnv);
                if (drawBloom && peakShadowAlpha > 0) {
                    int shadowRgb = cfg.bloomWhite
                            ? 0xFFFFFFFF
                            : (coverPal != null ? coverPal.primaryAccent : activePal[0]);
                    peakPaint.setShadowLayer(glowR * 0.6f, 0f, 0f,
                            WidgetPaletteExtractor.withAlpha(shadowRgb, peakShadowAlpha));
                } else {
                    peakPaint.clearShadowLayer();
                }
                canvas.drawPath(peakPath, peakPaint);
                if (!isGravity && dir == VisualizerConfig.DIR_CENTER_IN) {
                    canvas.drawPath(peakPathMirror, peakPaint);
                }
            }
        }

        if (!skipClip) {
            canvas.restoreToCount(save);
        }

        boolean animGrad = cfg.animatedGradient && cfg.gradOrient != VisualizerConfig.GRAD_BY_LEVEL;
        return (!isPreview && RealtimeAudioAnalyzer.isPlaying())
                || activityEnv > 0f
                || idleActive
                || hasPeaks
                || pulse > 0f
                || animGrad
                || forceAnimate
                || syntheticMode
                || isGravity
                || (cfg.colorMode == VisualizerConfig.COLOR_COVER && CoverPaletteTracker.isFading());
    }

    private void drawShapes(Canvas canvas, Paint paint, boolean colorPass,
                            VisualizerConfig.Snapshot cfg, int n, int shape, int dir,
                            RectF rect, float gap, float barW,
                            float minHPx, float spanHPx,
                            int[] pal, boolean perBarColor, boolean shadowPerBar,
                            boolean floor, float renderEnv, float density) {
        int rawBloomAlpha = cfg.bloomAlpha;
        float glowR = cfg.bloom
                ? (cfg.bloomRadius * (1.0f + 0.8f * pulse * cfg.beatStrength)) * density
                : 0f;

        if (shape == VisualizerConfig.SHAPE_WAVE || shape == VisualizerConfig.SHAPE_FILLED_WAVE) {
            if (dir == VisualizerConfig.DIR_GRAVITY) {
                drawGravityWave(canvas, paint, colorPass, shape == VisualizerConfig.SHAPE_FILLED_WAVE,
                        cfg.gradOrient == VisualizerConfig.GRAD_BY_LEVEL,
                        n, rect, minHPx, spanHPx, density);
                return;
            }
            float top = rect.top;
            float bottom = rect.bottom;
            float mid = rect.centerY();
            float baseY = (dir == VisualizerConfig.DIR_TOP_IN) ? top
                    : (dir == VisualizerConfig.DIR_CENTER_IN ? mid : bottom);
            boolean centered = (dir == VisualizerConfig.DIR_CENTER_IN);
            boolean filled = (shape == VisualizerConfig.SHAPE_FILLED_WAVE);

            float startX = rect.left;
            float endX = rect.right;
            float stepX = n > 1 ? (endX - startX) / (n - 1) : (endX - startX);

            wavePath.reset();
            if (!filled) wavePathMirror.reset();
            if (colorPass) {
                peakPath.reset();
                peakPathMirror.reset();
            }

            float prevX = startX;
            float prevY = baseY;
            float prevMY = mid;
            float prevPY = baseY;
            float prevMPY = mid;

            // Forward pass: primary curve (top half in Center mode)
            for (int i = 0; i < n; i++) {
                float x = (i == n - 1) ? endX : (startX + i * stepX);
                float h = minHPx + bars[i] * spanHPx;
                float y = barY(dir, h, top, bottom, mid);
                float my = mid + h * 0.5f;

                float ph = minHPx + peaks[i] * spanHPx;
                float py = barY(dir, ph, top, bottom, mid);
                float mpy = mid + ph * 0.5f;

                if (i == 0) {
                    if (filled && !centered) {
                        wavePath.moveTo(startX, baseY);
                        wavePath.lineTo(x, y);
                    } else {
                        wavePath.moveTo(x, y);
                    }
                    if (!filled && centered) wavePathMirror.moveTo(x, my);
                    if (colorPass) {
                        peakPath.moveTo(x, py);
                        if (centered) peakPathMirror.moveTo(x, mpy);
                    }
                } else if (i == n - 1) {
                    wavePath.quadTo(prevX, prevY, x, y);
                    if (!filled && centered) wavePathMirror.quadTo(prevX, prevMY, x, my);
                    if (colorPass) {
                        peakPath.quadTo(prevX, prevPY, x, py);
                        if (centered) peakPathMirror.quadTo(prevX, prevMPY, x, mpy);
                    }
                } else {
                    float mx = (prevX + x) * 0.5f;
                    wavePath.quadTo(prevX, prevY, mx, (prevY + y) * 0.5f);
                    if (!filled && centered) wavePathMirror.quadTo(prevX, prevMY, mx, (prevMY + my) * 0.5f);
                    if (colorPass) {
                        peakPath.quadTo(prevX, prevPY, mx, (prevPY + py) * 0.5f);
                        if (centered) peakPathMirror.quadTo(prevX, prevMPY, mx, (prevMPY + mpy) * 0.5f);
                    }
                }
                prevX = x;
                prevY = y;
                prevMY = my;
                prevPY = py;
                prevMPY = mpy;
            }

            if (filled) {
                if (centered) {
                    // Reverse pass: seamless mirrored bottom curve forming one closed silhouette
                    float bPrevX = endX;
                    float bPrevY = mid + (minHPx + bars[n - 1] * spanHPx) * 0.5f;
                    wavePath.lineTo(bPrevX, bPrevY);
                    for (int i = n - 2; i >= 0; i--) {
                        float x = (i == 0) ? startX : (startX + i * stepX);
                        float h = minHPx + bars[i] * spanHPx;
                        float by = mid + h * 0.5f;
                        if (i == 0) {
                            wavePath.quadTo(bPrevX, bPrevY, x, by);
                        } else {
                            float mx = (bPrevX + x) * 0.5f;
                            wavePath.quadTo(bPrevX, bPrevY, mx, (bPrevY + by) * 0.5f);
                        }
                        bPrevX = x;
                        bPrevY = by;
                    }
                    wavePath.close();
                } else {
                    wavePath.lineTo(endX, baseY);
                    wavePath.lineTo(startX, baseY);
                    wavePath.close();
                }
                paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(wavePath, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, 2f * density));
                canvas.drawPath(wavePath, paint);
                if (centered) {
                    canvas.drawPath(wavePathMirror, paint);
                }
            }
            return;
        }

        if (shape == VisualizerConfig.SHAPE_CIRCLES) {
            paint.setStyle(Paint.Style.FILL);
            float top = rect.top;
            float bottom = rect.bottom;
            float mid = rect.centerY();
            boolean centered = (dir == VisualizerConfig.DIR_CENTER_IN);
            for (int i = 0; i < n; i++) {
                float lvl = bars[i];
                if (colorPass && perBarColor) {
                    int c = applyEnvAlpha(VisualizerConfig.samplePalette(pal, lvl), renderEnv);
                    setBarColor(paint, c, shadowPerBar, glowR, rawBloomAlpha);
                }
                float cxBar = rect.left + i * (barW + gap) + barW * 0.5f;
                float h = minHPx + lvl * spanHPx;
                float cr = (1f + 3f * lvl) * density;
                if (dir == VisualizerConfig.DIR_GRAVITY) {
                    float gy = gravXY[1];
                    float upperR = cr * Math.min(1f, 2f * (1f - gy));
                    float lowerR = cr * Math.min(1f, 2f * gy);
                    if (upperR > 0.1f) {
                        canvas.drawCircle(cxBar, (bottom - h) * (1f - gy) + top * gy, upperR, paint);
                    }
                    if (lowerR > 0.1f) {
                        canvas.drawCircle(cxBar, bottom * (1f - gy) + (top + h) * gy, lowerR, paint);
                    }
                } else {
                    canvas.drawCircle(cxBar, barY(dir, h, top, bottom, mid), cr, paint);
                    if (centered) {
                        canvas.drawCircle(cxBar, mid + h * 0.5f, cr, paint);
                    }
                }
            }
            return;
        }

        // Square bars (0), Rounded bars (1), Lasers (3)
        paint.setStyle(Paint.Style.FILL);
        boolean isLaser = (shape == VisualizerConfig.SHAPE_LASERS);
        boolean isSquare = (shape == VisualizerConfig.SHAPE_SQUARE);
        float drawW = isLaser ? Math.min(barW, Math.max(1f, 1.5f * density)) : barW;
        float cornerR = (isSquare || isLaser) ? 0f : (drawW * 0.5f);
        float capH = Math.max(1f, 2f * density);
        float top = rect.top;
        float bottom = rect.bottom;
        float mid = rect.centerY();

        for (int i = 0; i < n; i++) {
            float lvl = bars[i];
            float pk = peaks[i];
            boolean hasPk = cfg.peakHold && pk > 0.001f;
            if (lvl <= 0.001f && !floor && !hasPk) continue;

            float xLeft = rect.left + i * (barW + gap) + (barW - drawW) * 0.5f;
            float xRight = xLeft + drawW;

            if (lvl > 0.001f || floor) {
                if (colorPass && perBarColor) {
                    int c = applyEnvAlpha(VisualizerConfig.samplePalette(pal, lvl), renderEnv);
                    setBarColor(paint, c, shadowPerBar, glowR, rawBloomAlpha);
                }
                float h = minHPx + lvl * spanHPx;
                float bTop;
                float bBot;
                if (dir == VisualizerConfig.DIR_GRAVITY) {
                    float gy = gravXY[1];
                    bTop = (bottom - h) * (1f - gy) + top * gy;
                    bBot = bottom * (1f - gy) + (top + h) * gy;
                } else if (dir == VisualizerConfig.DIR_TOP_IN) {
                    bTop = top;
                    bBot = top + h;
                } else if (dir == VisualizerConfig.DIR_CENTER_IN) {
                    bTop = mid - h * 0.5f;
                    bBot = mid + h * 0.5f;
                } else {
                    bTop = bottom - h;
                    bBot = bottom;
                }
                drawRectBar(canvas, paint, xLeft, bTop, xRight, bBot, cornerR);
            }

            if (hasPk) {
                if (colorPass && perBarColor) {
                    int pc = applyEnvAlpha(VisualizerConfig.samplePalette(pal, pk), renderEnv);
                    setBarColor(paint, pc, shadowPerBar, glowR, rawBloomAlpha);
                }
                float ph = minHPx + pk * spanHPx;
                if (dir == VisualizerConfig.DIR_GRAVITY) {
                    float gy = gravXY[1];
                    float pt = (bottom - ph) * (1f - gy) + top * gy;
                    float pb = bottom * (1f - gy) + (top + ph) * gy;
                    if (gy < 0.70f) drawRectBar(canvas, paint, xLeft, pt - capH, xRight, pt, cornerR);
                    if (gy > 0.30f) drawRectBar(canvas, paint, xLeft, pb, xRight, pb + capH, cornerR);
                } else if (dir == VisualizerConfig.DIR_TOP_IN) {
                    drawRectBar(canvas, paint, xLeft, top + ph, xRight, top + ph + capH, cornerR);
                } else if (dir == VisualizerConfig.DIR_CENTER_IN) {
                    float pt = mid - ph * 0.5f;
                    float pb = mid + ph * 0.5f;
                    drawRectBar(canvas, paint, xLeft, pt, xRight, pt + capH, cornerR);
                    drawRectBar(canvas, paint, xLeft, pb - capH, xRight, pb, cornerR);
                } else {
                    drawRectBar(canvas, paint, xLeft, bottom - ph - capH, xRight, bottom - ph, cornerR);
                }
            }
        }
    }

    /**
     * 2D water inside the capsule: the rectangle is cut by a waterline perpendicular to gravity,
     * with a constant liquid area at any angle. No per-frame allocations.
     */
    private void drawGravityWave(Canvas canvas, Paint paint, boolean colorPass, boolean filled,
                                 boolean rotateGradByLevel, int n, RectF rect,
                                 float minHPx, float spanHPx, float density) {
        float left = rect.left;
        float top = rect.top;
        float right = rect.right;
        float bottom = rect.bottom;
        float w = right - left;
        float h = bottom - top;
        if (w <= 1f || h <= 1f) return;

        float nx = lastGravNx;
        float ny = lastGravNy;
        // Outward normal pointing from water into air
        float outX = -nx;
        float outY = -ny;

        // Corners clockwise (Y-down): TL, TR, BR, BL
        gravCornerX[0] = left;  gravCornerY[0] = top;
        gravCornerX[1] = right; gravCornerY[1] = top;
        gravCornerX[2] = right; gravCornerY[2] = bottom;
        gravCornerX[3] = left;  gravCornerY[3] = bottom;

        float minD = Float.MAX_VALUE;
        for (int k = 0; k < 4; k++) {
            float d = nx * gravCornerX[k] + ny * gravCornerY[k];
            gravCornerD[k] = d;
            if (d < minD) minD = d;
        }

        // Closed-form constant-volume waterline: underwater is (nx*x + ny*y >= c)
        float a = Math.abs(nx) * w;
        float b = Math.abs(ny) * h;
        float s = Math.min(a, b);
        float l = Math.max(a, b);
        float air = clampRange(1f - gravFill, 0.05f, 0.95f);
        float t;
        if (s < 0.0001f) {
            t = air * l;
        } else {
            float a1 = s / (2f * l);
            if (air <= a1) {
                t = (float) Math.sqrt(2f * air * s * l);
            } else if (air <= 1f - a1) {
                t = (air * 2f * l + s) * 0.5f;
            } else {
                t = (s + l) - (float) Math.sqrt(2f * (1f - air) * s * l);
            }
        }
        float c = minD + t;

        boolean foundExit = false;
        boolean foundEnter = false;
        float p0x = 0f, p0y = 0f; // liquid -> air: start of the free surface
        float p1x = 0f, p1y = 0f; // air -> liquid: end of the free surface
        int enterNextIdx = 0;

        for (int k = 0; k < 4; k++) {
            int kn = (k + 1) & 3;
            float dA = gravCornerD[k] - c;
            float dB = gravCornerD[kn] - c;
            boolean inA = dA >= 0f;
            boolean inB = dB >= 0f;
            if (inA == inB) continue;
            float denom = dB - dA;
            float frac = Math.abs(denom) > 1e-6f ? (-dA / denom) : 0.5f;
            float ix = gravCornerX[k] + frac * (gravCornerX[kn] - gravCornerX[k]);
            float iy = gravCornerY[k] + frac * (gravCornerY[kn] - gravCornerY[k]);
            if (inA) {
                p0x = ix;
                p0y = iy;
                foundExit = true;
            } else {
                p1x = ix;
                p1y = iy;
                enterNextIdx = kn;
                foundEnter = true;
            }
        }

        if (!foundExit || !foundEnter) return;

        // Ripples oscillate around the waterline without collapsing it
        float meanBar = 0f;
        for (int i = 0; i < n; i++) meanBar += bars[i];
        meanBar /= Math.max(1, n);

        float rippleAmp = Math.min(h, minHPx + spanHPx) * 0.72f;
        boolean reverseBars = p0x > p1x + 1f;

        // Turn the By-Volume gradient perpendicular to the surface (one cached unit shader)
        if (colorPass && rotateGradByLevel && gravUnitShader != null) {
            float midPx = (p0x + p1x) * 0.5f;
            float midPy = (p0y + p1y) * 0.5f;
            float maxD = 0f;
            for (int k = 0; k < 4; k++) {
                maxD = Math.max(maxD, gravCornerD[k] - c);
            }
            float deepOffset = Math.max(12f * density, maxD);
            float gradLen = Math.max(16f * density, deepOffset + rippleAmp * 0.55f);
            float deg = (float) Math.toDegrees(Math.atan2(-nx, ny));
            gradMatrix.reset();
            gradMatrix.postScale(1f, gradLen);
            gradMatrix.postRotate(deg);
            gradMatrix.postTranslate(midPx + nx * deepOffset, midPy + ny * deepOffset);
            gravUnitShader.setLocalMatrix(gradMatrix);
            paint.setShader(gravUnitShader); // re-attach so the new matrix is picked up
        }

        wavePath.reset();
        if (colorPass) peakPath.reset();

        float surfDx = p1x - p0x;
        float surfDy = p1y - p0y;
        float prevX = p0x, prevY = p0y;
        float prevPX = p0x, prevPY = p0y;

        for (int i = 0; i < n; i++) {
            float u = n > 1 ? (float) i / (n - 1) : 0.5f;
            int bIdx = reverseBars ? (n - 1 - i) : i;
            float bx = p0x + u * surfDx;
            float by = p0y + u * surfDy;

            float bVal = bars[bIdx];
            float pVal = peaks[bIdx];
            float disp = (bVal - meanBar) * rippleAmp * 1.15f + (bVal * 0.25f) * rippleAmp;
            float pDisp = Math.max(disp,
                    (pVal - meanBar) * rippleAmp * 1.15f + (pVal * 0.25f) * rippleAmp);

            float rx = bx + outX * disp;
            float ry = by + outY * disp;
            float prx = bx + outX * pDisp;
            float pry = by + outY * pDisp;

            if (i == 0) {
                wavePath.moveTo(rx, ry);
                if (colorPass) peakPath.moveTo(prx, pry);
            } else if (i == n - 1) {
                wavePath.quadTo(prevX, prevY, rx, ry);
                if (colorPass) peakPath.quadTo(prevPX, prevPY, prx, pry);
            } else {
                wavePath.quadTo(prevX, prevY, (prevX + rx) * 0.5f, (prevY + ry) * 0.5f);
                if (colorPass) {
                    peakPath.quadTo(prevPX, prevPY, (prevPX + prx) * 0.5f, (prevPY + pry) * 0.5f);
                }
            }
            prevX = rx;
            prevY = ry;
            prevPX = prx;
            prevPY = pry;
        }

        if (filled) {
            wavePath.lineTo(p1x, p1y);
            for (int step = 0; step < 4; step++) {
                int idx = (enterNextIdx + step) & 3;
                if (gravCornerD[idx] - c < 0f) break;
                wavePath.lineTo(gravCornerX[idx], gravCornerY[idx]);
            }
            wavePath.lineTo(p0x, p0y);
            wavePath.close();
            paint.setStyle(Paint.Style.FILL);
            canvas.drawPath(wavePath, paint);
        } else {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, 2f * density));
            canvas.drawPath(wavePath, paint);
        }
    }

    private static float clampRange(float v, float min, float max) {
        return v < min ? min : Math.min(max, v);
    }

    /** Decorative signals that ignore audio; also used by the settings preview. */
    static void fillSyntheticSignal(float[] out, int mode, int n, double nowSec,
                                    float speed, float lineAngle, float lineVolume) {
        double tSec = nowSec * Math.max(0.1f, speed);
        if (mode == VisualizerConfig.SIGNAL_LINE) {
            double deg = Math.max(-89.9, Math.min(89.9, lineAngle));
            double tan = Math.tan(Math.toRadians(deg));
            double vol = lineVolume * 2.0;
            for (int i = 0; i < n; i++) {
                double t = n > 1 ? (double) i / (n - 1) : 0.5;
                out[i] = (float) Math.max(0.0, Math.min(1.0, ((t - 0.5) * tan + 0.5) * vol));
            }
        } else if (mode == VisualizerConfig.SIGNAL_SINE) {
            for (int i = 0; i < n; i++) {
                double v = 0.5 + 0.45 * Math.sin(3.0 * tSec + ((double) i / Math.max(1, n)) * 2.0 * Math.PI);
                out[i] = (float) Math.max(0.01, Math.min(1.0, v));
            }
        } else if (mode == VisualizerConfig.SIGNAL_PINGPONG) {
            double t = (tSec % 2.0) / 2.0;
            if (t > 0.5) t = 1.0 - t;
            t *= 2.0;
            double denom = Math.max(1, n - 1);
            for (int i = 0; i < n; i++) {
                double d = Math.abs((i / denom) - t) / 0.08;
                out[i] = (float) Math.max(0.01, Math.exp(-d * d));
            }
        } else if (mode == VisualizerConfig.SIGNAL_BREATHE) {
            float v = (float) (0.50 + 0.42 * Math.sin(2.2 * tSec));
            for (int i = 0; i < n; i++) {
                out[i] = v;
            }
        } else if (mode == VisualizerConfig.SIGNAL_AURORA) {
            double inv = 1.0 / Math.max(1, n);
            for (int i = 0; i < n; i++) {
                double x = i * inv * 2.0 * Math.PI;
                double v = 0.50
                        + 0.24 * Math.sin(2.1 * tSec + x)
                        + 0.16 * Math.sin(-1.4 * tSec + 2.0 * x + 1.1)
                        + 0.08 * Math.sin(3.7 * tSec + 3.0 * x);
                out[i] = (float) Math.max(0.02, Math.min(1.0, v));
            }
        }
    }

    private void drawRectBar(Canvas c, Paint p, float l, float t, float r, float b, float corner) {
        barRect.set(l, Math.min(t, b), r, Math.max(t, b));
        if (corner <= 0f) {
            c.drawRect(barRect, p);
        } else {
            c.drawRoundRect(barRect, corner, corner, p);
        }
    }

    private static float barY(int dir, float h, float top, float bottom, float mid) {
        if (dir == VisualizerConfig.DIR_TOP_IN) return top + h;
        if (dir == VisualizerConfig.DIR_CENTER_IN) return mid - h * 0.5f;
        return bottom - h;
    }

    private void setBarColor(Paint p, int color, boolean shadowPerBar, float glowR, int rawBloomAlpha) {
        p.setColor(color);
        if (shadowPerBar) {
            // color already has renderEnv (opacity * activityEnv) applied, so multiply only by rawBloomAlpha
            int sa = (Color.alpha(color) * rawBloomAlpha) / 255;
            p.setShadowLayer(glowR, 0f, 0f, WidgetPaletteExtractor.withAlpha(color, sa));
        }
    }

    private int[] resolvePalette(VisualizerConfig.Snapshot cfg, View page,
                                 WidgetPaletteExtractor.PaletteColors coverPal) {
        switch (cfg.colorMode) {
            case VisualizerConfig.COLOR_LAVA:
                return VisualizerConfig.PAL_LAVA;
            case VisualizerConfig.COLOR_SUNSET:
                return VisualizerConfig.PAL_SUNSET;
            case VisualizerConfig.COLOR_EMERALD:
                return VisualizerConfig.PAL_EMERALD;
            case VisualizerConfig.COLOR_WHITE:
                return VisualizerConfig.PAL_WHITE;
            case VisualizerConfig.COLOR_THEME: {
                int base = VisualizerConfig.resolveThemeAccent(page != null ? page.getContext() : null);
                int r = Color.red(base);
                int g = Color.green(base);
                int b = Color.blue(base);
                pal2[0] = Color.argb(220, r, g, b);
                pal2[1] = Color.argb(220, Math.min(255, r + 40), Math.min(255, g + 60), Math.min(255, b + 80));
                return pal2;
            }
            case VisualizerConfig.COLOR_CUSTOM:
                return cfg.customColors;
            case VisualizerConfig.COLOR_COVER:
                if (coverPal != null) {
                    if (cfg.shapeMode == VisualizerConfig.SHAPE_FILLED_WAVE) {
                        waveColors3[0] = WidgetPaletteExtractor.withAlpha(coverPal.secondaryAccent, 190);
                        waveColors3[1] = WidgetPaletteExtractor.withAlpha(coverPal.primaryAccent, 225);
                        waveColors3[2] = WidgetPaletteExtractor.withAlpha(coverPal.likedTint, 245);
                        return waveColors3;
                    }
                    pal3[0] = WidgetPaletteExtractor.withAlpha(coverPal.secondaryAccent, 220);
                    pal3[1] = WidgetPaletteExtractor.withAlpha(coverPal.primaryAccent, 220);
                    pal3[2] = WidgetPaletteExtractor.withAlpha(coverPal.likedTint, 220);
                    return pal3;
                }
                return VisualizerConfig.PAL_NEON;
            default:
                return VisualizerConfig.PAL_NEON;
        }
    }

    private void updateShader(VisualizerConfig.Snapshot cfg, RectF rect, int dir, float maxHPx,
                              int[] pal, int palHash, double nowSec) {
        float x0;
        float y0;
        float x1;
        float y1;
        boolean centerByLevel = (cfg.gradOrient == VisualizerConfig.GRAD_BY_LEVEL
                && dir == VisualizerConfig.DIR_CENTER_IN);

        boolean gravityByLevel = (cfg.gradOrient == VisualizerConfig.GRAD_BY_LEVEL
                && dir == VisualizerConfig.DIR_GRAVITY);

        if (cfg.gradOrient == VisualizerConfig.GRAD_BY_LEVEL) {
            x0 = rect.centerX();
            x1 = x0;
            if (gravityByLevel) {
                // Anchor follows the liquid; mirrored tiling makes the direction irrelevant
                float gy = gravXY[1];
                float centerness = 1f - Math.abs(2f * gy - 1f);
                y0 = rect.bottom * (1f - gy) + rect.top * gy;
                y1 = y0 - maxHPx * (1f - 0.5f * centerness);
            } else if (dir == VisualizerConfig.DIR_TOP_IN) {
                y0 = rect.top;
                y1 = rect.top + maxHPx;
            } else if (dir == VisualizerConfig.DIR_CENTER_IN) {
                y0 = rect.centerY();
                y1 = rect.centerY() - maxHPx * 0.5f;
            } else {
                y0 = rect.bottom;
                y1 = rect.bottom - maxHPx;
            }
        } else if (cfg.gradOrient == VisualizerConfig.GRAD_VERT) {
            x0 = rect.centerX();
            x1 = x0;
            y0 = rect.bottom;
            y1 = rect.top;
        } else {
            x0 = rect.left;
            x1 = rect.right;
            y0 = rect.centerY();
            y1 = y0;
        }

        boolean anim = cfg.animatedGradient && cfg.gradOrient != VisualizerConfig.GRAD_BY_LEVEL;
        boolean useMirror = anim || centerByLevel || gravityByLevel;

        if (cachedShader == null
                || shaderHash != palHash
                || shaderCfgVersion != cfg.version
                || shaderMirror != useMirror
                || Float.compare(shaderX0, x0) != 0
                || Float.compare(shaderY0, y0) != 0
                || Float.compare(shaderX1, x1) != 0
                || Float.compare(shaderY1, y1) != 0) {
            cachedShader = new LinearGradient(
                    x0, y0, x1, y1,
                    pal, null,
                    useMirror ? Shader.TileMode.MIRROR : Shader.TileMode.CLAMP);
            shaderHash = palHash;
            shaderCfgVersion = cfg.version;
            shaderMirror = useMirror;
            shaderX0 = x0;
            shaderY0 = y0;
            shaderX1 = x1;
            shaderY1 = y1;
        }

        if (anim) {
            gradMatrix.reset();
            float span = (cfg.gradOrient == VisualizerConfig.GRAD_VERT)
                    ? Math.max(1f, rect.height())
                    : Math.max(1f, rect.width());
            float speed = Math.max(0.1f, cfg.gradSpeed);
            float phase = (float) ((nowSec % speed) / speed);
            if (cfg.gradAnimType == 2) {
                gradMatrix.setRotate(phase * 360f, rect.centerX(), rect.centerY());
            } else {
                float shift = (cfg.gradAnimType == 0)
                        ? (phase * span * 2f)
                        : (float) ((Math.sin(phase * Math.PI * 2.0) * 0.5 + 0.5) * span * 2.0);
                if (cfg.gradOrient == VisualizerConfig.GRAD_VERT) {
                    gradMatrix.setTranslate(0f, shift);
                } else {
                    gradMatrix.setTranslate(shift, 0f);
                }
            }
            cachedShader.setLocalMatrix(gradMatrix);
        } else {
            cachedShader.setLocalMatrix(null);
        }
    }

    private void fillIdleBars(int mode, int n, double nowSec, float speed) {
        double tSec = nowSec * Math.max(0.1f, speed);
        if (mode == 1) {
            for (int i = 0; i < n; i++) {
                double v = 0.5 + 0.45 * Math.sin(6.0 * tSec + ((double) i / n) * 2.0 * Math.PI);
                idleBuf[i] = (float) Math.max(0.01, Math.min(1.0, v));
            }
        } else if (mode == 2) {
            double t = (tSec % 2.0) / 2.0;
            if (t > 0.5) t = 1.0 - t;
            t *= 2.0;
            double denom = Math.max(1, n - 1);
            for (int i = 0; i < n; i++) {
                double d = Math.abs((i / denom) - t) / 0.08;
                idleBuf[i] = (float) Math.max(0.01, Math.exp(-d * d));
            }
        } else {
            for (int i = 0; i < n; i++) {
                idleBuf[i] = 0f;
            }
        }
    }

    private boolean updateBeat(int source, float level, float dtSec, long nowNanos) {
        int src = Math.max(0, Math.min(4, source));
        if (src != beatSourceState) {
            beatSourceState = src;
            beatPrimed = false;
        }
        if (!beatPrimed) {
            beatLag = level;
            beatAvg = level;
            beatDev = 0.05f;
            beatPrimed = true;
            beatArmed = false;
            lastBeatNanos = nowNanos;
            return false;
        }
        float thresh = Math.max(BEAT_MIN_RISE[src], BEAT_DEV_RISE[src] * beatDev);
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
        float lagAlpha = (float) (1.0 - Math.exp(-dtSec / BEAT_LAG_TAU[src]));
        beatLag += (level - beatLag) * lagAlpha;
        beatAvg += (level - beatAvg) * avgAlpha;
        beatDev += (Math.abs(level - beatAvg) - beatDev) * avgAlpha;
        return triggered;
    }

    private static float levelFromBars(float[] arr, int len, int source) {
        if (len <= 0) return 0f;
        float startF = 0f;
        float endF = 1f;
        if (source == 1) {
            endF = 0.08f;
        } else if (source == 2) {
            startF = 0.45f;
            endF = 0.75f;
        } else if (source == 3) {
            startF = 0.8f;
            endF = 1.0f;
        } else if (source == 0) {
            endF = 1f / 6f;
        }
        int start = Math.min(len - 1, (int) (startF * len));
        int end = Math.max(start + 1, Math.min(len, (int) Math.ceil(endF * len)));
        float sum = 0f;
        for (int i = start; i < end; i++) sum += arr[i];
        return sum / (end - start);
    }

    private static int applyEnvAlpha(int color, float env) {
        if (env >= 0.999f) return color;
        return WidgetPaletteExtractor.withAlpha(color, Math.round(Color.alpha(color) * env));
    }

    private static int hashPalette(int[] pal) {
        int h = 1;
        for (int i = 0; i < pal.length; i++) {
            h = 31 * h + pal[i];
        }
        return h;
    }

    private static float clamp01(float v) {
        if (v < 0f) return 0f;
        return Math.min(1f, v);
    }
}