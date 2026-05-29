package com.audiophile.player;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.MediaStore;
import android.util.Log;
import android.Manifest;
import android.content.pm.PackageManager;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import android.hardware.usb.UsbManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbConstants;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import android.os.ParcelFileDescriptor;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

@CapacitorPlugin(name = "AndroidAudioEngine")
public class AndroidAudioEnginePlugin extends Plugin {

    private static final String TAG = "AndroidAudioEnginePlugin";

    private AudioPlaybackService audioService;
    private boolean isBound = false;
    private String lastPlayedUri = null;
    private BroadcastReceiver volumeReceiver;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName className, IBinder service) {
            AudioPlaybackService.LocalBinder binder =
                    (AudioPlaybackService.LocalBinder) service;
            audioService = binder.getService();
            isBound = true;
            Log.d(TAG, "Service bound");

            // Forward native playback events to the Capacitor web layer
            audioService.setListener(new AudioPlaybackService.AudioPlaybackListener() {
                @Override public void onPlay()  { notifyListeners("onPlay",  new JSObject()); }
                @Override public void onPause() { notifyListeners("onPause", new JSObject()); }
                @Override public void onNext()  { notifyListeners("onNext",  new JSObject()); }
                @Override public void onPrev()  { notifyListeners("onPrev",  new JSObject()); }
            });
        }

        @Override
        public void onServiceDisconnected(ComponentName arg0) {
            isBound = false;
            Log.w(TAG, "Service disconnected unexpectedly");
        }
    };

    // -------------------------------------------------------------------------
    // Plugin lifecycle
    // -------------------------------------------------------------------------

    @Override
    public void load() {
        super.load();
        Intent intent = new Intent(getContext(), AudioPlaybackService.class);
        getContext().startService(intent);
        getContext().bindService(intent, connection, Context.BIND_AUTO_CREATE);

        volumeReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if ("android.media.VOLUME_CHANGED_ACTION".equals(intent.getAction())) {
                    android.media.AudioManager am = (android.media.AudioManager)
                            getContext().getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        int maxVol = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
                        int currentVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                        double volume = maxVol > 0 ? (double) currentVol / maxVol : 0;
                        JSObject result = new JSObject();
                        result.put("volume", volume);
                        notifyListeners("volumeChanged", result);
                    }
                }
            }
        };
        getContext().registerReceiver(volumeReceiver, new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));
    }

    @Override
    protected void handleOnDestroy() {
        super.handleOnDestroy();
        if (isBound) {
            getContext().unbindService(connection);
            isBound = false;
        }
        if (volumeReceiver != null) {
            getContext().unregisterReceiver(volumeReceiver);
        }
    }

    // -------------------------------------------------------------------------
    // Plugin methods (called from JS/TS via Capacitor bridge)
    // -------------------------------------------------------------------------

    /**
     * Update MediaSession metadata and notification.
     * Expected call data: { title, artist, album, duration (ms) }
     */
    @PluginMethod
    public void setMetadata(PluginCall call) {
        if (!assertBound(call)) return;
        String title    = call.getString("title",    "Unknown");
        String artist   = call.getString("artist",   "Unknown");
        String album    = call.getString("album",    "Unknown");
        int    duration = call.getInt("duration",    0);
        audioService.setMetadata(title, artist, album, duration);
        call.resolve();
    }

    /**
     * Sync playback state to MediaSession and notification.
     * Expected call data: { isPlaying: boolean, position: number (ms) }
     */
    @PluginMethod
    public void setPlaybackState(PluginCall call) {
        if (!assertBound(call)) return;
        boolean isPlaying = Boolean.TRUE.equals(call.getBoolean("isPlaying", false));
        long    position  = call.getInt("position", 0).longValue();
        audioService.setPlaybackState(isPlaying, position);
        call.resolve();
    }

    /**
     * Switch the active audio pipeline.
     * Expected call data: { bitPerfect: boolean }
     *
     * true  → Bit-Perfect path (low-latency AudioTrack, no DSP, format verifier active)
     * false → DSP path (10-band EQ → preamp → stereo widener → AudioTrack)
     */
    @PluginMethod
    public void setAudioMode(PluginCall call) {
        if (!assertBound(call)) return;
        boolean bitPerfect = Boolean.TRUE.equals(call.getBoolean("bitPerfect", false));
        audioService.setAudioMode(bitPerfect);
        JSObject result = new JSObject();
        result.put("mode", bitPerfect ? "bit-perfect" : "dsp");
        call.resolve(result);
    }

    /**
     * Set a single DSP EQ band gain.
     * Expected call data: { band: 0–9, gainDb: number }
     */
    @PluginMethod
    public void setEqBand(PluginCall call) {
        if (!assertBound(call)) return;
        int    band   = call.getInt("band",   0);
        double gainDb = call.getDouble("gainDb", 0.0);
        audioService.getPlaybackController().setEqBand(band, gainDb);
        call.resolve();
    }

    /**
     * Set DSP preamp gain.
     * Expected call data: { gainDb: number }
     */
    @PluginMethod
    public void setPreampDb(PluginCall call) {
        if (!assertBound(call)) return;
        double gainDb = call.getDouble("gainDb", 0.0);
        audioService.getPlaybackController().setPreampDb(gainDb);
        call.resolve();
    }

    /**
     * Set stereo width for the M/S widener.
     * Expected call data: { width: 0.0–2.0 }
     */
    @PluginMethod
    public void setStereoWidth(PluginCall call) {
        if (!assertBound(call)) return;
        double width = call.getDouble("width", 1.0);
        audioService.getPlaybackController().setStereoWidth((float) width);
        call.resolve();
    }

    // -------------------------------------------------------------------------
    // Directory picker + file scanning
    // -------------------------------------------------------------------------

    private static final int PERMISSION_REQUEST_CODE = 1001;

    /**
     * Open a directory picker and scan audio files from the chosen folder.
     * Uses Storage Access Framework (no permission needed — user grants via picker).
     * Returns: { files: [{ id, title, artist, album, duration, filePath }] }
     *
     * Uses @ActivityCallback so the PluginCall survives activity recreation
     * (Android destroys the activity when the SAF picker opens on low-memory devices).
     */
    @PluginMethod
    public void pickDirectoryAndScan(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(call, intent, "handleDirectoryPickResult");
    }

    @com.getcapacitor.annotation.ActivityCallback
    private void handleDirectoryPickResult(PluginCall call, androidx.activity.result.ActivityResult result) {
        if (call == null) {
            Log.e(TAG, "Lost plugin call on directory pick result");
            return;
        }

        if (result.getResultCode() != android.app.Activity.RESULT_OK) {
            call.reject("Directory selection cancelled");
            return;
        }

        Intent data = result.getData();
        if (data == null || data.getData() == null) {
            call.reject("No directory selected");
            return;
        }

        Uri treeUri = data.getData();

        // Persist permission so we can re-read on next launch
        try {
            getContext().getContentResolver().takePersistableUriPermission(
                    treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            Log.w(TAG, "Could not persist URI permission", e);
        }

        // Scanning runs on a worker thread to keep the UI responsive.
        // Capacitor's PluginCall.resolve is thread-safe — it forwards to
        // the bridge handler internally.
        new Thread(() -> performDirectoryScan(call, treeUri),
                "sona-scanner").start();
    }

    /**
     * Also keep a simple scan method that uses the last picked directory (from persisted URI).
     */
    @PluginMethod
    public void scanAudioFiles(PluginCall call) {
        // Check permission
        String permission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;

        if (ContextCompat.checkSelfPermission(getContext(), permission)
                != PackageManager.PERMISSION_GRANTED) {
            saveCall(call);
            ActivityCompat.requestPermissions(
                    getActivity(),
                    new String[]{ permission },
                    PERMISSION_REQUEST_CODE
            );
            return;
        }

        performMediaStoreScan(call);
    }

    @Override
    protected void handleRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.handleRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_CODE) {
            PluginCall savedCall = getSavedCall();
            if (savedCall == null) return;

            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                performMediaStoreScan(savedCall);
            } else {
                savedCall.reject("Permission denied");
            }
        }
    }

    /**
     * Two-phase scan, but the call resolves at the end of Phase 1.
     *
     *   Phase 1 — synchronous: a single cursor walk that returns the list of
     *               files (no metadata) instantly. UI populates immediately.
     *
     *   Phase 2 — background: parallel {@link MediaMetadataRetriever} pass
     *               that pulls title/artist/album/cover and streams results
     *               back to JS in batches via the "metadataBatch" event.
     */
    private void performDirectoryScan(PluginCall call, Uri treeUri) {
        long t0 = android.os.SystemClock.elapsedRealtime();

        // Extract the relative path from the SAF tree URI document ID.
        // Document IDs look like "primary:Music" or "XXXX-XXXX:Music/Sub".
        String treeDocId = android.provider.DocumentsContract.getTreeDocumentId(treeUri);
        String relativePath = "";
        int colonIdx = treeDocId.indexOf(':');
        if (colonIdx >= 0 && colonIdx < treeDocId.length() - 1) {
            relativePath = treeDocId.substring(colonIdx + 1);
        }

        // -----------------------------------------------------------------
        // Strategy: Use MediaStore (OS-indexed, instant) to find audio files
        // under the selected path. Falls back to a shallow SAF scan if
        // MediaStore returns nothing (e.g. files not yet indexed).
        // -----------------------------------------------------------------
        List<JSObject> files = scanViaMediaStore(relativePath, treeUri);

        if (files.isEmpty()) {
            // Fallback: shallow SAF scan (max 3 levels deep)
            Log.i(TAG, "MediaStore returned 0 files, falling back to SAF scan");
            files = scanViaSAF(treeUri, 3);
        }

        long t1 = android.os.SystemClock.elapsedRealtime();
        Log.i(TAG, "Phase 1 (enumerate) took " + (t1 - t0) + "ms for "
                + files.size() + " files");

        // -------------------------------------------------------------------
        // Resolve the plugin call NOW. The UI gets the list instantly.
        // -------------------------------------------------------------------
        JSArray filesArray = new JSArray();
        for (JSObject f : files) filesArray.put(f);

        JSObject result = new JSObject();
        result.put("files", filesArray);
        result.put("directoryUri", treeUri.toString());
        call.resolve(result);

        if (files.isEmpty()) return;

        // -------------------------------------------------------------------
        // Phase 2 — background cover art extraction. MediaStore gives us
        // title/artist/album but NOT embedded cover art. We always run
        // Phase 2 to extract album art from the files.
        // -------------------------------------------------------------------
        kickOffMetadataExtraction(files);
    }

    /**
     * Fast path: query MediaStore for audio files whose path starts with the
     * given relative directory. MediaStore is indexed — this returns in <50ms
     * regardless of how many subdirectories exist.
     */
    private List<JSObject> scanViaMediaStore(String relativePath, Uri treeUri) {
        final List<JSObject> files = new ArrayList<>();

        Uri collection = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;

        String[] projection = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.DISPLAY_NAME,
        };

        // Filter by path prefix. DATA column works on all versions (read-only on 10+).
        String selection;
        String[] selectionArgs;
        if (relativePath.isEmpty()) {
            selection = MediaStore.Audio.Media.IS_MUSIC + " != 0";
            selectionArgs = null;
        } else {
            selection = MediaStore.Audio.Media.IS_MUSIC + " != 0 AND "
                    + MediaStore.Audio.Media.DATA + " LIKE ?";
            selectionArgs = new String[]{"%" + "/" + relativePath + "/%"};
        }

        try (Cursor cursor = getContext().getContentResolver().query(
                collection, projection, selection, selectionArgs,
                MediaStore.Audio.Media.TITLE + " ASC")) {

            if (cursor == null) return files;

            int idCol       = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
            int titleCol    = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
            int artistCol   = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
            int albumCol    = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
            int durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
            int dataCol     = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA);
            int nameCol     = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME);

            int index = 0;
            while (cursor.moveToNext()) {
                String filePath    = cursor.getString(dataCol);
                String displayName = cursor.getString(nameCol);
                String title       = cursor.getString(titleCol);
                String artist      = cursor.getString(artistCol);
                String album       = cursor.getString(albumCol);
                long   duration    = cursor.getLong(durationCol);

                // Build a content URI for playback
                Uri contentUri = android.content.ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        cursor.getLong(idCol));

                // Also build a SAF URI so the existing playback code works
                // (it expects a document URI from the tree)
                String safUri = contentUri.toString();
                if (filePath != null && !filePath.isEmpty()) {
                    // Prefer file path for the native decoder
                    safUri = filePath;
                }

                JSObject file = new JSObject();
                file.put("id", String.valueOf(index));
                file.put("title", title != null ? title : displayName);
                file.put("artist", artist != null ? artist : "Unknown Artist");
                file.put("album", album != null ? album : "");
                file.put("duration", duration);
                file.put("filePath", safUri);
                file.put("fileName", displayName != null ? displayName : "");
                file.put("format", extensionOf(displayName));
                file.put("coverUrl", "");
                files.add(file);
                index++;
            }
        } catch (Exception e) {
            Log.w(TAG, "MediaStore scan failed: " + e.getMessage());
        }

        Log.i(TAG, "MediaStore found " + files.size() + " files under '" + relativePath + "'");
        return files;
    }

    /**
     * Fallback: depth-limited SAF recursive scan. Used only when MediaStore
     * returns nothing (files not yet indexed, or unusual storage providers).
     */
    private List<JSObject> scanViaSAF(Uri treeUri, int maxDepth) {
        final List<JSObject> files = new ArrayList<>();

        String[] projection = {
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
        };

        // BFS with depth tracking
        final java.util.ArrayDeque<String[]> dirQueue = new java.util.ArrayDeque<>();
        // Each entry: [docId, depth]
        String rootDocId = android.provider.DocumentsContract.getTreeDocumentId(treeUri);
        dirQueue.add(new String[]{rootDocId, "0"});

        int index = 0;
        final long deadline = android.os.SystemClock.elapsedRealtime() + 5000; // 5s max

        try {
            while (!dirQueue.isEmpty()) {
                // Time cap — resolve with what we have
                if (android.os.SystemClock.elapsedRealtime() > deadline) {
                    Log.w(TAG, "SAF scan hit 5s time cap with " + files.size() + " files found");
                    break;
                }

                String[] entry = dirQueue.poll();
                String parentDocId = entry[0];
                int depth = Integer.parseInt(entry[1]);

                Uri childrenUri = android.provider.DocumentsContract
                        .buildChildDocumentsUriUsingTree(treeUri, parentDocId);

                try (Cursor cursor = getContext().getContentResolver().query(
                        childrenUri, projection, null, null, null)) {

                    if (cursor == null) continue;

                    int idCol   = cursor.getColumnIndexOrThrow(
                            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                    int nameCol = cursor.getColumnIndexOrThrow(
                            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                    int mimeCol = cursor.getColumnIndexOrThrow(
                            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE);

                    while (cursor.moveToNext()) {
                        String mimeType    = cursor.getString(mimeCol);
                        String displayName = cursor.getString(nameCol);
                        String docId       = cursor.getString(idCol);

                        // Recurse into subdirectories (depth-limited)
                        if (android.provider.DocumentsContract.Document.MIME_TYPE_DIR
                                .equals(mimeType)) {
                            if (depth < maxDepth) {
                                dirQueue.add(new String[]{docId, String.valueOf(depth + 1)});
                            }
                            continue;
                        }

                        if (!isAudioFile(mimeType, displayName)) continue;

                        Uri fileUri = android.provider.DocumentsContract
                                .buildDocumentUriUsingTree(treeUri, docId);

                        String title = displayName;
                        int dotIdx = displayName.lastIndexOf('.');
                        if (dotIdx > 0) title = displayName.substring(0, dotIdx);

                        JSObject file = new JSObject();
                        file.put("id", String.valueOf(index));
                        file.put("title", title);
                        file.put("artist", "Unknown Artist");
                        file.put("album", "");
                        file.put("duration", 0);
                        file.put("filePath", fileUri.toString());
                        file.put("fileName", displayName);
                        file.put("format", extensionOf(displayName));
                        file.put("coverUrl", "");
                        files.add(file);
                        index++;
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "SAF scan error", e);
        }

        return files;
    }

    private void kickOffMetadataExtraction(final List<JSObject> files) {
        final File coverDir = new File(getContext().getCacheDir(), "artwork");
        if (!coverDir.exists()) coverDir.mkdirs();

        final int workers = Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
        final ExecutorService pool = Executors.newFixedThreadPool(workers);
        // Separate single-thread executor to enforce per-file timeouts
        final ExecutorService timeoutRunner = Executors.newFixedThreadPool(workers);
        final long t1 = android.os.SystemClock.elapsedRealtime();

        // Batch results so we don't post a JS event per file (cheap on the
        // bridge but adds up for large folders).
        final List<JSObject> pending = java.util.Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger completed = new AtomicInteger(0);
        final int total = files.size();
        final int batchSize = Math.max(4, Math.min(10, total / 3));

        for (final JSObject file : files) {
            final String ext = file.getString("format", "");
            // DSD path — MediaMetadataRetriever can't open these formats and the
            // attempt blocks for several seconds before throwing. Skip outright.
            if ("dsf".equals(ext) || "dff".equals(ext) || "dsd".equals(ext)) {
                int done = completed.incrementAndGet();
                if (done == total) flushBatch(pending, true);
                continue;
            }

            pool.submit(() -> {
                // Per-file timeout: 5 seconds max. If MMR hangs on a corrupt
                // file we skip it instead of blocking the whole batch.
                java.util.concurrent.Future<JSObject> future =
                        timeoutRunner.submit(() -> enrichOneFile(file, coverDir));
                JSObject patch = null;
                try {
                    patch = future.get(5, TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException te) {
                    future.cancel(true);
                    Log.w(TAG, "Metadata timeout for " + file.getString("fileName"));
                } catch (Exception e) {
                    Log.d(TAG, "Metadata error for " + file.getString("fileName"));
                }

                if (patch != null) {
                    pending.add(patch);
                    if (pending.size() >= batchSize) flushBatch(pending, false);
                }
                int done = completed.incrementAndGet();
                if (done == total) flushBatch(pending, true);
            });
        }

        pool.shutdown();

        // Watchdog — scale timeout to file count. Small libraries finish fast;
        // large ones get more time but never more than 30s.
        final long watchdogMs = Math.max(5000, Math.min(30000L, (long) total * 800));
        new Thread(() -> {
            try {
                if (!pool.awaitTermination(watchdogMs, TimeUnit.MILLISECONDS)) {
                    pool.shutdownNow();
                    timeoutRunner.shutdownNow();
                    Log.w(TAG, "Metadata pool did not finish in " + watchdogMs
                            + "ms — forced stop");
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            timeoutRunner.shutdown();
            flushBatch(pending, true);
            long t2 = android.os.SystemClock.elapsedRealtime();
            Log.i(TAG, "Phase 2 done in " + (t2 - t1) + "ms");
        }, "sona-metadata-watchdog").start();
    }

    /**
     * Read metadata + embedded cover for a single file. Uses
     * {@link ParcelFileDescriptor} — substantially faster than the
     * {@code MediaMetadataRetriever#setDataSource(Context, Uri)} overload
     * because it skips the ContentResolver pipe round-trip.
     */
    private JSObject enrichOneFile(JSObject file, File coverDir) {
        String filePath = file.getString("filePath");
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        ParcelFileDescriptor pfd = null;
        try {
            if (filePath.startsWith("/")) {
                // Raw file path (from MediaStore) — use direct path access
                mmr.setDataSource(filePath);
            } else {
                // Content URI (from SAF) — use FileDescriptor
                Uri uri = Uri.parse(filePath);
                pfd = getContext().getContentResolver().openFileDescriptor(uri, "r");
                if (pfd == null) return null;
                FileDescriptor fd = pfd.getFileDescriptor();
                mmr.setDataSource(fd);
            }

            JSObject patch = new JSObject();
            patch.put("id", file.getString("id"));

            String title  = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            String artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            String album  = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);

            if (title  != null && !title.isEmpty())  patch.put("title", title);
            if (artist != null && !artist.isEmpty()) patch.put("artist", artist);
            if (album  != null && !album.isEmpty())  patch.put("album", album);

            byte[] art = mmr.getEmbeddedPicture();
            if (art != null && art.length > 0) {
                File coverFile = new File(coverDir, "cover_" + file.getString("id") + ".jpg");
                try (FileOutputStream fos = new FileOutputStream(coverFile)) {
                    fos.write(art);
                    patch.put("coverUrl", coverFile.getAbsolutePath());
                } catch (IOException ioe) {
                    Log.w(TAG, "Failed to cache cover", ioe);
                }
            }
            return patch;
        } catch (Exception e) {
            Log.d(TAG, "Skipped metadata for " + file.getString("fileName")
                    + ": " + e.getMessage());
            return null;
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
            if (pfd != null) try { pfd.close(); } catch (IOException ignored) {}
        }
    }

    private void flushBatch(List<JSObject> pending, boolean isFinal) {
        JSArray batch;
        synchronized (pending) {
            if (pending.isEmpty() && !isFinal) return;
            batch = new JSArray();
            for (JSObject p : pending) batch.put(p);
            pending.clear();
        }
        JSObject payload = new JSObject();
        payload.put("updates", batch);
        payload.put("isFinal", isFinal);
        notifyListeners("metadataBatch", payload);
    }

    // (legacy enrichWithMediaStore removed — superseded by parallel
    //  MediaMetadataRetriever extraction in performDirectoryScan)

    private void performMediaStoreScan(PluginCall call) {
        JSArray filesArray = new JSArray();

        Uri collection = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;

        String[] projection = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA
        };

        String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0";
        String sortOrder = MediaStore.Audio.Media.TITLE + " ASC";

        try (Cursor cursor = getContext().getContentResolver().query(
                collection, projection, selection, null, sortOrder)) {

            if (cursor != null) {
                int idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
                int titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
                int artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
                int albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
                int durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
                int dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA);

                while (cursor.moveToNext()) {
                    JSObject file = new JSObject();
                    file.put("id", String.valueOf(cursor.getLong(idCol)));
                    file.put("title", cursor.getString(titleCol));
                    file.put("artist", cursor.getString(artistCol));
                    file.put("album", cursor.getString(albumCol));
                    file.put("duration", cursor.getLong(durationCol));
                    file.put("filePath", cursor.getString(dataCol));
                    filesArray.put(file);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error scanning audio files", e);
            call.reject("Failed to scan audio files: " + e.getMessage());
            return;
        }

        JSObject result = new JSObject();
        result.put("files", filesArray);
        call.resolve(result);
    }

    // -------------------------------------------------------------------------
    // Audiophile-grade format detection
    //
    // The system mime type alone is not sufficient. DSD (.dsf, .dff) is almost
    // always reported as application/octet-stream by the Storage Access
    // Framework, and some FLAC/ALAC files come back unlabelled. We keep the
    // mime check (cheap and authoritative when present) and fall back to the
    // file extension for everything else.
    // -------------------------------------------------------------------------

    private static final String[] AUDIO_EXTENSIONS = {
            // Lossless
            "flac", "alac", "wav", "aiff", "aif",
            // Lossy
            "mp3", "aac", "m4a", "ogg", "oga", "opus", "wma",
            // Containers
            "mka", "mp4", "m4b",
            // DSD — enumerated in Phase 1 so they appear in the library;
            // Phase 2 metadata extraction skips them (MMR can't read DSD).
            "dsf", "dff", "dsd"
    };

    private static boolean isAudioFile(String mimeType, String displayName) {
        if (mimeType != null && mimeType.startsWith("audio/")) return true;
        if (displayName == null) return false;
        String ext = extensionOf(displayName);
        if (ext.isEmpty()) return false;
        for (String candidate : AUDIO_EXTENSIONS) {
            if (candidate.equals(ext)) return true;
        }
        return false;
    }

    private static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(java.util.Locale.US);
    }

    // -------------------------------------------------------------------------
    // Native playback bridge — hands a SAF URI to the PlaybackController so
    // decoding runs entirely natively (MediaCodec → AudioTrack), bypassing the
    // hidden HTMLAudioElement on the web side.
    // -------------------------------------------------------------------------

    @PluginMethod
    public void play(PluginCall call) {
        if (!assertBound(call)) return;
        String uriString = call.getString("uri");
        if (uriString == null || uriString.isEmpty()) {
            call.reject("Missing 'uri'");
            return;
        }
        lastPlayedUri = uriString;
        try {
            if (uriString.startsWith("/")) {
                audioService.playPath(uriString);
            } else {
                audioService.playUri(getContext(), Uri.parse(uriString));
            }
            call.resolve();
        } catch (Exception e) {
            Log.e(TAG, "play() failed for " + uriString, e);
            call.reject("Failed to play: " + e.getMessage());
        }
    }

    @PluginMethod
    public void pausePlayback(PluginCall call) {
        if (!assertBound(call)) return;
        audioService.getPlaybackController().pause();
        call.resolve();
    }

    @PluginMethod
    public void resumePlayback(PluginCall call) {
        if (!assertBound(call)) return;
        PlaybackController pc = audioService.getPlaybackController();
        if (pc.isPlaying() || pc.isPaused()) {
            // There's an active/paused pipeline — just resume
            pc.resume();
        } else {
            // Nothing running — need to start fresh playback
            // Get the last URI from the call or stored state
            if (lastPlayedUri != null) {
                try {
                    if (lastPlayedUri.startsWith("/")) {
                        audioService.playPath(lastPlayedUri);
                    } else {
                        audioService.playUri(getContext(), android.net.Uri.parse(lastPlayedUri));
                    }
                } catch (Exception e) {
                    Log.e(TAG, "resumePlayback fallback failed", e);
                }
            }
        }
        call.resolve();
    }

    @PluginMethod
    public void stopPlayback(PluginCall call) {
        if (!assertBound(call)) return;
        audioService.getPlaybackController().stop();
        call.resolve();
    }

    @PluginMethod
    public void seekTo(PluginCall call) {
        if (!assertBound(call)) return;
        long positionMs = call.getInt("position", 0).longValue();
        audioService.getPlaybackController().seekTo(positionMs);
        call.resolve();
    }

    /**
     * Extract cover art for a single file on demand.
     * Expected: { filePath: "/storage/..." }
     * Returns: { coverUrl: "https://localhost/_capacitor_file_/..." } or { coverUrl: "" }
     */
    @PluginMethod
    public void getCoverArt(PluginCall call) {
        String filePath = call.getString("filePath");
        if (filePath == null || filePath.isEmpty()) {
            call.reject("Missing 'filePath'");
            return;
        }

        new Thread(() -> {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(filePath);
                byte[] art = mmr.getEmbeddedPicture();
                if (art != null && art.length > 0) {
                    File coverDir = new File(getContext().getCacheDir(), "artwork");
                    if (!coverDir.exists()) coverDir.mkdirs();
                    String hash = String.valueOf(filePath.hashCode() & 0x7fffffff);
                    File coverFile = new File(coverDir, "cover_" + hash + ".jpg");
                    if (!coverFile.exists()) {
                        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(coverFile)) {
                            fos.write(art);
                        }
                    }
                    JSObject result = new JSObject();
                    result.put("coverUrl", coverFile.getAbsolutePath());
                    call.resolve(result);
                } else {
                    JSObject result = new JSObject();
                    result.put("coverUrl", "");
                    call.resolve(result);
                }
            } catch (Exception e) {
                JSObject result = new JSObject();
                result.put("coverUrl", "");
                call.resolve(result);
            } finally {
                try { mmr.release(); } catch (Exception ignored) {}
            }
        }).start();
    }

    /**
     * Set the music stream volume.
     * Expected: { volume: 0.0–1.0 }
     */
    @PluginMethod
    public void setVolume(PluginCall call) {
        double volume = call.getDouble("volume", 0.5);
        android.media.AudioManager am = (android.media.AudioManager)
                getContext().getSystemService(android.content.Context.AUDIO_SERVICE);
        if (am != null) {
            int maxVol = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            int target = (int) Math.round(volume * maxVol);
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, target, 0);
        }
        call.resolve();
    }

    /**
     * Get the current music stream volume as 0.0–1.0.
     */
    @PluginMethod
    public void getVolume(PluginCall call) {
        android.media.AudioManager am = (android.media.AudioManager)
                getContext().getSystemService(android.content.Context.AUDIO_SERVICE);
        double volume = 0.5;
        if (am != null) {
            int maxVol = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            int curVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            volume = maxVol > 0 ? (double) curVol / maxVol : 0.5;
        }
        JSObject result = new JSObject();
        result.put("volume", volume);
        call.resolve(result);
    }

    /**
     * Check if a USB audio device (DAC) is connected.
     */
    @PluginMethod
    public void isUsbDacConnected(PluginCall call) {
        android.media.AudioManager am = (android.media.AudioManager)
                getContext().getSystemService(android.content.Context.AUDIO_SERVICE);
        boolean connected = false;
        if (am != null) {
            android.media.AudioDeviceInfo[] devices = am.getDevices(
                    android.media.AudioManager.GET_DEVICES_OUTPUTS);
            for (android.media.AudioDeviceInfo device : devices) {
                if (device.getType() == android.media.AudioDeviceInfo.TYPE_USB_DEVICE
                        || device.getType() == android.media.AudioDeviceInfo.TYPE_USB_HEADSET) {
                    connected = true;
                    break;
                }
            }
        }
        JSObject result = new JSObject();
        result.put("connected", connected);
        call.resolve(result);
    }

    private UsbDeviceConnection activeUsbConnection = null;
    private static final String ACTION_USB_PERMISSION = "com.audiophile.player.USB_PERMISSION";
    private PluginCall pendingUsbCall = null;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                synchronized (this) {
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        if (device != null) {
                            lockDac(device);
                        }
                    } else {
                        Log.d(TAG, "permission denied for device " + device);
                        if (pendingUsbCall != null) {
                            pendingUsbCall.reject("Permission denied");
                            pendingUsbCall = null;
                        }
                    }
                }
            }
        }
    };

    private void lockDac(UsbDevice device) {
        UsbManager manager = (UsbManager) getContext().getSystemService(Context.USB_SERVICE);
        if (activeUsbConnection != null) {
            activeUsbConnection.close();
        }
        activeUsbConnection = manager.openDevice(device);
        Log.i(TAG, "Opened USB DAC connection to bypass Android mixer for: " + device.getProductName());
        if (pendingUsbCall != null) {
            JSObject res = new JSObject();
            res.put("success", true);
            pendingUsbCall.resolve(res);
            pendingUsbCall = null;
        }
    }

    @PluginMethod
    public void requestUsbPermission(PluginCall call) {
        UsbManager manager = (UsbManager) getContext().getSystemService(Context.USB_SERVICE);
        
        UsbDevice dacDevice = null;
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (isCompatibleUsbAudioDevice(device)) {
                dacDevice = device;
                break;
            }
        }

        if (dacDevice == null) {
            call.reject("No compatible USB audio DAC found");
            return;
        }

        if (manager.hasPermission(dacDevice)) {
            lockDac(dacDevice);
            JSObject res = new JSObject();
            res.put("success", true);
            call.resolve(res);
        } else {
            pendingUsbCall = call;
            PendingIntent permissionIntent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                permissionIntent = PendingIntent.getBroadcast(getContext(), 0, new Intent(ACTION_USB_PERMISSION), PendingIntent.FLAG_MUTABLE);
            } else {
                permissionIntent = PendingIntent.getBroadcast(getContext(), 0, new Intent(ACTION_USB_PERMISSION), 0);
            }
            IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                getContext().registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                getContext().registerReceiver(usbReceiver, filter);
            }
            manager.requestPermission(dacDevice, permissionIntent);
        }
    }

    private boolean isCompatibleUsbAudioDevice(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface usbInterface = device.getInterface(i);
            if (usbInterface.getInterfaceClass() == UsbConstants.USB_CLASS_AUDIO &&
                usbInterface.getInterfaceSubclass() == 0x02) {
                
                for (int e = 0; e < usbInterface.getEndpointCount(); e++) {
                    UsbEndpoint endpoint = usbInterface.getEndpoint(e);
                    if (endpoint.getDirection() == UsbConstants.USB_DIR_OUT &&
                        endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    /** Reject the call and return false if the service is not yet bound. */
    private boolean assertBound(PluginCall call) {
        if (!isBound || audioService == null) {
            call.reject("AudioPlaybackService not bound");
            return false;
        }
        return true;
    }
}
