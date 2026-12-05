package com.example.soundshare.ui.party

import com.example.soundshare.LyricsHelper
import com.example.soundshare.ui.state.PartyLyricWordUi
import com.example.soundshare.ui.state.PartyLyricsUi

/**
 * Computes clean display lines and word-level timing spans from parsed LRC lines.
 * Uses inline Enhanced LRC word tags (`<mm:ss.xx>`) when present, and falls back to
 * character-weighted interpolation across each line's start/end interval.
 */
object PartyLyricTimings {

    private val ENHANCED_WORD_TAG = Regex("<(\\d{2}):(\\d{2})(?:\\.(\\d{1,3}))?>")
    private val WHITESPACE = Regex("\\s+")

    data class BuiltLyricsTimings(
        val cleanLines: List<String>,
        val lineStartMs: List<Long>,
        val lineEndMs: List<Long>,
        val lineWords: List<List<PartyLyricWordUi>>,
    )

    fun build(
        rawLines: List<LyricsHelper.LyricLine>,
        trackDurationMs: Long,
    ): BuiltLyricsTimings {
        if (rawLines.isEmpty()) {
            return BuiltLyricsTimings(emptyList(), emptyList(), emptyList(), emptyList())
        }

        val cleanLines = ArrayList<String>(rawLines.size)
        val starts = ArrayList<Long>(rawLines.size)
        val ends = ArrayList<Long>(rawLines.size)
        val wordsPerLine = ArrayList<List<PartyLyricWordUi>>(rawLines.size)

        for (i in rawLines.indices) {
            val lineStart = rawLines[i].timeMs.coerceAtLeast(0L)
            val rawEnd = if (i + 1 < rawLines.size) {
                rawLines[i + 1].timeMs.coerceAtLeast(lineStart + 450L)
            } else {
                maxOf(lineStart + 4_500L, trackDurationMs)
            }
            val lineEnd = rawEnd.coerceAtLeast(lineStart + 450L)

            val rawText = rawLines[i].text.orEmpty()
            val cleaned = stripEnhancedTags(rawText)
            cleanLines.add(cleaned)
            starts.add(lineStart)
            ends.add(lineEnd)
            wordsPerLine.add(
                parseOrInterpolateWords(
                    rawLine = rawText,
                    cleanLine = cleaned,
                    lineStartMs = lineStart,
                    lineEndMs = lineEnd,
                ),
            )
        }

        return BuiltLyricsTimings(
            cleanLines = cleanLines,
            lineStartMs = starts,
            lineEndMs = ends,
            lineWords = wordsPerLine,
        )
    }

    fun stripEnhancedTags(raw: String): String =
        raw.replace(ENHANCED_WORD_TAG, " ")
            .replace(WHITESPACE, " ")
            .trim()

    fun resolveWordsForLine(
        lyrics: PartyLyricsUi,
        lineIndex: Int,
        fallbackPositionMs: Long,
    ): List<PartyLyricWordUi> {
        val explicit = lyrics.lineWords.getOrNull(lineIndex)
        if (!explicit.isNullOrEmpty()) return explicit

        val text = lyrics.lines.getOrNull(lineIndex).orEmpty().trim()
        if (text.isEmpty()) return emptyList()

        val startMs = lyrics.lineStartMs.getOrNull(lineIndex)
            ?: syntheticLineStart(lineIndex, lyrics.activeLineIndex, fallbackPositionMs)
        val endMs = lyrics.lineEndMs.getOrNull(lineIndex)
            ?: (startMs + 3_600L)
        return interpolateWords(text, startMs, endMs.coerceAtLeast(startMs + 450L))
    }

    internal fun parseOrInterpolateWords(
        rawLine: String,
        cleanLine: String,
        lineStartMs: Long,
        lineEndMs: Long,
    ): List<PartyLyricWordUi> {
        val matches = ENHANCED_WORD_TAG.findAll(rawLine).toList()
        if (matches.isEmpty()) {
            return interpolateWords(cleanLine, lineStartMs, lineEndMs)
        }

        val parsed = ArrayList<Pair<Long, String>>()
        // Include any words appearing before the first inline tag
        if (matches.first().range.first > 0) {
            val prefix = rawLine.substring(0, matches.first().range.first).trim()
            if (prefix.isNotEmpty()) {
                parsed.add(lineStartMs to prefix)
            }
        }
        for (idx in matches.indices) {
            val m = matches[idx]
            val tagMs = parseTagMs(m)
            val segStart = m.range.last + 1
            val segEnd = if (idx + 1 < matches.size) matches[idx + 1].range.first else rawLine.length
            val segment = rawLine.substring(segStart, segEnd).trim()
            if (segment.isNotEmpty()) {
                parsed.add(tagMs to segment)
            }
        }
        if (parsed.isEmpty()) {
            return interpolateWords(cleanLine, lineStartMs, lineEndMs)
        }

        val result = ArrayList<PartyLyricWordUi>()
        for (idx in parsed.indices) {
            val (segStartMs, segText) = parsed[idx]
            val segEndMs = if (idx + 1 < parsed.size) {
                parsed[idx + 1].first.coerceAtLeast(segStartMs + 120L)
            } else {
                lineEndMs.coerceAtLeast(segStartMs + 250L)
            }
            val subWords = segText.split(WHITESPACE).filter { it.isNotEmpty() }
            if (subWords.size <= 1) {
                if (segText.isNotEmpty()) {
                    result.add(PartyLyricWordUi(segText, segStartMs, segEndMs))
                }
            } else {
                result.addAll(interpolateWords(segText, segStartMs, segEndMs))
            }
        }
        return result
    }

    internal fun interpolateWords(
        cleanLine: String,
        lineStartMs: Long,
        lineEndMs: Long,
    ): List<PartyLyricWordUi> {
        val tokens = cleanLine.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        val totalSpan = (lineEndMs - lineStartMs).coerceAtLeast(tokens.size * 120L)
        val weights = tokens.map { wordWeight(it) }
        val totalWeight = weights.sum().coerceAtLeast(1.0)

        var cursorMs = lineStartMs.toDouble()
        val out = ArrayList<PartyLyricWordUi>(tokens.size)
        for (i in tokens.indices) {
            val start = cursorMs.toLong()
            val slice = (weights[i] / totalWeight) * totalSpan
            val next = if (i == tokens.lastIndex) {
                (lineStartMs + totalSpan)
            } else {
                (cursorMs + slice).toLong().coerceAtLeast(start + 80L)
            }
            cursorMs += slice
            out.add(
                PartyLyricWordUi(
                    text = tokens[i],
                    startMs = start,
                    endMs = next.coerceAtLeast(start + 80L),
                ),
            )
        }
        return out
    }

    private fun wordWeight(token: String): Double {
        var w = token.length.coerceAtLeast(2).toDouble() + 1.2
        val last = token.lastOrNull()
        if (last == ',' || last == ';' || last == ':') w += 1.5
        if (last == '.' || last == '!' || last == '?') w += 2.2
        return w
    }

    private fun parseTagMs(match: MatchResult): Long {
        val min = match.groupValues[1].toLongOrNull() ?: 0L
        val sec = match.groupValues[2].toLongOrNull() ?: 0L
        val frac = match.groupValues[3]
        val ms = when (frac.length) {
            0 -> 0L
            1 -> (frac.toLongOrNull() ?: 0L) * 100L
            2 -> (frac.toLongOrNull() ?: 0L) * 10L
            else -> frac.substring(0, 3).toLongOrNull() ?: 0L
        }
        return (min * 60L + sec) * 1000L + ms
    }

    private fun syntheticLineStart(
        lineIndex: Int,
        activeIndex: Int,
        positionMs: Long,
    ): Long {
        val anchor = if (activeIndex >= 0) activeIndex else 0
        // Position the active line halfway through its synthetic span at playback positionMs
        val deltaLines = lineIndex - anchor
        return (positionMs - 1_500L) + deltaLines * 3_600L
    }
}
