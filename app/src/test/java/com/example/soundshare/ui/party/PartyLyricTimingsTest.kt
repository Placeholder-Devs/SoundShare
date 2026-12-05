package com.example.soundshare.ui.party

import com.example.soundshare.LyricsHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyLyricTimingsTest {

    @Test
    fun build_interpolatesWordTimingsProportionallyAcrossLine() {
        val raw = listOf(
            LyricsHelper.LyricLine(10_000L, "Sub bass pulse builds"),
            LyricsHelper.LyricLine(14_000L, "Drop hits hard"),
        )
        val built = PartyLyricTimings.build(raw, trackDurationMs = 20_000L)

        assertEquals(2, built.cleanLines.size)
        assertEquals(listOf(10_000L, 14_000L), built.lineStartMs)
        assertEquals(listOf(14_000L, 20_000L), built.lineEndMs)

        val firstWords = built.lineWords[0]
        assertEquals(listOf("Sub", "bass", "pulse", "builds"), firstWords.map { it.text })
        assertEquals(10_000L, firstWords.first().startMs)
        assertEquals(14_000L, firstWords.last().endMs)
        for (i in 0 until firstWords.lastIndex) {
            assertTrue(firstWords[i].endMs <= firstWords[i + 1].startMs + 1L)
            assertTrue(firstWords[i].endMs > firstWords[i].startMs)
        }
    }

    @Test
    fun build_parsesEnhancedInlineLrcWordTimestampsAndStripsTags() {
        val raw = listOf(
            LyricsHelper.LyricLine(
                5_000L,
                "<00:05.00>Lights <00:05.80>fade <00:06.50>slowly",
            ),
        )
        val built = PartyLyricTimings.build(raw, trackDurationMs = 10_000L)

        assertEquals("Lights fade slowly", built.cleanLines.single())
        val words = built.lineWords.single()
        assertEquals(3, words.size)
        assertEquals(5_000L, words[0].startMs)
        assertEquals(5_800L, words[0].endMs)
        assertEquals(5_800L, words[1].startMs)
        assertEquals(6_500L, words[1].endMs)
        assertEquals(6_500L, words[2].startMs)
        assertEquals(10_000L, words[2].endMs)
    }
}
