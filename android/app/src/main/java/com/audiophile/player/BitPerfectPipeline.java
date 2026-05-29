package com.audiophile.player;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.util.Log;

/**
 * BitPerfectPipeline — Exclusivity / Direct Path
 *
 * Enforces strict constraints to maximise the chance of a hardware
 * direct-output path (bypassing the Android software mixer):
 *
 *  • Uses {@link AudioTrack#getMinBufferSize} to minimise time-in-system
 *    and reduce the window for sample-rate conversion.
 *  • Requests {@link AudioTrack#PERFORMANCE_MODE_LOW_LATENCY} and
 *    {@link AudioAttributes#FLAG_LOW_LATENCY} (API 26+).
 *  • Uses {@link AudioAttributes#USAGE_MEDIA} +
 *    {@link AudioAttributes#CONTENT_TYPE_MUSIC}.
 *  • Encoding is kept at the source bit depth (16-bit PCM or 32-bit float).
 *
 * The {@link BitPerfectVerifier} is wired in to detect any silent
 * format conversion applied by the HAL.
 */
public final class BitPerfectPipeline {

    private static final String TAG = "BitPerfectPipeline";

    private AudioTrack audioTrack;
    private final BitPerfectVerifier verifier = new BitPerfectVerifier();

    private int sampleRate;
    private int channelMask;
    private int encoding;
    private int minBufferBytes;

    private volatile boolean active = false;

    public BitPerfectPipeline() {}

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    /**
     * Initialise the AudioTrack for the given source format.
     *
     * @param sampleRate  Source sample rate (e.g. 44100, 48000, 96000, 192000)
     * @param channels    Channel count (1 = mono, 2 = stereo)
     * @param bitDepth    Source bit depth (16 or 32)
     */
    public void prepare(int sampleRate, int channels, int bitDepth) {
        release();

        this.sampleRate  = sampleRate;
        this.channelMask = (channels == 1)
                ? AudioFormat.CHANNEL_OUT_MONO
                : AudioFormat.CHANNEL_OUT_STEREO;
        this.encoding    = (bitDepth == 32)
                ? AudioFormat.ENCODING_PCM_FLOAT
                : AudioFormat.ENCODING_PCM_16BIT;

        minBufferBytes = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding);
        if (minBufferBytes <= 0) {
            Log.e(TAG, "getMinBufferSize returned " + minBufferBytes
                    + " — format may be unsupported");
            minBufferBytes = 4096; // safe fallback
        }

        AudioAttributes.Builder attrBuilder = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            attrBuilder.setFlags(AudioAttributes.FLAG_LOW_LATENCY);
        }

        AudioAttributes attrs = attrBuilder.build();

        AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .setEncoding(encoding)
                .build();

        AudioTrack.Builder trackBuilder = new AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
        }

        audioTrack = trackBuilder.build();

        // Arm verifier with source format
        verifier.arm(sampleRate, bitDepth, channels);

        // Start playback immediately — matches working project pattern
        audioTrack.play();

        Log.i(TAG, String.format(
                "Prepared + playing: %d Hz / %d-bit / %dch | minBuf=%d bytes | state=%d",
                sampleRate, bitDepth, channels, minBufferBytes,
                audioTrack.getState()));
    }

    public void setVerifierListener(BitPerfectVerifier.Listener listener) {
        verifier.setListener(listener);
    }

    public void start() {
        // AudioTrack is already playing from prepare() — just ensure it's not paused
        if (audioTrack != null) {
            if (audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                audioTrack.play();
            }
        }
    }

    public void pause() {
        if (audioTrack != null) {
            audioTrack.pause();
        }
    }

    public void stop() {
        if (audioTrack != null) {
            try { audioTrack.pause(); } catch (Exception ignored) {}
            try { audioTrack.flush(); } catch (Exception ignored) {}
        }
    }

    public void release() {
        if (audioTrack != null) {
            try {
                audioTrack.stop();
            } catch (IllegalStateException ignored) {}
            audioTrack.release();
            audioTrack = null;
        }
        verifier.reset();
    }

    // -------------------------------------------------------------------------
    // Write path
    // -------------------------------------------------------------------------

    /**
     * Write raw PCM bytes to the AudioTrack.
     * The verifier checks format integrity on every call.
     */
    public int write(byte[] data, int offset, int length) {
        if (audioTrack == null) return -1;

        // Feed source bytes into verifier before write
        verifier.feedSourceBytes(data, offset, length);

        int written;
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(data, offset, length);
                written = audioTrack.write(bb, length, AudioTrack.WRITE_BLOCKING);
            } else {
                written = -1; // Fallback for unsupported API
            }
        } else {
            written = audioTrack.write(data, offset, length);
        }

        if (written > 0) {
            verifier.verifyBuffer(
                    audioTrack.getSampleRate(),
                    encoding == AudioFormat.ENCODING_PCM_FLOAT ? 32 : 16,
                    (channelMask == AudioFormat.CHANNEL_OUT_MONO) ? 1 : 2,
                    data, offset, written);
        } else if (written < 0) {
            Log.e(TAG, "AudioTrack.write error: " + written);
        }

        return written;
    }

    /**
     * Write float PCM samples (interleaved stereo) to the AudioTrack.
     * Only valid when encoding is {@link AudioFormat#ENCODING_PCM_FLOAT}.
     */
    public int writeFloat(float[] data, int offsetInFloats, int sizeInFloats) {
        if (audioTrack == null) return -1;
        if (encoding != AudioFormat.ENCODING_PCM_FLOAT) {
            Log.w(TAG, "writeFloat called but encoding is not PCM_FLOAT");
            return -1;
        }
        return audioTrack.write(data, offsetInFloats, sizeInFloats,
                AudioTrack.WRITE_BLOCKING);
    }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    public int getMinBufferBytes()  { return minBufferBytes; }
    public boolean isActive()       { return audioTrack != null && audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING; }
    public AudioTrack getTrack()    { return audioTrack; }
}
