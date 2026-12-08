package com.example.soundshare.fileshare;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.example.soundshare.FileQueueItem;
import com.example.soundshare.FileShareFragment;
import com.example.soundshare.FileShareNotificationHelper;
import com.example.soundshare.LyricsHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * File Share on the Rust sync engine (FILESHARE_SYNC_SPEC Phase 4): "party mode". Every phone
 * in the session plays the whole stereo track on one host timeline; the engine keeps them within
 * a sample or two (Kalman clock + drift PLL + AAudio timestamps) with no speed nudging.
 *
 * <p>The engine owns the queue, the files and the timeline; this class mirrors them into the
 * existing {@link FileShareFragment} UI, the lyrics view and the media notification. Main thread
 * only, except where noted.
 */
public final class FileShareController implements NativeFileShareEngine.Callback {
    private static final String TAG = "FileShare2";

    /** What the controller needs from MainActivity. */
    public interface Ui {
        @Nullable FileShareFragment fileShareFragment();

        @Nullable FileShareNotificationHelper fileShareNotifications();

        String deviceIp();

        /** The session ended on its own (host gone, wrong code): tidy up the mode. */
        void onFileShareSessionEnded();
    }

    private final Context app;
    private final Ui ui;
    private final boolean host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File cacheDir;

    private long handle;
    private boolean ended;
    private final List<FileQueueItem> queue = new ArrayList<>();
    /** Tracks this phone added: id → the picked Uri (for saving and metadata). */
    private final Map<String, Uri> ownUris = new HashMap<>();
    private String currentTrack = "";
    private int playState = NativeFileShareEngine.PLAY_STOPPED;
    private String code = "";
    private String hostName = "";
    private String sessionHostIp = "";
    private boolean lastClockLocked = false;
    private int lastTotalPhones = 1;
    private Bitmap art;
    private int artRequest;
    private long lastNotifMs;
    private long lastFreeMs;
    private boolean transferShown;
    private final long[] status = new long[12];

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (handle <= 0 || ended) return;
            onTick();
            main.postDelayed(this, 50);
        }
    };

    public FileShareController(Context context, Ui ui, boolean host) {
        this.app = context.getApplicationContext();
        this.ui = ui;
        this.host = host;
        this.cacheDir = new File(app.getCacheDir(), "fileshare2");
    }

    public boolean isHost() {
        return host;
    }

    /** Starts hosting, or joins {@code hostIp} with {@code code6}. False on immediate failure. */
    public boolean start(@Nullable String hostIp, @Nullable String code6) {
        if (!NativeFileShareEngine.isAvailable()) {
            toast("File Share engine missing from this build");
            return false;
        }
        clearCache();
        //noinspection ResultOfMethodCallIgnored
        cacheDir.mkdirs();
        handle = NativeFileShareEngine.nativeFsCreate(host, deviceName(), cacheDir.getAbsolutePath(),
                this);
        if (handle <= 0) {
            toast("File Share could not start (" + handle + ")");
            handle = 0;
            return false;
        }
        NativeFileShareEngine.nativeFsSetFreeBytes(handle, cacheDir.getUsableSpace());
        int rc;
        if (host) {
            rc = NativeFileShareEngine.nativeFsHostStart(handle, 0);
        } else {
            rc = NativeFileShareEngine.nativeFsConnect(handle, hostIp, code6, lanHandleFor(hostIp));
        }
        if (rc != 0) {
            toast(FsProtocol.errorText(rc));
            stop();
            return false;
        }
        sessionHostIp = host ? ui.deviceIp() : (hostIp != null ? hostIp.trim() : "");
        lastClockLocked = false;
        lastTotalPhones = 1;
        FileShareFragment f = fragment();
        if (f != null) {
            f.setSessionInfo(host, sessionHostIp);
        }
        main.post(tick);
        return true;
    }

    /** Ends the session and frees everything (idempotent). */
    public void stop() {
        ended = true;
        main.removeCallbacks(tick);
        long h = handle;
        handle = 0;
        if (h > 0) {
            // Joins native threads (≤ ~2 s): keep it off the main thread.
            new Thread(() -> {
                NativeFileShareEngine.nativeFsDestroy(h);
                clearCache();
            }, "FileShare2Stop").start();
        }
        queue.clear();
        ownUris.clear();
        currentTrack = "";
        artRequest++;
        FileShareNotificationHelper n = ui.fileShareNotifications();
        if (n != null) n.clearNotification();
    }

    private void clearCache() {
        File[] files = cacheDir.listFiles();
        if (files == null) return;
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    // ---------------------------------------------------------------- user actions

    public void playPause() {
        request(NativeFileShareEngine.ACT_TOGGLE, "", 0);
    }

    public void seek(int positionMs) {
        request(NativeFileShareEngine.ACT_SEEK, "", Math.max(0, positionMs));
    }

    public void next() {
        request(NativeFileShareEngine.ACT_NEXT, "", 0);
    }

    public void prev() {
        request(NativeFileShareEngine.ACT_PREV, "", 0);
    }

    public void select(int index) {
        if (index >= 0 && index < queue.size()) {
            request(NativeFileShareEngine.ACT_TRACK, queue.get(index).getId(), 0);
        }
    }

    public void remove(int index) {
        if (handle > 0 && index >= 0 && index < queue.size()) {
            NativeFileShareEngine.nativeFsRemove(handle, queue.get(index).getId());
        }
    }

    public void move(int from, int to) {
        if (handle > 0 && from >= 0 && from < queue.size() && to >= 0 && to < queue.size()) {
            NativeFileShareEngine.nativeFsMove(handle, queue.get(from).getId(), to);
        }
    }

    public void setStereoMode(int mode) {
        if (handle > 0) NativeFileShareEngine.nativeFsSetChannelMode(handle, mode);
    }

    private void request(int action, String track, long posMs) {
        if (handle <= 0) return;
        int rc = NativeFileShareEngine.nativeFsRequest(handle, action, track, posMs);
        if (rc != 0) setStatus("Not connected to the host yet");
    }

    public List<FileQueueItem> queue() {
        return queue;
    }

    public int currentIndex() {
        return indexOf(currentTrack);
    }

    @Nullable
    public FileQueueItem currentItem() {
        int i = currentIndex();
        return i >= 0 ? queue.get(i) : null;
    }

    private int indexOf(String id) {
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).getId().equals(id)) return i;
        }
        return -1;
    }

    /** Adds picked files (blocking I/O: call off the main thread). */
    public void addUrisBlocking(List<Uri> uris) {
        int added = 0;
        for (Uri uri : uris) {
            if (handle <= 0) return;
            if (addOne(uri)) added++;
        }
        final int n = added;
        main.post(() -> setStatus(n > 0
                ? "Added " + n + " song(s). Every phone gets a copy, then plays it in sync."
                : "Could not add those files"));
    }

    private boolean addOne(Uri uri) {
        ContentResolver cr = app.getContentResolver();
        String name = "Audio Track";
        try (Cursor c = cr.query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && c.getString(i) != null) name = c.getString(i);
            }
        } catch (Exception e) {
            Log.w(TAG, "query failed: " + e.getMessage());
        }
        String mime = cr.getType(uri);
        if (mime == null) mime = "audio/*";
        String artist = "Unknown Artist";
        String album = "";
        int durMs = 0;
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(app, uri);
            String a = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (a != null && !a.isEmpty()) artist = a;
            String b = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            if (b != null) album = b;
            String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) durMs = Integer.parseInt(d);
        } catch (Exception ignored) {
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
        // The engine needs a seekable file with a real size: use the picked fd when it is a
        // plain file, otherwise copy to our cache first.
        Uri local = uri;
        int fd = -1;
        try {
            ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r");
            if (pfd != null && pfd.getStatSize() > 0) {
                fd = pfd.detachFd();
            } else if (pfd != null) {
                pfd.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "open failed: " + e.getMessage());
        }
        if (fd < 0) {
            File copy = copyToCache(uri);
            if (copy == null) return false;
            local = Uri.fromFile(copy);
            try {
                fd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY).detachFd();
            } catch (Exception e) {
                return false;
            }
        }
        long h = handle;
        if (h <= 0) {
            try {
                ParcelFileDescriptor.adoptFd(fd).close();
            } catch (Exception ignored) {
            }
            return false;
        }
        String id = NativeFileShareEngine.nativeFsAddTrack(h, fd, name, artist, album, mime, durMs,
                FsProtocol.formatDescription(name, mime));
        if (id == null) return false;
        final Uri own = local;
        main.post(() -> {
            ownUris.put(id, own);
            for (FileQueueItem it : queue) {
                if (it.getId().equals(id)) it.setLocalUri(own);
            }
        });
        return true;
    }

    @Nullable
    private File copyToCache(Uri uri) {
        File out = new File(cacheDir, "fileshare_src_" + System.nanoTime());
        try (InputStream in = app.getContentResolver().openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            if (in == null) return null;
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) fos.write(buf, 0, r);
            return out.length() > 0 ? out : null;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            return null;
        }
    }

    // ---------------------------------------------------------------- engine events

    @Override
    public void onFsEvent(int kind, int a, long b, String s, byte[] data) {
        // fs-cb thread: hand everything to the main thread.
        main.post(() -> {
            if (ended) return;
            switch (kind) {
                case NativeFileShareEngine.EV_STATE: onState(a, b); break;
                case NativeFileShareEngine.EV_CODE: onCode(s); break;
                case NativeFileShareEngine.EV_QUEUE: onQueue(data); break;
                case NativeFileShareEngine.EV_TIMELINE: onTimeline(a, s); break;
                case NativeFileShareEngine.EV_PEERS: onPeers(a, s, data); break;
                case NativeFileShareEngine.EV_PROGRESS: onProgress(a, s); break;
                case NativeFileShareEngine.EV_MESSAGE: setStatus(s); toast(s); break;
                default: break;
            }
        });
    }

    private void onState(int state, long err) {
        FileShareFragment f = fragment();
        switch (state) {
            case NativeFileShareEngine.ST_HOSTING:
                if (f != null) {
                    f.setDeviceIp(ui.deviceIp());
                    f.setSessionInfo(true, ui.deviceIp());
                    if (!code.isEmpty()) f.setPairingCode(code);
                    f.setSyncStatus(true, 0, true);
                }
                setStatus("Waiting for phones to join");
                break;
            case NativeFileShareEngine.ST_CONNECTING:
                lastClockLocked = false;
                if (f != null) f.setSyncStatus(false, otherPhones(), false);
                setStatus(err == 0 ? "Connecting to host…" : "Connection lost, reconnecting…");
                break;
            case NativeFileShareEngine.ST_AUTHENTICATING:
                lastClockLocked = false;
                if (f != null) f.setSyncStatus(false, otherPhones(), false);
                setStatus("Checking pairing code…");
                break;
            case NativeFileShareEngine.ST_CONNECTED:
                if (f != null) {
                    f.setSessionInfo(false, sessionHostIp);
                    f.setSyncStatus(lastClockLocked, otherPhones(), false);
                }
                setStatus("Connected · Syncing clock…");
                break;
            case NativeFileShareEngine.ST_DISCONNECTED:
                if (err != 0) toast(FsProtocol.errorText(err));
                ended = true;
                main.removeCallbacks(tick);
                ui.onFileShareSessionEnded();
                break;
            default:
                break;
        }
    }

    private void onCode(String c) {
        code = c;
        FileShareFragment f = fragment();
        if (f != null) {
            f.setDeviceIp(ui.deviceIp());
            f.setSessionInfo(true, ui.deviceIp());
            f.setPairingCode(c);
        }
    }

    private void onQueue(byte[] data) {
        List<FsProtocol.Entry> entries = FsProtocol.parseQueue(data);
        queue.clear();
        for (FsProtocol.Entry e : entries) {
            Uri own = ownUris.get(e.id);
            String path = e.path.isEmpty() ? null : e.path;
            FileQueueItem it = new FileQueueItem(e.id, e.name, e.artist, e.album, e.size, e.mime,
                    e.durationMs, FsProtocol.formatDuration(e.durationMs), e.formatDesc, own, path,
                    e.ready);
            queue.add(it);
        }
        FileShareFragment f = fragment();
        if (f != null) f.updateQueue(queue, currentIndex());
        int missing = 0;
        for (FileQueueItem it : queue) if (!it.isReady()) missing++;
        if (missing > 0) setStatus("Copying " + missing + " song(s) to this phone…");
        // A track that became ready may now show its art and lyrics.
        FileQueueItem cur = currentItem();
        if (cur != null && cur.isReady() && art == null) loadTrackUi(cur);
    }

    private void onTimeline(int state, String track) {
        boolean changed = !track.equals(currentTrack);
        currentTrack = track;
        playState = state;
        FileShareFragment f = fragment();
        FileQueueItem cur = currentItem();
        if (f != null) {
            if (cur == null) {
                f.showPlaybackControls(false);
            } else if (changed) {
                f.showPlaybackControls(true);
                art = null;
                loadTrackUi(cur);
            }
            f.setPlayPauseIcon(state == NativeFileShareEngine.PLAY_PLAYING);
            f.updateQueue(queue, currentIndex());
        }
        if (cur == null) {
            FileShareNotificationHelper n = ui.fileShareNotifications();
            if (n != null) n.clearNotification();
        } else if (!cur.isReady()) {
            setStatus("Downloading “" + cur.getFileName() + "”: joins in as soon as it arrives");
        }
        lastNotifMs = 0;
    }

    private void loadTrackUi(FileQueueItem item) {
        FileShareFragment f = fragment();
        if (f == null) return;
        int index = indexOf(item.getId());
        f.setCurrentTrackItem(item);
        f.setCurrentPlayingTrack(index, item.getFileName(), item.getArtist(), item.getAlbum(),
                item.getFormatDesc(), null, item.getDurationMs());
        if (!item.isReady()) return;
        final int req = ++artRequest;
        final Uri uri = item.getLocalUri();
        final String path = item.getLocalFilePath();
        new Thread(() -> {
            Bitmap bmp = null;
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                if (uri != null) mmr.setDataSource(app, uri);
                else if (path != null) mmr.setDataSource(path);
                bmp = decodeBounded(mmr.getEmbeddedPicture(), 512);
            } catch (Exception ignored) {
            } finally {
                try {
                    mmr.release();
                } catch (Exception ignored) {
                }
            }
            final Bitmap result = bmp;
            main.post(() -> {
                if (req != artRequest || ended) return;
                art = result;
                FileShareFragment g = fragment();
                FileQueueItem cur = currentItem();
                if (g != null && cur != null && result != null) {
                    g.setCurrentPlayingTrack(indexOf(cur.getId()), cur.getFileName(),
                            cur.getArtist(), cur.getAlbum(), cur.getFormatDesc(), result,
                            cur.getDurationMs());
                }
                lastNotifMs = 0;
            });
        }, "FileShare2Art").start();
        f.setLyricsLoading();
        LyricsHelper.fetchLyrics(app, item, new LyricsHelper.LyricsCallback() {
            @Override
            public void onLyricsLoaded(LyricsHelper.ParsedLyrics lyrics) {
                main.post(() -> {
                    FileShareFragment g = fragment();
                    if (g != null && item.getId().equals(currentTrack)) g.setLyrics(lyrics);
                });
            }

            @Override
            public void onLyricsError(String message) {
                main.post(() -> {
                    FileShareFragment g = fragment();
                    if (g != null && item.getId().equals(currentTrack)) {
                        if (LyricsHelper.ERROR_ONLINE_LYRICS_DISABLED.equals(message)) {
                            g.showLyricsOptInPrompt();
                        } else {
                            g.setLyrics(null);
                        }
                    }
                });
            }
        });
    }

    /**
     * Every phone in the party for the Connected devices list: the host first, then the guests
     * the host reports. The host lists itself; a guest finds itself among the guests by name
     * (the engine does not tell it its peer id), so a duplicate name may mark the wrong one.
     */
    private void publishPartyPhones(FileShareFragment f, List<FsProtocol.Peer> guests) {
        int n = guests.size() + 1;
        String[] names = new String[n];
        int[] roles = new int[n];
        boolean[] synced = new boolean[n];
        String own = deviceName();
        names[0] = host ? own : (hostName.isEmpty() ? "" : hostName);
        roles[0] = FileShareFragment.PHONE_HOST | (host ? FileShareFragment.PHONE_SELF : 0);
        synced[0] = true; // the host is the clock
        boolean selfMarked = host;
        for (int i = 0; i < guests.size(); i++) {
            FsProtocol.Peer p = guests.get(i);
            names[i + 1] = p.name == null ? "" : p.name;
            synced[i + 1] = p.synced;
            if (!selfMarked && own.trim().equals(names[i + 1].trim())) {
                roles[i + 1] = FileShareFragment.PHONE_SELF;
                selfMarked = true;
            }
        }
        f.setPartyPhones(names, roles, synced);
    }

    /**
     * Guest: the other phones in the party (the host and the other guests), as the UI's
     * connected count means everywhere ("phones connected to this one", 0 = none). The host
     * reports its guests the same way.
     */
    private int otherPhones() {
        return Math.max(0, lastTotalPhones - 1);
    }

    private void onPeers(int count, String name, byte[] data) {
        List<FsProtocol.Peer> peers = FsProtocol.parsePeers(data);
        FileShareFragment f = fragment();
        if (!host && name != null && !name.isEmpty()) hostName = name;
        if (f != null) publishPartyPhones(f, peers);
        if (host) {
            int synced = 0;
            for (FsProtocol.Peer p : peers) if (p.synced) synced++;
            boolean allSynced = !peers.isEmpty() && synced == peers.size();
            setStatus(peers.isEmpty()
                    ? "Waiting for phones to join"
                    : peers.size() + (peers.size() == 1 ? " phone" : " phones")
                            + " connected · " + synced + " synced");
            if (f != null) {
                f.setSyncStatus(allSynced, peers.size(), true);
            }
        } else {
            lastTotalPhones = Math.max(1, count + 1);
            setStatus("Connected to " + (hostName.isEmpty() ? "host" : hostName)
                    + " · " + lastTotalPhones + (lastTotalPhones == 1 ? " phone" : " phones"));
            if (f != null) {
                f.setSyncStatus(lastClockLocked, otherPhones(), false);
            }
        }
    }

    private void onProgress(int percent, String track) {
        FileShareFragment f = fragment();
        if (f == null) return;
        int i = indexOf(track);
        String name = i >= 0 ? queue.get(i).getFileName() : "song";
        if (!transferShown) {
            transferShown = true;
            f.showTransferProgress(true);
        }
        if (percent < 100) {
            f.updateTransferProgress(percent, "Receiving " + name);
        } else {
            f.setTransferComplete();
            transferShown = false;
            main.postDelayed(() -> {
                FileShareFragment g = fragment();
                if (g != null && !transferShown) g.showTransferProgress(false);
            }, 2000);
        }
    }

    private void onTick() {
        int rc = NativeFileShareEngine.nativeFsGetStatus(handle, status);
        if (rc != 0) return;
        long now = System.currentTimeMillis();
        FileQueueItem cur = currentItem();
        FileShareFragment f = fragment();
        int pos = (int) Math.max(0, status[2]);
        boolean playing = status[1] == NativeFileShareEngine.PLAY_PLAYING;
        boolean clockLocked = status[4] != 0;
        if (!host && clockLocked != lastClockLocked) {
            lastClockLocked = clockLocked;
            if (f != null) {
                f.setSyncStatus(clockLocked, otherPhones(), false);
            }
        }
        if (f != null && cur != null) {
            int dur = Math.max(cur.getDurationMs(), 1);
            f.updatePlayback(Math.min(pos, dur), dur, playing);
        }
        if (cur != null && now - lastNotifMs >= 1000) {
            lastNotifMs = now;
            FileShareNotificationHelper n = ui.fileShareNotifications();
            if (n != null) {
                n.updateNotification(cur.getFileName(), cur.getArtist(), cur.getFormatDesc(), art,
                        playing, cur.getDurationMs(), pos);
            }
        }
        if (now - lastFreeMs >= 5000) {
            lastFreeMs = now;
            NativeFileShareEngine.nativeFsSetFreeBytes(handle, cacheDir.getUsableSpace());
        }
    }

    // ---------------------------------------------------------------- helpers

    @Nullable
    private FileShareFragment fragment() {
        FileShareFragment f = ui.fileShareFragment();
        return f != null && f.isAdded() ? f : null;
    }

    private void setStatus(String s) {
        FileShareFragment f = fragment();
        if (f != null) f.setStatus(s);
    }

    private void toast(String s) {
        if (s != null && !s.isEmpty()) Toast.makeText(app, s, Toast.LENGTH_SHORT).show();
    }

    private String deviceName() {
        String n = null;
        try {
            n = Settings.Global.getString(app.getContentResolver(), Settings.Global.DEVICE_NAME);
        } catch (Exception ignored) {
        }
        if (n == null || n.trim().isEmpty()) n = Build.MODEL;
        return n == null ? "Phone" : n.trim();
    }

    /** The Wi-Fi network whose subnet holds {@code ip}, else 0 (unbound: route by table). */
    private long lanHandleFor(@Nullable String ip) {
        if (ip == null) return 0;
        try {
            InetAddress target = InetAddress.getByName(ip);
            if (!(target instanceof Inet4Address)) return 0;
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            if (cm == null) return 0;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (LinkAddress la : lp.getLinkAddresses()) {
                    if (la.getAddress() instanceof Inet4Address
                            && sameSubnet(la.getAddress(), target, la.getPrefixLength())) {
                        return n.getNetworkHandle();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    private static boolean sameSubnet(InetAddress a, InetAddress b, int prefix) {
        if (prefix <= 0 || prefix > 32) return false;
        byte[] x = a.getAddress();
        byte[] y = b.getAddress();
        int ix = ((x[0] & 0xff) << 24) | ((x[1] & 0xff) << 16) | ((x[2] & 0xff) << 8) | (x[3] & 0xff);
        int iy = ((y[0] & 0xff) << 24) | ((y[1] & 0xff) << 16) | ((y[2] & 0xff) << 8) | (y[3] & 0xff);
        int mask = prefix == 32 ? -1 : ~((1 << (32 - prefix)) - 1);
        return (ix & mask) == (iy & mask);
    }

    @Nullable
    private static Bitmap decodeBounded(@Nullable byte[] bytes, int maxSide) {
        if (bytes == null || bytes.length == 0) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        int sample = 1;
        while (bounds.outWidth > 0 && bounds.outHeight > 0
                && (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide)) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }
}
