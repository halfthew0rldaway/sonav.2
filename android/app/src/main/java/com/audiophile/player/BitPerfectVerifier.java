package com.audiophile.player;

import android.util.Log;

/**
 * BitPerfectVerifier
 *
 * Validates that the audio pipeline has not silently altered the source
 * format (sample rate, bit depth, channel count). Runs a lightweight
 * checksum over a sample window and compares observed vs. expected
 * parameters on every buffer write.
 *
 * Any detected violation is logged at ERROR level and surfaced via
 * {@link Listener} so the UI can display a warning badge.
 */
public final class BitPerfectVerifier {

    private static final String TAG = "BitPerfectVerifier";

    public interface Listener {
        /** Called on the playback thread when a format violation is detected. */
        void onViolation(String reason);
        /** Called when the pipeline is confirmed bit-perfect for this buffer. */
        void onVerified();
    }

    private int expectedSampleRate;
    private int expectedBitDepth;
    private int expectedChannels;

    private volatile Listener listener;

    // Running XOR checksum over raw source bytes for integrity spot-checks
    private long sourceChecksum;
    private long pipelineChecksum;
    private boolean checksumArmed;

    public BitPerfectVerifier() {}

    /**
     * Arm the verifier with the source file's declared format.
     * Must be called before the first {@link #verifyBuffer} call.
     */
    public void arm(int sampleRate, int bitDepth, int channels) {
        this.expectedSampleRate = sampleRate;
        this.expectedBitDepth   = bitDepth;
        this.expectedChannels   = channels;
        this.sourceChecksum     = 0L;
        this.pipelineChecksum   = 0L;
        this.checksumArmed      = true;
        Log.d(TAG, String.format("Armed: %d Hz / %d-bit / %dch",
                sampleRate, bitDepth, channels));
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /**
     * Verify a buffer of raw PCM bytes as they leave the decoder (source side).
     * Call this before any DSP or pipeline processing.
     */
    public void feedSourceBytes(byte[] buf, int offset, int length) {
        if (!checksumArmed) return;
        long csum = sourceChecksum;
        for (int i = offset; i < offset + length; i++) {
            csum ^= ((long) buf[i] & 0xFF) << ((i & 7) * 8);
        }
        sourceChecksum = csum;
    }

    /**
     * Verify a buffer of raw PCM bytes as they are written to AudioTrack
     * (pipeline output side). Compares against the source checksum.
     *
     * @param observedSampleRate  Sample rate reported by AudioTrack
     * @param observedBitDepth    Bit depth reported by AudioTrack
     * @param observedChannels    Channel count reported by AudioTrack
     * @param buf                 Output buffer bytes
     * @param offset              Buffer offset
     * @param length              Byte count
     */
    public void verifyBuffer(int observedSampleRate, int observedBitDepth,
                              int observedChannels,
                              byte[] buf, int offset, int length) {
        if (!checksumArmed) return;

        boolean ok = true;

        if (observedSampleRate != expectedSampleRate) {
            String msg = "Sample rate mismatch: expected " + expectedSampleRate
                    + " Hz, got " + observedSampleRate + " Hz (SRC applied!)";
            Log.e(TAG, msg);
            notify(msg);
            ok = false;
        }

        if (observedBitDepth != expectedBitDepth) {
            String msg = "Bit depth mismatch: expected " + expectedBitDepth
                    + "-bit, got " + observedBitDepth + "-bit";
            Log.e(TAG, msg);
            notify(msg);
            ok = false;
        }

        if (observedChannels != expectedChannels) {
            String msg = "Channel count mismatch: expected " + expectedChannels
                    + "ch, got " + observedChannels + "ch";
            Log.e(TAG, msg);
            notify(msg);
            ok = false;
        }

        // Checksum comparison (spot-check: only when source bytes were fed)
        if (ok && sourceChecksum != 0L) {
            long csum = pipelineChecksum;
            for (int i = offset; i < offset + length; i++) {
                csum ^= ((long) buf[i] & 0xFF) << ((i & 7) * 8);
            }
            pipelineChecksum = csum;

            if (pipelineChecksum != sourceChecksum) {
                String msg = "Checksum mismatch — pipeline modified PCM data";
                Log.e(TAG, msg);
                notify(msg);
                ok = false;
            }
        }

        if (ok) {
            Listener l = listener;
            if (l != null) l.onVerified();
        }
    }

    public void reset() {
        checksumArmed    = false;
        sourceChecksum   = 0L;
        pipelineChecksum = 0L;
    }

    private void notify(String reason) {
        Listener l = listener;
        if (l != null) l.onViolation(reason);
    }
}
