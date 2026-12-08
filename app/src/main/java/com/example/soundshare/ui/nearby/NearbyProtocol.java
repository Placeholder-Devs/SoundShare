package com.example.soundshare.ui.nearby;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Wire format of the read-only Nearby scan (UI_STATE_MAP decision G2). Pure Java, so it is unit-tested on the JVM.
 *
 * <ul>
 *   <li>Party and Direct: UDP 5007, the existing {@code SS_DISCOVER_ALL} probe. A hosting phone answers
 *       {@code SS_HOST_<FILE|STREAM|DUPLEX>:<ip>}. The reply carries no name or count.</li>
 *   <li>Surround: UDP 5013, {@code SS_SURROUND_DISCOVER:1} (SURROUND_SPEC §4). The host answers
 *       {@code SS_SURROUND_HOST:<proto_ver>:<ipv4>:<session 8 lowercase hex>:<pairing 0|1>:<name>}.</li>
 * </ul>
 *
 * In both cases the phone to connect to is the UDP <b>source address</b> of the reply; the advertised IP is
 * informational only (SPEC §4). Nothing here opens a session, starts a service or touches the engines.
 */
public final class NearbyProtocol {
    private NearbyProtocol() {}

    public static final int LEGACY_PORT = 5007;
    public static final int SURROUND_PORT = 5013;

    /** Asks every Party / Send / Two-way host to answer with its mode. */
    public static final String LEGACY_PROBE = "SS_DISCOVER_ALL";
    /** 22 ASCII bytes; ":1" = the highest Surround proto_ver this app speaks (SPEC §4, W7). */
    public static final String SURROUND_PROBE = "SS_SURROUND_DISCOVER:1";
    /** The Surround proto_ver this app speaks. */
    public static final int SURROUND_PROTO_VER = 1;
    /** SPEC §4: a reply is at most 96 bytes. */
    public static final int SURROUND_REPLY_MAX = 96;
    /** SPEC §4: the host name is cut to 32 characters. */
    public static final int SURROUND_NAME_MAX = 32;

    public static byte[] legacyProbeBytes() {
        return LEGACY_PROBE.getBytes(StandardCharsets.US_ASCII);
    }

    public static byte[] surroundProbeBytes() {
        return SURROUND_PROBE.getBytes(StandardCharsets.US_ASCII);
    }

    /** What a Nearby card is. */
    public enum Kind { PARTY, SURROUND, CAST, TWO_WAY }

    /** Whether this phone can join the host. */
    public enum Status {
        OK,
        /** Surround host with 6 speakers already (pairing flag 0). */
        FULL,
        /** Surround host speaks a newer protocol than this app. */
        TOO_NEW,
        /** Surround host speaks an older protocol than this app. */
        TOO_OLD
    }

    /** One parsed reply. {@link #ip} is the reply's source address (the one to connect to). */
    public static final class Host {
        @NonNull public final Kind kind;
        @NonNull public final String ip;
        /** Surround only (Party/Direct replies carry no name). */
        @Nullable public final String name;
        @NonNull public final Status status;

        public Host(@NonNull Kind kind, @NonNull String ip, @Nullable String name, @NonNull Status status) {
            this.kind = kind;
            this.ip = ip;
            this.name = name;
            this.status = status;
        }

        /** One card per phone and mode. */
        @NonNull
        public String key() {
            return kind.name() + "@" + ip;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Host)) return false;
            Host h = (Host) o;
            return kind == h.kind && ip.equals(h.ip) && Objects.equals(name, h.name) && status == h.status;
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, ip, name, status);
        }

        @NonNull
        @Override
        public String toString() {
            return kind + " " + ip + (name != null ? " \"" + name + "\"" : "") + " " + status;
        }
    }

    /**
     * Parses a UDP 5007 reply ({@code SS_HOST_FILE:<ip>}, {@code SS_HOST_STREAM:<ip>}, {@code SS_HOST_DUPLEX:<ip>}).
     * Returns null for anything else, including a probe echoed back by a phone's own broadcast.
     */
    @Nullable
    public static Host parseLegacyReply(@Nullable String reply, @Nullable String sourceIp) {
        if (reply == null || !isIpv4(sourceIp)) return null;
        String r = reply.trim();
        Kind kind;
        if (r.startsWith("SS_HOST_FILE:")) kind = Kind.PARTY;
        else if (r.startsWith("SS_HOST_STREAM:")) kind = Kind.CAST;
        else if (r.startsWith("SS_HOST_DUPLEX:")) kind = Kind.TWO_WAY;
        else return null;
        return new Host(kind, sourceIp, null, Status.OK);
    }

    /**
     * Parses a UDP 5013 reply per SURROUND_SPEC §4. Returns null when it is malformed (wrong prefix or field count,
     * a version that is not a positive number, an advertised address that is not IPv4, a session id that is not
     * 8 lowercase hex digits, a pairing flag other than 0/1, or more than 96 bytes). A well-formed reply whose
     * proto_ver differs from {@link #SURROUND_PROTO_VER} comes back as {@code TOO_NEW} / {@code TOO_OLD}: listed,
     * never joinable.
     */
    @Nullable
    public static Host parseSurroundReply(@Nullable String reply, @Nullable String sourceIp) {
        if (reply == null || !isIpv4(sourceIp)) return null;
        if (reply.getBytes(StandardCharsets.UTF_8).length > SURROUND_REPLY_MAX) return null;
        final String prefix = "SS_SURROUND_HOST:";
        if (!reply.startsWith(prefix)) return null;
        // ver : ipv4 : session : pairing : name   (the name may be empty; limit 5 keeps any ':' in it)
        String[] f = reply.substring(prefix.length()).split(":", 5);
        if (f.length != 5) return null;

        int ver;
        if (f[0].isEmpty() || f[0].length() > 3 || !allDigits(f[0])) return null;
        ver = Integer.parseInt(f[0]);
        if (ver < 1) return null;
        if (!isIpv4(f[1])) return null;
        if (!isLowerHex8(f[2])) return null;
        boolean pairing;
        if ("1".equals(f[3])) pairing = true;
        else if ("0".equals(f[3])) pairing = false;
        else return null;
        String name = cleanName(f[4]);

        Status status;
        if (ver > SURROUND_PROTO_VER) status = Status.TOO_NEW;
        else if (ver < SURROUND_PROTO_VER) status = Status.TOO_OLD;
        else status = pairing ? Status.OK : Status.FULL;
        return new Host(Kind.SURROUND, sourceIp, name.isEmpty() ? null : name, status);
    }

    /** SPEC §4 filters names to {@code [A-Za-z0-9 ._-]}, max 32; re-apply it, since replies are untrusted. */
    @NonNull
    static String cleanName(@NonNull String raw) {
        StringBuilder b = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length() && b.length() < SURROUND_NAME_MAX; i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == ' ' || c == '.' || c == '_' || c == '-';
            if (ok) b.append(c);
        }
        return b.toString().trim();
    }

    public static boolean isIpv4(@Nullable String s) {
        if (s == null) return false;
        String[] p = s.split("\\.", -1);
        if (p.length != 4) return false;
        for (String part : p) {
            if (part.isEmpty() || part.length() > 3 || !allDigits(part)) return false;
            if (Integer.parseInt(part) > 255) return false;
        }
        return true;
    }

    private static boolean isLowerHex8(String s) {
        if (s.length() != 8) return false;
        for (int i = 0; i < 8; i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    private static boolean allDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }
}
