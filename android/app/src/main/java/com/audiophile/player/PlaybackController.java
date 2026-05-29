package com.audiophile.player;

import android.os.Process;
import android.util.Log;

import java.io.IOException;

/**
 * PlaybackController — Dual-Pipeline Orchestrator
 *
 * Manages the two operating modes defined by the Sona architecture:
 *
 *   • Bit-Perfect (Exclusivity Path): routes decoded PCM bytes directly
 *     to {@link BitPerfectPipeline} with no DSP processing. The
 *     {@link BitPerfectVerifier} monitors every buffer for silent
 *     format conversion by the HAL.
 *
 *   • DSP Mode (HiFi Path): routes decoded float samples through
 *     {@link DspPipeline} (10-band EQ → preamp → stereo widener)
 *     before delivery to AudioTrack.
 *
 * The decode/write loop runs on a dedicated thread at
 * {@link Process#THREAD_PRIORITY_URGENT_AUDIO} (-19) to prevent
 * preemption by UI or background tasks.
 *
 * Zero-copy intent: all intermediate buffers (byteBuffer, floatBuffer)
 * are allocated once and reused across the entire playback session to
 * eliminate GC pressure — the primary cause of audible pops/clicks.
 */
public final class PlaybackController {

    private static final String TAG            = "PlaybackController";
    private static final int    DEFAULT_SR     = 44100;
    private static final int    DEFAULT_CH     = 2;
    private static final int    DEFAULT_DEPTH  = 16;

    // -------------------------------------------------------------------------
    // Sub-systems
    // -------------------------------------------------------------------------

    private final BitPerfectPipeline bitPerfectPipeline = new BitPerfectPipeline();
    private final DspPipeline        dspPipeline        = new DspPipeline();
    private final WavDecoderSource   wavDecoder         = new WavDecoderSource();
    private final MediaDecoderSource mediaDecoder       = new MediaDecoderSource();

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    private volatile boolean bitPerfectMode = false;
    private volatile boolean playing        = false;
    private volatile boolean paused         = false;
    private volatile boolean stopRequested  = false;

    public boolean isPlaying() { return playing; }
    public boolean isPaused()  { return paused; }

    private int sampleRate = DEFAULT_SR;
    private int channels   = DEFAULT_CH;
    private int bitDepth   = DEFAULT_DEPTH;

    // Reusable buffers — allocated once, never inside the hot loop
    private byte[]  byteBuffer  = new byte[8192];
    private float[] floatBuffer = new float[8192];

    private Thread playbackThread;

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Switch between Bit-Perfect and DSP mode.
     * Safe to call while playback is running; takes effect on the next buffer.
     */
    public synchronized void setMode(boolean bitPerfect) {
        if (this.bitPerfectMode == bitPerfect) return;
        this.bitPerfectMode = bitPerfect;
        Log.i(TAG, "Mode → " + (bitPerfect ? "Bit-Perfect" : "DSP"));

        if (bitPerfect) {
            // DSP pipeline is idle in bit-perfect mode
            dspPipeline.resetEq();
        }
        
        // Re-apply media format to reconfigure AudioTrack bit depth
        if (mediaDecoder.isOpened()) {
            boolean wasPlaying = playing;
            applyMediaFormat();
            if (wasPlaying) {
                bitPerfectPipeline.start();
            }
        }
    }

    /**
     * Configure the DSP pipeline's EQ band.
     *
     * @param bandIndex 0–9 (31 Hz … 16 kHz)
     * @param gainDb    Gain in dB
     */
    public void setEqBand(int bandIndex, double gainDb) {
        dspPipeline.setBandGain(bandIndex, gainDb);
    }

    /** Set DSP preamp gain in dB. */
    public void setPreampDb(double gainDb) {
        dspPipeline.setPreampDb(gainDb);
    }

    /** Set stereo width (0.0 = mono, 1.0 = unity, 2.0 = max). */
    public void setStereoWidth(float width) {
        dspPipeline.setStereoWidth(width);
    }

    /**
     * Open a WAV file and start playback on the dedicated audio thread.
     * The correct pipeline is selected automatically based on the current mode.
     */
    public synchronized void playWav(String path) {
        stopAndJoin();
        try {
            wavDecoder.open(path);
            sampleRate = wavDecoder.getSampleRate();
            channels   = wavDecoder.getChannels();
            bitDepth   = wavDecoder.getBitDepth();
            preparePipelines();
            startPlaybackThread(this::runWavLoop);
        } catch (IOException e) {
            Log.e(TAG, "Failed to open WAV: " + path, e);
        }
    }

    /**
     * Open a compressed audio file (FLAC, ALAC, AAC, MP3) and start playback.
     */
    public synchronized void playMedia(String path) {
        stopAndJoin();
        try {
            mediaDecoder.open(path);
            applyMediaFormat();
            startPlaybackThread(this::runMediaLoop);
        } catch (IOException e) {
            Log.e(TAG, "Failed to open media: " + path, e);
        }
    }

    /**
     * Open a Storage Access Framework {@link android.net.Uri} (content://...)
     * and start playback. Used when the user picks files via the system
     * folder picker.
     */
    public synchronized void playMedia(android.content.Context context, android.net.Uri uri) {
        stopAndJoin();
        try {
            mediaDecoder.open(context, uri);
            applyMediaFormat();
            startPlaybackThread(this::runMediaLoop);
        } catch (IOException e) {
            Log.e(TAG, "Failed to open media URI: " + uri, e);
        }
    }

    private void applyMediaFormat() {
        sampleRate = mediaDecoder.getSampleRate() > 0
                ? mediaDecoder.getSampleRate() : DEFAULT_SR;
        channels   = mediaDecoder.getChannels() > 0
                ? mediaDecoder.getChannels() : DEFAULT_CH;
        // Detect actual codec output encoding
        int codecEncoding = mediaDecoder.getPcmEncoding();
        if (bitPerfectMode) {
            // Bit-perfect: match codec output exactly
            bitDepth = (codecEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) ? 32 : 16;
        } else {
            // DSP: always use float AudioTrack for processing headroom
            bitDepth = 32;
        }
        Log.i(TAG, "Format: " + sampleRate + " Hz / " + channels + "ch / " + bitDepth + "-bit | codecEncoding=" + codecEncoding);
        preparePipelines();
    }

    public synchronized void pause() {
        playing = false;
        paused = true;
        bitPerfectPipeline.pause();
        Log.d(TAG, "Paused");
    }

    public synchronized void resume() {
        playing = true;
        paused = false;
        bitPerfectPipeline.start();
        Log.d(TAG, "Resumed");
    }

    public synchronized void stop() {
        stopAndJoin();
    }

    public synchronized void release() {
        stopAndJoin();
        bitPerfectPipeline.release();
        wavDecoder.close();
        mediaDecoder.close();
    }

    public synchronized void seekTo(long positionMs) {
        if (mediaDecoder.isOpened()) {
            mediaDecoder.seekTo(positionMs * 1000L);
            bitPerfectPipeline.stop();
            bitPerfectPipeline.start();
        } else if (wavDecoder.isOpened()) {
            try {
                wavDecoder.seekToSample(positionMs * sampleRate / 1000L);
                bitPerfectPipeline.stop();
                bitPerfectPipeline.start();
            } catch (IOException e) {}
        }
    }

    public boolean isBitPerfectMode() { return bitPerfectMode; }
    public DspPipeline getDspPipeline() { return dspPipeline; }

    // -------------------------------------------------------------------------
    // Internal — pipeline setup
    // -------------------------------------------------------------------------

    private void preparePipelines() {
        bitPerfectPipeline.prepare(sampleRate, channels, bitDepth);
        bitPerfectPipeline.setVerifierListener(new BitPerfectVerifier.Listener() {
            @Override
            public void onViolation(String reason) {
                Log.e(TAG, "BIT-PERFECT VIOLATION: " + reason);
            }
            @Override
            public void onVerified() {}
        });
        dspPipeline.setSampleRate(sampleRate);
    }

    // -------------------------------------------------------------------------
    // Internal — playback loops
    // -------------------------------------------------------------------------

    private void runWavLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        Log.d(TAG, "WAV loop started | thread priority = URGENT_AUDIO");

        bitPerfectPipeline.start();
        playing = true;

        ensureByteBuffer(wavDecoder.getMinReadBytes());

        try {
            int read;
            while (!stopRequested && (read = wavDecoder.read(byteBuffer, 0, byteBuffer.length)) > 0) {
                if (!playing) {
                    while (!playing && !stopRequested) {
                        try { Thread.sleep(10); } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                bitPerfectPipeline.write(byteBuffer, 0, read);
            }
        } catch (IOException e) {
            Log.e(TAG, "WAV read error", e);
        } finally {
            bitPerfectPipeline.stop();
            wavDecoder.close();
            Log.d(TAG, "WAV loop ended");
        }
    }

    private void runMediaLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        Log.d(TAG, "Media loop started | thread priority = URGENT_AUDIO");

        bitPerfectPipeline.start();
        playing = true;

        mediaDecoder.decodeAllBytes((data, offset, size, sr, ch) -> {
            if (stopRequested) return false;

            if (!playing) {
                while (!playing && !stopRequested) {
                    try { Thread.sleep(10); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
            
            if (stopRequested) return false;

            int codecEncoding = mediaDecoder.getPcmEncoding();
            int expectedBitDepth = bitPerfectMode ? (codecEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT ? 32 : 16) : 32;

            if (this.sampleRate != sr || this.channels != ch || this.bitDepth != expectedBitDepth) {
                Log.w(TAG, "Format changed mid-stream to " + sr + "Hz " + ch + "ch " + expectedBitDepth + "-bit, restarting pipeline!");
                this.sampleRate = sr;
                this.channels = ch;
                this.bitDepth = expectedBitDepth;

                boolean wasPlaying = playing;
                bitPerfectPipeline.stop();
                preparePipelines();
                if (wasPlaying) {
                    bitPerfectPipeline.start();
                }
            }

            if (bitPerfectMode) {
                // Bit-perfect: write raw PCM bytes directly — no processing
                bitPerfectPipeline.write(data, offset, size);
            } else {
                // DSP mode: convert raw bytes to float, process, write float
                int bytesPerSample = mediaDecoder.getBytesPerSample();
                int samples = size / bytesPerSample;
                ensureFloatBuffer(samples);

                if (bytesPerSample == 4) {
                    // Codec outputs float PCM — read floats directly from bytes
                    java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(data, offset, size)
                            .order(java.nio.ByteOrder.nativeOrder());
                    for (int i = 0; i < samples; i++) {
                        floatBuffer[i] = bb.getFloat();
                    }
                } else {
                    // Codec outputs 16-bit PCM — convert to float
                    for (int i = 0; i < samples; i++) {
                        int idx = offset + i * 2;
                        int lo = data[idx] & 0xFF;
                        int hi = data[idx + 1];
                        short s = (short)((hi << 8) | lo);
                        floatBuffer[i] = s / 32768.0f;
                    }
                }

                int frames = samples / Math.max(ch, 1);
                dspPipeline.process(floatBuffer, 0, frames);
                bitPerfectPipeline.writeFloat(floatBuffer, 0, samples);
            }
            return true;
        });

        bitPerfectPipeline.stop();
        mediaDecoder.close();
        Log.d(TAG, "Media loop ended");
    }

    // -------------------------------------------------------------------------
    // Internal — thread management
    // -------------------------------------------------------------------------

    private void startPlaybackThread(Runnable loop) {
        stopRequested = false;
        playbackThread = new Thread(loop, "sona-playback");
        playbackThread.setDaemon(true);
        playbackThread.start();
    }

    private void stopAndJoin() {
        stopRequested = true;
        playing       = false;
        bitPerfectPipeline.stop();
        if (playbackThread != null && playbackThread.isAlive()) {
            try {
                playbackThread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            playbackThread = null;
        }
    }

    // -------------------------------------------------------------------------
    // Internal — buffer helpers
    // -------------------------------------------------------------------------

    /** Grow byte buffer if needed — never shrink to avoid GC churn. */
    private void ensureByteBuffer(int required) {
        if (byteBuffer.length < required) {
            byteBuffer = new byte[required];
        }
    }

    /** Grow float buffer if needed. */
    private void ensureFloatBuffer(int required) {
        if (floatBuffer.length < required) {
            floatBuffer = new float[required + 1024];
        }
    }

    /**
     * Convert raw PCM bytes to normalised float samples in-place.
     * Supports 16-bit and 32-bit integer PCM.
     *
     * @return Number of float samples written into dst
     */
    private static int pcmBytesToFloat(byte[] src, int srcOff, int srcLen,
                                        float[] dst, int bitDepth) {
        if (bitDepth == 16) {
            int samples = srcLen / 2;
            for (int i = 0; i < samples; i++) {
                int lo = src[srcOff + i * 2]     & 0xFF;
                int hi = src[srcOff + i * 2 + 1] & 0xFF;
                short s = (short)((hi << 8) | lo);
                dst[i] = s / 32768.0f;
            }
            return samples;
        } else if (bitDepth == 32) {
            int samples = srcLen / 4;
            for (int i = 0; i < samples; i++) {
                int b0 = src[srcOff + i * 4]     & 0xFF;
                int b1 = src[srcOff + i * 4 + 1] & 0xFF;
                int b2 = src[srcOff + i * 4 + 2] & 0xFF;
                int b3 = src[srcOff + i * 4 + 3] & 0xFF;
                int raw = (b3 << 24) | (b2 << 16) | (b1 << 8) | b0;
                dst[i] = raw / 2147483648.0f;
            }
            return samples;
        }
        return 0;
    }
}
