package com.example.soundshare.surround;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** JVM tests for the Start/Stop state machine, source-file checks and host stream texts. */
public class SurroundUiTest {

    @Test
    public void phaseFromServiceFacts() {
        // (destroying, hasEngine, foreground, isActive)
        assertEquals(SurroundUi.PHASE_IDLE, SurroundUi.phase(false, false, false, false));
        assertEquals(SurroundUi.PHASE_STARTING, SurroundUi.phase(false, false, false, true));
        assertEquals(SurroundUi.PHASE_RUNNING, SurroundUi.phase(false, true, true, true));
        // Engine creation failed but the FGS is up: still stoppable.
        assertEquals(SurroundUi.PHASE_RUNNING, SurroundUi.phase(false, false, true, true));
        assertEquals(SurroundUi.PHASE_STOPPING, SurroundUi.phase(true, false, true, true));
        // The stop bug: after a completed stop the bound service reports idle, not active.
        assertEquals(SurroundUi.PHASE_IDLE, SurroundUi.phase(false, false, false, false));
    }

    @Test
    public void startStopButtonStateMachine() {
        assertEquals("Start", SurroundUi.startStopLabel(SurroundUi.PHASE_IDLE));
        assertTrue(SurroundUi.startStopEnabled(SurroundUi.PHASE_IDLE));
        assertFalse(SurroundUi.buttonStops(SurroundUi.PHASE_IDLE));
        assertTrue(SurroundUi.modeSelectable(SurroundUi.PHASE_IDLE));

        // Stop is available while starting (cancels the start) and running.
        for (int p : new int[]{SurroundUi.PHASE_STARTING, SurroundUi.PHASE_RUNNING}) {
            assertEquals("Stop", SurroundUi.startStopLabel(p));
            assertTrue(SurroundUi.startStopEnabled(p));
            assertTrue(SurroundUi.buttonStops(p));
            assertFalse(SurroundUi.modeSelectable(p));
        }
        // While stopping: a second press does nothing (idempotent), the label says so.
        assertEquals("Stopping…", SurroundUi.startStopLabel(SurroundUi.PHASE_STOPPING));
        assertFalse(SurroundUi.startStopEnabled(SurroundUi.PHASE_STOPPING));
        assertFalse(SurroundUi.buttonStops(SurroundUi.PHASE_STOPPING));
        assertFalse(SurroundUi.modeSelectable(SurroundUi.PHASE_STOPPING));
    }

    @Test
    public void losslessOrUnknownFilesPassTheCheck() {
        assertNull(SurroundUi.sourceProblem("audio/flac", "Song.flac"));
        assertNull(SurroundUi.sourceProblem("audio/x-flac", "Song.FLAC"));
        assertNull(SurroundUi.sourceProblem("audio/wav", "take.wav"));
        assertNull(SurroundUi.sourceProblem("audio/x-wav", "take.wav"));
        assertNull(SurroundUi.sourceProblem("video/x-matroska", "movie51.mkv"));
        assertNull(SurroundUi.sourceProblem("audio/x-matroska", "album.mka"));
        assertNull(SurroundUi.sourceProblem("application/octet-stream", "track.flac"));
        assertNull(SurroundUi.sourceProblem(null, null)); // unknown: native decides
    }

    @Test
    public void dolbyCandidatesReachNative() {
        // M4A/MP4 may hold Dolby (decoded natively, D24) or AAC (native refuses): native decides.
        assertNull(SurroundUi.sourceProblem("audio/mp4", "Atmos.m4a"));
        assertNull(SurroundUi.sourceProblem("audio/x-m4a", "Atmos.M4A"));
        assertNull(SurroundUi.sourceProblem("video/mp4", "movie.mp4"));
        assertNull(SurroundUi.sourceProblem("audio/eac3", "film.ec3"));
        assertNull(SurroundUi.sourceProblem("audio/eac3-joc", "film.eac3"));
        assertNull(SurroundUi.sourceProblem("audio/ac3", "film.ac3"));
        assertNull(SurroundUi.sourceProblem("audio/ac4", "film.ac4"));
        assertTrue(SurroundUi.SUPPORTED_FORMATS.contains("Dolby Atmos"));
        assertTrue(SurroundUi.SUPPORTED_FORMATS.contains("not bit-perfect"));
    }

    @Test
    public void dolbyContainersReachNativeWhateverMimeThePickerReports() {
        // Android's storage provider reports every .m4a as audio/mpeg (seen on an SM-S948B
        // with a Dolby Atmos M4A); the extension wins for containers that may hold Dolby.
        assertNull(SurroundUi.sourceProblem("audio/mpeg", "01. Run It Up.m4a"));
        assertNull(SurroundUi.sourceProblem("audio/aac", "Atmos.M4A"));
        assertNull(SurroundUi.sourceProblem("audio/mpeg", "film.mp4"));
        assertNull(SurroundUi.sourceProblem("audio/mpeg", "film.ec3"));
        assertNull(SurroundUi.sourceProblem("audio/ogg", "concert.mkv"));
        // A real MP3 is still refused up front.
        assertTrue(SurroundUi.sourceProblem("audio/mpeg", "Song.mp3") != null);
    }

    @Test
    public void lossyFilesAreRefusedWithTheSupportedFormats() {
        String[][] lossy = {
                {"audio/mpeg", "Song.mp3"}, {null, "Book.m4b"}, {"audio/aac", "x.aac"},
                {"audio/ogg", "x.ogg"}, {"audio/opus", "x.opus"}, {null, "Voice.amr"},
                {"application/octet-stream", "Song.MP3"}};
        for (String[] f : lossy) {
            String m = SurroundUi.sourceProblem(f[0], f[1]);
            assertTrue(f[1], m != null && m.contains("lossless") && m.contains("FLAC, WAV (PCM)"));
            assertTrue(m, m.contains(f[1]));
        }
        String img = SurroundUi.sourceProblem("image/jpeg", "photo.jpg");
        assertTrue(img, img.contains("not an audio file") && img.contains("Supported:"));
    }

    @Test
    public void nativeSourceErrorsHaveClearMessages() {
        assertEquals("", SurroundUi.sourceErrorMessage(SurroundProtocol.OK, "a.flac"));
        String u = SurroundUi.sourceErrorMessage(SurroundProtocol.ERR_UNSUPPORTED, "a.m4a");
        assertTrue(u, u.startsWith("Can't play \"a.m4a\"") && u.contains(SurroundUi.SUPPORTED_FORMATS));
        String d = SurroundUi.sourceErrorMessage(SurroundProtocol.ERR_DECODE, null);
        assertTrue(d, d.contains("this file") && d.contains("could not be decoded"));
        String io = SurroundUi.sourceErrorMessage(SurroundProtocol.ERR_IO, "b.wav");
        assertTrue(io, io.contains("Can't read \"b.wav\""));
        assertEquals("Start hosting first, then pick a file.",
                SurroundUi.sourceErrorMessage(SurroundProtocol.ERR_INVALID_STATE, "x"));
    }

    @Test
    public void hostStreamPanelIsExplicitAboutWhoHearsIt() {
        // Nothing picked, nobody connected.
        String s0 = SurroundUi.hostStreamInfo(20, null, false, 0, new int[0], new String[0]);
        assertTrue(s0, s0.contains("Nothing playing") && s0.contains("No speakers connected"));
        // Streaming with two speakers, one without a role.
        String s1 = SurroundUi.hostStreamInfo(21, "Live 5.1.flac", false, 83_000,
                new int[]{0, 255}, new String[]{"Pixel 7", "Galaxy"});
        assertTrue(s1, s1.startsWith("Now streaming: Live 5.1.flac  01:23"));
        assertTrue(s1, s1.contains("Receiving: Front left (Pixel 7)"));
        assertFalse(s1, s1.contains("Galaxy"));
        // Streaming but nobody has a role: say that nothing is heard.
        String s2 = SurroundUi.hostStreamInfo(21, "a.wav", false, 0, new int[]{255}, new String[]{"P"});
        assertTrue(s2, s2.contains("none has a position yet: nothing is being heard"));
        // Finished.
        String s3 = SurroundUi.hostStreamInfo(20, "a.wav", true, 0, new int[]{3}, new String[]{"Sub"});
        assertTrue(s3, s3.startsWith("Finished: a.wav. Choose more music") && s3.contains("Subwoofer (Sub)"));
        assertTrue(SurroundUi.HOST_NO_LOCAL_AUDIO.contains("does not play audio itself"));
    }

    @Test
    public void elapsedAndHintsAndCalibrationRefusals() {
        assertEquals("00:00", SurroundUi.formatElapsed(-5));
        assertEquals("01:05", SurroundUi.formatElapsed(65_400));
        assertEquals("1:00:01", SurroundUi.formatElapsed(3_601_000));
        assertTrue(SurroundUi.idleHint(true).contains("choose music"));
        assertTrue(SurroundUi.idleHint(false).contains("find the host"));
        assertTrue(SurroundUi.calibrationRefusal(SurroundProtocol.ERR_INVALID_STATE).contains("playing file"));
        assertTrue(SurroundUi.calibrationRefusal(SurroundProtocol.ERR_UNSUPPORTED).contains("no microphone"));
        assertEquals("flac", SurroundUi.extension("a.b.FLAC"));
        assertEquals("", SurroundUi.extension("noext"));
        assertEquals("", SurroundUi.extension("trailing."));
    }

    private static long[] tel(int state, int role, long epoch, long pkts, boolean clock) {
        long[] t = new long[16];
        t[SurroundProtocol.T_STATE] = state;
        t[SurroundProtocol.T_ROLE] = role;
        t[SurroundProtocol.T_EPOCH] = epoch;
        t[SurroundProtocol.T_PKTS] = pkts;
        t[SurroundProtocol.T_CLOCK_LOCKED] = clock ? 1 : 0;
        t[SurroundProtocol.T_BUFFER_MS] = 160;
        return t;
    }

    @Test
    public void peerDiagnosisExplainsWhyNothingPlays() {
        // The reported bug: connected but no role → nothing is received.
        String noRole = SurroundUi.peerDiagnosis(tel(4, 255, 0, 0, true), false, 0);
        assertTrue(noRole, noRole.contains("no role yet") && noRole.contains("Request role"));
        String waiting = SurroundUi.peerDiagnosis(tel(4, 0, 0, 0, true), false, 0);
        assertTrue(waiting, waiting.contains("Waiting for the host to play a file"));
        String noUdp = SurroundUi.peerDiagnosis(tel(5, 1, 1, 0, true), false, 5000);
        assertTrue(noUdp, noUdp.contains("no audio arrives") && noUdp.contains("5011"));
        assertTrue(SurroundUi.peerDiagnosis(tel(5, 1, 1, 0, true), false, 1000).contains("waiting for audio"));
        String noClock = SurroundUi.peerDiagnosis(tel(5, 1, 1, 0, false), false, 5000);
        assertTrue(noClock, noClock.contains("clock sync") && noClock.contains("5012"));
        String ok = SurroundUi.peerDiagnosis(tel(5, 2, 1, 900, true), false, 9000);
        assertEquals("Playing FC (buffer 160 ms).", ok);
        assertTrue(SurroundUi.peerDiagnosis(tel(5, 2, 1, 900, true), true, 9000).contains("audio output"));
        assertEquals("", SurroundUi.peerDiagnosis(tel(0, 255, 0, 0, false), false, 0));
        assertTrue(SurroundUi.peerDiagnostics(tel(5, 3, 2, 77, true)).contains("role LFE, epoch 2, pkts 77"));
    }

    @Test
    public void hostDeliveryWarningOnlyWhenRolesGetNothing() {
        assertEquals("", SurroundUi.hostDeliveryWarning(true, 10_000, 2, 500));
        assertEquals("", SurroundUi.hostDeliveryWarning(true, 2_000, 2, 0)); // too early
        assertEquals("", SurroundUi.hostDeliveryWarning(true, 10_000, 0, 0)); // nobody has a role
        assertEquals("", SurroundUi.hostDeliveryWarning(false, 10_000, 2, 0));
        assertTrue(SurroundUi.hostDeliveryWarning(true, 10_000, 2, 0).contains("report no audio"));
    }

    @Test
    public void calibrationBusySaysWhy() {
        assertTrue(SurroundUi.calibrationAbortReason(1, false, true, true).contains("not playing a file"));
        assertTrue(SurroundUi.calibrationAbortReason(1, true, false, false).contains("no speaker has a role"));
        assertTrue(SurroundUi.calibrationAbortReason(1, true, true, true).contains("already running"));
        assertTrue(SurroundUi.calibrationAbortReason(2, true, true, true).contains("timed out"));
        assertTrue(SurroundUi.calibrationAbortReason(3, true, true, true).contains("microphone"));
        assertTrue(SurroundUi.calibrationAbortReason(4, true, true, true).contains("setup changed"));
        int st = SurroundProtocol.ERR_INVALID_STATE;
        assertTrue(SurroundUi.hostCalibrationRefusal(st, true, true, true).contains("already running"));
        assertTrue(SurroundUi.hostCalibrationRefusal(st, false, true, false).contains("playing file"));
        assertTrue(SurroundUi.hostCalibrationRefusal(st, true, false, false).contains("with a role"));
        assertTrue(SurroundUi.hostCalibrationRefusal(SurroundProtocol.ERR_UNSUPPORTED, true, true, false)
                .contains("no microphone"));
    }

    @Test
    public void everydayLabelsReplaceProtocolNames() {
        assertEquals("Front left", SurroundUi.roleLabel(0));
        assertEquals("Centre", SurroundUi.roleLabel(2));
        assertEquals("Subwoofer", SurroundUi.roleLabel(3));
        assertEquals("Surround right", SurroundUi.roleLabel(5));
        assertEquals("No position yet", SurroundUi.roleLabel(SurroundProtocol.ROLE_STANDBY));
        assertEquals("Unknown position", SurroundUi.roleLabel(9));
        assertEquals(6, SurroundUi.roleLabels().length);
        assertEquals("This phone plays: Centre", SurroundUi.positionLine(2));
        assertTrue(SurroundUi.positionLine(SurroundProtocol.ROLE_STANDBY).contains("choose one"));
        assertEquals("Not running", SurroundUi.statusTitle(SurroundProtocol.STATE_IDLE));
        assertEquals("Hosting · playing", SurroundUi.statusTitle(SurroundProtocol.STATE_HOST_STREAMING));
        assertEquals("Front right", SurroundUi.channelReadout(1));
        assertEquals("No spot yet", SurroundUi.channelReadout(SurroundProtocol.ROLE_STANDBY));
        assertEquals("Sub", SurroundUi.roleShort(3));
        assertEquals("Rear left", SurroundUi.roleShort(4));
        assertEquals("", SurroundUi.roleShort(9));
        assertEquals("Playing", SurroundUi.statusTitle(SurroundProtocol.STATE_STREAMING));
        // Unknown states fall back to the protocol text instead of an empty headline.
        assertEquals(SurroundProtocol.stateName(99), SurroundUi.statusTitle(99));
        assertTrue(SurroundUi.advancedLabel(false).contains("Advanced"));
        assertTrue(SurroundUi.advancedLabel(true).contains("Hide"));
    }

    @Test
    public void silentSpeakerHintOnlyWhenItCanHappen() {
        int[] frontOnly = {0, 1};
        int[] withCentreAndSub = {0, 2, 3, 2, SurroundProtocol.ROLE_STANDBY};
        assertEquals("", SurroundUi.silentRoleHint(false, false, withCentreAndSub)); // not playing
        assertEquals("", SurroundUi.silentRoleHint(true, true, withCentreAndSub)); // Virtual 5.1 on
        assertEquals("", SurroundUi.silentRoleHint(true, false, frontOnly)); // fronts always play
        assertEquals("", SurroundUi.silentRoleHint(true, false, null));
        String h = SurroundUi.silentRoleHint(true, false, withCentreAndSub);
        assertTrue(h, h.startsWith("If this song is stereo, Centre, Subwoofer stay silent"));
        assertTrue(h, h.contains("Fill all speakers from stereo songs"));
    }

    @Test
    public void roomMapNamesByRole() {
        String[] m = SurroundUi.namesByRole(new int[]{2, SurroundProtocol.ROLE_STANDBY, 0, 2, 7},
                new String[]{"Pixel", "Idle", "Galaxy", "Moto", "Bad"});
        assertEquals("Galaxy", m[0]);
        assertEquals("Pixel + Moto", m[2]); // two phones on one spot are both shown
        assertNull(m[1]);
        assertNull(m[3]);
        assertEquals(6, m.length);
        assertEquals(6, SurroundUi.namesByRole(null, null).length);
        // Mismatched array lengths never throw.
        assertEquals("A", SurroundUi.namesByRole(new int[]{5, 4}, new String[]{"A"})[5]);
    }

    @Test
    public void readoutTrimsAndCollapsesWhitespaceKeepingCase() {
        assertEquals("Hosting · playing", SurroundUi.readout("Hosting · playing"));
        assertEquals("Front left", SurroundUi.readout("Front left"));
        assertEquals("a b", SurroundUi.readout("  a   b  "));
        assertEquals("Café", SurroundUi.readout("Café"));
        assertEquals("", SurroundUi.readout(null));
    }

    @Test
    public void phase3RoleBadgesAndFormatBadges() {
        assertEquals("FL", SurroundUi.roleCode(0));
        assertEquals("LFE", SurroundUi.roleCode(3));
        assertEquals("SR", SurroundUi.roleCode(5));
        assertEquals("", SurroundUi.roleCode(SurroundProtocol.ROLE_STANDBY));

        assertEquals("Role: FL — Front left", SurroundUi.roleBadgeText(0));
        assertEquals("Role: LFE — Subwoofer", SurroundUi.roleBadgeText(3));
        assertEquals("Role: Standby — No position yet",
                SurroundUi.roleBadgeText(SurroundProtocol.ROLE_STANDBY));

        assertEquals("FC — Centre", SurroundUi.speakerSheetRoleLabel(2));
        assertEquals("Standby — No position yet",
                SurroundUi.speakerSheetRoleLabel(SurroundProtocol.ROLE_STANDBY));

        assertEquals("FLAC", SurroundUi.formatBadge("01 - Track.FLAC"));
        assertEquals("WAV", SurroundUi.formatBadge("master.wav"));
        assertEquals("Atmos", SurroundUi.formatBadge("Demo_Atmos.m4a"));
        assertEquals("Atmos", SurroundUi.formatBadge("movie_atmos.eac3"));
        assertEquals("Dolby", SurroundUi.formatBadge("movie.eac3"));
        assertEquals("Dolby", SurroundUi.formatBadge("track.ec3"));
        assertEquals("MKV", SurroundUi.formatBadge("concert.mkv"));
        assertEquals("", SurroundUi.formatBadge(null));
    }

    @Test
    public void surroundModeAffectsOnlyFilesThatMayHoldDolby() {
        assertFalse(SurroundUi.surroundModeAffects("song.FLAC"));
        assertFalse(SurroundUi.surroundModeAffects("take.wav"));
        assertTrue(SurroundUi.surroundModeAffects("Demo_Atmos.m4a"));
        assertTrue(SurroundUi.surroundModeAffects("movie.mkv"));
        assertTrue(SurroundUi.surroundModeAffects("album.mka"));
        assertTrue(SurroundUi.surroundModeAffects("film.ec3"));
        assertTrue(SurroundUi.surroundModeAffects(null));
    }

    @Test
    public void phase3SilentBannersAndTelemetryCaption() {
        int[] frontOnly = {0, 1};
        int[] withSurround = {0, 4};
        assertFalse(SurroundUi.hasSilentSurroundRoles(false, false, withSurround));
        assertFalse(SurroundUi.hasSilentSurroundRoles(true, true, withSurround));
        assertFalse(SurroundUi.hasSilentSurroundRoles(true, false, frontOnly));
        assertTrue(SurroundUi.hasSilentSurroundRoles(true, false, withSurround));

        assertEquals("", SurroundUi.silentRoleBannerText(true, true, withSurround));
        String hostBanner = SurroundUi.silentRoleBannerText(true, false, withSurround);
        assertTrue(hostBanner, hostBanner.contains("Stereo track playing"));
        assertTrue(hostBanner, hostBanner.contains("Virtual 5.1"));

        assertEquals("", SurroundUi.peerSilentRoleHint(true, 0));
        assertEquals("", SurroundUi.peerSilentRoleHint(false, 4));
        assertTrue(SurroundUi.peerSilentRoleHint(true, 4).contains("Virtual 5.1"));

        String cap = SurroundUi.peerTelemetryCaption(tel(5, 0, 1, 420, true));
        assertTrue(cap, cap.contains("UDP 5011") && cap.contains("420 pkts") && cap.contains("160 ms buf"));
    }

    @Test
    public void phase3HostInfoParsersAndCalibratablePeerSelection() {
        String base = SurroundUi.hostStreamInfo(21, "Live 5.1.flac", false, 83_000,
                new int[]{0, 2}, new String[]{"Pixel 7", "Galaxy"});
        String withErr = "Can't play \"Song.mp3\": MP3 (lossy).\n" + base;

        assertEquals("Can't play \"Song.mp3\": MP3 (lossy).",
                SurroundUi.extractHostSourceError(withErr));
        assertEquals("", SurroundUi.extractHostSourceError(base));
        assertEquals("Live 5.1.flac", SurroundUi.extractHostTrackName(withErr));
        assertEquals("01:23", SurroundUi.extractHostTrackElapsed(withErr));
        assertTrue(SurroundUi.extractHostReceivingLine(withErr).contains("Receiving: Front left (Pixel 7)"));

        String finished = SurroundUi.hostStreamInfo(20, "take.wav", true, 0,
                new int[]{3}, new String[]{"Sub"});
        assertEquals("take.wav", SurroundUi.extractHostTrackName(finished));
        assertEquals("", SurroundUi.extractHostTrackElapsed(finished));

        assertEquals(-1, SurroundUi.firstCalibratablePeerIndex(new int[0], new int[0]));
        assertEquals(1, SurroundUi.firstCalibratablePeerIndex(
                new int[]{10, 20}, new int[]{SurroundProtocol.ROLE_STANDBY, 0}));
        assertEquals(0, SurroundUi.firstCalibratablePeerIndex(
                new int[]{10}, new int[]{SurroundProtocol.ROLE_STANDBY}));
    }
}
