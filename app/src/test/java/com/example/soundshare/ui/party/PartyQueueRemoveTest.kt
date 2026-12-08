package com.example.soundshare.ui.party

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Removing songs from the Party queue sheet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PartyQueueRemoveTest {

    @get:Rule
    val compose = createComposeRule()

    private fun track(id: String) = PartyTrackUi(
        id = id,
        title = "Song $id",
        artist = "Artist",
        album = "Album",
        durationMs = 200_000,
        durationText = "3:20",
        formatDesc = "FLAC",
        ready = true,
        canSave = false,
    )

    @Test
    fun deleteButtonRemovesThatRow() {
        val removed = mutableListOf<Int>()
        compose.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                PartyQueueSheetContent(
                    queue = listOf(track("a"), track("b")),
                    currentTrackIndex = 0,
                    isPlaying = false,
                    undoTrack = null,
                    onClose = {},
                    onAddSongs = {},
                    onSelectTrack = {},
                    onMoveTrack = { _, _ -> },
                    onRemoveTrack = { removed += it },
                    onUndoRemove = {},
                    onUndoTimeout = {},
                    onSaveTrack = {},
                )
            }
        }
        compose.onNodeWithTag("party_queue_remove_b").performClick()
        assertEquals(listOf(1), removed)
    }

    @Test
    fun closingTheSheetBeforeUndoResolvesStillCommitsTheRemoval() {
        var commits = 0
        var undos = 0
        var sheetOpen by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                if (sheetOpen) {
                    PartyQueueSheetContent(
                        queue = listOf(track("b")),
                        currentTrackIndex = 0,
                        isPlaying = false,
                        undoTrack = track("a"), // "a" was just removed; Undo is showing
                        onClose = {},
                        onAddSongs = {},
                        onSelectTrack = {},
                        onMoveTrack = { _, _ -> },
                        onRemoveTrack = {},
                        onUndoRemove = { undos++ },
                        onUndoTimeout = { commits++ },
                        onSaveTrack = {},
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(500) // well inside the Undo window
        compose.onNodeWithText("Undo", substring = true, ignoreCase = true).assertExists()
        assertEquals(0, commits)
        compose.runOnUiThread {
            sheetOpen = false
            Snapshot.sendApplyNotifications()
        }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText("Undo", substring = true, ignoreCase = true).assertDoesNotExist()
        assertEquals("closing the sheet commits the pending removal", 1, commits)
        assertEquals(0, undos)
    }
}
