package nl.johninnl.soundcloud;

import androidx.media3.common.audio.AudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Zero-allocation pass-through Media3 AudioProcessor tap.
 * Copies incoming PCM into a reusable direct buffer without altering playback audio.
 */
@SuppressWarnings("unused")
public final class AudioTapProcessor implements AudioProcessor {

    private static final int ENCODING_PCM_16BIT = 2;
    private static final int ENCODING_PCM_FLOAT = 4;
    private static final ByteBuffer EMPTY = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder());

    private boolean active;
    private int sampleRate;
    private int channelCount;
    private int encoding;
    private boolean inputEnded;
    private ByteBuffer output = EMPTY;
    private ByteBuffer buffer = EMPTY;

    /** Injection point in DefaultAudioSink$DefaultAudioProcessorChain.<init>. */
    public static AudioProcessor[] withProcessor(AudioProcessor[] chain) {
        try {
            if (chain == null) {
                return new AudioProcessor[]{new AudioTapProcessor()};
            }
            AudioProcessor[] extended = new AudioProcessor[chain.length + 1];
            extended[0] = new AudioTapProcessor();
            System.arraycopy(chain, 0, extended, 1, chain.length);
            return extended;
        } catch (Throwable t) {
            return chain;
        }
    }

    @Override
    public AudioFormat g(AudioFormat format) {
        active = format != null
                && (format.c == ENCODING_PCM_16BIT || format.c == ENCODING_PCM_FLOAT)
                && format.b > 0
                && format.a > 0;
        if (!active) {
            return AudioFormat.e;
        }
        boolean formatChanged = sampleRate != format.a || channelCount != format.b || encoding != format.c;
        sampleRate = format.a;
        channelCount = format.b;
        encoding = format.c;
        if (formatChanged) {
            RealtimeAudioAnalyzer.onFlush(this, sampleRate, channelCount, encoding);
        }
        return format;
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public void c(ByteBuffer input) {
        if (input == null) return;
        int size = input.remaining();
        if (size <= 0) return;

        // Tap samples without modifying the caller's read state before copying
        RealtimeAudioAnalyzer.feed(this, input.duplicate(), sampleRate, channelCount, encoding);

        if (buffer.capacity() < size) {
            buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
        }
        buffer.clear();
        buffer.put(input);
        buffer.flip();
        output = buffer;
    }

    @Override
    public void d() {
        inputEnded = true;
    }

    @Override
    public ByteBuffer e() {
        ByteBuffer result = output;
        output = EMPTY;
        return result;
    }

    @Override
    public boolean b() {
        return inputEnded && output == EMPTY;
    }

    @Override
    public void flush() {
        output = EMPTY;
        inputEnded = false;
        if (active && sampleRate > 0) {
            RealtimeAudioAnalyzer.onFlush(this, sampleRate, channelCount, encoding);
        }
    }

    @Override
    public void reset() {
        output = EMPTY;
        inputEnded = false;
        buffer = EMPTY;
        active = false;
        RealtimeAudioAnalyzer.onReset(this);
    }
}