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

    private val TECHNICAL_TOKEN_REGEX = Regex(
        """^(?:(?:mp3|m4a|aac|flac|wav|ogg|opus|alac|wma|aiff|pcm|hi-?res|uncompressed|lossless|float|stereo|mono)\b(?:\s*[/·-]?\s*(?:mp3|m4a|aac|flac|wav|ogg|opus|alac|wma|aiff|pcm|hi-?res|uncompressed|audio|lossless|stream|float|stereo|mono|\d+-bit))*|audio(?:\s+stream)?|\d+(?:\.\d+)?\s*k?hz(?:\s+hi-?res)?|\d+\s*kbps|\d+-bit(?:\s+(?:uncompressed|hi-?res|pcm|flac|lossless|float))*|5\.1(?:\s+surround)?|full\s+duplex(?:\s+stream)?)$""",
        RegexOption.IGNORE_CASE,
    )

    fun sanitizeArtist(rawArtist: String): String {
        val trimmed = rawArtist.trim()
        return if (
            trimmed.isBlank() ||
            trimmed.equals("Unknown Artist", ignoreCase = true) ||
            TECHNICAL_TOKEN_REGEX.matches(trimmed)
        ) {
            ""
        } else {
            trimmed
        }
    }

    fun sanitizeAlbum(rawAlbum: String): String {
        val trimmed = rawAlbum.trim()
        return if (
            trimmed.isBlank() ||
            trimmed.equals("Unknown Album", ignoreCase = true) ||
            TECHNICAL_TOKEN_REGEX.matches(trimmed)
        ) {
            ""
        } else {
            trimmed
        }
    }

    /**
     * Removes raw audio codec/format/technical segments (e.g. `MP3 Audio`, `48.0 kHz`, `FLAC Lossless`)
     * from a combined subtitle string so only clean artist/album metadata remains.
     */
    fun sanitizeTechnicalSubtitle(rawSubtitle: String): String {
        val segments = rawSubtitle
            .split("·", "—", "–")
            .map { it.trim() }
            .filter { part ->
                part.isNotBlank() &&
                    !part.equals("Unknown Artist", ignoreCase = true) &&
                    !part.equals("Unknown Album", ignoreCase = true) &&
                    !TECHNICAL_TOKEN_REGEX.matches(part)
            }
        return segments.joinToString(" · ")
    }

    fun format(
        rawTitle: String,
        rawArtist: String = "",
        rawAlbum: String = "",
    ): DisplayMetadata {
        val cleanArtist = sanitizeArtist(rawArtist)
        val cleanAlbum = sanitizeAlbum(rawAlbum)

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
            val candidateArtist = sanitizeArtist(parts[0])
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
