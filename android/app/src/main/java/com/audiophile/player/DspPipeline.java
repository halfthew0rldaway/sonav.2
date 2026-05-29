package com.audiophile.player;

import android.util.Log;

/**
 * Pro-Audio DSP Pipeline.
 *
 * Processing chain (all Float32):
 *   1. 10-band peaking EQ  (31 Hz → 16 kHz, RBJ biquad)
 *   2. Preamp gain          (-12 dB … +12 dB)
 *   3. M/S stereo widener   (side-signal scaling, phase-aligned)
 *
 * Designed for interleaved stereo float buffers [L0, R0, L1, R1, …].
 * All coefficient updates are thread-safe; processing runs on the
 * dedicated playback thread at THREAD_PRIORITY_URGENT_AUDIO.
 */
public final class DspPipeline {

    private static final String TAG = "DspPipeline";

    // Standard 10-band ISO centre frequencies (Hz)
    public static final double[] BAND_FREQUENCIES = {
        31.0, 62.0, 125.0, 250.0, 500.0,
        1000.0, 2000.0, 4000.0, 8000.0, 16000.0
    };

    private static final int BAND_COUNT = BAND_FREQUENCIES.length;
    private static final double DEFAULT_Q = 1.41; // ~1 octave bandwidth

    private final BiquadFilter[] eqBands = new BiquadFilter[BAND_COUNT];

    // Preamp: linear gain multiplier derived from dB value
    private volatile float preampGain = 1.0f;

    // Stereo width: 0.0 = mono, 1.0 = unity, >1.0 = wider
    private volatile float stereoWidth = 1.0f;

    private volatile double sampleRate = 44100.0;

    public DspPipeline() {
        for (int i = 0; i < BAND_COUNT; i++) {
            eqBands[i] = new BiquadFilter();
        }
    }

    // -------------------------------------------------------------------------
    // Configuration API (safe to call from any thread)
    // -------------------------------------------------------------------------

    /**
     * Update the sample rate and recompute all EQ coefficients.
     * Must be called before the first {@link #process} call and after any
     * sample-rate change.
     */
    public synchronized void setSampleRate(double sampleRate) {
        this.sampleRate = sampleRate;
        recomputeAllBands();
        Log.d(TAG, "Sample rate set to " + sampleRate + " Hz");
    }

    /**
     * Set the gain for a single EQ band.
     *
     * @param bandIndex 0–9
     * @param gainDb    Gain in dB (-12 … +12 recommended)
     */
    public synchronized void setBandGain(int bandIndex, double gainDb) {
        if (bandIndex < 0 || bandIndex >= BAND_COUNT) return;
        eqBands[bandIndex].setCoefficients(
                BiquadFilter.Type.PEAKING_EQ,
                sampleRate,
                BAND_FREQUENCIES[bandIndex],
                gainDb,
                DEFAULT_Q);
    }

    /**
     * Set preamp gain in dB. Applied after EQ, before stereo widening.
     */
    public void setPreampDb(double gainDb) {
        preampGain = (float) Math.pow(10.0, gainDb / 20.0);
        Log.d(TAG, "Preamp set to " + gainDb + " dB (linear=" + preampGain + ")");
    }

    /**
     * Set stereo width.
     * 0.0 = full mono, 1.0 = unchanged, 2.0 = maximum widening.
     */
    public void setStereoWidth(float width) {
        this.stereoWidth = Math.max(0f, Math.min(2f, width));
    }

    /** Reset all EQ bands to 0 dB (flat response). */
    public synchronized void resetEq() {
        for (int i = 0; i < BAND_COUNT; i++) {
            eqBands[i].setCoefficients(
                    BiquadFilter.Type.PEAKING_EQ,
                    sampleRate,
                    BAND_FREQUENCIES[i],
                    0.0,
                    DEFAULT_Q);
        }
        Log.d(TAG, "EQ reset to flat");
    }

    // -------------------------------------------------------------------------
    // Processing (called on playback thread only)
    // -------------------------------------------------------------------------

    /**
     * Process an interleaved stereo float buffer in-place.
     * Buffer layout: [L0, R0, L1, R1, …]
     *
     * @param buf    Interleaved stereo samples
     * @param offset Start offset in buf
     * @param frames Number of stereo frames to process
     */
    public void process(float[] buf, int offset, int frames) {
        final float gain  = preampGain;
        final float width = stereoWidth;

        // Precompute M/S coefficients once per block
        // mid  = (L + R) / 2
        // side = (L - R) / 2  * width
        // L'   = mid + side
        // R'   = mid - side
        final float midCoeff  = 0.5f;
        final float sideCoeff = 0.5f * width;

        for (int f = 0; f < frames; f++) {
            int li = offset + f * 2;
            int ri = li + 1;

            float l = buf[li];
            float r = buf[ri];

            // --- 10-band EQ ---
            for (int b = 0; b < BAND_COUNT; b++) {
                l = eqBands[b].processLeft(l);
                r = eqBands[b].processRight(r);
            }

            // --- Preamp ---
            l *= gain;
            r *= gain;

            // --- M/S stereo widener ---
            float mid  = (l + r) * midCoeff;
            float side = (l - r) * sideCoeff;
            buf[li] = mid + side;
            buf[ri] = mid - side;
        }
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private void recomputeAllBands() {
        for (int i = 0; i < BAND_COUNT; i++) {
            eqBands[i].setCoefficients(
                    BiquadFilter.Type.PEAKING_EQ,
                    sampleRate,
                    BAND_FREQUENCIES[i],
                    0.0,
                    DEFAULT_Q);
        }
    }
}
