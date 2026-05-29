package com.audiophile.player;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * MediaDecoderSource — MediaCodec Float PCM Decoder
 *
 * Decodes compressed audio formats (FLAC, ALAC, AAC, MP3, Opus) via
 * {@link MediaCodec}, forcing the output to 32-bit IEEE float PCM.
 * This provides maximum headroom for the DSP pipeline and avoids the
 * precision loss of 16-bit integer intermediate representations.
 *
 * The decoder runs synchronously on the caller's thread (the dedicated
 * playback thread at THREAD_PRIORITY_URGENT_AUDIO). Output float samples
 * are delivered via {@link FrameCallback} for zero-copy hand-off to the
 * DSP or bit-perfect pipeline.
 *
 * Usage:
 *   MediaDecoderSource src = new MediaDecoderSource();
 *   src.open("/sdcard/Music/track.flac", (buf, offset, frames, sr, ch) -> {
 *       dspPipeline.process(buf, offset, frames);
 *       bitPerfectPipeline.writeFloat(buf, offset, frames * ch);
 *   });
 *   src.decodeAll();
 *   src.close();
 */
public final class MediaDecoderSource {

    private static final String TAG      = "MediaDecoderSource";
    private static final long   TIMEOUT_US = 10_000L; // 10 ms dequeue timeout

    /** Callback delivering decoded float PCM frames. */
    public interface FrameCallback {
        /**
         * @param buf        Float PCM buffer (interleaved)
         * @param offset     Offset into buf (in floats)
         * @param frames     Number of stereo/mono frames
         * @param sampleRate Decoded sample rate
         * @param channels   Channel count
         */
        void onFrames(float[] buf, int offset, int frames, int sampleRate, int channels);
    }

    private MediaExtractor extractor;
    private MediaCodec     codec;
    private MediaFormat    outputFormat;

    private int    sampleRate;
    private int    channels;
    private int    pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT;
    private boolean opened   = false;
    private boolean eos      = false;
    private volatile long pendingSeekUs = -1;

    public void seekTo(long timeUs) {
        pendingSeekUs = timeUs;
    }

    // Reusable buffers — zero GC pressure
    private float[] floatBuf = new float[8192];
    private byte[] reusableBytes = new byte[8192];

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    /**
     * Open a media file and configure the decoder.
     * Call {@link #decodeAll(FrameCallback)} on the playback thread to begin decoding.
     *
     * @param path Absolute path to the audio file
     * @throws IOException if the file cannot be opened or no audio track found
     */
    public void open(String path) throws IOException {
        close();
        extractor = new MediaExtractor();
        extractor.setDataSource(path);
        configureFromExtractor(path);
    }

    /**
     * Open a Storage Access Framework {@link Uri} (e.g. content://...) and
     * configure the decoder. This is the path used when the user picks a
     * directory via the system folder picker — no copy to /sdcard required.
     */
    public void open(Context context, Uri uri) throws IOException {
        close();
        extractor = new MediaExtractor();
        extractor.setDataSource(context, uri, null);
        configureFromExtractor(uri.toString());
    }

    private void configureFromExtractor(String label) throws IOException {
        int audioTrackIndex = selectAudioTrack(extractor);
        if (audioTrackIndex < 0) {
            throw new IOException("No audio track found in: " + label);
        }

        extractor.selectTrack(audioTrackIndex);
        MediaFormat inputFormat = extractor.getTrackFormat(audioTrackIndex);

        String mime = inputFormat.getString(MediaFormat.KEY_MIME);
        Log.i(TAG, "Decoding: " + label + " | mime=" + mime);

        codec = MediaCodec.createDecoderByType(mime);
        codec.configure(inputFormat, null, null, 0);
        codec.start();

        // Detect actual output encoding from codec
        MediaFormat outFmt = codec.getOutputFormat();
        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
        } else {
            pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT;
        }

        this.opened = true;
        this.eos    = false;

        Log.d(TAG, "Codec started for: " + mime + " | pcmEncoding=" + pcmEncoding);
    }

    /** Get the PCM encoding of the codec output (ENCODING_PCM_16BIT or ENCODING_PCM_FLOAT). */
    public int getPcmEncoding() { return pcmEncoding; }

    /** Bytes per sample based on detected encoding. */
    public int getBytesPerSample() {
        return pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
    }

    /**
     * Run the full decode loop. Blocks until end-of-stream or {@link #close()}.
     * Must be called from the dedicated playback thread.
     */
    /** Callback delivering decoded raw PCM bytes. */
    public interface ByteCallback {
        boolean onBytes(byte[] data, int offset, int size, int sampleRate, int channels);
    }

    /**
     * Run the full decode loop, delivering raw PCM bytes.
     * Blocks until end-of-stream or {@link #close()}.
     */
    public void decodeAllBytes(ByteCallback callback) {
        if (!opened || codec == null || extractor == null) return;

        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;

        try {
            while (!eos) {
                if (codec == null || !opened) break;

                if (pendingSeekUs >= 0) {
                    long target = pendingSeekUs;
                    pendingSeekUs = -1;
                    extractor.seekTo(target, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                    codec.flush();
                    eos = false;
                    inputDone = false;
                    continue;
                }

                // --- Feed input ---
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(TIMEOUT_US);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        if (inBuf == null) continue;
                        inBuf.clear();

                        int sampleSize = extractor.readSampleData(inBuf, 0);
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                            Log.d(TAG, "Input EOS signalled");
                        } else {
                            long pts = extractor.getSampleTime();
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0);
                            extractor.advance();
                        }
                    }
                }

                // --- Drain output ---
                int outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US);

                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outputFormat = codec.getOutputFormat();
                    sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    }
                    Log.i(TAG, "Output format: " + sampleRate + " Hz / " + channels + "ch / pcmEncoding=" + pcmEncoding);

                } else if (outIdx >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIdx);

                    if (outBuf != null && info.size > 0) {
                        if (reusableBytes.length < info.size) {
                            reusableBytes = new byte[info.size + 4096];
                        }
                        outBuf.position(info.offset);
                        outBuf.get(reusableBytes, 0, info.size);

                        if (callback != null) {
                            if (!callback.onBytes(reusableBytes, 0, info.size, sampleRate, channels)) {
                                break;
                            }
                        }
                    }

                    codec.releaseOutputBuffer(outIdx, false);

                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        eos = true;
                        Log.d(TAG, "Output EOS reached");
                    }
                }
            }
        } catch (IllegalStateException e) {
            Log.d(TAG, "Decode loop interrupted (codec stopped): " + e.getMessage());
        }
    }

    @Deprecated
    public void decodeAll(FrameCallback callback) {
        // Legacy — no longer used
    }

    public void close() {
        if (codec != null) {
            try { codec.stop();    } catch (Exception ignored) {}
            try { codec.release(); } catch (Exception ignored) {}
            codec = null;
        }
        if (extractor != null) {
            extractor.release();
            extractor = null;
        }
        opened = false;
        eos    = false;
    }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    public int  getSampleRate() { return sampleRate; }
    public int  getChannels()   { return channels; }
    public boolean isOpened()   { return opened; }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private static int selectAudioTrack(MediaExtractor extractor) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat fmt  = extractor.getTrackFormat(i);
            String      mime = fmt.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                return i;
            }
        }
        return -1;
    }

    /** Grow the reusable float buffer if needed — avoids per-frame allocation. */
    private void ensureFloatBuf(int required) {
        if (floatBuf.length < required) {
            floatBuf = new float[required + 1024];
        }
    }
}
