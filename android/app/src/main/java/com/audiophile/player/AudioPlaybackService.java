package com.audiophile.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

public class AudioPlaybackService extends Service {

    private static final String TAG             = "AudioPlaybackService";
    private static final String CHANNEL_ID      = "audiophile_channel";
    private static final int    NOTIFICATION_ID = 1;

    // Notification action intents
    private static final String ACTION_PLAY  = "com.audiophile.player.ACTION_PLAY";
    private static final String ACTION_PAUSE = "com.audiophile.player.ACTION_PAUSE";
    private static final String ACTION_NEXT  = "com.audiophile.player.ACTION_NEXT";
    private static final String ACTION_PREV  = "com.audiophile.player.ACTION_PREV";

    // -------------------------------------------------------------------------
    // Listener interface (forwarded to Capacitor plugin)
    // -------------------------------------------------------------------------

    public interface AudioPlaybackListener {
        void onPlay();
        void onPause();
        void onNext();
        void onPrev();
    }

    // -------------------------------------------------------------------------
    // Sub-systems
    // -------------------------------------------------------------------------

    private final PlaybackController   playbackController = new PlaybackController();
    private       UsbAudioRouteManager usbRouteManager;

    private final IBinder binder = new LocalBinder();
    private AudioPlaybackListener listener;

    private MediaSessionCompat mediaSession;
    private AudioManager       audioManager;
    private AudioFocusRequest  audioFocusRequest; // API 26+ — stored for proper abandonment

    // Pre-O (API 24/25): store a stable listener instance so abandonAudioFocus
    // can match the exact object that was registered. A method reference creates
    // a new lambda on every call, which would silently fail to unregister.
    private final AudioManager.OnAudioFocusChangeListener legacyFocusListener =
            this::onAudioFocusChange;

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    private String  currentTitle  = "Unknown";
    private String  currentArtist = "Unknown";
    private boolean isPlaying     = false;

    // -------------------------------------------------------------------------
    // Binder
    // -------------------------------------------------------------------------

    public class LocalBinder extends Binder {
        AudioPlaybackService getService() {
            return AudioPlaybackService.this;
        }
    }

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        // MediaSession — handles lock-screen / notification transport controls
        mediaSession = new MediaSessionCompat(this, "AudioPlaybackService");
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override public void onPlay()           { dispatchPlay(); }
            @Override public void onPause()          { dispatchPause(); }
            @Override public void onSkipToNext()     { dispatchNext(); }
            @Override public void onSkipToPrevious() { dispatchPrev(); }
        });
        mediaSession.setActive(true);

        // USB audio route manager
        usbRouteManager = new UsbAudioRouteManager(this);
        usbRouteManager.setListener(new UsbAudioRouteManager.Listener() {
            @Override
            public void onUsbAudioDeviceConnected(android.hardware.usb.UsbDevice device) {
                Log.i(TAG, "USB DAC connected: " + device.getProductName());
                // Future: reconfigure pipeline sample rate to match DAC capabilities
            }
            @Override
            public void onUsbAudioDeviceDisconnected() {
                Log.i(TAG, "USB DAC disconnected — falling back to built-in output");
            }
        });
        usbRouteManager.start();

        Log.i(TAG, "Service created");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            handleNotificationAction(intent.getAction());
        }
        // START_STICKY: service restarts if killed, preserving MediaSession state
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        playbackController.release();
        usbRouteManager.stop();
        abandonAudioFocus();
        mediaSession.release();
        Log.i(TAG, "Service destroyed");
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    // -------------------------------------------------------------------------
    // Public API (called by AndroidAudioEnginePlugin)
    // -------------------------------------------------------------------------

    public void setListener(AudioPlaybackListener listener) {
        this.listener = listener;
    }

    public void setMetadata(String title, String artist, String album, int durationMs) {
        this.currentTitle  = title;
        this.currentArtist = artist;

        MediaMetadataCompat metadata = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE,    title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST,   artist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM,    album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION,   durationMs)
                .build();
        mediaSession.setMetadata(metadata);
        updateNotification();
    }

    public void setPlaybackState(boolean playing, long positionMs) {
        this.isPlaying = playing;

        if (playing) {
            requestAudioFocus();
            startForeground(NOTIFICATION_ID, buildNotification());
        } else {
            abandonAudioFocus();
            // Keep notification visible but demote from foreground
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_DETACH);
            } else {
                stopForeground(false);
            }
            updateNotification();
        }

        int state = playing
                ? PlaybackStateCompat.STATE_PLAYING
                : PlaybackStateCompat.STATE_PAUSED;

        PlaybackStateCompat pbState = new PlaybackStateCompat.Builder()
                .setActions(
                        PlaybackStateCompat.ACTION_PLAY |
                        PlaybackStateCompat.ACTION_PAUSE |
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT |
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS |
                        PlaybackStateCompat.ACTION_SEEK_TO)
                .setState(state, positionMs, 1.0f)
                .build();
        mediaSession.setPlaybackState(pbState);
    }

    /**
     * Switch the active audio pipeline.
     * Bit-Perfect: bypasses DSP, routes directly to low-latency AudioTrack.
     * DSP:         routes through 10-band EQ → preamp → stereo widener.
     */
    public void setAudioMode(boolean bitPerfect) {
        playbackController.setMode(bitPerfect);
        Log.i(TAG, "Audio mode → " + (bitPerfect ? "Bit-Perfect" : "DSP"));
    }

    public PlaybackController getPlaybackController() {
        return playbackController;
    }

    /**
     * Begin playback of a Storage Access Framework {@link android.net.Uri}.
     * Routes through {@link PlaybackController} so DSP / Bit-Perfect mode is
     * honoured.
     */
    public void playUri(Context context, android.net.Uri uri) {
        playbackController.playMedia(context, uri);
        requestAudioFocus();
        startForeground(NOTIFICATION_ID, buildNotification());
        this.isPlaying = true;
    }

    /**
     * Begin playback of a raw file path (from MediaStore).
     * Same lifecycle as playUri — foreground + audio focus.
     */
    public void playPath(String path) {
        playbackController.playMedia(path);
        requestAudioFocus();
        startForeground(NOTIFICATION_ID, buildNotification());
        this.isPlaying = true;
    }

    // -------------------------------------------------------------------------
    // Notification action dispatch
    // -------------------------------------------------------------------------

    private void handleNotificationAction(@Nullable String action) {
        if (action == null) return;
        switch (action) {
            case ACTION_PLAY:  dispatchPlay();  break;
            case ACTION_PAUSE: dispatchPause(); break;
            case ACTION_NEXT:  dispatchNext();  break;
            case ACTION_PREV:  dispatchPrev();  break;
        }
    }

    private long getCurrentPositionMs() {
        PlaybackStateCompat state = mediaSession.getController().getPlaybackState();
        return state != null ? state.getPosition() : 0;
    }

    private void dispatchPlay() {
        playbackController.resume();
        setPlaybackState(true, getCurrentPositionMs());
        if (listener != null) listener.onPlay();
    }
    private void dispatchPause() {
        playbackController.pause();
        setPlaybackState(false, getCurrentPositionMs());
        if (listener != null) listener.onPause();
    }
    private void dispatchNext()  { if (listener != null) listener.onNext(); }
    private void dispatchPrev()  { if (listener != null) listener.onPrev(); }

    // -------------------------------------------------------------------------
    // Audio focus
    // -------------------------------------------------------------------------

    private void requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Already holding focus — don't re-request (causes self-eviction)
            if (audioFocusRequest != null) return;

            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();

            audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(this::onAudioFocusChange)
                    .build();

            int result = audioManager.requestAudioFocus(audioFocusRequest);
            Log.d(TAG, "Audio focus request result: " + result);
        } else {
            //noinspection deprecation
            audioManager.requestAudioFocus(
                    legacyFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN);
        }
    }

    private void abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (audioFocusRequest != null) {
                audioManager.abandonAudioFocusRequest(audioFocusRequest);
                audioFocusRequest = null;
            }
        } else {
            //noinspection deprecation
            audioManager.abandonAudioFocus(legacyFocusListener);
        }
    }

    private void onAudioFocusChange(int focusChange) {
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_LOSS:
                Log.d(TAG, "Audio focus lost (permanent) — ignoring, user controls playback");
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                Log.d(TAG, "Audio focus lost (transient) — ignoring");
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                Log.d(TAG, "Audio focus gained");
                break;
        }
    }

    // -------------------------------------------------------------------------
    // Notification
    // -------------------------------------------------------------------------

    private Notification buildNotification() {
        int pendingFlags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;

        PendingIntent playIntent  = buildActionIntent(ACTION_PLAY,  pendingFlags);
        PendingIntent pauseIntent = buildActionIntent(ACTION_PAUSE, pendingFlags);
        PendingIntent nextIntent  = buildActionIntent(ACTION_NEXT,  pendingFlags);
        PendingIntent prevIntent  = buildActionIntent(ACTION_PREV,  pendingFlags);

        // Tap notification → open app
        Intent openApp = new Intent(this, MainActivity.class);
        openApp.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 0, openApp, pendingFlags);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(currentTitle)
                .setContentText(currentArtist)
                .setContentIntent(contentIntent)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_media_previous, "Previous", prevIntent)
                .addAction(
                        isPlaying ? android.R.drawable.ic_media_pause
                                  : android.R.drawable.ic_media_play,
                        isPlaying ? "Pause" : "Play",
                        isPlaying ? pauseIntent : playIntent)
                .addAction(android.R.drawable.ic_media_next, "Next", nextIntent)
                .setStyle(new MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));

        return builder.build();
    }

    private PendingIntent buildActionIntent(String action, int flags) {
        Intent intent = new Intent(this, AudioPlaybackService.class);
        intent.setAction(action);
        return PendingIntent.getService(this, action.hashCode(), intent, flags);
    }

    private void updateNotification() {
        NotificationManager nm =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification());
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Audiophile Playback",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Sona audio playback controls");
            channel.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(channel);
        }
    }
}
