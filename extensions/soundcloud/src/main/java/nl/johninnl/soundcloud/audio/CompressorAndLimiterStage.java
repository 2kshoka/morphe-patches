package nl.johninnl.soundcloud.audio;

/**
 * Stereo-linked Soft-Knee Dynamic Range Compressor (Threshold, Ratio, Makeup Gain)
 * followed by a fast Peak Limiter and final anti-clip safety ceiling.
 */
final class CompressorAndLimiterStage implements DspStage {

    private static final double HARD_SAFETY_CEILING = 0.992; // -0.07 dBFS anti-clip guard
    private static final double COMP_KNEE_DB = 4.0;

    private int sampleRate = 44100;
    private int glideFrames = 882;

    // Compressor state
    private double compAttackCoef, compReleaseCoef;
    private double compEnvDb = -96.0;
    private final SmoothRamp compMix = new SmoothRamp(0.0);
    private final SmoothRamp compMakeupLin = new SmoothRamp(1.0);

    // Peak Limiter state
    private double limReleaseCoef;
    private double limEnv;
    private double limGain = 1.0;
    private final SmoothRamp limCeilingLin = new SmoothRamp(0.966);
    private final SmoothRamp limEnableMix = new SmoothRamp(1.0);

    private AudioSettingsSnapshot applied;

    @Override
    public void configure(int sampleRate, int channels) {
        this.sampleRate = Math.max(8000, sampleRate);
        this.glideFrames = Math.max(1, (int) Math.round(0.020 * this.sampleRate));

        compAttackCoef = 1.0 - Math.exp(-1.0 / (0.008 * this.sampleRate));
        compReleaseCoef = 1.0 - Math.exp(-1.0 / (0.120 * this.sampleRate));
        limReleaseCoef = 1.0 - Math.exp(-1.0 / (0.080 * this.sampleRate));

        reset();
    }

    @Override
    public void reset() {
        compEnvDb = -96.0;
        limEnv = 0.0;
        limGain = 1.0;
        compMix.snap(0.0);
        compMakeupLin.snap(1.0);
        limCeilingLin.snap(0.966);
        limEnableMix.snap(1.0);
        applied = null;
    }

    @Override
    public void onNewTrack() {
        compEnvDb = -96.0;
        limEnv = 0.0;
        limGain = 1.0;
    }

    @Override
    public void process(double[] interleaved, int frames, int channels, AudioSettingsSnapshot params) {
        refresh(params);

        double thresh = params.compThresholdDb;
        double ratio = Math.max(1.0, params.compRatio);
        double slope = (1.0 / ratio) - 1.0;
        double halfKnee = COMP_KNEE_DB * 0.5;

        for (int f = 0; f < frames; f++) {
            double cMix = compMix.next();
            double cMakeup = compMakeupLin.next();
            double ceil = limCeilingLin.next();
            double lMix = limEnableMix.next();

            int base = f * channels;

            // ---- 1. Stereo-linked Compressor ----
            if (cMix > 1e-4) {
                double peak = 0.0;
                for (int c = 0; c < channels; c++) {
                    peak = Math.max(peak, Math.abs(interleaved[base + c]));
                }
                double inDb = 20.0 * Math.log10(Math.max(1e-5, peak));
                double coef = inDb > compEnvDb ? compAttackCoef : compReleaseCoef;
                compEnvDb += (inDb - compEnvDb) * coef;

                double over = compEnvDb - thresh;
                double gainRedDb = 0.0;
                if (over > -halfKnee) {
                    if (over < halfKnee) {
                        double t = over + halfKnee;
                        gainRedDb = (slope * t * t) / (2.0 * COMP_KNEE_DB);
                    } else {
                        gainRedDb = slope * over;
                    }
                }
                double targetCompGain = Math.pow(10.0, gainRedDb / 20.0) * cMakeup;
                double finalCompGain = 1.0 + cMix * (targetCompGain - 1.0);

                for (int c = 0; c < channels; c++) {
                    interleaved[base + c] *= finalCompGain;
                }
            }

            // ---- 2. Peak Limiter + Anti-Clip Ceiling ----
            double peak = 0.0;
            for (int c = 0; c < channels; c++) {
                peak = Math.max(peak, Math.abs(interleaved[base + c]));
            }

            double activeCeil = lMix > 1e-4
                    ? (HARD_SAFETY_CEILING + lMix * (ceil - HARD_SAFETY_CEILING))
                    : HARD_SAFETY_CEILING;

            if (peak > limEnv) {
                limEnv = peak; // zero-overshoot catch
            } else {
                limEnv = peak + (limEnv - peak) * (1.0 - limReleaseCoef);
            }

            double targetLimGain = limEnv > activeCeil ? (activeCeil / limEnv) : 1.0;
            if (targetLimGain < limGain) {
                limGain = targetLimGain;
            } else {
                limGain += (targetLimGain - limGain) * limReleaseCoef;
            }

            // Hard safety clamp guarantees sample never exceeds HARD_SAFETY_CEILING
            double safetyGain = limGain;
            if (peak * safetyGain > HARD_SAFETY_CEILING) {
                safetyGain = HARD_SAFETY_CEILING / peak;
            }

            if (safetyGain < 0.99999) {
                for (int c = 0; c < channels; c++) {
                    interleaved[base + c] *= safetyGain;
                }
            }
        }
    }

    private void refresh(AudioSettingsSnapshot now) {
        if (now == applied) return;
        int frames = applied == null ? 0 : glideFrames;
        applied = now;

        compMix.glideTo(now.compressorEnabled ? 1.0 : 0.0, frames);
        compMakeupLin.glideTo(now.compressorEnabled ? Math.pow(10.0, now.compMakeupDb / 20.0) : 1.0, frames);
        limEnableMix.glideTo(now.limiterEnabled ? 1.0 : 0.0, frames);
        limCeilingLin.glideTo(Math.max(0.15, Math.min(HARD_SAFETY_CEILING, Math.pow(10.0, now.limiterCeilingDb / 20.0))), frames);
    }
}
