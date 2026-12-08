package com.example.soundshare.binaural

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.soundshare.R
import com.example.soundshare.ui.binaural.HrirChannelLayout
import com.example.soundshare.ui.binaural.HrirPresetInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil

/**
 * Manages bundled HRIR WAV presets (`R.raw.hrir_*`) and user-imported custom WAV presets
 * persisted under `context.filesDir/hrir_presets/` with an `index.json` metadata manifest.
 *
 * WAV headers are parsed in pure Kotlin so preset listing and validation work safely on JVM
 * without requiring the native Rust library.
 */
open class HrirPresetRepository(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    data class LoadedPresetBytes(
        val info: HrirPresetInfo,
        val wavBytes: ByteArray,
        val orderHint: Int = NativeBinauralEngine.HESUVI_ORDER_AUTO,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is LoadedPresetBytes) return false
            return info == other.info &&
                orderHint == other.orderHint &&
                wavBytes.contentEquals(other.wavBytes)
        }

        override fun hashCode(): Int {
            var result = info.hashCode()
            result = 31 * result + wavBytes.contentHashCode()
            result = 31 * result + orderHint
            return result
        }
    }

    private data class BundledSpec(
        val id: String,
        val resId: Int,
        val displayName: String,
        val fallbackLayout: HrirChannelLayout,
        val fallbackRate: Int,
        val fallbackLength: Int,
    )

    private val appContext: Context = context.applicationContext ?: context
    private val storageDir: File = File(appContext.filesDir, STORAGE_DIR_NAME)
    private val indexFile: File = File(storageDir, INDEX_FILE_NAME)
    private val mutex = Mutex()
    private val bundledInfoCache = LinkedHashMap<String, HrirPresetInfo>()

    private val bundledSpecs: List<BundledSpec> = listOf(
        BundledSpec(
            id = ID_ATMOS,
            resId = R.raw.hrir_atmos,
            displayName = "Dolby Atmos",
            fallbackLayout = HrirChannelLayout.HESUVI_14CH,
            fallbackRate = 48_000,
            fallbackLength = 512,
        ),
        BundledSpec(
            id = ID_DTS,
            resId = R.raw.hrir_dts_spacious_earbuds,
            displayName = "DTS Spacious Earbuds",
            fallbackLayout = HrirChannelLayout.HESUVI_14CH,
            fallbackRate = 48_000,
            fallbackLength = 512,
        ),
        BundledSpec(
            id = ID_OAL,
            resId = R.raw.hrir_oal_dflt,
            displayName = "OpenAL Soft Default",
            fallbackLayout = HrirChannelLayout.HESUVI_7CH_SYMMETRIC,
            fallbackRate = 48_000,
            fallbackLength = 64,
        ),
    )

    open fun defaultPresetId(): String = ID_DTS

    open suspend fun listPresets(): List<HrirPresetInfo> = withContext(ioDispatcher) {
        val out = ArrayList<HrirPresetInfo>(bundledSpecs.size + 4)

        for (spec in bundledSpecs) {
            val cached = mutex.withLock { bundledInfoCache[spec.id] }
            if (cached != null) {
                out.add(cached)
                continue
            }
            val parsed = runCatching {
                val bytes = readBundledBytes(spec)
                parseWavHeader(
                    bytes = bytes,
                    id = spec.id,
                    name = spec.displayName,
                    isBundled = true,
                )
            }.getOrElse {
                HrirPresetInfo(
                    id = spec.id,
                    name = spec.displayName,
                    sampleRate = TARGET_SAMPLE_RATE,
                    originalSampleRate = spec.fallbackRate,
                    layout = spec.fallbackLayout,
                    impulseLength = spec.fallbackLength,
                    isBundled = true,
                )
            }
            mutex.withLock { bundledInfoCache[spec.id] = parsed }
            out.add(parsed)
        }

        val customPresets = mutex.withLock { readOrRebuildCustomPresetsLocked() }
        out.addAll(customPresets)
        out
    }

    open suspend fun loadPresetBytes(id: String): Result<LoadedPresetBytes> = withContext(ioDispatcher) {
        runCatching {
            val bundled = bundledSpecs.firstOrNull { it.id == id }
            if (bundled != null) {
                val bytes = readBundledBytes(bundled)
                val info = parseWavHeader(
                    bytes = bytes,
                    id = bundled.id,
                    name = bundled.displayName,
                    isBundled = true,
                )
                mutex.withLock { bundledInfoCache[bundled.id] = info }
                return@runCatching LoadedPresetBytes(
                    info = info,
                    wavBytes = bytes,
                    orderHint = NativeBinauralEngine.HESUVI_ORDER_AUTO,
                )
            }

            if (id.startsWith(CUSTOM_PREFIX)) {
                val stem = sanitizeStem(id.removePrefix(CUSTOM_PREFIX))
                val wavFile = File(storageDir, "$stem.wav")
                if (!wavFile.isFile) {
                    throw IllegalArgumentException("Custom HRIR preset not found: $id")
                }
                val bytes = wavFile.readBytes()
                val indexedName = mutex.withLock {
                    readIndexEntriesLocked().firstOrNull { it.id == id }?.name
                } ?: stem
                val info = parseWavHeader(
                    bytes = bytes,
                    id = id,
                    name = indexedName,
                    isBundled = false,
                )
                return@runCatching LoadedPresetBytes(
                    info = info,
                    wavBytes = bytes,
                    orderHint = NativeBinauralEngine.HESUVI_ORDER_AUTO,
                )
            }

            throw IllegalArgumentException("Unknown HRIR preset id: $id")
        }
    }

    open suspend fun importWav(uriString: String, displayName: String? = null): Result<LoadedPresetBytes> =
        withContext(ioDispatcher) {
            runCatching {
                val uri = Uri.parse(uriString)
                val bytes = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    readStreamBounded(stream, MAX_WAV_BYTES)
                } ?: throw IllegalStateException("Unable to open WAV URI: $uriString")

                val resolvedName = resolveDisplayName(uri, displayName)
                val stem = buildCustomStem(resolvedName)
                val id = CUSTOM_PREFIX + stem

                val info = parseWavHeader(
                    bytes = bytes,
                    id = id,
                    name = resolvedName,
                    isBundled = false,
                )

                mutex.withLock {
                    if (!storageDir.exists()) {
                        storageDir.mkdirs()
                    }
                    File(storageDir, "$stem.wav").writeBytes(bytes)
                    val entries = readIndexEntriesLocked()
                        .filterNot { it.id == id }
                        .toMutableList()
                    entries.add(info)
                    writeIndexEntriesLocked(entries)
                }

                LoadedPresetBytes(
                    info = info,
                    wavBytes = bytes,
                    orderHint = NativeBinauralEngine.HESUVI_ORDER_AUTO,
                )
            }
        }

    open suspend fun deletePreset(id: String): Boolean = withContext(ioDispatcher) {
        if (!id.startsWith(CUSTOM_PREFIX)) {
            return@withContext false
        }
        val stem = runCatching { sanitizeStem(id.removePrefix(CUSTOM_PREFIX)) }.getOrNull()
            ?: return@withContext false

        mutex.withLock {
            val wavFile = File(storageDir, "$stem.wav")
            val deletedFile = !wavFile.exists() || wavFile.delete()
            val entries = readIndexEntriesLocked()
            val filtered = entries.filterNot { it.id == id }
            if (filtered.size != entries.size) {
                writeIndexEntriesLocked(filtered)
            }
            deletedFile && filtered.size != entries.size
        }
    }

    private fun readBundledBytes(spec: BundledSpec): ByteArray {
        return appContext.resources.openRawResource(spec.resId).use { stream ->
            readStreamBounded(stream, MAX_WAV_BYTES)
        }
    }

    private fun readOrRebuildCustomPresetsLocked(): List<HrirPresetInfo> {
        if (!storageDir.isDirectory) return emptyList()

        val indexedById = readIndexEntriesLocked().associateBy { it.id }
        val wavFiles = storageDir.listFiles { file ->
            file.isFile && file.name.endsWith(".wav", ignoreCase = true)
        }?.sortedBy { it.name } ?: emptyList()

        if (wavFiles.isEmpty()) return emptyList()

        val validPresets = ArrayList<HrirPresetInfo>(wavFiles.size)
        var dirty = false
        for (wavFile in wavFiles) {
            val id = CUSTOM_PREFIX + wavFile.nameWithoutExtension
            val cached = indexedById[id]
            if (cached != null) {
                validPresets.add(cached)
            } else {
                val parsed = runCatching {
                    parseWavHeader(
                        bytes = wavFile.readBytes(),
                        id = id,
                        name = wavFile.nameWithoutExtension,
                        isBundled = false,
                    )
                }.getOrNull()
                if (parsed != null) {
                    validPresets.add(parsed)
                    dirty = true
                }
            }
        }

        if (dirty || validPresets.size != indexedById.size) {
            runCatching { writeIndexEntriesLocked(validPresets) }
        }
        return validPresets
    }

    private fun readIndexEntriesLocked(): List<HrirPresetInfo> {
        if (!indexFile.isFile) return emptyList()
        return runCatching {
            val raw = indexFile.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching emptyList()
            val array = JSONArray(raw)
            val list = ArrayList<HrirPresetInfo>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").takeIf { it.startsWith(CUSTOM_PREFIX) } ?: continue
                val name = obj.optString("name", "").takeIf { it.isNotBlank() } ?: continue
                val sr = obj.optInt("sampleRate", TARGET_SAMPLE_RATE)
                val origSr = obj.optInt("originalSampleRate", sr)
                val layoutName = obj.optString("layout", HrirChannelLayout.HESUVI_14CH.name)
                val layout = runCatching { HrirChannelLayout.valueOf(layoutName) }
                    .getOrDefault(HrirChannelLayout.HESUVI_14CH)
                val len = obj.optInt("impulseLength", 256).coerceAtLeast(1)
                list.add(
                    HrirPresetInfo(
                        id = id,
                        name = name,
                        sampleRate = sr,
                        originalSampleRate = origSr,
                        layout = layout,
                        impulseLength = len,
                        isBundled = false,
                    ),
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun writeIndexEntriesLocked(entries: List<HrirPresetInfo>) {
        if (!storageDir.exists()) {
            storageDir.mkdirs()
        }
        val array = JSONArray()
        for (entry in entries) {
            val obj = JSONObject().apply {
                put("id", entry.id)
                put("name", entry.name)
                put("sampleRate", entry.sampleRate)
                put("originalSampleRate", entry.originalSampleRate)
                put("layout", entry.layout.name)
                put("impulseLength", entry.impulseLength)
            }
            array.put(obj)
        }
        indexFile.writeText(array.toString(), StandardCharsets.UTF_8)
    }

    private fun resolveDisplayName(uri: Uri, explicitName: String?): String {
        val raw = explicitName?.takeIf { it.isNotBlank() }
            ?: queryContentDisplayName(uri)
            ?: uri.lastPathSegment
            ?: "Custom HRIR"
        val stripped = raw.substringAfterLast('/').substringAfterLast(':')
        return stripped.removeSuffix(".wav").removeSuffix(".WAV").ifBlank { "Custom HRIR" }
    }

    private fun queryContentDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    private fun buildCustomStem(displayName: String): String {
        val slug = displayName
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(32)
            .ifBlank { "hrir" }
        val suffix = UUID.randomUUID().toString().substring(0, 8)
        return "${slug}_$suffix"
    }

    private fun sanitizeStem(stem: String): String {
        val clean = stem.replace(Regex("[^a-zA-Z0-9_-]"), "")
        require(clean.isNotEmpty() && clean == stem) { "Invalid preset identifier: $stem" }
        return clean
    }

    companion object {
        const val TARGET_SAMPLE_RATE: Int = 48_000
        const val MAX_WAV_BYTES: Int = 64 * 1024 * 1024
        const val MAX_HRIR_DURATION_SEC: Double = 5.0

        const val ID_ATMOS: String = "bundled:hrir_atmos"
        const val ID_DTS: String = "bundled:hrir_dts_spacious_earbuds"
        const val ID_OAL: String = "bundled:hrir_oal_dflt"
        const val CUSTOM_PREFIX: String = "custom:"

        private const val STORAGE_DIR_NAME: String = "hrir_presets"
        private const val INDEX_FILE_NAME: String = "index.json"

        private const val WAVE_FORMAT_PCM = 0x0001
        private const val WAVE_FORMAT_IEEE_FLOAT = 0x0003
        private const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE

        fun parseWavHeader(
            bytes: ByteArray,
            id: String,
            name: String,
            isBundled: Boolean,
        ): HrirPresetInfo {
            if (bytes.size < 12) {
                throw IllegalArgumentException("File too small to be a RIFF/WAVE file (${bytes.size} bytes)")
            }
            if (fourCc(bytes, 0) != "RIFF" || fourCc(bytes, 8) != "WAVE") {
                throw IllegalArgumentException("Invalid RIFF/WAVE header")
            }

            var formatTag = -1
            var effectiveTag = -1
            var channelCount = 0
            var sampleRate = 0
            var blockAlign = 0
            var bitsPerSample = 0
            var dataSize = -1

            var offset = 12
            while (offset + 8 <= bytes.size) {
                val chunkId = fourCc(bytes, offset)
                val chunkSizeLong = u32LE(bytes, offset + 4)
                val payloadOffset = offset + 8
                if (chunkSizeLong < 0L || payloadOffset + chunkSizeLong > bytes.size.toLong()) {
                    throw IllegalArgumentException("Truncated WAV chunk '$chunkId'")
                }
                val chunkSize = chunkSizeLong.toInt()

                if (chunkId == "fmt " && formatTag < 0) {
                    if (chunkSize < 16) {
                        throw IllegalArgumentException("WAV 'fmt ' chunk too small ($chunkSize bytes)")
                    }
                    formatTag = u16LE(bytes, payloadOffset)
                    channelCount = u16LE(bytes, payloadOffset + 2)
                    val srLong = u32LE(bytes, payloadOffset + 4)
                    if (srLong <= 0L || srLong > 384_000L) {
                        throw IllegalArgumentException("Unsupported WAV sample rate: $srLong")
                    }
                    sampleRate = srLong.toInt()
                    blockAlign = u16LE(bytes, payloadOffset + 12)
                    bitsPerSample = u16LE(bytes, payloadOffset + 14)

                    effectiveTag = if (formatTag == WAVE_FORMAT_EXTENSIBLE) {
                        if (chunkSize < 40) {
                            throw IllegalArgumentException("Invalid WAVE_FORMAT_EXTENSIBLE chunk")
                        }
                        u16LE(bytes, payloadOffset + 24)
                    } else {
                        formatTag
                    }
                } else if (chunkId == "data" && dataSize < 0) {
                    dataSize = chunkSize
                }

                val padded = chunkSizeLong + (chunkSizeLong and 1L)
                val next = payloadOffset.toLong() + padded
                offset = if (next > bytes.size.toLong()) bytes.size else next.toInt()
            }

            if (formatTag < 0) {
                throw IllegalArgumentException("WAV file missing 'fmt ' chunk")
            }
            if (dataSize <= 0) {
                throw IllegalArgumentException("WAV file missing audio 'data' chunk")
            }
            if (effectiveTag != WAVE_FORMAT_PCM && effectiveTag != WAVE_FORMAT_IEEE_FLOAT) {
                throw IllegalArgumentException("Unsupported WAV audio format tag: 0x${effectiveTag.toString(16)}")
            }
            if (effectiveTag == WAVE_FORMAT_PCM && bitsPerSample !in intArrayOf(16, 24, 32)) {
                throw IllegalArgumentException("Unsupported PCM bit depth: $bitsPerSample")
            }
            if (effectiveTag == WAVE_FORMAT_IEEE_FLOAT && bitsPerSample !in intArrayOf(32, 64)) {
                throw IllegalArgumentException("Unsupported IEEE float bit depth: $bitsPerSample")
            }
            if (blockAlign <= 0 || dataSize % blockAlign != 0) {
                throw IllegalArgumentException("Invalid WAV block alignment (dataSize=$dataSize, blockAlign=$blockAlign)")
            }

            val layout = when (channelCount) {
                14 -> HrirChannelLayout.HESUVI_14CH
                7 -> HrirChannelLayout.HESUVI_7CH_SYMMETRIC
                2 -> HrirChannelLayout.STEREO_2CH
                else -> throw IllegalArgumentException(
                    "Unsupported HRIR channel count $channelCount; expected 2, 7, or 14",
                )
            }

            val frameCount = dataSize / blockAlign
            if (frameCount <= 0) {
                throw IllegalArgumentException("WAV file contains zero frames")
            }
            val durationSec = frameCount.toDouble() / sampleRate.toDouble()
            if (durationSec > MAX_HRIR_DURATION_SEC) {
                throw IllegalArgumentException("HRIR WAV duration (${"%.2f".format(Locale.US, durationSec)} s) exceeds ${MAX_HRIR_DURATION_SEC}s limit")
            }

            val estimatedLenAt48k = ceil(frameCount.toDouble() * TARGET_SAMPLE_RATE.toDouble() / sampleRate.toDouble())
                .toInt()
                .coerceIn(1, 8192)

            return HrirPresetInfo(
                id = id,
                name = name,
                sampleRate = TARGET_SAMPLE_RATE,
                originalSampleRate = sampleRate,
                layout = layout,
                impulseLength = estimatedLenAt48k,
                isBundled = isBundled,
            )
        }

        private fun readStreamBounded(stream: InputStream, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IllegalArgumentException("WAV file exceeds maximum size ($maxBytes bytes)")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun fourCc(bytes: ByteArray, offset: Int): String =
            String(bytes, offset, 4, StandardCharsets.US_ASCII)

        private fun u16LE(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

        private fun u32LE(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xFFL) or
                ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
                ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
                ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
    }
}
