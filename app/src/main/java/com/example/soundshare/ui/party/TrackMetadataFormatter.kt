package com.example.soundshare.ui.party

/**
 * Formats track display metadata across the mini-player, full player card, and queue list.
 * Strips raw file extensions (e.g. `.m4a`, `.mp3`, `.flac`) and leading track-number prefixes
 * while preserving genuine numeric song titles (e.g. `1999`, `7 Rings`).
 */
object TrackMetadataFormatter {

    data class DisplayMetadata(
        val title: String,
        val artist: String,
    )

    private val AUDIO_EXTENSION_REGEX = Regex(
        """\.(mp3|m4a|aac|flac|wav|ogg|opus|alac|wma|aiff|webm|3gp|amr)$""",
        RegexOption.IGNORE_CASE,
    )

    // Matches delimiters like "01 - ", "02. ", "1. ", "03_ ", "disc 1 - 02 " or zero-padded "04 Title".
    private val TRACK_NUMBER_PREFIX_REGEX = Regex(
        """^(?:(?:disc|cd)\s*\d+\s*[-._\s]+)?(?:\d{1,3}(?:[-.]\d{1,2})?\s*[-._)]+\s*|0\d\s+)""",
        RegexOption.IGNORE_CASE,
    )

    fun sanitizeArtist(rawArtist: String): String {
        val trimmed = rawArtist.trim()
        return if (trimmed.isBlank() || trimmed.equals("Unknown Artist", ignoreCase = true)) {
            ""
        } else {
            trimmed
        }
    }

    fun format(
        rawTitle: String,
        rawArtist: String = "",
        rawAlbum: String = "",
    ): DisplayMetadata {
        val cleanArtist = sanitizeArtist(rawArtist)
        val cleanAlbum = rawAlbum.trim()

        var title = rawTitle.trim()
        title = title.replace(AUDIO_EXTENSION_REGEX, "").trim()

        // Strip leading track numbers safely (keeps meaningful titles if stripping empties string).
        val numberStripped = title.replaceFirst(TRACK_NUMBER_PREFIX_REGEX, "").trim()
        if (numberStripped.isNotBlank()) {
            title = numberStripped
        }

        // Remove redundant leading "<Artist> - " prefix when artist metadata is already shown.
        if (cleanArtist.isNotEmpty()) {
            val duplicateArtistPrefix = Regex(
                "^${Regex.escape(cleanArtist)}\\s*[-–—:]\\s*",
                RegexOption.IGNORE_CASE,
            )
            val withoutArtist = title.replaceFirst(duplicateArtistPrefix, "").trim()
            if (withoutArtist.isNotBlank()) {
                title = withoutArtist
            }
        }

        // Fallback if artist tag was blank/unknown and filename used "Artist - Title" format.
        val resolvedArtist = if (cleanArtist.isEmpty() && cleanAlbum.isEmpty() && title.contains(" - ")) {
            val parts = title.split(" - ", limit = 2)
            val candidateArtist = parts[0].trim()
            val candidateTitle = parts[1].trim()
            if (candidateArtist.isNotBlank() && candidateTitle.isNotBlank()) {
                title = candidateTitle
                candidateArtist
            } else {
                ""
            }
        } else {
            cleanArtist
        }

        return DisplayMetadata(
            title = title.ifBlank { rawTitle.trim().ifBlank { "Untitled Track" } },
            artist = resolvedArtist,
        )
    }

    fun formatRemainingDuration(positionMs: Int, durationMs: Int): String {
        val remaining = (durationMs - positionMs).coerceAtLeast(0)
        return "-${com.example.soundshare.fileshare.FsProtocol.formatDuration(remaining)}"
    }
}
