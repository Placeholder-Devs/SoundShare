package com.example.soundshare.surround;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** JVM tests for the pure surround protocol helpers (SPEC §1.2, §4, §11.1, §16.4-§16.6). */
public class SurroundProtocolTest {

    @Test
    public void portsAreOutsideLegacyRange() {
        int[] ports = {SurroundProtocol.PORT_CTRL, SurroundProtocol.PORT_AUDIO,
                SurroundProtocol.PORT_CLOCK, SurroundProtocol.PORT_DISCOVERY};
        assertArrayEquals(new int[]{5010, 5011, 5012, 5013}, ports);
        for (int p : ports) assertTrue(p > 5007);
    }

    @Test
    public void errorCodesMatchSpec() {
        int[] codes = {SurroundProtocol.OK, SurroundProtocol.ERR_INVALID_ARG,
                SurroundProtocol.ERR_INVALID_HANDLE, SurroundProtocol.ERR_INVALID_STATE,
                SurroundProtocol.ERR_PANIC, SurroundProtocol.ERR_IO, SurroundProtocol.ERR_PORT_IN_USE,
                SurroundProtocol.ERR_TIMEOUT, SurroundProtocol.ERR_AUTH_FAILED,
                SurroundProtocol.ERR_PEER_CAP, SurroundProtocol.ERR_LOCKED_OUT,
                SurroundProtocol.ERR_VERSION_MISMATCH, SurroundProtocol.ERR_ROLE_TAKEN,
                SurroundProtocol.ERR_AUDIO_DEVICE, SurroundProtocol.ERR_UNSUPPORTED,
                SurroundProtocol.ERR_NO_NETWORK, SurroundProtocol.ERR_LEGACY_ACTIVE,
                SurroundProtocol.ERR_NOT_AVAILABLE, SurroundProtocol.ERR_DECODE,
                SurroundProtocol.ERR_INTERNAL};
        for (int i = 0; i < codes.length; i++) {
            assertEquals(-i, codes[i]);
            if (i > 0) assertFalse(SurroundProtocol.errorMessage(codes[i]).isEmpty());
        }
        assertEquals("", SurroundProtocol.errorMessage(0));
        assertEquals("Port 5010 is in use by another app.", SurroundProtocol.portInUseMessage(5010));
        assertEquals(SurroundProtocol.NOT_AVAILABLE_MESSAGE,
                SurroundProtocol.errorMessage(SurroundProtocol.ERR_NOT_AVAILABLE));
        assertEquals("Surround engine is not included in this build",
                SurroundProtocol.NOT_AVAILABLE_MESSAGE);
    }

    @Test
    public void statesMatchSpec() {
        assertEquals(0, SurroundProtocol.STATE_IDLE);
        assertEquals(5, SurroundProtocol.STATE_STREAMING);
        assertEquals(8, SurroundProtocol.STATE_ERROR);
        assertEquals(20, SurroundProtocol.STATE_HOST_LISTENING);
        assertEquals(22, SurroundProtocol.STATE_HOST_CALIBRATING);
        assertEquals(16, SurroundProtocol.TELEMETRY_SLOTS);
        assertEquals(15, SurroundProtocol.T_EPOCH);
    }

    @Test
    public void clockFaultMessageIsExact() {
        assertEquals("The capture clock is out of range. Surround stopped. Tap Start to try again.",
                SurroundProtocol.CLOCK_FAULT_MESSAGE);
        assertEquals(SurroundProtocol.CLOCK_FAULT_MESSAGE, SurroundProtocol.hostStateMessage(
                SurroundProtocol.STATE_HOST_LISTENING, SurroundProtocol.ERR_AUDIO_DEVICE));
        assertEquals(SurroundProtocol.stateName(SurroundProtocol.STATE_HOST_STREAMING),
                SurroundProtocol.hostStateMessage(SurroundProtocol.STATE_HOST_STREAMING, 0));
    }

    @Test
    public void rolesUseWireOrderWithAliases() {
        assertEquals("FL", SurroundProtocol.roleName(0));
        assertEquals("LFE", SurroundProtocol.roleName(3));
        assertEquals("SL (RL)", SurroundProtocol.roleName(4));
        assertEquals("SR (RR)", SurroundProtocol.roleName(5));
        assertEquals("Standby", SurroundProtocol.roleName(255));
        assertEquals("?", SurroundProtocol.roleName(6));
        assertEquals(6, SurroundProtocol.roleNames().length);
        assertTrue(SurroundProtocol.isValidRoleRequest(0));
        assertTrue(SurroundProtocol.isValidRoleRequest(255));
        assertFalse(SurroundProtocol.isValidRoleRequest(6));
        assertFalse(SurroundProtocol.isValidRoleRequest(-1));
    }

    @Test
    public void pairingCodeValidation() {
        assertTrue(SurroundProtocol.isValidCode6("000000"));
        assertTrue(SurroundProtocol.isValidCode6("123456"));
        assertFalse(SurroundProtocol.isValidCode6("12345"));
        assertFalse(SurroundProtocol.isValidCode6("1234567"));
        assertFalse(SurroundProtocol.isValidCode6("12a456"));
        assertFalse(SurroundProtocol.isValidCode6("12 456"));
        assertFalse(SurroundProtocol.isValidCode6(null));
        assertFalse(SurroundProtocol.isValidCode6("１２３４５６")); // full-width digits
    }

    @Test
    public void ipv4Validation() {
        assertTrue(SurroundProtocol.isValidIpv4("192.168.1.20"));
        assertTrue(SurroundProtocol.isValidIpv4(" 10.0.0.1 "));
        assertFalse(SurroundProtocol.isValidIpv4("192.168.1"));
        assertFalse(SurroundProtocol.isValidIpv4("192.168.1.256"));
        assertFalse(SurroundProtocol.isValidIpv4("a.b.c.d"));
        assertFalse(SurroundProtocol.isValidIpv4(""));
        assertFalse(SurroundProtocol.isValidIpv4(null));
        assertTrue(SurroundProtocol.isAllowedSurroundIp("172.16.0.1"));
        assertTrue(SurroundProtocol.isAllowedSurroundIp("100.64.0.1"));
        assertTrue(SurroundProtocol.isAllowedSurroundIp("169.254.1.1"));
        assertFalse(SurroundProtocol.isAllowedSurroundIp("172.32.0.1"));
        assertFalse(SurroundProtocol.isAllowedSurroundIp("8.8.8.8"));
        assertFalse(SurroundProtocol.isAllowedSurroundIp("127.0.0.1"));
    }

    @Test
    public void offsetClamps() {
        assertEquals(1_000, SurroundProtocol.nudgeStep(0, 1));
        assertEquals(-1_000, SurroundProtocol.nudgeStep(0, -3));
        assertEquals(50_000, SurroundProtocol.nudgeStep(50_000, 1));
        assertEquals(-50_000, SurroundProtocol.nudgeStep(-50_000, -1));
        assertEquals(50_000, SurroundProtocol.clampNudgeUs(Long.MAX_VALUE));
        assertEquals(0, SurroundProtocol.clampDeviceLatencyUs(-1));
        assertEquals(200_000, SurroundProtocol.clampDeviceLatencyUs(Long.MAX_VALUE));
        assertEquals("+3 ms", SurroundProtocol.formatOffsetMs(3_000));
        assertEquals("-12 ms", SurroundProtocol.formatOffsetMs(-12_000));
    }

    @Test
    public void hostFlagsAndCaps() {
        assertEquals(0, SurroundProtocol.hostFlags(false, false));
        assertEquals(1, SurroundProtocol.hostFlags(true, false));
        assertEquals(2, SurroundProtocol.hostFlags(false, true));
        assertEquals(3, SurroundProtocol.hostFlags(true, true));
        // Lossless codecs + AAudio timestamps, no MIC_CALIBRATOR (Phase 3).
        assertEquals(0x2f, SurroundProtocol.PEER_CAPS);
        assertEquals("FLAC 24-bit", SurroundProtocol.modeName(SurroundProtocol.MODE_FLAC24));
    }

    @Test
    public void discoveredHostsCompatibleAndIncompatible() {
        SurroundProtocol.DiscoveredHost ok = SurroundProtocol.parseDiscovered(
                "192.168.1.20", "192.168.1.20", 0x1a2b3c4d, true, "Desk");
        assertTrue(ok.isCompatible());
        assertNull(ok.incompatibility);
        assertTrue(ok.pairing);
        assertEquals("1a2b3c4d", ok.sessionHex());
        assertEquals("Desk (192.168.1.20)", ok.label());

        SurroundProtocol.DiscoveredHost neu = SurroundProtocol.parseDiscovered(
                "192.168.1.21", "10.0.0.9", 7, true, "!new:Lab");
        assertFalse(neu.isCompatible());
        assertFalse(neu.pairing);
        assertEquals("Lab", neu.name);
        assertEquals("host too new", neu.incompatibility);

        SurroundProtocol.DiscoveredHost old = SurroundProtocol.parseDiscovered(
                "192.168.1.22", "192.168.1.22", 8, false, "!old:");
        assertEquals("host too old", old.incompatibility);
        assertEquals("Host (192.168.1.22, host too old)", old.label());

        SurroundProtocol.DiscoveredHost full = SurroundProtocol.parseDiscovered(
                "192.168.1.23", null, -1, false, null);
        assertTrue(full.isCompatible());
        assertEquals("ffffffff", full.sessionHex());
        assertEquals("Host (192.168.1.23, not accepting new speakers)", full.label());
    }

    @Test
    public void telemetryFormatting() {
        long[] t = new long[16];
        t[SurroundProtocol.T_ROLE] = 3;
        t[SurroundProtocol.T_RTT_US] = 2_500;
        t[SurroundProtocol.T_CLOCK_LOCKED] = 1;
        t[SurroundProtocol.T_OFFSET_SIGMA_US] = 120;
        t[SurroundProtocol.T_PLL_PPM_X100] = -1234;
        t[SurroundProtocol.T_BUFFER_MS] = 150;
        t[SurroundProtocol.T_PKTS] = 999;
        t[SurroundProtocol.T_FEC_RECOVERED] = 4;
        String s = SurroundProtocol.formatTelemetry(t, false);
        assertTrue(s, s.contains("Role: LFE"));
        assertTrue(s, s.contains("RTT: 2.5 ms"));
        assertTrue(s, s.contains("Clock: locked"));
        assertTrue(s, s.contains("PLL: -12.34 ppm"));
        assertTrue(s, s.contains("Buffer: 150 ms"));
        assertTrue(s, s.contains("FEC recovered: 4"));
        t[SurroundProtocol.T_PEER_COUNT] = 2;
        assertTrue(SurroundProtocol.formatTelemetry(t, true).contains("Speakers: 2"));
        assertEquals("", SurroundProtocol.formatTelemetry(new long[3], false));
        assertEquals("", SurroundProtocol.formatTelemetry(null, true));
    }

    @Test
    public void calibrationStatusText() {
        assertEquals("applied", SurroundProtocol.calibrationStatus(0));
        assertEquals("unchanged (slot failed)", SurroundProtocol.calibrationStatus(1));
        assertEquals("aborted: busy", SurroundProtocol.calibrationStatus(17));
        assertEquals("aborted: timeout", SurroundProtocol.calibrationStatus(18));
    }

    @Test
    public void d23LimitAndMessage() {
        assertEquals("Total delay for this speaker can't exceed 100 ms.",
                SurroundProtocol.OFFSET_LIMIT_MESSAGE);
        assertTrue(SurroundProtocol.offsetsFit(95_000, 5_000));
        assertFalse(SurroundProtocol.offsetsFit(95_000, 5_001));
        assertTrue(SurroundProtocol.offsetsFit(100_000, -50_000));
        assertTrue(SurroundProtocol.offsetsFit(-100_000, 50_000));
        // nudge' = min(nudge, 100 000 − role_offset), the same formula as native.
        assertEquals(3_000, SurroundProtocol.reducedNudge(8_000, 97_000));
        assertEquals(8_000, SurroundProtocol.reducedNudge(8_000, 90_000));
        assertEquals(0, SurroundProtocol.reducedNudge(50_000, 100_000));
        assertEquals(-2_000, SurroundProtocol.reducedNudge(-2_000, 100_000));
        assertEquals(50_000, SurroundProtocol.reducedNudge(50_000, -100_000));
    }

    /** FAIL-1 (rev 13a): the Java mirror is overflow-safe for every int (Java int wraps silently). */
    @Test
    public void offsetHelpersAreOverflowSafe() {
        int min = Integer.MIN_VALUE, max = Integer.MAX_VALUE;
        // offsetsFit: role + nudge computed in long, never wrapping to a small value.
        assertFalse(SurroundProtocol.offsetsFit(max, max));
        assertFalse(SurroundProtocol.offsetsFit(max, 1));
        assertFalse(SurroundProtocol.offsetsFit(100_000, max));
        assertTrue(SurroundProtocol.offsetsFit(min, min));
        assertTrue(SurroundProtocol.offsetsFit(min, max)); // −1 total
        // reducedNudge = min(nudge, 100 000 − role) without int overflow of 100 000 − role.
        assertEquals(min, SurroundProtocol.reducedNudge(min, min));
        assertEquals(max, SurroundProtocol.reducedNudge(max, min));
        assertEquals(100_000 - max, SurroundProtocol.reducedNudge(max, max));
        assertEquals(100_000 - max, SurroundProtocol.reducedNudge(0, max));
        // Clamps and steps saturate instead of wrapping.
        assertEquals(-50_000, SurroundProtocol.nudgeStep(min, -1));
        assertEquals(50_000, SurroundProtocol.nudgeStep(max, 1));
        assertEquals(-50_000, SurroundProtocol.clampNudgeUs(Long.MIN_VALUE));
        assertEquals(0, SurroundProtocol.clampDeviceLatencyUs(min));
        assertEquals(200_000, SurroundProtocol.clampDeviceLatencyUs(max));
    }
}
