package com.example.soundshare.binaural;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

import com.example.soundshare.MainActivity;
import com.example.soundshare.R;

import java.lang.ref.WeakReference;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Lightweight {@code mediaPlayback} foreground service keeping SoundShare Spatial 7.1 / Atmos
 * playback alive in the background with notification media controls and {@link PowerManager.WakeLock}.
 *
 * <p>Uses the deferred-stop pattern matching {@code SurroundService}: a stop arriving while
 * {@code startForegroundService} is in flight runs immediately after {@code startForeground}.
 */
public class BinauralService extends Service {
    private static final String TAG = "SoundShareBinaural";
    public static final String CHANNEL_ID = "soundshare_binaural";
    public static final int NOTIFICATION_ID = 2012;

    public static final String ACTION_START = "com.example.soundshare.binaural.START";
    public static final String ACTION_STOP = "com.example.soundshare.binaural.STOP";
    public static final String ACTION_PLAY_PAUSE = "com.example.soundshare.binaural.PLAY_PAUSE";

    public static final String BROADCAST_PLAY_PAUSE = "com.example.soundshare.binaural.BROADCAST_PLAY_PAUSE";
    public static final String BROADCAST_STOP = "com.example.soundshare.binaural.BROADCAST_STOP";

    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SUBTITLE = "subtitle";
    public static final String EXTRA_PLAYING = "playing";

    /** Listener notified when the user triggers Play/Pause or Stop from notification / MediaSession. */
    public interface ActionListener {
        void onNotificationPlayPause();

        void onNotificationStop();
    }

    private static volatile boolean sActive = false;

    private static final Object LOCK = new Object();
    private static int sPendingStarts = 0;
    private static boolean sStopPending = false;

    private static volatile String sTitle = "Spatial 7.1 / Atmos";
    private static volatile String sSubtitle = "Headphone spatializer";
    private static volatile Bitmap sAlbumArt = null;
    private static volatile boolean sPlaying = false;
    private static WeakReference<BinauralService> sInstance = new WeakReference<>(null);

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<ActionListener> ACTION_LISTENERS = new CopyOnWriteArraySet<>();

    /** True from {@link #start} until the service is stopped and destroyed. */
    public static boolean isActive() {
        return sActive;
    }

    public static void addActionListener(@Nullable ActionListener listener) {
        if (listener != null) {
            ACTION_LISTENERS.add(listener);
        }
    }

    public static void removeActionListener(@Nullable ActionListener listener) {
        if (listener != null) {
            ACTION_LISTENERS.remove(listener);
        }
    }

    /**
     * Starts the foreground service synchronously setting {@link #isActive()} before
     * {@code startForegroundService} is dispatched.
     */
    public static int start(
            @Nullable Context context,
            @Nullable String title,
            @Nullable String subtitle,
            boolean playing) {
        if (context == null) return NativeBinauralEngine.ERR_INVALID_ARG;
        if (!NativeBinauralEngine.isAvailable()) return NativeBinauralEngine.ERR_NOT_AVAILABLE;

        String resolvedTitle = (title != null && !title.isEmpty()) ? title : "Spatial 7.1 / Atmos";
        String resolvedSub = (subtitle != null && !subtitle.isEmpty()) ? subtitle : "Headphone spatializer";
        sTitle = resolvedTitle;
        sSubtitle = resolvedSub;
        sPlaying = playing;

        synchronized (LOCK) {
            sPendingStarts++;
            sStopPending = false;
            sActive = true;
        }

        Intent intent = new Intent(context, BinauralService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TITLE, resolvedTitle)
                .putExtra(EXTRA_SUBTITLE, resolvedSub)
                .putExtra(EXTRA_PLAYING, playing);
        try {
            ContextCompat.startForegroundService(context, intent);
            return NativeBinauralEngine.OK;
        } catch (Exception e) {
            Log.e(TAG, "startForegroundService failed", e);
            synchronized (LOCK) {
                if (sPendingStarts > 0) sPendingStarts--;
                if (sPendingStarts == 0) {
                    sStopPending = false;
                    sActive = false;
                }
            }
            return NativeBinauralEngine.ERR_INTERNAL;
        }
    }

    /** Stops the service (deferred cleanly if a start is currently in flight). */
    public static void stop(@Nullable Context context) {
        if (context == null) return;
        boolean shouldSendStop;
        synchronized (LOCK) {
            shouldSendStop = sActive || sPendingStarts > 0;
            if (sPendingStarts > 0) {
                sStopPending = true;
            }
        }
        if (!shouldSendStop) return;

        try {
            context.startService(new Intent(context, BinauralService.class).setAction(ACTION_STOP));
        } catch (Exception e) {
            Log.w(TAG, "stop intent failed: " + e.getMessage());
        }
    }

    /** Updates media notification and {@link MediaSessionCompat} state while the service is running. */
    public static void updateMetadata(
            @Nullable Context context,
            @Nullable String title,
            @Nullable String subtitle,
            @Nullable Bitmap albumArt,
            boolean playing) {
        sTitle = (title != null && !title.isEmpty()) ? title : "Spatial 7.1 / Atmos";
        sSubtitle = (subtitle != null && !subtitle.isEmpty()) ? subtitle : "Headphone spatializer";
        sAlbumArt = albumArt;
        sPlaying = playing;

        BinauralService svc = sInstance.get();
        if (svc != null) {
            MAIN.post(svc::refreshNotificationIfForeground);
        }
    }

    public final class LocalBinder extends Binder {
        public BinauralService service() {
            return BinauralService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private PowerManager.WakeLock wakeLock;
    private MediaSessionCompat mediaSession;
    private boolean foreground = false;
    private int lastStartId = 0;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver actionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (BROADCAST_PLAY_PAUSE.equals(action)) {
                dispatchPlayPause();
            } else if (BROADCAST_STOP.equals(action)) {
                dispatchStop();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = new WeakReference<>(this);
        createChannel();
        setupMediaSession();
        registerActionReceiver();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            boolean stopNow;
            synchronized (LOCK) {
                stopNow = sPendingStarts == 0 && !foreground;
            }
            if (stopNow) stopSelfResult(startId);
            return START_NOT_STICKY;
        }

        lastStartId = startId;
        String action = intent.getAction();

        if (ACTION_STOP.equals(action)) {
            boolean defer;
            synchronized (LOCK) {
                defer = sPendingStarts > 0;
                if (defer) sStopPending = true;
            }
            if (!defer) shutdown();
            return START_NOT_STICKY;
        }

        if (ACTION_PLAY_PAUSE.equals(action)) {
            dispatchPlayPause();
            return START_NOT_STICKY;
        }

        if (intent.hasExtra(EXTRA_TITLE)) {
            String t = intent.getStringExtra(EXTRA_TITLE);
            if (t != null && !t.isEmpty()) sTitle = t;
        }
        if (intent.hasExtra(EXTRA_SUBTITLE)) {
            String s = intent.getStringExtra(EXTRA_SUBTITLE);
            if (s != null && !s.isEmpty()) sSubtitle = s;
        }
        if (intent.hasExtra(EXTRA_PLAYING)) {
            sPlaying = intent.getBooleanExtra(EXTRA_PLAYING, sPlaying);
        }

        boolean ok = goForeground();
        boolean stopNow;
        synchronized (LOCK) {
            if (sPendingStarts > 0) sPendingStarts--;
            stopNow = sPendingStarts == 0 && (sStopPending || !ok);
            if (stopNow) sStopPending = false;
        }
        if (stopNow) {
            shutdown();
        } else {
            refreshNotificationIfForeground();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiping the activity out of Recents keeps background spatial playback alive.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        sInstance.clear();
        unregisterActionReceiver();
        releaseMediaSession();
        releaseWakeLock();
        synchronized (LOCK) {
            if (sPendingStarts == 0) {
                sActive = false;
            }
        }
        super.onDestroy();
    }

    private boolean goForeground() {
        try {
            updateMediaSessionState();
            updateMediaSessionMetadata();
            ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            );
            foreground = true;
            acquireWakeLock();
            return true;
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
            return false;
        }
    }

    private void shutdown() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        } catch (Exception ignored) {
        }
        foreground = false;
        releaseWakeLock();
        releaseMediaSession();
        stopSelfResult(lastStartId);
        synchronized (LOCK) {
            if (sPendingStarts == 0) {
                sActive = false;
            }
        }
    }

    private void refreshNotificationIfForeground() {
        if (!foreground) return;
        try {
            if (mediaSession == null) {
                setupMediaSession();
            } else if (!mediaSession.isActive()) {
                mediaSession.setActive(true);
            }
            updateMediaSessionState();
            updateMediaSessionMetadata();
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification());
            }
        } catch (Exception e) {
            Log.w(TAG, "refreshNotification failed: " + e.getMessage());
        }
    }

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Spatial 7.1 / Atmos",
                NotificationManager.IMPORTANCE_LOW
        );
        ch.setDescription("Keeps spatial binaural headphone playback running in the background");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
    }

    private void setupMediaSession() {
        try {
            releaseMediaSession();
            mediaSession = new MediaSessionCompat(this, "SoundShareBinauralSession");
            mediaSession.setFlags(
                    MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                            | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            );
            mediaSession.setCallback(new MediaSessionCompat.Callback() {
                @Override
                public void onPlay() {
                    dispatchPlayPause();
                }

                @Override
                public void onPause() {
                    dispatchPlayPause();
                }

                @Override
                public void onStop() {
                    dispatchStop();
                }
            });
            mediaSession.setActive(true);
        } catch (Exception e) {
            Log.w(TAG, "setupMediaSession failed: " + e.getMessage());
        }
    }

    private void releaseMediaSession() {
        if (mediaSession != null) {
            try {
                mediaSession.setActive(false);
                mediaSession.release();
            } catch (Exception ignored) {
            }
            mediaSession = null;
        }
    }

    private void updateMediaSessionState() {
        if (mediaSession == null) return;
        try {
            int state = sPlaying ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED;
            PlaybackStateCompat playbackState = new PlaybackStateCompat.Builder()
                    .setActions(
                            PlaybackStateCompat.ACTION_PLAY
                                    | PlaybackStateCompat.ACTION_PAUSE
                                    | PlaybackStateCompat.ACTION_PLAY_PAUSE
                                    | PlaybackStateCompat.ACTION_STOP
                    )
                    .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 0f,
                            SystemClock.elapsedRealtime())
                    .build();
            mediaSession.setPlaybackState(playbackState);
        } catch (Exception ignored) {
        }
    }

    private void updateMediaSessionMetadata() {
        if (mediaSession == null) return;
        try {
            MediaMetadataCompat.Builder builder = new MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, sTitle)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, sSubtitle);
            Bitmap art = sAlbumArt;
            if (art != null && !art.isRecycled()) {
                builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art);
                builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, art);
            }
            mediaSession.setMetadata(builder.build());
        } catch (Exception ignored) {
        }
    }

    @NonNull
    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(
                this,
                201,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        PendingIntent playPausePi = PendingIntent.getBroadcast(
                this,
                202,
                new Intent(BROADCAST_PLAY_PAUSE).setPackage(getPackageName()),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        PendingIntent stopPi = PendingIntent.getBroadcast(
                this,
                203,
                new Intent(BROADCAST_STOP).setPackage(getPackageName()),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        boolean playing = sPlaying;
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(sTitle)
                .setContentText(sSubtitle)
                .setSmallIcon(R.drawable.ic_nav_surround)
                .setContentIntent(contentPi)
                .setOngoing(playing)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(
                        playing ? R.drawable.ic_pause : R.drawable.ic_play,
                        playing ? "Pause" : "Play",
                        playPausePi
                )
                .addAction(R.drawable.ic_stop, "Stop", stopPi);

        Bitmap art = sAlbumArt;
        if (art != null && !art.isRecycled()) {
            builder.setLargeIcon(art);
        }

        if (mediaSession != null) {
            builder.setStyle(
                    new MediaStyle()
                            .setMediaSession(mediaSession.getSessionToken())
                            .setShowActionsInCompactView(0, 1)
                            .setShowCancelButton(true)
                            .setCancelButtonIntent(stopPi)
            );
        }

        return builder.build();
    }

    private void registerActionReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(BROADCAST_PLAY_PAUSE);
        filter.addAction(BROADCAST_STOP);
        try {
            ContextCompat.registerReceiver(this, actionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
            receiverRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "registerReceiver failed: " + e.getMessage());
        }
    }

    private void unregisterActionReceiver() {
        if (!receiverRegistered) return;
        receiverRegistered = false;
        try {
            unregisterReceiver(actionReceiver);
        } catch (Exception ignored) {
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "soundshare:binaural_wakelock");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Exception e) {
            Log.w(TAG, "wakeLock acquire failed: " + e.getMessage());
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    private void dispatchPlayPause() {
        MAIN.post(() -> {
            for (ActionListener l : ACTION_LISTENERS) {
                try {
                    l.onNotificationPlayPause();
                } catch (RuntimeException e) {
                    Log.w(TAG, "ActionListener.onNotificationPlayPause failed: " + e.getMessage());
                }
            }
        });
    }

    private void dispatchStop() {
        MAIN.post(() -> {
            if (ACTION_LISTENERS.isEmpty()) {
                shutdown();
                return;
            }
            for (ActionListener l : ACTION_LISTENERS) {
                try {
                    l.onNotificationStop();
                } catch (RuntimeException e) {
                    Log.w(TAG, "ActionListener.onNotificationStop failed: " + e.getMessage());
                }
            }
        });
    }
}
