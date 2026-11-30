package com.example.soundshare.surround;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** JVM tests for the pure calibration helpers (SPEC §13): source choice, buffer plan, timing. */
public class SurroundCalibrationTest {

    private static final long S = 1_000_000_000L; // 1 s in ns

    @Test
    public void audioSourceFallsBackToVoiceRecognition() {
        assertEquals(SurroundCalibration.SOURCE_UNPROCESSED, SurroundCalibration.chooseAudioSource("true"));
        assertEquals(SurroundCalibration.SOURCE_UNPROCESSED, SurroundCalibration.chooseAudioSource(" TRUE "));
        assertEquals(SurroundCalibration.SOURCE_VOICE_RECOGNITION, SurroundCalibration.chooseAudioSource("false"));
        assertEquals(SurroundCalibration.SOURCE_VOICE_RECOGNITION, SurroundCalibration.chooseAudioSource(null));
        assertEquals(SurroundCalibration.SOURCE_VOICE_RECOGNITION, SurroundCalibration.chooseAudioSource(""));
        // The Android constants these mirror.
        assertEquals(9, SurroundCalibration.SOURCE_UNPROCESSED);
        assertEquals(6, SurroundCalibration.SOURCE_VOICE_RECOGNITION);
    }

    @Test
    public void sixSpeakerPlanIsOneBufferOf4100Ms() {
        long now = 100 * S;
        long start = now + 1_500_000_000L; // CAL_ARM leads capture_start by 1.5 s
        SurroundCalibration.Plan p = SurroundCalibration.plan(now, start, 3500);
        assertEquals(start - 500_000_000L, p.startAtNs);
        assertEquals(196_800, p.samples); // (0.5 + 3.5 + 0.1) s × 48 000
        assertTrue(SurroundCalibration.covers(p.startAtNs, p.samples, start, 3500));
    }

    @Test
    public void smallestPlanAndLateArm() {
        long now = 50 * S;
        SurroundCalibration.Plan one = SurroundCalibration.plan(now, now + 2 * S, 1000);
        assertEquals(76_800, one.samples); // 0.5 + 1.0 + 0.1 s
        // CAL_ARM arrived only 200 ms before capture_start: start now, shorter pre-roll.
        SurroundCalibration.Plan late = SurroundCalibration.plan(now, now + 200_000_000L, 2000);
        assertEquals(now, late.startAtNs);
        assertEquals(110_400, late.samples); // 0.2 + 2.0 + 0.1 s
        // Too late, or out-of-range durations.
        assertNull(SurroundCalibration.plan(now, now, 2000));
        assertNull(SurroundCalibration.plan(now, now - 1, 2000));
        assertNull(SurroundCalibration.plan(now, now + S, 999));
        assertNull(SurroundCalibration.plan(now, now + S, 3501));
    }

    @Test
    public void planNeverExceedsTheCap() {
        for (int d = 1000; d <= 3500; d += 500) {
            SurroundCalibration.Plan p = SurroundCalibration.plan(0, 10 * S, d);
            assertTrue(p.samples <= SurroundCalibration.MAX_SAMPLES);
            assertTrue(SurroundCalibration.covers(p.startAtNs, p.samples, 10 * S, d));
        }
    }

    @Test
    public void firstSampleTimeFromAudioTimestamp() {
        // Frame 48 000 was captured at t = 10 s → pcm[0] (frame 0) at 9 s.
        assertEquals(9 * S, SurroundCalibration.firstSampleNs(10 * S, 48_000, 0));
        // pcm[0] is frame 480 of the stream.
        assertEquals(9 * S + 10_000_000L, SurroundCalibration.firstSampleNs(10 * S, 48_000, 480));
        assertEquals(0, SurroundCalibration.firstSampleNs(1000, 48_000, 0)); // non-positive → failed
    }

    @Test
    public void coverage() {
        long start = 20 * S;
        assertTrue(SurroundCalibration.covers(start, 96_000, start, 2000));
        assertFalse(SurroundCalibration.covers(start, 95_999, start, 2000));
        assertFalse(SurroundCalibration.covers(start + 1, 200_000, start, 2000));
        assertFalse(SurroundCalibration.covers(0, 200_000, start, 2000));
    }

    @Test
    public void resultAndProgressTexts() {
        assertEquals("FL: +7.31 ms applied", SurroundCalibration.slotResult(0, 7312, 0));
        assertEquals("SL (RL): not detected, unchanged", SurroundCalibration.slotResult(4, 0, 1));
        assertEquals("FC: aborted: timeout", SurroundCalibration.slotResult(2, 0, 18));
        long start = 10 * S;
        assertTrue(SurroundCalibration.progress(start - 1_200_000_000L, start, 2000).contains("1.2 s"));
        assertTrue(SurroundCalibration.progress(start + S, start, 2000).contains("listening"));
        assertTrue(SurroundCalibration.progress(start + 3 * S, start, 2000).contains("analysing"));
    }

    @Test
    public void peerCapsAddMicCalibratorOnlyWithAMicrophone() {
        assertEquals(0x2f, SurroundProtocol.peerCaps(false));
        assertEquals(0x3f, SurroundProtocol.peerCaps(true));
    }
}
