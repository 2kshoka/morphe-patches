package nl.johninnl.soundcloud.audio;

import java.util.Arrays;

/**
 * Stereo Width, Mono downmix, L/R Balance, and zero-allocation Schroeder/Freeverb
 * with smooth continuous Reverb Wet and Room Size modulation.
 */
final class StereoAndReverbStage implements DspStage {

    private static final int[] COMB_BASE = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
    private static final int[] ALLPASS_BASE = {556, 441, 341, 225};
    private static final int STEREO_SPREAD = 23;
    private static final double MAX_ROOM_SCALE = 1.40;
    private static final float ALLPASS_FB = 0.5f;

    private int sampleRate = 44100;
    private int channels = 2;
    private int glideFrames = 882;

    private final SmoothRamp widthRamp = new SmoothRamp(1.0);
    private final SmoothRamp monoRamp = new SmoothRamp(0.0);
    private final SmoothRamp leftGainRamp = new SmoothRamp(1.0);
    private final SmoothRamp rightGainRamp = new SmoothRamp(1.0);
    private final SmoothRamp reverbWetRamp = new SmoothRamp(0.0);
    private final SmoothRamp roomSizeRamp = new SmoothRamp(0.5);

    private float[][][] combBuf;
    private int[][] combWritePos;
    private float[][] combDamped;
    private float[][][] allpassBuf;
    private int[][] allpassWritePos;

    private AudioSettingsSnapshot applied;

    @Override
    public void configure(int sampleRate, int channels) {
        this.sampleRate = Math.max(8000, sampleRate);
        this.channels = Math.max(1, channels);
        this.glideFrames = Math.max(1, (int) Math.round(0.020 * this.sampleRate));

        double srScale = (this.sampleRate / 44100.0) * MAX_ROOM_SCALE;
        combBuf = new float[this.channels][COMB_BASE.length][];
        combWritePos = new int[this.channels][COMB_BASE.length];
        combDamped = new float[this.channels][COMB_BASE.length];
        allpassBuf = new float[this.channels][ALLPASS_BASE.length][];
        allpassWritePos = new int[this.channels][ALLPASS_BASE.length];

        for (int c = 0; c < this.channels; c++) {
            for (int i = 0; i < COMB_BASE.length; i++) {
                int maxLen = Math.max(16, (int) Math.ceil((COMB_BASE[i] + c * STEREO_SPREAD) * srScale) + 4);
                combBuf[c][i] = new float[maxLen];
            }
            for (int i = 0; i < ALLPASS_BASE.length; i++) {
                int maxLen = Math.max(8, (int) Math.ceil((ALLPASS_BASE[i] + c * STEREO_SPREAD) * srScale) + 4);
                allpassBuf[c][i] = new float[maxLen];
            }
        }
        reset();
    }

    @Override
    public void reset() {
        clearReverb();
        widthRamp.snap(1.0);
        monoRamp.snap(0.0);
        leftGainRamp.snap(1.0);
        rightGainRamp.snap(1.0);
        reverbWetRamp.snap(0.0);
        roomSizeRamp.snap(0.5);
        applied = null;
    }

    @Override
    public void onSeekFlush() {
        clearReverb();
    }

    @Override
    public void onNewTrack() {
        clearReverb();
    }

    private void clearReverb() {
        if (combBuf == null) return;
        for (float[][] ch : combBuf) for (float[] l : ch) Arrays.fill(l, 0f);
        for (float[][] ch : allpassBuf) for (float[] l : ch) Arrays.fill(l, 0f);
        for (float[] d : combDamped) Arrays.fill(d, 0f);
    }

    @Override
    public void process(double[] interleaved, int frames, int channels, AudioSettingsSnapshot params) {
        refresh(params);
        if (isIdle()) {
            return;
        }

        double srRatio = sampleRate / 4410