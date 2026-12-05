package com.example.soundshare.ui.party

import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.StereoChannelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyViewModelTest {

    @Test
    fun telemetryMapper_mapsOnlyRealStatusFields() {
        val status = longArrayOf(
            1L,      // state
            1L,      // play state
            45_000L, // pos ms
            2L,      // devices
            1L,      // clock locked
            1_450L,  // rtt us -> 1.5 ms
            48L,     // clock sigma us -> 48 µs
            125L,    // pll ppm x 100 -> +1.25 ppm
            0L,      // underruns
            1L,      // pll locked
            3L,      // queue len
            0L,      // current index
        )
        val summary = PartyTelemetryMapper.fromNativeStatus(status)
        assertNotNull(summary)
        summary!!
        assertFalse(summary.warningHighlight)
        assertEquals(6, summary.metrics.size)
        assertEquals("1.5 ms", summary.metrics[0].value)
        assertEquals("48 µs", summary.metrics[1].value)
        assertEquals("+1.25 ppm", summary.metrics[2].value)
        assertEquals("0", summary.metrics[3].value)
        assertEquals("Locked", summary.metrics[4].value)
        assertEquals(LedStatus.LIVE, summary.metrics[4].tone)
        assertEquals("Locked", summary.metrics[5].value)
    }

    @Test
    fun viewModel_optimisticRemoveAndUndoRestoresTrackWithoutBridgeCall() {
        var removedIndex = -1
        val bridge = object : NoOpPartyBridge(sampleActiveState()) {
            override fun removeTrack(index: Int) {
                removedIndex = index
            }
        }
        val testScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        try {
            val vm = PartyViewModel(bridge, scope = testScope)

            vm.requestRemoveTrack(1)
            val afterRemove = vm.uiState.value as PartyUiState.Active
            assertEquals(1, afterRemove.queue.size)
            assertEquals("t1", afterRemove.queue.first().id)
            assertEquals("t2", vm.undoCandidate.value?.id)
            assertEquals(-1, removedIndex)

            vm.undoRemoveTrack()
            val afterUndo = vm.uiState.value as PartyUiState.Active
            assertEquals(2, afterUndo.queue.size)
            assertNull(vm.undoCandidate.value)
            assertEquals(-1, removedIndex)

            vm.requestRemoveTrack(1)
            vm.commitPendingRemoval()
            assertEquals(1, removedIndex)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun viewModel_togglesLyricsVisibilityOverride() {
        val bridge = NoOpPartyBridge(sampleActiveState())
        val testScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        try {
            val vm = PartyViewModel(bridge, scope = testScope)

            assertFalse((vm.uiState.value as PartyUiState.Active).lyrics.visible)
            vm.toggleLyricsVisible()
            assertTrue((vm.uiState.value as PartyUiState.Active).lyrics.visible)
        } finally {
            testScope.cancel()
        }
    }

    private fun sampleActiveState() = PartyUiState.Active(
        isHost = true,
        hostIp = "192.168.1.42",
        pairingCode = "482917",
        statusText = "1 phone connected",
        clockLocked = true,
        peers = emptyList(),
        queue = listOf(
            PartyTrackUi("t1", "Track One", "Artist", "Album", 120_000, "2:00", "FLAC Lossless", true, true),
            PartyTrackUi("t2", "Track Two", "Artist", "Album", 180_000, "3:00", "MP3 Audio", true, true),
        ),
        currentTrackIndex = 0,
        isPlaying = true,
        positionMs = 10_000,
        durationMs = 120_000,
        channelMode = StereoChannelMode.STEREO,
    )
}
