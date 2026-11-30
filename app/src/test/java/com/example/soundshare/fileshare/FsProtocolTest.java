package com.example.soundshare.fileshare;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.Test;

/** The Java side of the File Share event payloads (engine.rs encode_queue_snapshot, FS_PEERS). */
public class FsProtocolTest {

    private static void str16(DataOutputStream o, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        o.writeShort(b.length);
        o.write(b);
    }

    /** One QUEUE_ADD plaintext exactly as soundshare-core encodes it. */
    private static byte[] queueAdd(byte idByte, String name, long size, int durMs) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(bos);
        for (int i = 0; i < 16; i++) o.writeByte(idByte);
        str16(o, name);
        str16(o, "Artist");
        str16(o, "Album");
        o.writeLong(size);
        str16(o, "audio/flac");
        o.writeInt(durMs);
        str16(o, "FLAC Lossless");
        for (int i = 0; i < 32; i++) o.writeByte(9);
        o.writeByte(0);
        return bos.toByteArray();
    }

    private static byte[] snapshot(boolean truncate) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(bos);
        o.writeShort(2);
        byte[] a = queueAdd((byte) 0xab, "Song ♪.flac", 1234, 61_000);
        o.writeShort(a.length);
        o.write(a);
        o.writeByte(1);
        str16(o, "/cache/fileshare2/fileshare_ab.flac");
        byte[] b = queueAdd((byte) 0x01, "Two.flac", 99, 5_000);
        o.writeShort(b.length);
        o.write(b);
        o.writeByte(0);
        str16(o, "");
        byte[] all = bos.toByteArray();
        if (truncate) {
            byte[] cut = new byte[all.length - 3];
            System.arraycopy(all, 0, cut, 0, cut.length);
            return cut;
        }
        return all;
    }

    @Test
    public void parsesTheQueueSnapshot() throws IOException {
        List<FsProtocol.Entry> q = FsProtocol.parseQueue(snapshot(false));
        assertEquals(2, q.size());
        FsProtocol.Entry e = q.get(0);
        assertEquals("abababababababababababababababab", e.id);
        assertEquals("Song ♪.flac", e.name);
        assertEquals("Artist", e.artist);
        assertEquals(1234, e.size);
        assertEquals(61_000, e.durationMs);
        assertEquals("FLAC Lossless", e.formatDesc);
        assertTrue(e.ready);
        assertEquals("/cache/fileshare2/fileshare_ab.flac", e.path);
        assertFalse(q.get(1).ready);
        assertEquals("", q.get(1).path);
    }

    @Test
    public void malformedInputNeverThrows() throws IOException {
        assertEquals(1, FsProtocol.parseQueue(snapshot(true)).size());
        assertTrue(FsProtocol.parseQueue(null).isEmpty());
        assertTrue(FsProtocol.parseQueue(new byte[]{0x7f}).isEmpty());
        assertTrue(FsProtocol.parseQueue(new byte[]{0x00, 0x05, (byte) 0xff, (byte) 0xff}).isEmpty());
        assertTrue(FsProtocol.parsePeers(new byte[]{3, 1}).isEmpty());
        assertTrue(FsProtocol.parsePeers(null).isEmpty());
    }

    @Test
    public void parsesPeers() {
        byte[] d = {2, 1, 1, 1, 'A', 2, 0, 3, 'B', 'o', 'b'};
        List<FsProtocol.Peer> p = FsProtocol.parsePeers(d);
        assertEquals(2, p.size());
        assertEquals(1, p.get(0).id);
        assertTrue(p.get(0).synced);
        assertEquals("A", p.get(0).name);
        assertEquals("Bob", p.get(1).name);
        assertFalse(p.get(1).synced);
    }

    @Test
    public void helpers() {
        assertEquals("1:01", FsProtocol.formatDuration(61_000));
        assertEquals("0:00", FsProtocol.formatDuration(-5));
        assertEquals("123 456", FsProtocol.spacedCode("123456"));
        assertEquals("12", FsProtocol.spacedCode("12"));
        assertEquals("FLAC Lossless", FsProtocol.formatDescription("a.FLAC", null));
        assertEquals("AAC / M4A Audio", FsProtocol.formatDescription("x", "audio/mp4"));
        assertEquals("MP3 Audio", FsProtocol.formatDescription("song.mp3", "audio/mpeg"));
        assertTrue(FsProtocol.errorText(-8).startsWith("Wrong code"));
        assertEquals("0a10", FsProtocol.hex(new byte[]{0x0a, 0x10}));
    }
}
