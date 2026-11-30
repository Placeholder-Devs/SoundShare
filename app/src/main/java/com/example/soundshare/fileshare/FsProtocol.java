package com.example.soundshare.fileshare;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java decoding of the File Share engine's event payloads, plus small formatting helpers.
 * Malformed input yields an empty list, never an exception.
 */
public final class FsProtocol {
    private FsProtocol() {}

    /** One queue entry as the engine reports it. */
    public static final class Entry {
        public final String id;
        public final String name;
        public final String artist;
        public final String album;
        public final long size;
        public final String mime;
        public final int durationMs;
        public final String formatDesc;
        /** This phone has a complete, verified copy. */
        public final boolean ready;
        /** Local path of a received copy ("" for this phone's own files). */
        public final String path;

        Entry(String id, String name, String artist, String album, long size, String mime,
              int durationMs, String formatDesc, boolean ready, String path) {
            this.id = id;
            this.name = name;
            this.artist = artist;
            this.album = album;
            this.size = size;
            this.mime = mime;
            this.durationMs = durationMs;
            this.formatDesc = formatDesc;
            this.ready = ready;
            this.path = path;
        }
    }

    /** One connected phone. */
    public static final class Peer {
        public final int id;
        public final boolean synced;
        public final String name;

        Peer(int id, boolean synced, String name) {
            this.id = id;
            this.synced = synced;
            this.name = name;
        }
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    private static String str16(ByteBuffer bb, int max) {
        int n = bb.getShort() & 0xffff;
        if (n > max || n > bb.remaining()) throw new IllegalArgumentException("string");
        byte[] raw = new byte[n];
        bb.get(raw);
        return new String(raw, StandardCharsets.UTF_8);
    }

    /** Decodes an EV_QUEUE snapshot (engine.rs {@code encode_queue_snapshot}). */
    public static List<Entry> parseQueue(byte[] data) {
        if (data == null) return Collections.emptyList();
        List<Entry> out = new ArrayList<>();
        try {
            ByteBuffer bb = ByteBuffer.wrap(data);
            int count = bb.getShort() & 0xffff;
            for (int i = 0; i < count; i++) {
                int len = bb.getShort() & 0xffff;
                if (len > bb.remaining()) break;
                ByteBuffer it = ByteBuffer.wrap(data, bb.position(), len).slice();
                bb.position(bb.position() + len);
                byte[] id = new byte[16];
                it.get(id);
                String name = str16(it, 256);
                String artist = str16(it, 256);
                String album = str16(it, 256);
                long size = it.getLong();
                String mime = str16(it, 64);
                int dur = it.getInt();
                String fmt = str16(it, 64);
                boolean ready = bb.get() != 0;
                String path = str16(bb, 4096);
                out.add(new Entry(hex(id), name, artist, album, size, mime, Math.max(0, dur),
                        fmt, ready, path));
            }
        } catch (RuntimeException e) {
            // Truncated or malformed: keep what parsed.
        }
        return out;
    }

    /** Decodes an EV_PEERS payload (FS_PEERS: count, then id, synced, name). */
    public static List<Peer> parsePeers(byte[] data) {
        if (data == null) return Collections.emptyList();
        List<Peer> out = new ArrayList<>();
        try {
            ByteBuffer bb = ByteBuffer.wrap(data);
            int n = bb.get() & 0xff;
            for (int i = 0; i < n; i++) {
                int id = bb.get() & 0xff;
                boolean synced = bb.get() != 0;
                int len = bb.get() & 0xff;
                if (len > 32 || len > bb.remaining()) break;
                byte[] raw = new byte[len];
                bb.get(raw);
                out.add(new Peer(id, synced, new String(raw, StandardCharsets.UTF_8)));
            }
        } catch (RuntimeException e) {
            // keep what parsed
        }
        return out;
    }

    public static String formatDuration(int ms) {
        int s = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    /** Same labels as the legacy queue ({@code MainActivity.getAudioFormatDescription}). */
    public static String formatDescription(String fileName, String mimeType) {
        String ext = "";
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0) ext = fileName.substring(dot + 1).toLowerCase(Locale.US);
        }
        String m = mimeType != null ? mimeType : "";
        if ("flac".equals(ext) || m.contains("flac")) return "FLAC Lossless";
        if ("mp3".equals(ext) || m.contains("mpeg")) return "MP3 Audio";
        if ("m4a".equals(ext) || "mp4".equals(ext) || "aac".equals(ext) || m.contains("mp4")) {
            return "AAC / M4A Audio";
        }
        if ("wav".equals(ext) || m.contains("wav")) return "WAV Lossless PCM";
        if ("ogg".equals(ext) || "opus".equals(ext) || m.contains("ogg") || m.contains("opus")) {
            return "OGG / OPUS Audio";
        }
        return ext.toUpperCase(Locale.US) + " Audio";
    }

    /** User-facing text for a session error code (SURROUND §16.4 codes). */
    public static String errorText(long code) {
        if (code == -8) return "Wrong code, or the host refused the connection";
        if (code == -7) return "The host did not answer (timed out)";
        if (code == -5) return "Connection lost";
        if (code == -6) return "File Share ports are busy (another session running?)";
        if (code == -15) return "No Wi-Fi network";
        if (code == -10) return "Too many wrong codes: try again in a minute";
        if (code == -9) return "The host is full";
        return "Error " + code;
    }

    /** "123 456" for a six-digit code. */
    public static String spacedCode(String code) {
        if (code == null || code.length() != 6) return code == null ? "" : code;
        return code.substring(0, 3) + " " + code.substring(3);
    }
}
