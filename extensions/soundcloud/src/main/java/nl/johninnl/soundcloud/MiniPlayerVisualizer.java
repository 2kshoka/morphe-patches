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
import android.view.ViewParent;

/**
 * Renders all 7 ExteraGram shapes, 5 directions, 8 color schemes, animated gradients,
 * colored/white bloom, peaks (caps + connected wave contour), multi-source beat pulse,
 * and idle animations. Zero per-frame heap allocations during steady playback.
 */
final class MiniPlayerVisualizer {

    private static final float MIN_HEIGHT_DP = 2.0f;
    private static final float SILENCE_THRESHOLD = 0.005f;
    private static final float SILENCE_HOLD_SEC = 0.35f;
    private static final double RISE_ENV_TAU_SEC = 0.095;
    private static final double FALL_ENV_TAU_SEC = 0.150;
    private static final double BAR_RELEASE_TAU_SEC = 0.090;

    // Exact ExteraGram BeatDetector constants for [BASS, KICK, SNARE, HIHAT, ALL]
    private static final double BEAT_AVG_TAU_SEC = 0.6;
    private static final double[] BEAT_LAG_TAU = {0.07, 0.05, 0.07, 0.05, 0.07};
    private static final float[] BEAT_MIN_RISE = {0.035f, 0.09f, 0.15f, 0.035f, 0.06f};
    private static final float[] BEAT_DEV_RISE = {0.7f, 1.0f, 1.0f, 0.7f, 1.0f};
    private static final long BEAT_MIN_INTERVAL_NANOS = 140_000_000L;

    private final float[] rawBars = new float[RealtimeAudioAnalyzer.MAX_BARS];
    private final float[] bars = new float[RealtimeAudioAnalyzer.MAX_BARS];
    private final float[] peaks = new float[RealtimeAudioAnalyzer.MAX_BARS];
    private final float[] idleBuf = new float[RealtimeAudioAnalyzer.MAX_BARS];

    private final int[] pal2 = new int[2];
    private final int[] pal3 = new int[3];
    private final int[] waveColors3 = new int[3];

    private final Path wavePath = new Path();
    private final Path peakPath = new Path();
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
    private boolean shaderAnimated;
    private float shaderX0;
    private float shaderY0;
    private float shaderX1;
    private float shaderY1;

    // Optional preview override for Radial center
    private boolean hasOverrideCenter;
    private float overrideCx;
    private float overrideCy;
    private float overrideRInner;

    // Play button id cache for Radial mode on real mini-player
    private int cachedPlayBtnId = -1;
    private boolean playBtnIdResolved;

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

    void setOverrideCenter(float cx, float cy, float rInner) {
        hasOverrideCenter = true;
        overrideCx = cx;
        overrideCy = cy;
        overrideRInner = rInner;
    }

    void clearOverrideCenter() {
        hasOverrideCenter = false;
    }

    /** Legacy 5-arg overload kept for LiquidGlassTabBar binary compatibility. */
    boolean draw(Canvas canvas, View page, RectF rect, float radius, float density) {
        return draw(canvas, page, rect, radius, density, null, false, false);
    }

    boolean draw(Canvas canvas, View page, RectF rect, float radius, float density,
                 float[] previewBars, boolean forceAnimate, boolean skipClip) {
        VisualizerConfig.Snapshot cfg = VisualizerConfig.get();
        boolean isPreview = (previewBars != null);

        if (!isPreview && (!RealtimeAudioAnalyzer.isEnabled() || !cfg.enabled)) {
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

            boolean wantsIdle = !audible && cfg.idleMode != 0 && RealtimeAudioAnalyzer.isPlaying();
            float targetIdle = wantsIdle ? 1.0f : 0.0f;
            idleEnv += (targetIdle - idleEnv) * (float) (1.0 - Math.exp(-dtSec / 0.16));
            if (idleEnv < 0.004f && targetIdle == 0f) idleEnv = 0f;
            idleActive = idleEnv > 0.004f;
        }

        // Fill smoothed bars array
        if (hasAudio && (audible || !idleActive)) {
            if (cfg.spatialSmooth && !isPreview) {
                boolean wrap = (cfg.shapeMode == VisualizerConfig.SHAPE_RADIAL);
                for (int i = 0; i < n; i++) {
                    int li = i > 0 ? i - 1 : (wrap ? n - 1 : 0);
                    int ri = i < n - 1 ? i + 1 : (wrap ? 0 : n - 1);
                    float smoothed = 0.15f * rawBars[li] + 0.70f * rawBars[i] + 0.15f * rawBars[ri];
                    bars[i] = smoothed * activityEnv;
                }
            } else {
                for (int i = 0; i < n; i++) {
                    bars[i] = rawBars[i] * activityEnv;
                }
            }
        } else if (idleActive) {
            fillIdleBars(cfg.idleMode, n, nowNanos / 1e9);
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
        if (cfg.beatPulse && !isPreview && audible) {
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
            if (isPreview) {
                peaks[i] = Math.max(clamped, Math.max(0f, peaks[i] - drop));
            } else {
                peaks[i] = Math.max(0f, Math.max(clamped, peaks[i] - drop));
            }
            if (peaks[i] > 0.002f) hasPeaks = true;
        }

        float renderEnv = isPreview ? 1f : Math.max(activityEnv, idleEnv);
        if (renderEnv <= 0f && !hasPeaks && pulse <= 0f) {
            return !isPreview && RealtimeAudioAnalyzer.isPlaying();
        }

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

        // Geometry
        float maxHPx = cfg.isOverflow()
                ? (cfg.maxHDp * density)
                : Math.min(rect.height(), cfg.maxHDp * density);
        float minHPx = Math.min(maxHPx, MIN_HEIGHT_DP * density * renderEnv);
        float spanHPx = Math.max(0f, maxHPx - minHPx);

        float sideMargin;
        if (shape == VisualizerConfig.SHAPE_FILLED_WAVE && dir <= VisualizerConfig.DIR_CENTER_IN) {
            sideMargin = 0f;
        } else if (dir <= VisualizerConfig.DIR_TOP_IN) {
            sideMargin = Math.min(radius * 0.4f, 8f * density);
        } else {
            sideMargin = 10f * density;
        }

        float availW = Math.max(1f, rect.width() - sideMargin * 2f);
        float rawGap = 2f * density;
        float gap = (n > 1 && rawGap * (n - 1) > availW * 0.45f)
                ? (availW * 0.45f) / (n - 1)
                : rawGap;
        float barW = Math.max(1f, (availW - gap * Math.max(0, n - 1)) / n);

        // Radial center resolution
        float cx = rect.centerX();
        float cy = rect.centerY();
        float rInner = Math.min(12f * density, rect.height() * 0.28f);
        if (shape == VisualizerConfig.SHAPE_RADIAL) {
            if (hasOverrideCenter) {
                cx = overrideCx;
                cy = overrideCy;
                rInner = overrideRInner;
            } else if (cfg.radialCenter == 0 && page != null) {
                View playBtn = findPlayButton(page);
                if (playBtn != null && playBtn.getVisibility() == View.VISIBLE && playBtn.getWidth() > 0) {
                    float[] off = computeRelativeCenter(playBtn, page);
                    cx = rect.left + off[0];
                    cy = rect.top + off[1];
                    rInner = Math.min(playBtn.getWidth(), playBtn.getHeight()) * 0.5f + 1.5f * density;
                } else {
                    cx = rect.left + 26f * density;
                    cy = rect.centerY();
                    rInner = 11f * density;
                }
            }
        }

        // Bloom setup
        float glowR = cfg.bloom
                ? (cfg.bloomRadius * (1.0f + 0.8f * pulse * cfg.beatStrength)) * density
                : 0f;
        int bloomAlpha = Math.round(cfg.bloomAlpha * renderEnv);
        boolean drawBloom = cfg.bloom && glowR > 0.5f && bloomAlpha > 0;
        boolean shadowPerBar = drawBloom && !cfg.bloomWhite && perBarColor;

        // Shader setup
        if (perBarColor) {
            wavePaint.setShader(null);
            wavePaint.clearShadowLayer();
        } else {
            updateShader(cfg, rect, dir, shape, cx, cy, maxHPx, sideMargin, activePal, palHash, nowNanos / 1e9);
            wavePaint.setShader(cachedShader);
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

        // 1. Beat pulse ring around the capsule (inside pill edge)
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

        // 2. Clip when drawing inside pill (caller can pass skipClip=true if already clipped)
        boolean doClip = !skipClip && !cfg.isOverflow();
        int save = -1;
        if (doClip) {
            save = canvas.save();
            clipPath.reset();
            clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.clipPath(clipPath);
        }

        // 3. White bloom under-pass (two-pass so white glow sits evenly behind colored gradient)
        if (drawBloom && cfg.bloomWhite) {
            glowPaint.setShader(null);
            glowPaint.setColor(0x01000000);
            glowPaint.setShadowLayer(glowR, 0f, 0f, Color.argb(bloomAlpha, 255, 255, 255));
            drawShapes(canvas, glowPaint, false, cfg, n, shape, dir, rect,
                    sideMargin, gap, barW, minHPx, spanHPx, cx, cy, rInner,
                    activePal, false, false, floor, renderEnv, density);
        }

        // 4. Main color pass
        drawShapes(canvas, wavePaint, true, cfg, n, shape, dir, rect,
                sideMargin, gap, barW, minHPx, spanHPx, cx, cy, rInner,
                activePal, perBarColor, shadowPerBar, floor, renderEnv, density);

        // 5. Connected glowing peak contour on Wave / Filled wave (SoundCloud unique feature)
        if (isWaveShape && cfg.peakHold && cfg.peakWaveLine) {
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
            }
        }

        if (doClip) {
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
                || (cfg.colorMode == VisualizerConfig.COLOR_COVER && CoverPaletteTracker.isFading());
    }

    private void drawShapes(Canvas canvas, Paint paint, boolean colorPass,
                            VisualizerConfig.Snapshot cfg, int n, int shape, int dir,
                            RectF rect, float sideMargin, float gap, float barW,
                            float minHPx, float spanHPx, float cx, float cy, float rInner,
                            int[] pal, boolean perBarColor, boolean shadowPerBar,
                            boolean floor, float renderEnv, float density) {
        int bloomAlpha = Math.round(cfg.bloomAlpha * renderEnv);
        float glowR = cfg.bloom
                ? (cfg.bloomRadius * (1.0f + 0.8f * pulse * cfg.beatStrength)) * density
                : 0f;

        if (shape == VisualizerConfig.SHAPE_RADIAL) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, 2f * density));
            float capLen = 2f * density;
            int sides = cfg.radialMirror ? 2 : 1;

            for (int i = 0; i < n; i++) {
                float lvl = bars[i];
                float pk = peaks[i];
                boolean hasPk = cfg.peakHold && pk > 0.001f;
                if (lvl <= 0.001f && !floor && !hasPk) continue;

                float h = minHPx + lvl * spanHPx;
                if (colorPass && perBarColor) {
                    int c = applyEnvAlpha(VisualizerConfig.samplePalette(pal, lvl), renderEnv);
                    setBarColor(paint, c, shadowPerBar, glowR, bloomAlpha);
                }

                for (int s = 0; s < sides; s++) {
                    double angle;
                    if (cfg.radialMirror) {
                        double step = Math.PI / n;
                        angle = (s == 0)
                                ? (i * step - Math.PI * 0.5)
                                : ((n - 1 - i) * step + Math.PI * 0.5);
                    } else {
                        angle = (i * (2.0 * Math.PI / n)) - Math.PI * 0.5;
                    }
                    float cos = (float) Math.cos(angle);
                    float sin = (float) Math.sin(angle);

                    if (lvl > 0.001f || floor) {
                        canvas.drawLine(
                                cx + rInner * cos, cy + rInner * sin,
                                cx + (rInner + h) * cos, cy + (rInner + h) * sin,
                                paint);
                    }
                    if (hasPk) {
                        if (colorPass && perBarColor) {
                            int pc = applyEnvAlpha(VisualizerConfig.samplePalette(pal, pk), renderEnv);
                            setBarColor(paint, pc, shadowPerBar, glowR, bloomAlpha);
                        }
                        float pr = rInner + minHPx + pk * spanHPx;
                        canvas.drawLine(
                                cx + pr * cos, cy + pr * sin,
                                cx + (pr + capLen) * cos, cy + (pr + capLen) * sin,
                                paint);
                    }
                }
            }
            return;
        }

        if (shape == VisualizerConfig.SHAPE_WAVE || shape == VisualizerConfig.SHAPE_FILLED_WAVE) {
            float top = rect.top;
            float bottom = rect.bottom;
            float mid = rect.centerY();
            float baseY;
            if (dir == VisualizerConfig.DIR_BOTTOM_IN || dir == VisualizerConfig.DIR_BOTTOM_OUT) {
                baseY = bottom;
            } else if (dir == VisualizerConfig.DIR_TOP_IN || dir == VisualizerConfig.DIR_TOP_OUT) {
                baseY = top;
            } else {
                baseY = mid;
            }

            wavePath.reset();
            if (colorPass) peakPath.reset();

            float startX = (shape == VisualizerConfig.SHAPE_FILLED_WAVE && dir <= VisualizerConfig.DIR_CENTER_IN)
                    ? rect.left
                    : (rect.left + sideMargin);
            float endX = (shape == VisualizerConfig.SHAPE_FILLED_WAVE && dir <= VisualizerConfig.DIR_CENTER_IN)
                    ? rect.right
                    : (rect.right - sideMargin);
            float spanW = Math.max(1f, endX - startX);
            float stepX = n > 1 ? spanW / (n - 1) : spanW;

            float firstX = startX;
            float lastX = startX;
            float prevX = startX;
            float prevY = baseY;
            float prevPY = baseY;

            for (int i = 0; i < n; i++) {
                float x = (i == n - 1) ? endX : (startX + i * stepX);
                float h = minHPx + bars[i] * spanHPx;
                float y = barY(dir, h, top, bottom, mid);
                float ph = minHPx + peaks[i] * spanHPx;
                float py = barY(dir, ph, top, bottom, mid);

                if (i == 0) {
                    firstX = x;
                    if (shape == VisualizerConfig.SHAPE_FILLED_WAVE) {
                        wavePath.moveTo(x, baseY);
                        wavePath.lineTo(x, y);
                    } else {
                        wavePath.moveTo(x, y);
                    }
                    if (colorPass) peakPath.moveTo(x, py);
                } else if (i == n - 1) {
                    wavePath.quadTo(prevX, prevY, x, y);
                    if (colorPass) peakPath.quadTo(prevX, prevPY, x, py);
                } else {
                    float mx = (prevX + x) * 0.5f;
                    wavePath.quadTo(prevX, prevY, mx, (prevY + y) * 0.5f);
                    if (colorPass) peakPath.quadTo(prevX, prevPY, mx, (prevPY + py) * 0.5f);
                }
                prevX = x;
                prevY = y;
                prevPY = py;
                lastX = x;
            }

            if (shape == VisualizerConfig.SHAPE_FILLED_WAVE) {
                paint.setStyle(Paint.Style.FILL);
                wavePath.lineTo(lastX, baseY);
                wavePath.lineTo(firstX, baseY);
                wavePath.close();
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, 2f * density));
            }
            canvas.drawPath(wavePath, paint);
            return;
        }

        if (shape == VisualizerConfig.SHAPE_CIRCLES) {
            paint.setStyle(Paint.Style.FILL);
            float top = rect.top;
            float bottom = rect.bottom;
            float mid = rect.centerY();
            for (int i = 0; i < n; i++) {
                float lvl = bars[i];
                if (colorPass && perBarColor) {
                    int c = applyEnvAlpha(VisualizerConfig.samplePalette(pal, lvl), renderEnv);
                    setBarColor(paint, c, shadowPerBar, glowR, bloomAlpha);
                }
                float cxBar = rect.left + sideMargin + i * (barW + gap) + barW * 0.5f;
                float h = minHPx + lvl * spanHPx;
                float cyBar = barY(dir, h, top, bottom, mid);
                float cr = (1f + 3f * lvl) * density;
                canvas.drawCircle(cxBar, cyBar, cr, paint);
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

            float xLeft = rect.left + sideMargin + i * (barW + gap) + (barW - drawW) * 0.5f;
            float xRight = xLeft + drawW;

            if (lvl > 0.001f || floor) {
                if (colorPass && perBarColor) {
                    int c = applyEnvAlpha(VisualizerConfig.samplePalette(pal, lvl), renderEnv);
                    setBarColor(paint, c, shadowPerBar, glowR, bloomAlpha);
                }
                float h = minHPx + lvl * spanHPx;
                float bTop;
                float bBot;
                if (dir == VisualizerConfig.DIR_TOP_IN) {
                    bTop = top;
                    bBot = top + h;
                } else if (dir == VisualizerConfig.DIR_CENTER_IN) {
                    bTop = mid - h * 0.5f;
                    bBot = mid + h * 0.5f;
                } else if (dir == VisualizerConfig.DIR_BOTTOM_OUT) {
                    bTop = bottom;
                    bBot = bottom + h;
                } else if (dir == VisualizerConfig.DIR_TOP_OUT) {
                    bTop = top - h;
                    bBot = top;
                } else {
                    bTop = bottom - h;
                    bBot = bottom;
                }
                drawRectBar(canvas, paint, xLeft, bTop, xRight, bBot, cornerR);
            }

            if (hasPk) {
                if (colorPass && perBarColor) {
                    int pc = applyEnvAlpha(VisualizerConfig.samplePalette(pal, pk), renderEnv);
                    setBarColor(paint, pc, shadowPerBar, glowR, bloomAlpha);
                }
                float ph = minHPx + pk * spanHPx;
                if (dir == VisualizerConfig.DIR_TOP_IN) {
                    drawRectBar(canvas, paint, xLeft, top + ph, xRight, top + ph + capH, cornerR);
                } else if (dir == VisualizerConfig.DIR_CENTER_IN) {
                    float pt = mid - ph * 0.5f;
                    float pb = mid + ph * 0.5f;
                    drawRectBar(canvas, paint, xLeft, pt, xRight, pt + capH, cornerR);
                    drawRectBar(canvas, paint, xLeft, pb - capH, xRight, pb, cornerR);
                } else if (dir == VisualizerConfig.DIR_BOTTOM_OUT) {
                    drawRectBar(canvas, paint, xLeft, bottom + ph, xRight, bottom + ph + capH, cornerR);
                } else if (dir == VisualizerConfig.DIR_TOP_OUT) {
                    drawRectBar(canvas, paint, xLeft, top - ph - capH, xRight, top - ph, cornerR);
                } else {
                    drawRectBar(canvas, paint, xLeft, bottom - ph - capH, xRight, bottom - ph, cornerR);
                }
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
        if (dir == VisualizerConfig.DIR_BOTTOM_OUT) return bottom + h;
        if (dir == VisualizerConfig.DIR_TOP_OUT) return top - h;
        return bottom - h;
    }

    private void setBarColor(Paint p, int color, boolean shadowPerBar, float glowR, int bloomAlpha) {
        p.setColor(color);
        if (shadowPerBar) {
            int sa = (Color.alpha(color) * bloomAlpha) / 255;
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

    private void updateShader(VisualizerConfig.Snapshot cfg, RectF rect, int dir, int shape,
                              float cx, float cy, float maxHPx, float sideMargin,
                              int[] pal, int palHash, double nowSec) {
        float x0;
        float y0;
        float x1;
        float y1;
        if (cfg.gradOrient == VisualizerConfig.GRAD_BY_LEVEL) {
            boolean upward = (dir != VisualizerConfig.DIR_TOP_IN && dir != VisualizerConfig.DIR_BOTTOM_OUT);
            float baseY;
            if (dir == VisualizerConfig.DIR_BOTTOM_IN || dir == VisualizerConfig.DIR_BOTTOM_OUT) {
                baseY = rect.bottom;
            } else if (dir == VisualizerConfig.DIR_TOP_IN || dir == VisualizerConfig.DIR_TOP_OUT) {
                baseY = rect.top;
            } else {
                baseY = rect.centerY();
            }
            x0 = rect.centerX();
            x1 = x0;
            y0 = baseY;
            y1 = upward ? (baseY - maxHPx) : (baseY + maxHPx);
        } else if (shape == VisualizerConfig.SHAPE_RADIAL) {
            float rad = Math.max(20f, maxHPx + 12f);
            x0 = cx - rad;
            x1 = cx + rad;
            y0 = cy;
            y1 = cy;
        } else if (cfg.gradOrient == VisualizerConfig.GRAD_VERT) {
            x0 = rect.centerX();
            x1 = x0;
            y0 = rect.bottom;
            y1 = rect.top;
        } else {
            x0 = rect.left + sideMargin;
            x1 = rect.right - sideMargin;
            y0 = rect.centerY();
            y1 = y0;
        }

        boolean anim = cfg.animatedGradient && cfg.gradOrient != VisualizerConfig.GRAD_BY_LEVEL;
        if (cachedShader == null
                || shaderHash != palHash
                || shaderCfgVersion != cfg.version
                || shaderAnimated != anim
                || Float.compare(shaderX0, x0) != 0
                || Float.compare(shaderY0, y0) != 0
                || Float.compare(shaderX1, x1) != 0
                || Float.compare(shaderY1, y1) != 0) {
            cachedShader = new LinearGradient(
                    x0, y0, x1, y1,
                    pal, null,
                    anim ? Shader.TileMode.MIRROR : Shader.TileMode.CLAMP);
            shaderHash = palHash;
            shaderCfgVersion = cfg.version;
            shaderAnimated = anim;
            shaderX0 = x0;
            shaderY0 = y0;
            shaderX1 = x1;
            shaderY1 = y1;
        }

        if (anim) {
            gradMatrix.reset();
            float span = (cfg.gradOrient == VisualizerConfig.GRAD_VERT)
                    ? Math.max(1f, rect.height())
                    : Math.max(1f, rect.width() - sideMargin * 2f);
            float speed = Math.max(0.1f, cfg.gradSpeed);
            float phase = (float) ((nowSec % speed) / speed);
            if (cfg.gradAnimType == 2) {
                float rCx = (shape == VisualizerConfig.SHAPE_RADIAL) ? cx : rect.centerX();
                float rCy = (shape == VisualizerConfig.SHAPE_RADIAL) ? cy : rect.centerY();
                gradMatrix.setRotate(phase * 360f, rCx, rCy);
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

    private void fillIdleBars(int mode, int n, double nowSec) {
        if (mode == 1) {
            for (int i = 0; i < n; i++) {
                double v = 0.5 + 0.45 * Math.sin(6.0 * nowSec + ((double) i / n) * 2.0 * Math.PI);
                idleBuf[i] = (float) Math.max(0.01, Math.min(1.0, v));
            }
        } else if (mode == 2) {
            double t = (nowSec % 2.0) / 2.0;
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

    private View findPlayButton(View page) {
        if (!playBtnIdResolved) {
            playBtnIdResolved = true;
            try {
                cachedPlayBtnId = page.getResources().getIdentifier(
                        "footer_play_pause", "id", page.getContext().getPackageName());
            } catch (Throwable ignored) {
            }
        }
        return cachedPlayBtnId > 0 ? page.findViewById(cachedPlayBtnId) : null;
    }

    private static float[] computeRelativeCenter(View child, View ancestor) {
        float x = child.getWidth() * 0.5f;
        float y = child.getHeight() * 0.5f;
        View cur = child;
        for (int d = 0; d < 8 && cur != null && cur != ancestor; d++) {
            x += cur.getLeft() + cur.getTranslationX();
            y += cur.getTop() + cur.getTranslationY();
            ViewParent p = cur.getParent();
            if (p instanceof View) {
                View pv = (View) p;
                x -= pv.getScrollX();
                y -= pv.getScrollY();
                cur = pv;
            } else {
                break;
            }
        }
        return new float[]{x, y};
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