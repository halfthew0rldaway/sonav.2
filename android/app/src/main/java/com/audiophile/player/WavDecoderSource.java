package com.audiophile.player;

import android.util.Log;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * WavDecoderSource — Manual RIFF/WAV Parser
 *
 * Parses the RIFF header directly without MediaCodec overhead, enabling
 * "instant-start" playback and unmodified access to raw PCM bytes.
 *
 * Supports:
 *   • PCM (format tag 0x0001) — 8, 16, 24, 32-bit integer
 *   • IEEE Float (format tag 0x0003) — 32-bit float
 *   • WAVE_FORMAT_EXTENSIBLE (format tag 0xFFFE)
 *
 * Usage:
 *   WavDecoderSource src = new WavDecoderSource();
 *   src.open("/sdcard/Music/track.wav");
 *   byte[] buf = new byte[src.getMinReadBytes()];
 *   int read;
 *   while ((read = src.read(buf, 0, buf.length)) > 0) {
 *       pipeline.write(buf, 0, read);
 *   }
 *   src.close();
 */
public final class WavDecoderSource {

    private static final String TAG = "WavDecoderSource";

    // RIFF / WAV constants
    private static final int RIFF_MAGIC   = 0x46464952; // "RIFF" LE
    private static final int WAVE_MAGIC   = 0x45564157; // "WAVE" LE
    private static final int FMT_CHUNK    = 0x20746D66; // "fmt " LE
    private static final int DATA_CHUNK   = 0x61746164; // "data" LE
    private static final int FMT_PCM      = 0x0001;
    private static final int FMT_FLOAT    = 0x0003;
    private static final int FMT_EXT      = 0xFFFE;

    // Parsed format fields
    private int sampleRate;
    private int channels;
    private int bitDepth;
    private int byteRate;
    private int blockAlign;
    private boolean isFloat;

    // Stream state
    private InputStream stream;
    private long dataOffset;   // byte offset of first PCM sample in file
    private long dataLength;   // total PCM data bytes
    private long bytesRead;    // bytes consumed from data chunk

    private boolean opened = false;

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Open and parse a WAV file at the given absolute path.
     *
     * @throws IOException if the file cannot be read or is not a valid WAV
     */
    public void open(String path) throws IOException {
        close();
        FileInputStream fis = new FileInputStream(path);
        parseHeader(fis);
        stream   = fis;
        bytesRead = 0;
        opened   = true;
        Log.i(TAG, String.format("Opened: %s | %d Hz / %d-bit / %dch | dataLen=%d",
                path, sampleRate, bitDepth, channels, dataLength));
    }

    /**
     * Read the next chunk of raw PCM bytes.
     *
     * @return Bytes read, 0 at end-of-stream, or -1 on error
     */
    public int read(byte[] buf, int offset, int length) throws IOException {
        if (!opened || stream == null) return -1;
        long remaining = dataLength - bytesRead;
        if (remaining <= 0) return 0;
        int toRead = (int) Math.min(length, remaining);
        int n = stream.read(buf, offset, toRead);
        if (n > 0) bytesRead += n;
        return n;
    }

    /** Seek to a sample position (best-effort; requires a seekable stream). */
    public void seekToSample(long sampleIndex) throws IOException {
        if (!opened) return;
        long bytePos = sampleIndex * blockAlign;
        if (bytePos < 0 || bytePos >= dataLength) bytePos = 0;
        // Re-open and skip to position
        close();
        // Caller must re-open; seeking on a raw FileInputStream requires skip
        Log.w(TAG, "seekToSample: re-open required for precise seek");
    }

    public void close() {
        if (stream != null) {
            try { stream.close(); } catch (IOException ignored) {}
            stream = null;
        }
        opened = false;
    }

    // -------------------------------------------------------------------------
    // Format accessors
    // -------------------------------------------------------------------------

    public int getSampleRate()    { return sampleRate; }
    public int getChannels()      { return channels; }
    public int getBitDepth()      { return bitDepth; }
    public boolean isFloat()      { return isFloat; }
    public long getDataLength()   { return dataLength; }
    public boolean isOpened()     { return opened; }

    /** Recommended read buffer size: 4 × blockAlign (one stereo frame per channel). */
    public int getMinReadBytes() {
        return Math.max(blockAlign * 4, 4096);
    }

    // -------------------------------------------------------------------------
    // RIFF header parser
    // -------------------------------------------------------------------------

    private void parseHeader(InputStream in) throws IOException {
        byte[] hdr = new byte[12];
        readFully(in, hdr, 0, 12);
        ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);

        int riff = bb.getInt();
        /* int fileSize = */ bb.getInt(); // total file size - 8, not needed
        int wave = bb.getInt();

        if (riff != RIFF_MAGIC) throw new IOException("Not a RIFF file");
        if (wave != WAVE_MAGIC) throw new IOException("Not a WAVE file");

        boolean fmtFound  = false;
        boolean dataFound = false;

        // Walk chunks
        byte[] chunkHdr = new byte[8];
        while (!dataFound) {
            readFully(in, chunkHdr, 0, 8);
            ByteBuffer ch = ByteBuffer.wrap(chunkHdr).order(ByteOrder.LITTLE_ENDIAN);
            int  chunkId   = ch.getInt();
            long chunkSize = ch.getInt() & 0xFFFFFFFFL;

            if (chunkId == FMT_CHUNK) {
                parseFmtChunk(in, (int) chunkSize);
                fmtFound = true;
            } else if (chunkId == DATA_CHUNK) {
                if (!fmtFound) throw new IOException("data chunk before fmt chunk");
                dataLength = chunkSize;
                dataFound  = true;
                // Stream is now positioned at first PCM byte
            } else {
                // Skip unknown chunk (LIST, INFO, etc.)
                long skipped = 0;
                while (skipped < chunkSize) {
                    long n = in.skip(chunkSize - skipped);
                    if (n <= 0) throw new IOException("Unexpected EOF in chunk skip");
                    skipped += n;
                }
                // Chunks are word-aligned
                if ((chunkSize & 1) != 0) in.read();
            }
        }
    }

    private void parseFmtChunk(InputStream in, int size) throws IOException {
        byte[] data = new byte[size];
        readFully(in, data, 0, size);
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);

        int formatTag  = bb.getShort() & 0xFFFF;
        channels       = bb.getShort() & 0xFFFF;
        sampleRate     = bb.getInt();
        byteRate       = bb.getInt();
        blockAlign     = bb.getShort() & 0xFFFF;
        bitDepth       = bb.getShort() & 0xFFFF;

        if (formatTag == FMT_EXT && size >= 18) {
            // WAVE_FORMAT_EXTENSIBLE: read sub-format GUID (first 2 bytes = actual tag)
            /* int cbSize = */ bb.getShort();
            /* int validBits = */ bb.getShort();
            /* int channelMask = */ bb.getInt();
            int subFormat = bb.getShort() & 0xFFFF;
            formatTag = subFormat;
        }

        if (formatTag == FMT_FLOAT) {
            isFloat = true;
        } else if (formatTag == FMT_PCM) {
            isFloat = false;
        } else {
            throw new IOException("Unsupported WAV format tag: 0x"
                    + Integer.toHexString(formatTag));
        }

        Log.d(TAG, String.format("fmt: tag=0x%04X ch=%d sr=%d bd=%d align=%d float=%b",
                formatTag, channels, sampleRate, bitDepth, blockAlign, isFloat));
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len)
            throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(buf, off + total, len - total);
            if (n < 0) throw new IOException("Unexpected EOF (needed "
                    + len + " bytes, got " + total + ")");
            total += n;
        }
    }
}
