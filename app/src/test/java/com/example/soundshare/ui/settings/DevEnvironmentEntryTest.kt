package com.example.soundshare.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DevEnvironmentEntryTest {

    @Test
    fun fiveQuickTapsOpenTheWorkspace() {
        var now = 1_000L
        val c = DevEnvironmentEntry.TapCounter { now }
        repeat(4) {
            assertFalse(c.onTap())
            now += 300
        }
        assertTrue(c.onTap())
        // The count starts over after opening.
        repeat(4) {
            now += 300
            assertFalse(c.onTap())
        }
    }

    @Test
    fun aSlowTapStartsTheCountOver() {
        var now = 0L
        val c = DevEnvironmentEntry.TapCounter { now }
        repeat(4) {
            c.onTap()
            now += 300
        }
        now += DevEnvironmentEntry.MAX_GAP_MS + 1 // too slow: this tap counts as the first
        assertFalse(c.onTap())
        repeat(3) {
            now += 300
            assertFalse(c.onTap())
        }
        now += 300
        assertTrue(c.onTap())
    }

    @Test
    fun opensTheDevenvActivityByName() {
        assertEquals(
            "com.example.soundshare.devenv.DevEnvironmentActivity",
            DevEnvironmentEntry.ACTIVITY_CLASS,
        )
    }
}
