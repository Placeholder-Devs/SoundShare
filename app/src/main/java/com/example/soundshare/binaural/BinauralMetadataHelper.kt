package com.example.soundshare.binaural

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.soundshare.FileQueueItem
import com.example.soundshare.LyricsHelper
import com.example.soundshare.SettingsFragment
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.ui.binaural.BinauralSharedMediaState
import com.example.soundshare.ui.party.PartyLyricTimings
import com.example.soundshare.ui.party.TrackMetadataFormatter
import com.example.soundshare.ui.state.PartyLyricsUi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Off-main-thread track metadata, bounded album-artwork, and synced-lyrics helper
 * feeding SoundShare's shared `FloatingGlassMediaBar` and `SharedMusicPlayerScreen`.
 */
object BinauralMetadataHelper {

    private const val MAX_ARTWORK_DIM_PX = 512

    data class ExtractedMedia(
        val sharedMedia: BinauralSharedMediaState,
        val displayName: String,
        val durationMs: Long,
        val containerExt: String,
        val queueItem: FileQueueItem,
    )

    suspend fun extractMetadata(
        context: Context,
        uri: Uri,
        explicitDisplayName: String? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): ExtractedMedia = withContext(ioDispatcher) {
        val appCtx = context.applicationContext ?: context
        val queried = queryOpenableInfo(appCtx, uri)
        val resolvedFileName = explicitDisplayName?.takeIf { it.isNotBlank() }
            ?: queried.displayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Audio Track"

        var rawTitle = ""
        var rawArtist = ""
        var rawAlbum = ""
        var durationMs = 0L
        var mimeType = ""
        var embeddedArt: ByteArray? = null

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(appCtx, uri)
            rawTitle = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty()
            rawArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
                .ifBlank { mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty() }
            rawAlbum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty()
            durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            mimeType = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            embeddedArt = mmr.embeddedPicture
        } catch (_: Throwable) {
            // Gracefully fall back to filename / content resolver metadata on unsupported containers or JVM tests.
        } finally {
            runCatching { mmr.release() }
        }

        val cleaned = TrackMetadataFormatter.format(
            rawTitle = rawTitle.ifBlank { resolvedFileName },
            rawArtist = rawArtist,
            rawAlbum = rawAlbum,
        )
        val cleanAlbum = TrackMetadataFormatter.sanitizeAlbum(rawAlbum)
        val subtitle = listOfNotNull(
            cleaned.artist.takeIf { it.isNotBlank() },
            cleanAlbum.takeIf { it.isNotBlank() && !it.equals(cleaned.artist, ignoreCase = true) },
        ).joinToString(" · ")

        var artError = false
        val bitmap: Bitmap? = if (embeddedArt != null && embeddedArt.isNotEmpty()) {
            val decoded = decodeBoundedBitmap(embeddedArt, MAX_ARTWORK_DIM_PX)
            if (decoded == null || decoded.isRecycled || decoded.width <= 0 || decoded.height <= 0) {
                artError = true
                null
            } else {
                decoded
            }
        } else {
            null
        }

        val trackId = "binaural_" + shortHash(uri.toString())
        val localFilePath = if ("file".equals(uri.scheme, ignoreCase = true)) uri.path else null
        val durationIntMs = durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val resolvedMime = mimeType.ifBlank {
            runCatching { appCtx.contentResolver.getType(uri) }.getOrNull().orEmpty()
        }
        val ext = resolveExtension(resolvedFileName, resolvedMime)

        val queueItem = FileQueueItem(
            trackId,
            cleaned.title,
            cleaned.artist,
            cleanAlbum,
            queried.sizeBytes,
            resolvedMime,
            durationIntMs,
            FsProtocol.formatDuration(durationIntMs),
            "",
            uri,
            localFilePath,
            true,
        )

        val sharedMedia = BinauralSharedMediaState(
            trackId = trackId,
            title = cleaned.title,
            artist = cleaned.artist,
            album = cleanAlbum,
            subtitle = subtitle,
            albumArt = bitmap,
            isAlbumArtError = artError,
            lyrics = PartyLyricsUi(),
        )

        ExtractedMedia(
            sharedMedia = sharedMedia,
            displayName = resolvedFileName,
            durationMs = durationMs,
            containerExt = ext,
            queueItem = queueItem,
        )
    }

    fun fetchLyrics(
        context: Context,
        queueItem: FileQueueItem,
        trackDurationMs: Long,
        currentPositionMs: () -> Long,
        currentlyVisible: () -> Boolean,
        onLyricsUpdated: (PartyLyricsUi) -> Unit,
    ) {
        val appCtx = context.applicationContext ?: context
        onLyricsUpdated(
            PartyLyricsUi(
                visible = currentlyVisible(),
                loading = true,
            ),
        )
        LyricsHelper.fetchLyrics(
            appCtx,
            queueItem,
            object : LyricsHelper.LyricsCallback {
                override fun onLyricsLoaded(lyrics: LyricsHelper.ParsedLyrics?) {
                    if (lyrics == null) {
                        onLyricsUpdated(PartyLyricsUi(visible = currentlyVisible()))
                        return
                    }
                    val posMs = currentPositionMs().coerceAtLeast(0L)
                    val built = PartyLyricTimings.build(lyrics.lines, trackDurationMs.coerceAtLeast(0L))
                    val activeIdx = lyrics.getActiveLineIndex(posMs)
                    val activeText = built.cleanLines.getOrNull(activeIdx)
                        ?: PartyLyricTimings.stripEnhancedTags(lyrics.getActiveLineText(posMs))
                    onLyricsUpdated(
                        PartyLyricsUi(
                            visible = currentlyVisible(),
                            optInRequired = false,
                            loading = false,
                            isSynced = lyrics.isSynced,
                            source = lyrics.source,
                            lines = built.cleanLines,
                            activeLineIndex = activeIdx,
                            activeLineText = activeText,
                            plainText = lyrics.plainText,
                            lineStartMs = built.lineStartMs,
                            lineEndMs = built.lineEndMs,
                            lineWords = built.lineWords,
                        ),
                    )
                }

                override fun onLyricsError(message: String?) {
                    if (LyricsHelper.ERROR_ONLINE_LYRICS_DISABLED == message) {
                        onLyricsUpdated(
                            PartyLyricsUi(
                                visible = true,
                                optInRequired = true,
                                loading = false,
                            ),
                        )
                    } else {
                        onLyricsUpdated(PartyLyricsUi(visible = currentlyVisible()))
                    }
                }
            },
        )
    }

    fun enableOnlineLyricsAndRetry(
        context: Context,
        queueItem: FileQueueItem,
        trackDurationMs: Long,
        currentPositionMs: () -> Long,
        currentlyVisible: () -> Boolean,
        onLyricsUpdated: (PartyLyricsUi) -> Unit,
    ) {
        val appCtx = context.applicationContext ?: context
        runCatching { SettingsFragment.setOnlineLyricsEnabled(appCtx, true) }
        fetchLyrics(
            context = appCtx,
            queueItem = queueItem,
            trackDurationMs = trackDurationMs,
            currentPositionMs = currentPositionMs,
            currentlyVisible = currentlyVisible,
            onLyricsUpdated = onLyricsUpdated,
        )
    }

    fun updateLyricsActiveLine(lyrics: PartyLyricsUi, positionMs: Long): PartyLyricsUi {
        if (!lyrics.isSynced || lyrics.lineStartMs.isEmpty()) return lyrics
        val starts = lyrics.lineStartMs
        var activeIdx = -1
        for (i in starts.indices) {
            if (positionMs >= starts[i]) {
                activeIdx = i
            } else {
                break
            }
        }
        if (activeIdx == lyrics.activeLineIndex) return lyrics
        val activeText = if (activeIdx in lyrics.lines.indices) {
            lyrics.lines[activeIdx]
        } else {
            ""
        }
        return lyrics.copy(
            activeLineIndex = activeIdx,
            activeLineText = activeText,
        )
    }

    private data class OpenableQueryResult(
        val displayName: String? = null,
        val sizeBytes: Long = 0L,
    )

    private fun queryOpenableInfo(context: Context, uri: Uri): OpenableQueryResult {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    OpenableQueryResult(displayName = name, sizeBytes = size.coerceAtLeast(0L))
                } else {
                    OpenableQueryResult()
                }
            } ?: OpenableQueryResult()
        }.getOrDefault(OpenableQueryResult())
    }

    private fun decodeBoundedBitmap(data: ByteArray, maxDimPx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxDimPx * 2 ||
                bounds.outHeight / sampleSize > maxDimPx * 2
            ) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        }.getOrNull()
    }

    internal fun resolveExtension(displayName: String, mimeType: String): String {
        val dot = displayName.lastIndexOf('.')
        if (dot >= 0 && dot + 1 < displayName.length) {
            val candidate = displayName.substring(dot + 1).lowercase()
            if (candidate.length in 1..8 && candidate.all { it.isLetterOrDigit() }) {
                return candidate
            }
        }
        return when (mimeType.lowercase()) {
            "audio/eac3", "audio/eac3-joc" -> "ec3"
            "audio/ac3" -> "ac3"
            "audio/mp4", "audio/m4a", "video/mp4" -> "m4a"
            "audio/flac" -> "flac"
            "audio/mpeg" -> "mp3"
            "audio/ogg", "audio/opus" -> "ogg"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/x-matroska", "audio/webm" -> "mka"
            else -> ""
        }
    }

    private fun shortHash(input: String): String {
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            buildString(16) {
                for (i in 0 until 8) {
                    val b = digest[i].toInt() and 0xFF
                    append(HEX_CHARS[b ushr 4])
                    append(HEX_CHARS[b and 0x0F])
                }
            }
        }.getOrElse { input.hashCode().toUInt().toString(16) }
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
