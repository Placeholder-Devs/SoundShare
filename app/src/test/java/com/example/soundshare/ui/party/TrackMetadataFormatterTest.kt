package com.example.soundshare.ui.party

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackMetadataFormatterTest {

    @Test
    fun format_stripsCommonAudioExtensions() {
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Singularity", artist = "Jon Hopkins"),
            TrackMetadataFormatter.format("Singularity.m4a", "Jon Hopkins"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Midnight City", artist = "M83"),
            TrackMetadataFormatter.format("Midnight City.mp3", "M83"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Blurred", artist = "Kiasmos"),
            TrackMetadataFormatter.format("Blurred.flac", "Kiasmos"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Kiara", artist = "Bonobo"),
            TrackMetadataFormatter.format("Kiara.FLAC", "Bonobo"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Intro", artist = "The xx"),
            TrackMetadataFormatter.format("Intro.opus", "The xx"),
        )
    }

    @Test
    fun format_stripsLeadingTrackNumbers() {
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Singularity", artist = "Jon Hopkins"),
            TrackMetadataFormatter.format("01 - Singularity.m4a", "Jon Hopkins"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Blurred", artist = "Kiasmos"),
            TrackMetadataFormatter.format("02. Blurred.flac", "Kiasmos"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Kiara", artist = "Bonobo"),
            TrackMetadataFormatter.format("03 Kiara.mp3", "Bonobo"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Intro", artist = "The xx"),
            TrackMetadataFormatter.format("1. Intro.mp3", "The xx"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Track Two", artist = "Artist"),
            TrackMetadataFormatter.format("disc 1 - 02 Track Two.flac", "Artist"),
        )
    }

    @Test
    fun format_stripsDuplicateLeadingArtistPrefix() {
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Singularity", artist = "Jon Hopkins"),
            TrackMetadataFormatter.format("Jon Hopkins - Singularity.m4a", "Jon Hopkins"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Singularity", artist = "Jon Hopkins"),
            TrackMetadataFormatter.format("01 - Jon Hopkins - Singularity.m4a", "Jon Hopkins"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Singularity", artist = "Jon Hopkins"),
            TrackMetadataFormatter.format("jon hopkins - Singularity.mp3", "Jon Hopkins"),
        )
    }

    @Test
    fun format_cleansUnknownArtist() {
        assertEquals("", TrackMetadataFormatter.sanitizeArtist("Unknown Artist"))
        assertEquals("", TrackMetadataFormatter.sanitizeArtist("  unknown artist  "))
        assertEquals("", TrackMetadataFormatter.sanitizeArtist("   "))
        assertEquals("Jon Hopkins", TrackMetadataFormatter.sanitizeArtist("  Jon Hopkins  "))

        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Singularity", artist = ""),
            TrackMetadataFormatter.format("Singularity.m4a", "Unknown Artist"),
        )
    }

    @Test
    fun format_splitsArtistAndTitleFallbackWhenArtistAndAlbumBlank() {
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Kiara", artist = "Bonobo"),
            TrackMetadataFormatter.format("Bonobo - Kiara.mp3", "", ""),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Kiara", artist = "Bonobo"),
            TrackMetadataFormatter.format("01 - Bonobo - Kiara.mp3", "Unknown Artist", ""),
        )
        // When album metadata exists, avoid splitting a hyphenated song title into an artist.
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Part I - Dawn", artist = ""),
            TrackMetadataFormatter.format("Part I - Dawn.flac", "", "Ambient Works"),
        )
    }

    @Test
    fun format_preservesGenuineNumericSongTitles() {
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "1999", artist = "Prince"),
            TrackMetadataFormatter.format("1999.mp3", "Prince"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "7 Rings", artist = "Ariana Grande"),
            TrackMetadataFormatter.format("7 Rings.m4a", "Ariana Grande"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "1999", artist = "Prince"),
            TrackMetadataFormatter.format("01 - 1999.mp3", "Prince"),
        )
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "21 Guns", artist = "Green Day"),
            TrackMetadataFormatter.format("21 Guns.flac", "Green Day"),
        )
    }

    @Test
    fun format_handlesBlankInputAndRemainingDuration() {
        assertEquals(
            TrackMetadataFormatter.DisplayMetadata(title = "Untitled Track", artist = ""),
            TrackMetadataFormatter.format("   ", ""),
        )
        assertEquals("-4:15", TrackMetadataFormatter.formatRemainingDuration(134_000, 389_000))
        assertEquals("-0:00", TrackMetadataFormatter.formatRemainingDuration(400_000, 389_000))
    }

    @Test
    fun sanitizeTechnicalSubtitleAndAlbum_stripFormatAndCodecLabels() {
        assertEquals("", TrackMetadataFormatter.sanitizeAlbum("Unknown Album"))
        assertEquals("Singularity", TrackMetadataFormatter.sanitizeAlbum("  Singularity  "))
        assertEquals("", TrackMetadataFormatter.sanitizeTechnicalSubtitle("48.0 kHz · Stereo · 16-bit"))
        assertEquals("", TrackMetadataFormatter.sanitizeTechnicalSubtitle("192.0 kHz · Stereo · 24-bit Hi-Res FLAC Lossless"))
        assertEquals("", TrackMetadataFormatter.sanitizeTechnicalSubtitle("48.0 kHz · Stereo · 16-bit Uncompressed PCM"))
        assertEquals("", TrackMetadataFormatter.sanitizeTechnicalSubtitle("FLAC Lossless · Audio Stream"))
        assertEquals("", TrackMetadataFormatter.sanitizeTechnicalSubtitle("MP3 Audio"))
        assertEquals("", TrackMetadataFormatter.sanitizeTechnicalSubtitle("AAC / M4A Audio"))
        assertEquals(
            "Jon Hopkins · Singularity",
            TrackMetadataFormatter.sanitizeTechnicalSubtitle("Jon Hopkins · Singularity"),
        )
        assertEquals(
            "Bonobo",
            TrackMetadataFormatter.sanitizeTechnicalSubtitle("Bonobo · 48.0 kHz · Stereo"),
        )
    }
}
