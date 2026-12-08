package com.example.soundshare.surround;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.example.soundshare.R;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Foreground service (type mediaPlayback) owning the native surround engine (SPEC §14
 * "Lifecycle", §17.2): engine handle, PARTIAL_WAKE_LOCK (12 h), Wi-Fi locks, its own LAN
 * {@link ConnectivityManager.NetworkCallback}, the discovery MulticastLock and notification
 * 2010. Swiping {@link SurroundActivity} out of Recents never stops playback; only the explicit
 * Stop (activity or notification) destroys the engine.
 *
 * <p>Start/stop use the deferred-stop pattern of {@code AudioReceiveService}: a stop that
 * arrives while {@code startForegroundService} is in flight runs right after
 * {@code startForeground}.
 */
public class SurroundService extends Service {
    private static final String TAG = "SoundShare51";
    static final String CHANNEL_ID = "soundshare_surround";
    static final int NOTIFICATION_ID = 2010;

    public static final int MODE_PEER = 1;
    public static final int MODE_HOST = 2;

    static final String ACTION_START = "com.example.soundshare.surround.START";
    static final String ACTION_STOP = "com.example.soundshare.surround.STOP";
    static final String EXTRA_MODE = "mode";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_HOST_MODE = "host_mode";
    static final String EXTRA_HOST_FLAGS = "host_flags";

    // ---- E2 contract (SPEC §1.4): plain volatile flag, no I/O, never throws ----
    private static volatile boolean sActive = false;

    // ---- deferred start/stop state (guarded by LOCK) ----
    private static final Object LOCK = new Object();
    private static int sPendingStarts = 0;
    private static boolean sStopPending = false;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** True from {@link #start} until the engine is destroyed and the service has stopped. */
    public static boolean isActive() {
        return sActive;
    }

    /** UI listener; every method is called on the main thread. */
    public interface Listener {
        void onSurroundUpdate();

        /**
         * Peer mode: this phone was armed as the calibration microphone (SPEC §13). The listener
         * (a foreground activity) records and calls {@link #submitCalibration}.
         *
         * @return true if it started the capture
         */
        default boolean onCalibrationArm(int calId, long captureStartNs, int durationMs) {
            return false;
        }
    }

    /** Local binder (same process only). */
    public final class LocalBinder extends Binder {
        public SurroundService service() {
            return SurroundService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();

    // ---- engine state (main thread) ----
    private long handle = 0;
    private int mode = 0;
    private boolean foreground = false;
    private boolean destroying = false;
    private int lastStartId = 0;
    private int state = SurroundProtocol.STATE_IDLE;
    private int lastError = SurroundProtocol.OK;
    private String message = "";
    private int role = SurroundProtocol.ROLE_STANDBY;
    private int roleOffsetUs = 0;
    private String pairingCode = null;
    private String hostName = "";
    private int hostMode = SurroundProtocol.MODE_PCM24;
    private int hostFlags = 0;
    private final List<SurroundProtocol.DiscoveredHost> discovered = new ArrayList<>();
    private int[] rosterIds = new int[0];
    private int[] rosterRoles = new int[0];
    private String[] rosterNames = new String[0];
    /** Phase 2b capture source (MediaProjection) active; never true in this build. */
    private boolean captureActive = false;
    // ---- peer diagnostics ----
    private boolean audioError = false;
    private long streamingSinceMs = 0;
    // ---- host stream status (SPEC D7: the host plays nothing itself) ----
    private String sourceName = null;
    /** The last file opened successfully, so a Surround mode switch can reopen it. */
    private Uri sourceUri = null;
    private String sourceMessage = "";
    private boolean sourceFinished = false;
    private long streamStartMs = 0;
    // ---- calibration (SPEC §13) ----
    private int calId = 0;
    private int[] calRoles = new int[0];
    private final List<String> calLines = new ArrayList<>();
    private String calMessage = "";

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.WifiLock wifiLowLatencyLock;
    private WifiManager.MulticastLock multicastLock;
    private ConnectivityManager.NetworkCallback lanCallback;
    private final java.util.Set<Network> lanNetworks = new java.util.LinkedHashSet<>();
    private volatile Network lanNetwork;

    // ------------------------------------------------------------------ static control API

    /**
     * Starts the service (from a user tap; Android 12+ forbids background FGS starts).
     * Returns {@code ERR_LEGACY_ACTIVE} while a legacy capture/receive service runs (SPEC §1.3),
     * {@code ERR_NOT_AVAILABLE} without the native library, else OK.
     */
    public static int start(Context c, int mode, String name, int hostMode, int hostFlags) {
        if (c == null) return SurroundProtocol.ERR_INVALID_ARG;
        if (!NativeSurroundEngine.isAvailable()) return SurroundProtocol.ERR_NOT_AVAILABLE;
        if (legacyServiceRunning(c)) return SurroundProtocol.ERR_LEGACY_ACTIVE;
        synchronized (LOCK) {
            sPendingStarts++;
            sStopPending = false;
            sActive = true; // synchronously, before startForegroundService (E2 contract)
        }
        Intent i = new Intent(c, SurroundService.class).setAction(ACTION_START)
                .putExtra(EXTRA_MODE, mode).putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_HOST_MODE, hostMode).putExtra(EXTRA_HOST_FLAGS, hostFlags);
        try {
            ContextCompat.startForegroundService(c, i);
            return SurroundProtocol.OK;
        } catch (Exception e) {
            Log.e(TAG, "startForegroundService failed", e);
            synchronized (LOCK) {
                if (sPendingStarts > 0) sPendingStarts--;
                if (sPendingStarts == 0) {
                    sStopPending = false;
                    sActive = false;
                }
            }
            return SurroundProtocol.ERR_INTERNAL;
        }
    }

    /** Explicit Stop: destroys the engine and stops the service (deferred if a start is in flight). */
    public static void stop(Context c) {
        if (c == null) return;
        try {
            c.startService(new Intent(c, SurroundService.class).setAction(ACTION_STOP));
        } catch (Exception e) {
            Log.w(TAG, "stop intent failed: " + e.getMessage());
        }
    }

    /** True while AudioCaptureService (Stream, Duplex host) or AudioReceiveService runs (§1.3). */
    @SuppressWarnings("deprecation")
    static boolean legacyServiceRunning(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            for (ActivityManager.RunningServiceInfo s : am.getRunningServices(Integer.MAX_VALUE)) {
                String cls = s.service.getClassName();
                if ("com.example.soundshare.AudioCaptureService".equals(cls)
                        || "com.example.soundshare.AudioReceiveService".equals(cls)) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        registerLanCallback();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            // System restart of an old instance: nothing to serve, and not an fg-required start.
            boolean stopNow;
            synchronized (LOCK) { stopNow = sPendingStarts == 0 && !foreground; }
            if (stopNow) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        lastStartId = startId;
        if (ACTION_STOP.equals(intent.getAction())) {
            boolean defer;
            synchronized (LOCK) {
                defer = sPendingStarts > 0;
                if (defer) sStopPending = true;
            }
            if (!defer) shutdown();
            return START_NOT_STICKY;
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
            return START_NOT_STICKY;
        }
        if (handle == 0) {
            createEngine(intent.getIntExtra(EXTRA_MODE, MODE_PEER),
                    intent.getStringExtra(EXTRA_NAME),
                    intent.getIntExtra(EXTRA_HOST_MODE, SurroundProtocol.MODE_PCM24),
                    intent.getIntExtra(EXTRA_HOST_FLAGS, 0));
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiping the activity away must not stop playback (SPEC §17.2).
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        long h = handle;
        handle = 0;
        if (h != 0) NativeSurroundEngine.nativeDestroy(h); // bounded (joins ≤ 2 s)
        releaseMulticast();
        releaseLocks();
        unregisterLanCallback();
        synchronized (LOCK) {
            if (sPendingStarts == 0) sActive = false;
        }
        super.onDestroy();
    }

    private boolean goForeground() {
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
            return false;
        }
        foreground = true;
        acquireLocks();
        return true;
    }

    /** Destroys the engine off the main thread, then stops the service. */
    private void shutdown() {
        if (destroying) return;
        destroying = true;
        final long h = handle;
        final int stopId = lastStartId;
        handle = 0;
        releaseMulticast();
        new Thread(() -> {
            if (h != 0) NativeSurroundEngine.nativeDestroy(h);
            MAIN.post(() -> {
                destroying = false;
                state = SurroundProtocol.STATE_IDLE;
                lastError = SurroundProtocol.OK;
                message = "Stopped";
                // Back to a clean idle screen.
                role = SurroundProtocol.ROLE_STANDBY;
                roleOffsetUs = 0;
                pairingCode = null;
                discovered.clear();
                rosterIds = new int[0];
                rosterRoles = new int[0];
                rosterNames = new String[0];
                calLines.clear();
                calMessage = "";
                sourceName = null;
                sourceUri = null;
                sourceMessage = "";
                sourceFinished = false;
                streamStartMs = 0;
                notifyListeners();
                if (handle != 0) return; // a newer start already created a new engine
                try {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
                } catch (Exception ignored) {
                }
                foreground = false;
                // No-op if a newer start reached the service meanwhile.
                if (stopSelfResult(stopId)) {
                    // The session is over: the engine is destroyed (nativeDestroy returned) and
                    // the service is no longer started or foreground. Clear the E2 flag now:
                    // onDestroy() does not run while SurroundActivity is still bound, which
                    // used to leave isActive() true and the screen stuck on "Stop".
                    synchronized (LOCK) {
                        if (sPendingStarts == 0 && handle == 0) sActive = false;
                    }
                }
                notifyListeners();
            });
        }, "ss51-destroy").start();
    }

    /**
     * Stop from the bound UI (idempotent; safe while starting, connecting, discovering,
     * calibrating or already stopping). A stop during an in-flight start is deferred until
     * right after startForeground.
     */
    public void stopSession() {
        boolean defer;
        synchronized (LOCK) {
            defer = sPendingStarts > 0;
            if (defer) sStopPending = true;
        }
        if (!defer) shutdown();
        notifyListeners();
    }

    /** {@link SurroundUi} phase for the Start/Stop button. */
    public int sessionPhase() {
        return SurroundUi.phase(destroying, handle != 0, foreground, sActive);
    }

    // ------------------------------------------------------------------ engine

    private void createEngine(int m, String name, int hMode, int hFlags) {
        mode = m == MODE_HOST ? MODE_HOST : MODE_PEER;
        String n = name == null ? "" : name;
        if (n.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 32) n = n.substring(0, 16);
        NativeSurroundEngine.Callback cb = new EngineCallback();
        long h;
        sourceName = null;
        sourceUri = null;
        sourceMessage = "";
        sourceFinished = false;
        streamStartMs = 0;
        if (mode == MODE_HOST) {
            hostName = n;
            hostMode = hMode;
            hostFlags = hFlags;
            h = NativeSurroundEngine.nativeCreateHost(n, hMode, hFlags, cb);
        } else {
            boolean mic = getPackageManager().hasSystemFeature(
                    android.content.pm.PackageManager.FEATURE_MICROPHONE);
            h = NativeSurroundEngine.nativeCreatePeer(n, SurroundProtocol.peerCaps(mic), cb);
        }
        if (h <= 0) {
            setError((int) h);
            return;
        }
        handle = h;
        if (mode == MODE_HOST) {
            int rc = NativeSurroundEngine.nativeHostStart(handle, hostNetHandle());
            if (rc != SurroundProtocol.OK) setError(rc);
        } else {
            // Persisted per-device nudge and latency (SPEC §11.1).
            SurroundDeviceCache cache = SurroundDeviceCache.forContext(this);
            String key = SurroundDeviceCache.deviceKey(android.os.Build.MANUFACTURER,
                    android.os.Build.MODEL);
            NativeSurroundEngine.nativeSetOffsets(handle, cache.getNudgeUs(key),
                    cache.getDeviceLatencyUs(key));
        }
        notifyListeners();
    }

    private void setError(int code) {
        lastError = code;
        message = SurroundProtocol.errorMessage(code);
        notifyListeners();
    }

    /** Callbacks arrive on ss51-cb: copy and hand off to the main thread immediately. */
    private final class EngineCallback implements NativeSurroundEngine.Callback {
        @Override public void onStateChanged(int st, int error) {
            MAIN.post(() -> handleState(st, error));
        }
        @Override public void onDiscovered(String replyIp, String advertisedIp, int sessionId,
                                           boolean pairing, String name) {
            SurroundProtocol.DiscoveredHost d = SurroundProtocol.parseDiscovered(
                    replyIp, advertisedIp, sessionId, pairing, name);
            MAIN.post(() -> {
                for (int i = 0; i < discovered.size(); i++) {
                    SurroundProtocol.DiscoveredHost o = discovered.get(i);
                    if (o.replyIp.equals(d.replyIp) && o.sessionId == d.sessionId) {
                        discovered.set(i, d);
                        notifyListeners();
                        return;
                    }
                }
                discovered.add(d);
                notifyListeners();
            });
        }
        @Override public void onRoleChanged(int r, int offsetUs) {
            MAIN.post(() -> {
                role = r;
                hostOffsetChanged(offsetUs);
                notifyListeners();
            });
        }
        @Override public void onRoster(int[] peerIds, int[] roles, String[] names) {
            MAIN.post(() -> {
                rosterIds = peerIds == null ? new int[0] : peerIds;
                rosterRoles = roles == null ? new int[0] : roles;
                rosterNames = names == null ? new String[0] : names;
                notifyListeners();
            });
        }
        @Override public void onPairingCode(String code6) {
            // Shown in the UI only; never logged (SPEC §5.1).
            MAIN.post(() -> {
                pairingCode = code6;
                notifyListeners();
            });
        }
        @Override public void onPeerEvent(int peerId, int event, int r, String name) {
            MAIN.post(() -> {
                if (event == SurroundProtocol.PEER_AUTH_FAILED) {
                    message = "A speaker entered a wrong code.";
                } else if (event == SurroundProtocol.PEER_JOINED) {
                    message = (name == null || name.isEmpty() ? "A speaker" : name) + " joined.";
                } else if (event == SurroundProtocol.PEER_LEFT) {
                    message = (name == null || name.isEmpty() ? "A speaker" : name) + " left.";
                }
                notifyListeners();
            });
        }
        @Override public void onCalibrationArm(int id, long captureStartMonoNs, int durationMs,
                                               int[] roles, long[] chirpMonoNs) {
            int[] r = roles == null ? new int[0] : roles.clone();
            MAIN.post(() -> handleCalArm(id, captureStartMonoNs, durationMs, r));
        }
        @Override public void onCalibrationResult(int id, int offsetUs, int status) {
            MAIN.post(() -> handleCalResult(id, offsetUs, status));
        }
    }

    private void handleCalArm(int id, long captureStartNs, int durationMs, int[] roles) {
        calId = id;
        calRoles = roles;
        calLines.clear();
        if (mode == MODE_HOST) {
            calMessage = "Calibrating " + roles.length + " speakers…";
        } else {
            boolean started = false;
            for (Listener l : listeners) {
                try {
                    started |= l.onCalibrationArm(id, captureStartNs, durationMs);
                } catch (RuntimeException e) {
                    Log.w(TAG, "calibration listener failed: " + e.getMessage());
                }
            }
            if (!started) {
                // No foreground activity (mic is while-in-use only): report a mic error now so
                // the host does not wait for its timeout.
                submitCalibration(id, new short[0], 0);
                calMessage = "Calibration needs this screen open.";
            } else {
                calMessage = SurroundCalibration.progress(System.nanoTime(), captureStartNs, durationMs);
            }
        }
        notifyListeners();
    }

    /**
     * Host-driven role offset (ROLE_ASSIGN / CAL_RESULT status 0): native already reduced the
     * nudge (D23); mirror it in the persisted nudge (SPEC §16.10).
     */
    private void hostOffsetChanged(int offsetUs) {
        roleOffsetUs = offsetUs;
        if (mode != MODE_PEER) return;
        SurroundDeviceCache.forContext(this).reduceNudgeFor(
                SurroundDeviceCache.deviceKey(android.os.Build.MANUFACTURER, android.os.Build.MODEL),
                offsetUs);
    }

    private void autoRequestRole() {
        if (handle == 0 || mode != MODE_PEER || state != SurroundProtocol.STATE_CONNECTED
                && state != SurroundProtocol.STATE_STREAMING) {
            return;
        }
        if (role != SurroundProtocol.ROLE_STANDBY) return;
        int preferred = SurroundDeviceCache.forContext(this).getPreferredRole();
        int rc = NativeSurroundEngine.nativeRequestRole(handle, preferred);
        message = rc == SurroundProtocol.OK
                ? "Requesting role " + (preferred == SurroundProtocol.ROLE_ANY ? "(any free)"
                : SurroundProtocol.roleName(preferred)) + "…"
                : SurroundProtocol.errorMessage(rc);
        notifyListeners();
    }

    private boolean anyRoleHeld() {
        for (int r : rosterRoles) {
            if (r != SurroundProtocol.ROLE_STANDBY) return true;
        }
        return false;
    }

    /** Peer: plain-language status line and compact diagnostics for the screen. */
    public String peerDiagnosis(long[] telemetry) {
        long since = streamingSinceMs == 0 ? 0
                : android.os.SystemClock.elapsedRealtime() - streamingSinceMs;
        return SurroundUi.peerDiagnosis(telemetry, audioError, since);
    }

    private void handleCalResult(int id, int offsetUs, int status) {
        if (mode == MODE_HOST) {
            if (status >= SurroundProtocol.CAL_STATUS_ABORT_BASE) {
                calLines.clear();
                calMessage = "Calibration " + SurroundProtocol.calibrationStatus(status);
            } else {
                int idx = calLines.size();
                int role = idx < calRoles.length ? calRoles[idx] : -1;
                calLines.add(SurroundCalibration.slotResult(role, offsetUs, status));
                calMessage = calLines.size() >= calRoles.length ? "Calibration done" : calMessage;
            }
        } else {
            if (status == 0) hostOffsetChanged(offsetUs);
            if (status >= SurroundProtocol.CAL_STATUS_ABORT_BASE) {
                // Say WHY (busy has several causes; the wire only carries the reason code).
                calMessage = SurroundUi.calibrationAbortReason(
                        status - SurroundProtocol.CAL_STATUS_ABORT_BASE,
                        state == SurroundProtocol.STATE_STREAMING
                                || state == SurroundProtocol.STATE_CALIBRATING,
                        anyRoleHeld(), role != SurroundProtocol.ROLE_STANDBY);
            } else {
                calMessage = status == 0
                        ? "Calibrated: this speaker plays " + SurroundProtocol.formatOffsetMs(offsetUs) + " later"
                        : "Calibration " + SurroundProtocol.calibrationStatus(status);
            }
        }
        message = calMessage;
        notifyListeners();
    }

    private void handleState(int st, int error) {
        int prev = state;
        state = st;
        lastError = error;
        if (mode == MODE_HOST) {
            boolean wasStreaming = prev == SurroundProtocol.STATE_HOST_STREAMING
                    || prev == SurroundProtocol.STATE_HOST_CALIBRATING;
            if (st == SurroundProtocol.STATE_HOST_STREAMING && !wasStreaming) {
                streamStartMs = android.os.SystemClock.elapsedRealtime();
                sourceFinished = false;
            } else if (st == SurroundProtocol.STATE_HOST_LISTENING && wasStreaming) {
                sourceFinished = error == SurroundProtocol.OK;
                if (error != SurroundProtocol.OK && error != SurroundProtocol.ERR_AUDIO_DEVICE) {
                    sourceMessage = SurroundUi.sourceErrorMessage(error, sourceName);
                }
            }
            message = SurroundProtocol.hostStateMessage(st, error);
            if (st == SurroundProtocol.STATE_HOST_LISTENING
                    && error == SurroundProtocol.ERR_AUDIO_DEVICE) {
                // Clock-fault stop (SPEC §16.8, §17.2, D18): native already sent STREAM_STOP and
                // keeps the session. Stop the capture source (Phase 2b: AudioRecord +
                // MediaProjection; not present in this build), keep the FGS, no auto-restart.
                captureActive = false;
                updateNotification();
            }
        } else {
            message = error == SurroundProtocol.OK ? SurroundProtocol.stateName(st)
                    : SurroundProtocol.errorMessage(error);
            if (error == SurroundProtocol.ERR_AUDIO_DEVICE) audioError = true;
            if (st == SurroundProtocol.STATE_STREAMING && prev != SurroundProtocol.STATE_STREAMING) {
                streamingSinceMs = android.os.SystemClock.elapsedRealtime();
            } else if (st != SurroundProtocol.STATE_STREAMING && st != SurroundProtocol.STATE_CALIBRATING) {
                streamingSinceMs = 0;
            }
            boolean wasSession = prev == SurroundProtocol.STATE_CONNECTED
                    || prev == SurroundProtocol.STATE_STREAMING || prev == SurroundProtocol.STATE_CALIBRATING;
            if (st == SurroundProtocol.STATE_CONNECTED && !wasSession) {
                // A speaker without a role receives nothing (SPEC §8): request the preferred
                // role (default: any free) after every connect and reconnect.
                audioError = false;
                MAIN.postDelayed(this::autoRequestRole, 300);
            }
            if (st != SurroundProtocol.STATE_DISCOVERING) releaseMulticast();
            if (prev == SurroundProtocol.STATE_DISCOVERING && st == SurroundProtocol.STATE_IDLE
                    && discovered.isEmpty()) {
                message = "No hosts found. Check that both phones are on the same Wi-Fi or "
                        + "hotspot, or type the host's IP address.";
            }
            if (st == SurroundProtocol.STATE_DISCONNECTED || st == SurroundProtocol.STATE_IDLE) {
                role = SurroundProtocol.ROLE_STANDBY;
            }
        }
        updateNotification();
        notifyListeners();
    }

    // ------------------------------------------------------------------ commands (main thread)

    public int startDiscovery(int timeoutMs) {
        if (handle == 0 || mode != MODE_PEER) return SurroundProtocol.ERR_INVALID_STATE;
        discovered.clear();
        acquireMulticast();
        Network n = lanNetwork;
        int rc = NativeSurroundEngine.nativeStartDiscovery(handle, n != null ? n.getNetworkHandle() : 0,
                timeoutMs);
        if (rc != SurroundProtocol.OK) {
            releaseMulticast();
        } else {
            MAIN.postDelayed(this::releaseMulticast, timeoutMs + 500L);
        }
        notifyListeners();
        return rc;
    }

    public int connect(String ip, String code6) {
        if (handle == 0 || mode != MODE_PEER) return SurroundProtocol.ERR_INVALID_STATE;
        if (!SurroundProtocol.isValidIpv4(ip) || !SurroundProtocol.isValidCode6(code6)) {
            return SurroundProtocol.ERR_INVALID_ARG;
        }
        releaseMulticast();
        NativeSurroundEngine.nativeStopDiscovery(handle);
        long net = netHandleFor(ip.trim());
        int rc = NativeSurroundEngine.nativeConnect(handle, ip.trim(), code6, net);
        if (rc != SurroundProtocol.OK) setError(rc);
        return rc;
    }

    public int disconnect() {
        if (handle == 0 || mode != MODE_PEER) return SurroundProtocol.ERR_INVALID_STATE;
        final long h = handle;
        new Thread(() -> NativeSurroundEngine.nativeDisconnect(h), "ss51-disconnect").start();
        return SurroundProtocol.OK;
    }

    public int requestRole(int r) {
        if (handle == 0 || mode != MODE_PEER) return SurroundProtocol.ERR_INVALID_STATE;
        int rc = NativeSurroundEngine.nativeRequestRole(handle, r);
        if (rc != SurroundProtocol.OK) setError(rc);
        return rc;
    }

    public int setOffsets(int nudgeUs, int deviceLatencyUs) {
        if (handle == 0 || mode != MODE_PEER) return SurroundProtocol.ERR_INVALID_STATE;
        return NativeSurroundEngine.nativeSetOffsets(handle, nudgeUs, deviceLatencyUs);
    }

    public int getTelemetry(long[] out16) {
        if (handle == 0 || out16 == null || out16.length != SurroundProtocol.TELEMETRY_SLOTS) {
            return SurroundProtocol.ERR_INVALID_STATE;
        }
        return NativeSurroundEngine.nativeGetTelemetry(handle, out16);
    }

    /** Opens a lossless 5.1 (or stereo) file and starts a new epoch from it. */
    public int hostSetSourceFile(Uri uri) {
        return hostSetSourceFile(uri, null, false);
    }

    /**
     * Opens the picked file and hands its fd to native (which takes ownership, SPEC §16.2). The
     * native open probes the file, so it runs off the main thread; the outcome is shown in the
     * host stream panel (never just a transient line). Returns OK when the open was started.
     */
    public int hostSetSourceFile(Uri uri, String displayName) {
        return hostSetSourceFile(uri, displayName, false);
    }

    /**
     * As {@link #hostSetSourceFile(Uri, String)}; {@code atmos} selects Dolby Atmos mode (object
     * rendering for Atmos tracks) instead of 5.1 mode (their 5.1 core mix).
     */
    public int hostSetSourceFile(Uri uri, String displayName, boolean atmos) {
        if (handle == 0 || mode != MODE_HOST || uri == null) return SurroundProtocol.ERR_INVALID_STATE;
        final long h = handle;
        final String name = displayName;
        sourceMessage = "Opening \"" + (name == null ? "file" : name) + "\"…";
        notifyListeners();
        new Thread(() -> {
            int rc;
            try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
                if (pfd == null) {
                    rc = SurroundProtocol.ERR_IO;
                } else {
                    int fd = pfd.detachFd(); // native takes ownership (SPEC §16.2)
                    rc = NativeSurroundEngine.nativeHostSetSourceFile(h, fd, atmos);
                }
            } catch (Exception e) {
                rc = SurroundProtocol.ERR_IO;
            }
            final int result = rc;
            MAIN.post(() -> {
                if (result == SurroundProtocol.OK) {
                    sourceUri = uri;
                    sourceName = name;
                    sourceFinished = false;
                    sourceMessage = "";
                } else {
                    sourceMessage = SurroundUi.sourceErrorMessage(result, name);
                }
                notifyListeners();
            });
        }, "ss51-open").start();
        return SurroundProtocol.OK;
    }

    /**
     * Reopens the current file in the given Surround mode (the track restarts). Skipped for
     * files the mode can't affect (FLAC, WAV): returns OK without doing anything.
     */
    public int hostReopenSource(boolean atmos) {
        if (sourceUri == null || !SurroundUi.surroundModeAffects(sourceName)) {
            return SurroundProtocol.OK;
        }
        return hostSetSourceFile(sourceUri, sourceName, atmos);
    }

    /** Shows a message in the host stream panel (e.g. a file refused before reaching native). */
    public void setSourceMessage(String m) {
        sourceMessage = m == null ? "" : m;
        notifyListeners();
    }

    /** The host stream panel text (SPEC D7: explicit that this phone plays nothing). */
    public String hostStreamInfo() {
        long elapsed = streamStartMs == 0 ? 0
                : android.os.SystemClock.elapsedRealtime() - streamStartMs;
        String info = SurroundUi.hostStreamInfo(state, sourceName, sourceFinished, elapsed,
                rosterRoles, rosterNames);
        long[] t = new long[SurroundProtocol.TELEMETRY_SLOTS];
        if (handle != 0 && NativeSurroundEngine.nativeGetTelemetry(handle, t) == SurroundProtocol.OK) {
            boolean streaming = state == SurroundProtocol.STATE_HOST_STREAMING
                    || state == SurroundProtocol.STATE_HOST_CALIBRATING;
            int held = 0;
            for (int r : rosterRoles) {
                if (r != SurroundProtocol.ROLE_STANDBY) held++;
            }
            if (streaming && held > 0) {
                info += "\nSpeakers report " + t[SurroundProtocol.T_PKTS] + " packets received (lost "
                        + t[SurroundProtocol.T_LOST] + ", late " + t[SurroundProtocol.T_LATE] + ").";
            }
            String warn = SurroundUi.hostDeliveryWarning(streaming, elapsed, held, t[SurroundProtocol.T_PKTS]);
            if (!warn.isEmpty()) info += "\n" + warn;
        }
        return sourceMessage.isEmpty() ? info : sourceMessage + "\n" + info;
    }

    /** "Start" while hosting: re-arms after a clock-fault stop (SPEC §16.8). */
    /** Pauses or resumes the current file (speakers stay connected and in sync). */
    public int hostSetPaused(boolean paused) {
        if (handle == 0 || mode != MODE_HOST) return SurroundProtocol.ERR_INVALID_STATE;
        int rc = NativeSurroundEngine.nativeHostSetPaused(handle, paused);
        notifyListeners();
        return rc;
    }

    /** [paused 0/1, position ms, duration ms (0 = unknown)] of the current file, or null. */
    public long[] hostPlayback() {
        if (handle == 0 || mode != MODE_HOST) return null;
        long[] out = new long[3];
        return NativeSurroundEngine.nativeHostGetPlayback(handle, out) == SurroundProtocol.OK ? out : null;
    }

    /** Plays the current file again from the start. */
    public int hostRestartSource(boolean atmos) {
        if (sourceUri == null) return SurroundProtocol.ERR_INVALID_STATE;
        return hostSetSourceFile(sourceUri, sourceName, atmos);
    }

    public int hostRestart() {
        if (handle == 0 || mode != MODE_HOST) return SurroundProtocol.ERR_INVALID_STATE;
        return NativeSurroundEngine.nativeHostStart(handle, hostNetHandle());
    }

    public int hostRotateCode() {
        if (handle == 0 || mode != MODE_HOST) return SurroundProtocol.ERR_INVALID_STATE;
        return NativeSurroundEngine.nativeHostRotateCode(handle);
    }

    public int hostKick(int peerId) {
        if (handle == 0 || mode != MODE_HOST) return SurroundProtocol.ERR_INVALID_STATE;
        return NativeSurroundEngine.nativeHostKick(handle, peerId);
    }

    /** Peer: asks the host to calibrate with this phone's microphone (CAL_REQUEST). */
    public int requestCalibration() {
        if (handle == 0 || mode != MODE_PEER) return SurroundProtocol.ERR_INVALID_STATE;
        int rc = NativeSurroundEngine.nativeRequestCalibration(handle);
        if (rc != SurroundProtocol.OK) setError(rc);
        else {
            calMessage = "Calibration requested…";
            notifyListeners();
        }
        return rc;
    }

    /**
     * Peer: hands the one capture to native (analysis runs on a native thread, CAL_REPORT
     * follows). {@code firstSampleNs == 0} reports a microphone failure (CAL_ABORT).
     * Callable from any thread.
     */
    public int submitCalibration(int id, short[] pcm, long firstSampleNs) {
        long h = handle;
        if (h == 0) return SurroundProtocol.ERR_INVALID_STATE;
        int rc = NativeSurroundEngine.nativeSubmitCalibrationCapture(h, id, pcm, firstSampleNs);
        MAIN.post(() -> {
            calMessage = rc == SurroundProtocol.OK ? "Calibration: analysing…"
                    : "Calibration failed: microphone capture unusable";
            notifyListeners();
        });
        return rc;
    }

    /** Host: calibrates with {@code peerId}'s microphone. */
    public int hostStartCalibration(int peerId) {
        if (handle == 0 || mode != MODE_HOST) return SurroundProtocol.ERR_INVALID_STATE;
        int rc = NativeSurroundEngine.nativeHostStartCalibration(handle, peerId);
        if (rc != SurroundProtocol.OK) {
            lastError = rc;
            calMessage = SurroundUi.hostCalibrationRefusal(rc,
                    state == SurroundProtocol.STATE_HOST_STREAMING
                            || state == SurroundProtocol.STATE_HOST_CALIBRATING,
                    anyRoleHeld(), state == SurroundProtocol.STATE_HOST_CALIBRATING);
            message = calMessage;
            notifyListeners();
        }
        return rc;
    }

    public String calibrationMessage() { return calMessage; }
    public List<String> calibrationLines() { return new ArrayList<>(calLines); }
    public int calibrationId() { return calId; }

    // ---- read-only state for the UI ----
    public boolean hasEngine() { return handle != 0; }
    public int mode() { return mode; }
    public int state() { return state; }
    public int lastError() { return lastError; }
    public String message() { return message; }
    public int role() { return role; }
    public int roleOffsetUs() { return roleOffsetUs; }
    public String pairingCode() { return pairingCode; }
    public String hostName() { return hostName; }
    public int hostMode() { return hostMode; }
    public int hostFlags() { return hostFlags; }
    public boolean captureActive() { return captureActive; }
    public List<SurroundProtocol.DiscoveredHost> discovered() { return new ArrayList<>(discovered); }
    public int[] rosterIds() { return rosterIds.clone(); }
    public int[] rosterRoles() { return rosterRoles.clone(); }
    public String[] rosterNames() { return rosterNames.clone(); }

    public void addListener(Listener l) { if (l != null) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    private void notifyListeners() {
        for (Listener l : listeners) {
            try {
                l.onSurroundUpdate();
            } catch (RuntimeException e) {
                Log.w(TAG, "listener failed: " + e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------ network (SPEC §3, §16.2)

    /** Same request as MainActivity.registerLanNetworkCallback: Wi-Fi | Ethernet, no INTERNET. */
    private void registerLanCallback() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null || lanCallback != null) return;
        NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(@NonNull Network n) {
                synchronized (lanNetworks) {
                    lanNetworks.add(n);
                    lanNetwork = n;
                }
            }
            @Override public void onLost(@NonNull Network n) {
                synchronized (lanNetworks) {
                    lanNetworks.remove(n);
                    if (n.equals(lanNetwork)) {
                        java.util.Iterator<Network> it = lanNetworks.iterator();
                        lanNetwork = it.hasNext() ? it.next() : null;
                    }
                }
            }
        };
        try {
            cm.registerNetworkCallback(req, cb);
            lanCallback = cb;
        } catch (Exception e) {
            Log.w(TAG, "registerNetworkCallback failed: " + e.getMessage());
        }
    }

    private void unregisterLanCallback() {
        ConnectivityManager.NetworkCallback cb = lanCallback;
        lanCallback = null;
        if (cb == null) return;
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm != null) cm.unregisterNetworkCallback(cb);
        } catch (Exception ignored) {
        }
        synchronized (lanNetworks) {
            lanNetworks.clear();
            lanNetwork = null;
        }
    }

    private String lanInterfaceName() {
        Network lan = lanNetwork;
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (lan == null || cm == null) return null;
        LinkProperties lp = cm.getLinkProperties(lan);
        return lp != null ? lp.getInterfaceName() : null;
    }

    /** LAN handle, or 0 when {@code targetIp} is on another local interface's subnet (hotspot). */
    long netHandleFor(String targetIp) {
        Network lan = lanNetwork;
        if (lan == null) return 0;
        try {
            InetAddress target = InetAddress.getByName(targetIp);
            if (!(target instanceof Inet4Address)) return lan.getNetworkHandle();
            String lanIface = lanInterfaceName();
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (!(ia.getAddress() instanceof Inet4Address)) continue;
                    if (sameSubnet(ia.getAddress(), target, ia.getNetworkPrefixLength())) {
                        boolean other = lanIface != null && !lanIface.equals(ni.getName());
                        return other ? 0 : lan.getNetworkHandle();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return lan.getNetworkHandle();
    }

    /**
     * Host sockets bind to 0.0.0.0 (SPEC §3). They are bound to the LAN network unless this
     * device also serves a hotspot (another private IPv4 interface), whose clients are only
     * reachable unbound.
     */
    long hostNetHandle() {
        Network lan = lanNetwork;
        if (lan == null) return 0;
        try {
            String lanIface = lanInterfaceName();
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.getName().equals(lanIface)) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (a instanceof Inet4Address
                            && SurroundProtocol.isAllowedSurroundIp(a.getHostAddress())) {
                        return 0;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return lan.getNetworkHandle();
    }

    private static boolean sameSubnet(InetAddress a, InetAddress b, int prefix) {
        if (prefix <= 0 || prefix > 32) return false;
        byte[] x = a.getAddress(), y = b.getAddress();
        int ax = ((x[0] & 255) << 24) | ((x[1] & 255) << 16) | ((x[2] & 255) << 8) | (x[3] & 255);
        int bx = ((y[0] & 255) << 24) | ((y[1] & 255) << 16) | ((y[2] & 255) << 8) | (y[3] & 255);
        int mask = prefix == 32 ? -1 : ~((1 << (32 - prefix)) - 1);
        return (ax & mask) == (bx & mask);
    }

    // ------------------------------------------------------------------ locks

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "soundshare:surround_wakelock");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Exception e) {
            Log.w(TAG, "wake lock failed: " + e.getMessage());
        }
        WifiManager wm = wifi();
        if (wm == null) return;
        try {
            if (wifiLock == null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "soundshare:surround_wifilock");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Exception e) {
            Log.w(TAG, "wifi lock failed: " + e.getMessage());
        }
        try {
            if (wifiLowLatencyLock == null) {
                wifiLowLatencyLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                        "soundshare:surround_wifilock_ll");
                wifiLowLatencyLock.setReferenceCounted(false);
                wifiLowLatencyLock.acquire();
            }
        } catch (Exception e) {
            Log.w(TAG, "wifi low-latency lock failed: " + e.getMessage());
        }
    }

    private void releaseLocks() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
        wakeLock = null;
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) {}
        wifiLock = null;
        try {
            if (wifiLowLatencyLock != null && wifiLowLatencyLock.isHeld()) wifiLowLatencyLock.release();
        } catch (Exception ignored) {}
        wifiLowLatencyLock = null;
    }

    private WifiManager wifi() {
        try {
            return (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        } catch (Exception e) {
            return null;
        }
    }

    /** Held only while scanning (SPEC §4), non-reference-counted. */
    private void acquireMulticast() {
        WifiManager wm = wifi();
        if (wm == null) return;
        try {
            if (multicastLock == null) {
                multicastLock = wm.createMulticastLock("soundshare:surround_discovery");
                multicastLock.setReferenceCounted(false);
            }
            multicastLock.acquire();
        } catch (Exception e) {
            Log.w(TAG, "multicast lock failed: " + e.getMessage());
        }
    }

    private void releaseMulticast() {
        try {
            if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ notification 2010

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "5.1 Surround",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Keeps 5.1 surround playback running in the background");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, SurroundActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 10, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopPi = PendingIntent.getService(this, 11,
                new Intent(this, SurroundService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String title = mode == MODE_HOST ? "5.1 Surround host" : "5.1 Surround speaker";
        String text = message == null || message.isEmpty() ? SurroundProtocol.stateName(state) : message;
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_notification)
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(openPi)
                .addAction(R.drawable.ic_stop, "Stop", stopPi)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build();
    }

    private void updateNotification() {
        if (!foreground) return;
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification());
        } catch (Exception ignored) {
        }
    }
}
