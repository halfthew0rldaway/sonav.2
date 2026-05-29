package com.audiophile.player;

/**
 * Second-order IIR Biquad filter — Direct Form II Transposed.
 * Coefficients derived from Robert Bristow-Johnson's Audio EQ Cookbook.
 * Coefficient math uses double precision; sample processing uses float.
 * Maintains independent delay state for left and right channels.
 */
public final class BiquadFilter {

    public enum Type {
        PEAKING_EQ,
        LOW_SHELF,
        HIGH_SHELF,
        LOW_PASS,
        HIGH_PASS,
        BAND_PASS,
        NOTCH
    }

    // Normalised feed-forward / feed-back coefficients
    private float b0 = 1f, b1 = 0f, b2 = 0f;
    private float a1 = 0f, a2 = 0f;

    // Per-channel delay registers
    private float z1L, z2L, z1R, z2R;

    /** Identity (pass-through) filter. */
    public BiquadFilter() {}

    /**
     * Recompute biquad coefficients.
     *
     * @param type       Filter topology
     * @param sampleRate Sample rate in Hz
     * @param freqHz     Centre / corner frequency in Hz
     * @param gainDb     Shelf / peak gain in dB (ignored for LP/HP/BP/Notch)
     * @param q          Quality factor
     */
    public synchronized void setCoefficients(Type type, double sampleRate,
                                              double freqHz, double gainDb, double q) {
        final double A    = Math.pow(10.0, gainDb / 40.0);
        final double w0   = 2.0 * Math.PI * freqHz / sampleRate;
        final double cosW = Math.cos(w0);
        final double sinW = Math.sin(w0);
        final double alph = sinW / (2.0 * q);
        final double sqA  = Math.sqrt(A);

        double b0d, b1d, b2d, a0d, a1d, a2d;

        switch (type) {
            case PEAKING_EQ:
                b0d =  1.0 + alph * A;
                b1d = -2.0 * cosW;
                b2d =  1.0 - alph * A;
                a0d =  1.0 + alph / A;
                a1d = -2.0 * cosW;
                a2d =  1.0 - alph / A;
                break;
            case LOW_SHELF:
                b0d =  A * ((A+1) - (A-1)*cosW + 2*sqA*alph);
                b1d =  2*A * ((A-1) - (A+1)*cosW);
                b2d =  A * ((A+1) - (A-1)*cosW - 2*sqA*alph);
                a0d =      (A+1) + (A-1)*cosW + 2*sqA*alph;
                a1d = -2 * ((A-1) + (A+1)*cosW);
                a2d =      (A+1) + (A-1)*cosW - 2*sqA*alph;
                break;
            case HIGH_SHELF:
                b0d =  A * ((A+1) + (A-1)*cosW + 2*sqA*alph);
                b1d = -2*A * ((A-1) + (A+1)*cosW);
                b2d =  A * ((A+1) + (A-1)*cosW - 2*sqA*alph);
                a0d =      (A+1) - (A-1)*cosW + 2*sqA*alph;
                a1d =  2 * ((A-1) - (A+1)*cosW);
                a2d =      (A+1) - (A-1)*cosW - 2*sqA*alph;
                break;
            case LOW_PASS:
                b0d = (1.0 - cosW) / 2.0;
                b1d =  1.0 - cosW;
                b2d = (1.0 - cosW) / 2.0;
                a0d =  1.0 + alph;
                a1d = -2.0 * cosW;
                a2d =  1.0 - alph;
                break;
            case HIGH_PASS:
                b0d =  (1.0 + cosW) / 2.0;
                b1d = -(1.0 + cosW);
                b2d =  (1.0 + cosW) / 2.0;
                a0d =   1.0 + alph;
                a1d =  -2.0 * cosW;
                a2d =   1.0 - alph;
                break;
            case BAND_PASS:
                b0d =  sinW / 2.0;
                b1d =  0.0;
                b2d = -sinW / 2.0;
                a0d =  1.0 + alph;
                a1d = -2.0 * cosW;
                a2d =  1.0 - alph;
                break;
            case NOTCH:
            default:
                b0d =  1.0;
                b1d = -2.0 * cosW;
                b2d =  1.0;
                a0d =  1.0 + alph;
                a1d = -2.0 * cosW;
                a2d =  1.0 - alph;
                break;
        }

        // Normalise by a0
        b0 = (float)(b0d / a0d);
        b1 = (float)(b1d / a0d);
        b2 = (float)(b2d / a0d);
        a1 = (float)(a1d / a0d);
        a2 = (float)(a2d / a0d);

        resetState();
    }

    /** Process a single left-channel sample (Direct Form II Transposed). */
    public float processLeft(float x) {
        float y = b0 * x + z1L;
        z1L = b1 * x - a1 * y + z2L;
        z2L = b2 * x - a2 * y;
        return y;
    }

    /** Process a single right-channel sample. */
    public float processRight(float x) {
        float y = b0 * x + z1R;
        z1R = b1 * x - a1 * y + z2R;
        z2R = b2 * x - a2 * y;
        return y;
    }

    /** Reset delay registers (call after coefficient change or seek). */
    public synchronized void resetState() {
        z1L = z2L = z1R = z2R = 0f;
    }
}
