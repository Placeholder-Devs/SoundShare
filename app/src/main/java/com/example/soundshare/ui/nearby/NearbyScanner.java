package com.example.soundshare.ui.nearby;

import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The merged Nearby scan for Home (UI_BRIEF §2.1, UI_STATE_MAP G1/G2). Read-only: it only sends the two discovery
 * probes from ephemeral sockets and collects <b>every</b> reply for {@link #SCAN_MS}. It opens no session, starts no
 * service, and never marks a mode active, so it can't block or disturb another mode.
 *
 * Timing follows the existing probes: Party/Direct 4 rounds 700 ms apart (as {@code scanForHost}), Surround 3 rounds
 * 300 ms apart (SURROUND_SPEC §4), all within one 3 s window.
 */
public final class NearbyScanner {
    private static final String TAG = "SoundShareNearby";
    public static final long SCAN_MS = 3000;

    public interface Listener {
        /** Main thread. Called with the growing list as replies arrive, then once more with done = true. */
        void onNearby(@NonNull List<NearbyProtocol.Host> hosts, boolean done);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Thread thread;

    /**
     * @param lanTargets   broadcast addresses reachable through {@code lanNetwork} (255.255.255.255 plus the LAN subnet)
     * @param otherTargets other up IPv4 subnets (e.g. this phone's hotspot), sent from an unbound socket
     * @param lanNetwork   the Wi-Fi/Ethernet network to bind the primary socket to, or null
     * @param ownAddresses this phone's IPv4 addresses: its own replies are dropped
     */
    public void scan(@NonNull List<InetAddress> lanTargets, @NonNull List<InetAddress> otherTargets,
                     @Nullable Network lanNetwork, @NonNull Set<String> ownAddresses,
                     @NonNull Listener listener) {
        cancel();
        Thread t = new Thread(() -> run(lanTargets, otherTargets, lanNetwork, ownAddresses, listener),
                "NearbyScanner");
        thread = t;
        t.start();
    }

    public boolean isScanning() {
        Thread t = thread;
        return t != null && t.isAlive();
    }

    public void cancel() {
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private void run(List<InetAddress> lanTargets, List<InetAddress> otherTargets, Network lanNetwork,
                     Set<String> own, Listener listener) {
        final Thread self = Thread.currentThread();
        final Map<String, NearbyProtocol.Host> found = new LinkedHashMap<>();
        final List<DatagramSocket> socks = new ArrayList<>();
        try {
            byte[] legacy = NearbyProtocol.legacyProbeBytes();
            byte[] surround = NearbyProtocol.surroundProbeBytes();

            DatagramSocket primary = new DatagramSocket();
            socks.add(primary);
            primary.setBroadcast(true);
            if (lanNetwork != null) {
                try {
                    lanNetwork.bindSocket(primary);
                } catch (Exception e) {
                    Log.d(TAG, "bind to LAN failed: " + e.getMessage());
                }
            }
            DatagramSocket secondary = null;
            List<InetAddress> primaryTargets = new ArrayList<>(lanTargets);
            if (lanNetwork != null && !otherTargets.isEmpty()) {
                secondary = new DatagramSocket();
                socks.add(secondary);
                secondary.setBroadcast(true);
            } else {
                primaryTargets.addAll(otherTargets);
            }
            for (DatagramSocket s : socks) s.setSoTimeout(60);

            byte[] buf = new byte[256];
            long start = SystemClock.elapsedRealtime();
            int legacyRounds = 0;
            int surroundRounds = 0;
            while (thread == self && SystemClock.elapsedRealtime() - start < SCAN_MS) {
                long now = SystemClock.elapsedRealtime() - start;
                if (legacyRounds < 4 && now >= legacyRounds * 700L) {
                    send(primary, legacy, primaryTargets, NearbyProtocol.LEGACY_PORT);
                    if (secondary != null) send(secondary, legacy, otherTargets, NearbyProtocol.LEGACY_PORT);
                    legacyRounds++;
                }
                if (surroundRounds < 3 && now >= surroundRounds * 300L) {
                    send(primary, surround, primaryTargets, NearbyProtocol.SURROUND_PORT);
                    if (secondary != null) send(secondary, surround, otherTargets, NearbyProtocol.SURROUND_PORT);
                    surroundRounds++;
                }
                boolean changed = false;
                for (DatagramSocket s : socks) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        s.receive(p);
                    } catch (SocketTimeoutException timeout) {
                        continue;
                    }
                    InetAddress src = p.getAddress();
                    if (src == null) continue;
                    String ip = src.getHostAddress();
                    if (ip == null || own.contains(ip)) continue;
                    String text = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                    NearbyProtocol.Host h = p.getPort() == NearbyProtocol.SURROUND_PORT
                            ? NearbyProtocol.parseSurroundReply(text, ip)
                            : NearbyProtocol.parseLegacyReply(text, ip);
                    if (h == null) h = NearbyProtocol.parseLegacyReply(text, ip);
                    if (h == null) h = NearbyProtocol.parseSurroundReply(text, ip);
                    if (h == null) continue;
                    NearbyProtocol.Host prev = found.put(h.key(), h);
                    if (!h.equals(prev)) changed = true;
                }
                if (changed) post(listener, found, false, self);
            }
        } catch (Exception e) {
            Log.w(TAG, "scan failed: " + e);
        } finally {
            for (DatagramSocket s : socks) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
            post(listener, found, true, self);
            if (thread == self) thread = null;
        }
    }

    private void post(Listener l, Map<String, NearbyProtocol.Host> found, boolean done, Thread self) {
        final List<NearbyProtocol.Host> copy = new ArrayList<>(found.values());
        main.post(() -> {
            // A newer scan superseded this one: its results win.
            Thread cur = thread;
            if (cur != null && cur != self) return;
            l.onNearby(copy, done);
        });
    }

    private static void send(DatagramSocket s, byte[] data, List<InetAddress> targets, int port) {
        for (InetAddress t : targets) {
            try {
                s.send(new DatagramPacket(data, data.length, t, port));
            } catch (Exception e) {
                Log.d(TAG, "send failed: " + e.getMessage());
            }
        }
    }
}
