package com.example.soundshare.ui.nearby;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

/** The read-only Nearby probe (decision G2) against SURROUND_SPEC §4 and the UDP 5007 replies MainActivity sends. */
public class NearbyProtocolTest {

    // ---------------------------------------------------------------- probes

    @Test
    public void surroundProbeIsThe22ByteVersionedForm() {
        byte[] b = NearbyProtocol.surroundProbeBytes();
        assertEquals(22, b.length);
        assertArrayEquals("SS_SURROUND_DISCOVER:1".getBytes(StandardCharsets.US_ASCII), b);
        assertEquals(':', b[20]);
        assertEquals('1', b[21]);   // W7: one digit 1-9, the highest proto_ver this app speaks
        assertEquals(5013, NearbyProtocol.SURROUND_PORT);
    }

    @Test
    public void legacyProbeAsksEveryMode() {
        assertArrayEquals("SS_DISCOVER_ALL".getBytes(StandardCharsets.US_ASCII), NearbyProtocol.legacyProbeBytes());
        assertEquals(5007, NearbyProtocol.LEGACY_PORT);
    }

    // ---------------------------------------------------------------- Surround replies (§4)

    @Test
    public void specExampleParses() {
        NearbyProtocol.Host h = NearbyProtocol.parseSurroundReply(
                "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:Desk", "192.168.1.20");
        assertNotNull(h);
        assertEquals(NearbyProtocol.Kind.SURROUND, h.kind);
        assertEquals("192.168.1.20", h.ip);
        assertEquals("Desk", h.name);
        assertEquals(NearbyProtocol.Status.OK, h.status);
    }

    @Test
    public void connectsToTheSourceAddressNotTheAdvertisedOne() {
        // §4: <ipv4> is informational; the peer MUST use the UDP source address.
        NearbyProtocol.Host h = NearbyProtocol.parseSurroundReply(
                "SS_SURROUND_HOST:1:10.0.0.9:1a2b3c4d:1:Desk", "192.168.1.20");
        assertNotNull(h);
        assertEquals("192.168.1.20", h.ip);
    }

    @Test
    public void pairingZeroMeansFull() {
        NearbyProtocol.Host h = NearbyProtocol.parseSurroundReply(
                "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:0:Desk", "192.168.1.20");
        assertNotNull(h);
        assertEquals(NearbyProtocol.Status.FULL, h.status);
    }

    @Test
    public void otherVersionsAreListedButNotJoinable() {
        NearbyProtocol.Host newer = NearbyProtocol.parseSurroundReply(
                "SS_SURROUND_HOST:2:192.168.1.20:1a2b3c4d:1:Desk", "192.168.1.20");
        assertNotNull(newer);
        assertEquals(NearbyProtocol.Status.TOO_NEW, newer.status);
        NearbyProtocol.Host older = NearbyProtocol.parseSurroundReply(
                "SS_SURROUND_HOST:0:192.168.1.20:1a2b3c4d:1:Desk", "192.168.1.20");
        assertNull("proto_ver 0 does not exist", older);
    }

    @Test
    public void emptyNameIsAllowed() {
        NearbyProtocol.Host h = NearbyProtocol.parseSurroundReply(
                "SS_SURROUND_HOST:1:192.168.1.20:00000000:1:", "192.168.1.20");
        assertNotNull(h);
        assertNull(h.name);
    }

    @Test
    public void nameIsRefilteredAndCut() {
        // Replies are untrusted: re-apply [A-Za-z0-9 ._-] and the 32-character cut.
        NearbyProtocol.Host h = NearbyProtocol.parseSurroundReply(
                "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:Ravi's <b>phone</b>", "192.168.1.20");
        assertNotNull(h);
        assertEquals("Ravis bphoneb", h.name);
        String longName = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        NearbyProtocol.Host l = NearbyProtocol.parseSurroundReply(
                "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:" + longName, "192.168.1.20");
        assertNotNull(l);
        assertEquals(32, l.name.length());
    }

    @Test
    public void malformedRepliesAreDropped() {
        String ip = "192.168.1.20";
        String[] bad = {
                "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1",          // 4 fields
                "SS_SURROUND_HOST:x:192.168.1.20:1a2b3c4d:1:Desk",     // version not a number
                "SS_SURROUND_HOST::192.168.1.20:1a2b3c4d:1:Desk",      // empty version
                "SS_SURROUND_HOST:1:192.168.1:1a2b3c4d:1:Desk",        // not IPv4
                "SS_SURROUND_HOST:1:192.168.1.256:1a2b3c4d:1:Desk",    // octet > 255
                "SS_SURROUND_HOST:1:192.168.1.20:1A2B3C4D:1:Desk",     // session not lowercase hex
                "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4:1:Desk",      // 7 hex digits
                "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:2:Desk",     // pairing not 0/1
                "SS_SURROUND_DISCOVER:1",                               // a probe, not a reply
                "SS_HOST_FILE:192.168.1.20",                            // other protocol
                "",
        };
        for (String r : bad) assertNull(r, NearbyProtocol.parseSurroundReply(r, ip));
        assertNull(NearbyProtocol.parseSurroundReply(null, ip));
        assertNull("source must be IPv4",
                NearbyProtocol.parseSurroundReply("SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:Desk", "fe80::1"));
    }

    @Test
    public void repliesOver96BytesAreDropped() {
        String head = "SS_SURROUND_HOST:1:192.168.100.200:1a2b3c4d:1:";
        StringBuilder name = new StringBuilder();
        while (head.length() + name.length() <= 96) name.append('a');
        assertTrue(head.length() + name.length() > 96);
        assertNull(NearbyProtocol.parseSurroundReply(head + name, "192.168.1.20"));
        String fits = head + name.substring(0, 96 - head.length());
        assertNotNull(NearbyProtocol.parseSurroundReply(fits, "192.168.1.20"));
    }

    // ---------------------------------------------------------------- Party / Direct replies (UDP 5007)

    @Test
    public void legacyRepliesMapToKinds() {
        assertEquals(NearbyProtocol.Kind.PARTY,
                NearbyProtocol.parseLegacyReply("SS_HOST_FILE:192.168.1.5", "192.168.1.5").kind);
        assertEquals(NearbyProtocol.Kind.CAST,
                NearbyProtocol.parseLegacyReply("SS_HOST_STREAM:192.168.1.5", "192.168.1.5").kind);
        assertEquals(NearbyProtocol.Kind.TWO_WAY,
                NearbyProtocol.parseLegacyReply("SS_HOST_DUPLEX:192.168.1.5", "192.168.1.5").kind);
    }

    @Test
    public void legacyReplyUsesSourceAddressAndCarriesNoName() {
        NearbyProtocol.Host h = NearbyProtocol.parseLegacyReply("SS_HOST_FILE:Loading...", "192.168.1.5");
        assertNotNull(h);
        assertEquals("192.168.1.5", h.ip);
        assertNull(h.name);
        assertEquals(NearbyProtocol.Status.OK, h.status);
    }

    @Test
    public void probesAndJunkOn5007AreDropped() {
        assertNull(NearbyProtocol.parseLegacyReply("SS_DISCOVER_ALL", "192.168.1.5"));
        assertNull(NearbyProtocol.parseLegacyReply("SS_HOST_CHAT:192.168.1.5", "192.168.1.5"));
        assertNull(NearbyProtocol.parseLegacyReply("SS_HOST_FILE:192.168.1.5", null));
    }

    @Test
    public void oneCardPerPhoneAndMode() {
        NearbyProtocol.Host a = NearbyProtocol.parseLegacyReply("SS_HOST_FILE:x", "192.168.1.5");
        NearbyProtocol.Host b = NearbyProtocol.parseLegacyReply("SS_HOST_FILE:y", "192.168.1.5");
        NearbyProtocol.Host c = NearbyProtocol.parseLegacyReply("SS_HOST_STREAM:y", "192.168.1.5");
        assertEquals(a.key(), b.key());
        assertFalse(a.key().equals(c.key()));
    }
}
