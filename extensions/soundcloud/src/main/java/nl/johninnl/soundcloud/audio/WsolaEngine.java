package nl.johninnl.soundcloud.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

public final class WsolaEngine {

    private static final int ENCODING_PCM_FLOAT = 4;
    private static final int MAX_CHANNELS = 8;
    private static final ByteBuffer EMPTY_BUFFER =
            ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder());

    private int sampleRate;
    private int channels;
    private boolean isFloat;
    private int bytesPerFrame;

    private volatile float targetSpeed = 1.0f;
    private volatile float targetPitch = 1.0f;
    private float curSpeed = 1.0f;
    private float curPitch = 1.0f;
    private boolean snapParamsPending = true;

    private int overlapFrames;
    private int seqFrames;
    private int stepOut;
    private int seekRange;
    private int halfSeek;
    private int declickFrames;
    private float[] hann;
    private float[] prevTail;
    private boolean tailPrimed;
    private double skipAcc;

    private final float[] lastOutSample = new float[MAX_CHANNELS];
    private final float[] declickFromSample = new float[MAX_CHANNELS];
    private boolean hasLastOutSample;
    private boolean needEntryDeclick;
    private int entryDeclickPos;

    private float[] inBuf = new float[0];
    private int inFrames;

    private float[] resInBuf = new float[0];
    private int resInFrames;
    private double resPos;

    private float[] outBuf = new float[0];
    private int outFrames;
    private ByteBuffer directOut = EMPTY_BUFFER;

    private boolean inputEnded;
    private boolean eosFlushed;
    private long inputBytes;
    private long outputBytes;

    public void configure(int sampleRate, int channelCount, int encoding) {
        int newChannels = Math.max(1, Math.min(MAX_CHANNELS, channelCount));
        if (this.channels != newChannels) {
            hasLastOutSample = false;
            Arrays.fill(lastOutSample, 0f);
        }
        this.sampleRate = Math.max(8000, sampleRate);
        this.channels = newChannels;
        this.isFloat = (encoding == ENCODING_PCM_FLOAT);
        this.bytesPerFrame = this.channels * (this.isFloat ? 4 : 2);

        this.overlapFrames = Math.max(64, (this.sampleRate * 10) / 1000);
        this.seqFrames = Math.max(overlapFrames * 3, (this.sampleRate * 44) / 1000);
        this.stepOut = seqFrames - overlapFrames;
        this.seekRange = Math.max(32, (this.sampleRate * 14) / 1000);
        this.halfSeek = seekRange / 2;
        this.declickFrames = Math.max(32, (this.sampleRate * 3) / 1000);

        this.hann = new float[overlapFrames];
        for (int i = 0; i < overlapFrames; i++) {
            hann[i] = 0.5f * (1.0f - (float) Math.cos(Math.PI * (i + 0.5) / overlapFrames));
        }

        this.prevTail = new float[overlapFrames * this.channels];
        int cap = Math.max(16384, seqFrames * 4) * this.channels;
        if (inBuf.length < cap) inBuf = new float[cap];
        if (resInBuf.length < cap) resInBuf = new float[cap];
        if (outBuf.length < cap) outBuf = new float[cap];
        snapParamsPending = true;
        flush();
    }

    public void setSpeed(float speed) {
        this.targetSpeed = Math.max(0.25f, Math.min(4.0f, speed));
    }

    public void setPitch(float pitch) {
        this.targetPitch = Math.max(0.25f, Math.min(4.0f, pitch));
    }

    public boolean shouldHandle() {
        return Math.abs(targetSpeed - 1.0f) >= 0.001f || Math.abs(targetPitch - 1.0f) >= 0.001f;
    }

    public void flush() {
        if (snapParamsPending) {
            curSpeed = targetSpeed;
            curPitch = targetPitch;
            snapParamsPending = false;
            hasLastOutSample = false;
            needEntryDeclick = false;
            Arrays.fill(lastOutSample, 0f);
            Arrays.fill(declickFromSample, 0f);
        } else if (hasLastOutSample) {
            System.arraycopy(lastOutSample, 0, declickFromSample, 0, channels);
            needEntryDeclick = true;
            entryDeclickPos = 0;
        } else {
            needEntryDeclick = false;
        }

        inFrames = 0;
        resInFrames = 0;
        outFrames = 0;
        resPos = 0.0;
        skipAcc = 0.0;
        tailPrimed = false;
        inputEnded = false;
        eosFlushed = false;
        inputBytes = 0L;
        outputBytes = 0L;
        if (prevTail != null) {
            Arrays.fill(prevTail, 0f);
        }
    }

    public void reset() {
        targetSpeed = 1.0f;
        targetPitch = 1.0f;
        curSpeed = 1.0f;
        curPitch = 1.0f;
        snapParamsPending = true;
        hasLastOutSample = false;
        needEntryDeclick = false;
        Arrays.fill(lastOutSample, 0f);
        Arrays.fill(declickFromSample, 0f);
        flush();
    }

    public void queueInput(ByteBuffer input) {
        if (input == null || !input.hasRemaining() || bytesPerFrame <= 0) return;
        input.order(ByteOrder.nativeOrder());
        int bytes = input.remaining();
        int frames = bytes / bytesPerFrame;
        if (frames <= 0) return;

        inputBytes += (long) frames * bytesPerFrame;
        ensureInCapacity(frames);
        int start = inFrames * channels;
        int totalSamples = frames * channels;

        if (isFloat) {
            for (int i = 0; i < totalSamples; i++) {
                inBuf[start + i] = input.getFloat();
            }
        } else {
            for (int i = 0; i < totalSamples; i++) {
                inBuf[start + i] = input.getShort() / 32768.0f;
            }
        }
        inFrames += frames;
        processPipeline();
    }

    public void queueEndOfStream() {
        if (inputEnded) return;
        inputEnded = true;
        if (!eosFlushed) {
            eosFlushed = true;
            boolean directToOut = Math.abs(curPitch - 1.0f) < 0.005f;
            if (tailPrimed) {
                if (directToOut) appendOut(prevTail, 0, overlapFrames);
                else appendResIn(prevTail, 0, overlapFrames);
                tailPrimed = false;
            }
            if (inFrames > 0) {
                if (directToOut) appendOut(inBuf, 0, inFrames);
                else appendResIn(inBuf, 0, inFrames);
                inFrames = 0;
            }
            if (!directToOut && resInFrames > 0) {
                resampleCubic(curPitch);
            }
        }
    }

    public ByteBuffer getOutput() {
        if (outFrames <= 0) return EMPTY_BUFFER;

        if (needEntryDeclick && declickFrames > 0) {
            int n = Math.min(outFrames, declickFrames - entryDeclickPos);
            for (int f = 0; f < n; f++) {
                float w = 0.5f - 0.5f * (float) Math.cos(Math.PI * (entryDeclickPos + f + 1) / (float) declickFrames);
                float inv = 1.0f - w;
                int base = f * channels;
                for (int c = 0; c < channels; c++) {
                    outBuf[base + c] = declickFromSample[c] * inv + outBuf[base + c] * w;
                }
            }
            entryDeclickPos += n;
            if (entryDeclickPos >= declickFrames) {
                needEntryDeclick = false;
            }
        }

        int lastBase = (outFrames - 1) * channels;
        for (int c = 0; c < channels; c++) {
            lastOutSample[c] = outBuf[lastBase + c];
        }
        hasLastOutSample = true;

        int totalSamples = outFrames * channels;
        int byteCount = outFrames * bytesPerFrame;
        if (directOut.capacity() < byteCount) {
            directOut = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder());
        } else {
            directOut.clear();
        }
        if (isFloat) {
            for (int i = 0; i < totalSamples; i++) {
                float v = outBuf[i];
                if (v > 1.0f) v = 1.0f;
                else if (v < -1.0f) v = -1.0f;
                directOut.putFloat(v);
            }
        } else {
            for (int i = 0; i < totalSamples; i++) {
                int s = Math.round(outBuf[i] * 32768.0f);
                if (s > 32767) s = 32767;
                else if (s < -32768) s = -32768;
                directOut.putShort((short) s);
            }
        }
        directOut.flip();
        outFrames = 0;
        outputBytes += byteCount;
        return directOut;
    }

    public boolean isEnded() {
        return inputEnded && outFrames == 0;
    }

    public long getMediaDuration(long playoutDuration) {
        long totalOutBytes = outputBytes + (long) outFrames * bytesPerFrame;
        if (totalOutBytes >= 32768L) {
            long bufferedInBytes = ((long) inFrames + Math.round(resInFrames * curPitch)) * bytesPerFrame;
            long processedIn = inputBytes - bufferedInBytes;
            if (processedIn > 0L) {
                return scaleLargeTimestamp(playoutDuration, processedIn, totalOutBytes);
            }
        }
        return Math.round((double) curSpeed * playoutDuration);
    }

    private void glideParams(float rate) {
        float tS = targetSpeed;
        float tP = targetPitch;
        float ds = tS - curSpeed;
        float dp = tP - curPitch;
        curSpeed = Math.abs(ds) < 0.002f ? tS : (curSpeed + ds * rate);
        curPitch = Math.abs(dp) < 0.002f ? tP : (curPitch + dp * rate);
    }

    private void processPipeline() {
        if (snapParamsPending) {
            curSpeed = targetSpeed;
            curPitch = targetPitch;
            snapParamsPending = false;
        } else {
            glideParams(0.45f);
        }

        if (Math.abs(curSpeed - curPitch) < 0.005f) {
            if (tailPrimed) {
                appendResIn(prevTail, 0, overlapFrames);
                tailPrimed = false;
            }
            if (inFrames > 0) {
                appendResIn(inBuf, 0, inFrames);
                inFrames = 0;
                resampleCubic(curPitch);
            }
            return;
        }

        boolean directToOut = Math.abs(curPitch - 1.0f) < 0.005f;
        if (directToOut && resInFrames > 0) {
            resampleCubic(1.0);
            resInFrames = 0;
            resPos = 0.0;
        }

        double maxSpeed = Math.max(curSpeed, targetSpeed);
        double minPitch = Math.min(curPitch, targetPitch);
        double worstNominal = stepOut * (maxSpeed / Math.max(0.25, minPitch));
        int minReq = Math.max(seekRange + seqFrames, (int) Math.ceil(worstNominal) + 2);

        while (inFrames >= minReq) {
            float ds = targetSpeed - curSpeed;
            curSpeed = Math.abs(ds) < 0.002f ? targetSpeed : (curSpeed + ds * 0.35f);
            double tempo = (double) curSpeed / (double) curPitch;
            double nominalSkip = (double) stepOut * tempo;

            if (!tailPrimed) {
                if (directToOut) appendOut(inBuf, 0, stepOut);
                else appendResIn(inBuf, 0, stepOut);
                System.arraycopy(inBuf, stepOut * channels, prevTail, 0, overlapFrames * channels);
                tailPrimed = true;
                skipAcc += nominalSkip - halfSeek;
            } else {
                int bestOff = findBestOverlapOffset();
                int bestBase = bestOff * channels;

                if (directToOut) {
                    writeCrossfadeToOut(bestBase);
                    int mid = stepOut - overlapFrames;
                    if (mid > 0) appendOut(inBuf, bestBase + overlapFrames * channels, mid);
                } else {
                    writeCrossfadeToResIn(bestBase);
                    int mid = stepOut - overlapFrames;
                    if (mid > 0) appendResIn(inBuf, bestBase + overlapFrames * channels, mid);
                }
                System.arraycopy(inBuf, bestBase + stepOut * channels, prevTail, 0, overlapFrames * channels);
                skipAcc += nominalSkip;
            }

            int skip = (int) Math.floor(skipAcc);
            if (skip > 0) {
                skipAcc -= skip;
                consumeIn(skip);
            }
        }

        if (!directToOut && resInFrames >= 4) {
            resampleCubic(curPitch);
        }
    }

    private int findBestOverlapOffset() {
        int ch = channels;
        int ov = overlapFrames;
        int coarseOffStep = Math.max(4, sampleRate / 12000);
        int coarseSampleStep = Math.max(2, sampleRate / 24000);
        int fineSampleStep = sampleRate > 64000 ? 2 : 1;

        int bestOff = halfSeek;
        double bestScore = -Double.MAX_VALUE;
        for (int off = 0; off <= seekRange; off += coarseOffStep) {
            double cross = 0.0;
            double energy = 1e-9;
            for (int f = 0; f < ov; f += coarseSampleStep) {
                int ti = f * ch;
                int bi = (off + f) * ch;
                for (int c = 0; c < ch; c++) {
                    float a = prevTail[ti + c];
                    float b = inBuf[bi + c];
                    cross += a * b;
                    energy += b * b;
                }
            }
            double score = cross >= 0.0 ? (cross * cross) / energy : -((cross * cross) / energy);
            if (score > bestScore) {
                bestScore = score;
                bestOff = off;
            }
        }

        int start = Math.max(0, bestOff - coarseOffStep);
        int end = Math.min(seekRange, bestOff + coarseOffStep);
        bestScore = -Double.MAX_VALUE;
        for (int off = start; off <= end; off++) {
            double cross = 0.0;
            double energy = 1e-9;
            for (int f = 0; f < ov; f += fineSampleStep) {
                int ti = f * ch;
                int bi = (off + f) * ch;
                for (int c = 0; c < ch; c++) {
                    float a = prevTail[ti + c];
                    float b = inBuf[bi + c];
                    cross += a * b;
                    energy += b * b;
                }
            }
            double score = cross >= 0.0 ? (cross * cross) / energy : -((cross * cross) / energy);
            if (score > bestScore) {
                bestScore = score;
                bestOff = off;
            }
        }
        return bestOff;
    }

    private void writeCrossfadeToOut(int bestBase) {
        ensureOutCapacity(overlapFrames);
        int ch = channels;
        int outPos = outFrames * ch;
        for (int f = 0; f < overlapFrames; f++) {
            float w = hann[f];
            float inv = 1.0f - w;
            int ti = f * ch;
            int bi = bestBase + ti;
            int oi = outPos + ti;
            for (int c = 0; c < ch; c++) {
                outBuf[oi + c] = prevTail[ti + c] * inv + inBuf[bi + c] * w;
            }
        }
        outFrames += overlapFrames;
    }

    private void writeCrossfadeToResIn(int bestBase) {
        ensureResInCapacity(overlapFrames);
        int ch = channels;
        int pos = resInFrames * ch;
        for (int f = 0; f < overlapFrames; f++) {
            float w = hann[f];
            float inv = 1.0f - w;
            int ti = f * ch;
            int bi = bestBase + ti;
            int ri = pos + ti;
            for (int c = 0; c < ch; c++) {
                resInBuf[ri + c] = prevTail[ti + c] * inv + inBuf[bi + c] * w;
            }
        }
        resInFrames += overlapFrames;
    }

    private void resampleCubic(double rate) {
        if (resInFrames < 4) return;
        int ch = channels;
        double pos = resPos;
        int maxIdx = resInFrames - 3;

        while (pos < maxIdx) {
            int i1 = (int) Math.floor(pos);
            float t = (float) (pos - i1);
            int i0 = Math.max(0, i1 - 1);
            int i2 = i1 + 1;
            int i3 = i1 + 2;

            ensureOutCapacity(1);
            int oi = outFrames * ch;
            for (int c = 0; c < ch; c++) {
                float y0 = resInBuf[i0 * ch + c];
                float y1 = resInBuf[i1 * ch + c];
                float y2 = resInBuf[i2 * ch + c];
                float y3 = resInBuf[i3 * ch + c];
                float a0 = -0.5f * y0 + 1.5f * y1 - 1.5f * y2 + 0.5f * y3;
                float a1 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3;
                float a2 = -0.5f * y0 + 0.5f * y2;
                float a3 = y1;
                outBuf[oi + c] = ((a0 * t + a1) * t + a2) * t + a3;
            }
            outFrames++;
            pos += rate;
        }

        int consumed = Math.max(0, (int) Math.floor(pos) - 1);
        if (consumed > 0 && consumed <= resInFrames) {
            int rem = resInFrames - consumed;
            if (rem > 0) {
                System.arraycopy(resInBuf, consumed * ch, resInBuf, 0, rem * ch);
            }
            resInFrames = rem;
            pos -= consumed;
        }
        resPos = pos;
    }

    private void consumeIn(int frames) {
        int drop = Math.min(frames, inFrames);
        int rem = inFrames - drop;
        if (rem > 0) {
            System.arraycopy(inBuf, drop * channels, inBuf, 0, rem * channels);
        }
        inFrames = rem;
    }

    private void appendOut(float[] src, int srcFloatOffset, int frames) {
        if (frames <= 0) return;
        ensureOutCapacity(frames);
        System.arraycopy(src, srcFloatOffset, outBuf, outFrames * channels, frames * channels);
        outFrames += frames;
    }

    private void appendResIn(float[] src, int srcFloatOffset, int frames) {
        if (frames <= 0) return;
        ensureResInCapacity(frames);
        System.arraycopy(src, srcFloatOffset, resInBuf, resInFrames * channels, frames * channels);
        resInFrames += frames;
    }

    private void ensureInCapacity(int addFrames) {
        int needed = (inFrames + addFrames) * channels;
        if (inBuf.length < needed) inBuf = Arrays.copyOf(inBuf, Math.max(needed, inBuf.length * 2));
    }

    private void ensureResInCapacity(int addFrames) {
        int needed = (resInFrames + addFrames) * channels;
        if (resInBuf.length < needed) resInBuf = Arrays.copyOf(resInBuf, Math.max(needed, resInBuf.length * 2));
    }

    private void ensureOutCapacity(int addFrames) {
        int needed = (outFrames + addFrames) * channels;
        if (outBuf.length < needed) outBuf = Arrays.copyOf(outBuf, Math.max(needed, outBuf.length * 2));
    }

    private static long scaleLargeTimestamp(long value, long mul, long div) {
        if (div <= 0L) return value;
        if (mul == div) return value;
        double factor = (double) mul / (double) div;
        return Math.round(value * factor);
    }
}