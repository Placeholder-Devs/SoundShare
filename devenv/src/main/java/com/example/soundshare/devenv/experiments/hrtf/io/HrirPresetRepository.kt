package com.example.soundshare.devenv.experiments.hrtf.io

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.soundshare.R
import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.HrirPresetInfo
import com.example.soundshare.devenv.experiments.hrtf.HrirRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.Properties
import java.util.UUID

/**
 * Repository managing bundled `R.raw.dev_hrir_*` presets, the synthetic spherical-head fallback,
 * and user-imported custom WAV HRIR files stored under `context.filesDir/devenv_hrir/`.
 */
class HrirPresetRepository(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HrirRepository {

    private val appContext: Context = context.applicationContext ?: context
    private val storageDir: File = File(appContext.filesDir, STORAGE_DIR_NAME)
    private val cacheMutex = Mutex()
    private val packCache = LinkedHashMap<String, HrirPack>()

    private data class BundledResourceEntry(
        val id: String,
        val rawName: String,
        val displayName: String,
        val resId: Int,
    )

    private val bundledResources: List<BundledResourceEntry> by lazy {
        discoverBundledResources()
    }

    override fun defaultPresetId(): String {
        val preferred = bundledResources.firstOrNull { it.rawName == DTS_RAW_NAME }
        return preferred?.id
            ?: bundledResources.firstOrNull()?.id
            ?: SyntheticHrirGenerator.PRESET_ID
    }

    override suspend fun listPresets(): List<HrirPresetInfo> = withContext(ioDispatcher) {
        val results = ArrayList<HrirPresetInfo>()

        // Bundled raw presets in deterministic order: DTS, Atmos, OpenAL Soft Default, then any others.
        val orderedBundled = bundledResources.sortedWith(
            compareBy<BundledResourceEntry> { bundledSortRank(it.rawName) }
                .thenBy { it.rawName },
        )
        for (entry in orderedBundled) {
            val pack = loadOrCacheBundled(entry).getOrNull()
            if (pack != null) {
                results += pack.toPresetInfo()
            }
        }

        // Built-in synthetic fallback.
        results += loadSynthetic().toPresetInfo()

        // User-imported custom WAVs sorted newest/alphabetical.
        val customDir = storageDir
        if (customDir.isDirectory) {
            val wavFiles = customDir.listFiles { file ->
                file.isFile && file.name.endsWith(".wav", ignoreCase = true)
            }?.sortedBy { it.name } ?: emptyList()

            for (wavFile in wavFiles) {
                val id = CUSTOM_PREFIX + wavFile.nameWithoutExtension
                val info = readCustomMetaInfo(id, wavFile)
                if (info != null) {
                    results += info
                }
            }
        }

        results
    }

    override suspend fun loadPack(id: String): Result<HrirPack> = withContext(ioDispatcher) {
        runCatching {
            if (id == SyntheticHrirGenerator.PRESET_ID) {
                return@runCatching loadSynthetic()
            }

            cacheMutex.withLock {
                packCache[id]?.let { return@runCatching it }
            }

            val bundled = bundledResources.firstOrNull { it.id == id }
            if (bundled != null) {
                return@runCatching loadOrCacheBundled(bundled).getOrThrow()
            }

            if (id.startsWith(CUSTOM_PREFIX)) {
                val safeStem = sanitizeIdStem(id.removePrefix(CUSTOM_PREFIX))
                val wavFile = File(storageDir, "$safeStem.wav")
                if (!wavFile.isFile) {
                    throw IllegalArgumentException("Custom HRIR preset not found: $id")
                }
                val metaProps = readMetaProperties(File(storageDir, "$safeStem.meta"))
                val displayName = metaProps?.getProperty(META_NAME) ?: safeStem
                val bytes = wavFile.readBytes()
                val pack = HrirPackParser.parseWavBytes(
                    bytes = bytes,
                    id = id,
                    name = displayName,
                    isBundled = false,
                )
                cacheMutex.withLock { packCache[id] = pack }
                return@runCatching pack
            }

            throw IllegalArgumentException("Unknown HRIR preset id: $id")
        }
    }

    override suspend fun importWav(uriString: String, displayName: String?): Result<HrirPack> =
        withContext(ioDispatcher) {
            runCatching {
                val uri = Uri.parse(uriString)
                val bytes = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    readStreamBounded(stream, WavReader.DEFAULT_MAX_BYTES)
                } ?: throw IllegalStateException("Unable to open WAV URI: $uriString")

                val resolvedName = resolveDisplayName(uri, displayName)
                val stem = buildCustomStem(resolvedName)
                val id = CUSTOM_PREFIX + stem

                // Parse & validate before persisting to disk.
                val pack = HrirPackParser.parseWavBytes(
                    bytes = bytes,
                    id = id,
                    name = resolvedName,
                    isBundled = false,
                )

                if (!storageDir.exists()) {
                    storageDir.mkdirs()
                }
                val wavFile = File(storageDir, "$stem.wav")
                wavFile.writeBytes(bytes)
                writeMetaProperties(File(storageDir, "$stem.meta"), pack)

                cacheMutex.withLock { packCache[id] = pack }
                pack
            }
        }

    override suspend fun deletePreset(id: String): Boolean = withContext(ioDispatcher) {
        if (!id.startsWith(CUSTOM_PREFIX)) {
            return@withContext false
        }
        val safeStem = sanitizeIdStem(id.removePrefix(CUSTOM_PREFIX))
        val wavFile = File(storageDir, "$safeStem.wav")
        val metaFile = File(storageDir, "$safeStem.meta")
        val deletedWav = !wavFile.exists() || wavFile.delete()
        val deletedMeta = !metaFile.exists() || metaFile.delete()
        cacheMutex.withLock { packCache.remove(id) }
        deletedWav && deletedMeta
    }

    private suspend fun loadOrCacheBundled(entry: BundledResourceEntry): Result<HrirPack> {
        cacheMutex.withLock {
            packCache[entry.id]?.let { return Result.success(it) }
        }
        return runCatching {
            val bytes = appContext.resources.openRawResource(entry.resId).use { stream ->
                readStreamBounded(stream, WavReader.DEFAULT_MAX_BYTES)
            }
            val pack = HrirPackParser.parseWavBytes(
                bytes = bytes,
                id = entry.id,
                name = entry.displayName,
                isBundled = true,
            )
            cacheMutex.withLock { packCache[entry.id] = pack }
            pack
        }
    }

    private suspend fun loadSynthetic(): HrirPack {
        cacheMutex.withLock {
            packCache[SyntheticHrirGenerator.PRESET_ID]?.let { return it }
        }
        val generated = SyntheticHrirGenerator.generate()
        cacheMutex.withLock { packCache[SyntheticHrirGenerator.PRESET_ID] = generated }
        return generated
    }

    private fun discoverBundledResources(): List<BundledResourceEntry> {
        return R.raw::class.java.fields.mapNotNull { field ->
            val rawName = field.name
            if (!rawName.startsWith(BUNDLED_RAW_PREFIX)) return@mapNotNull null
            val resId = runCatching { field.getInt(null) }.getOrNull() ?: return@mapNotNull null
            BundledResourceEntry(
                id = BUNDLED_PREFIX + rawName,
                rawName = rawName,
                displayName = formatBundledName(rawName),
                resId = resId,
            )
        }
    }

    private fun readCustomMetaInfo(id: String, wavFile: File): HrirPresetInfo? {
        val metaFile = File(storageDir, "${wavFile.nameWithoutExtension}.meta")
        val props = readMetaProperties(metaFile)
        if (props != null) {
            val name = props.getProperty(META_NAME)
            val sampleRate = props.getProperty(META_SAMPLE_RATE)?.toIntOrNull()
            val originalRate = props.getProperty(META_ORIGINAL_SAMPLE_RATE)?.toIntOrNull()
            val layout = props.getProperty(META_LAYOUT)?.let { raw ->
                runCatching { HrirChannelLayout.valueOf(raw) }.getOrNull()
            }
            val impulseLength = props.getProperty(META_IMPULSE_LENGTH)?.toIntOrNull()
            if (name != null && sampleRate != null && originalRate != null && layout != null && impulseLength != null) {
                return HrirPresetInfo(
                    id = id,
                    name = name,
                    sampleRate = sampleRate,
                    originalSampleRate = originalRate,
                    layout = layout,
                    impulseLength = impulseLength,
                    isBundled = false,
                )
            }
        }
        // Fallback: parse WAV directly and regenerate meta file.
        return runCatching {
            val pack = HrirPackParser.parseWavBytes(
                bytes = wavFile.readBytes(),
                id = id,
                name = wavFile.nameWithoutExtension,
                isBundled = false,
            )
            writeMetaProperties(metaFile, pack)
            pack.toPresetInfo()
        }.getOrNull()
    }

    private fun writeMetaProperties(metaFile: File, pack: HrirPack) {
        val props = Properties().apply {
            setProperty(META_NAME, pack.name)
            setProperty(META_SAMPLE_RATE, pack.sampleRate.toString())
            setProperty(META_ORIGINAL_SAMPLE_RATE, pack.originalSampleRate.toString())
            setProperty(META_LAYOUT, pack.layout.name)
            setProperty(META_IMPULSE_LENGTH, pack.impulseLength.toString())
        }
        metaFile.outputStream().use { out ->
            props.store(out, "SoundShare devenv custom HRIR metadata")
        }
    }

    private fun readMetaProperties(metaFile: File): Properties? {
        if (!metaFile.isFile) return null
        return runCatching {
            Properties().apply {
                metaFile.inputStream().use { load(it) }
            }
        }.getOrNull()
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
                    } else null
                }
        }.getOrNull()
    }

    private fun readStreamBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw WavParseException(
                    "WAV file exceeds maximum size ($maxBytes bytes)",
                    WavParseException.Reason.DURATION_EXCEEDED,
                )
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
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

    private fun sanitizeIdStem(stem: String): String {
        val clean = stem.replace(Regex("[^a-zA-Z0-9_-]"), "")
        require(clean.isNotEmpty() && clean == stem) { "Invalid preset identifier: $stem" }
        return clean
    }

    private fun HrirPack.toPresetInfo(): HrirPresetInfo = HrirPresetInfo(
        id = id,
        name = name,
        sampleRate = sampleRate,
        originalSampleRate = originalSampleRate,
        layout = layout,
        impulseLength = impulseLength,
        isBundled = isBundled,
    )

    companion object {
        private const val BUNDLED_RAW_PREFIX = "dev_hrir_"
        private const val BUNDLED_PREFIX = "bundled:"
        private const val CUSTOM_PREFIX = "custom:"
        private const val DTS_RAW_NAME = "dev_hrir_dts_spacious_earbuds"
        private const val DTS_DISPLAY_NAME = "DTS Sound Unbound — Spacious Earbuds"
        private const val ATMOS_RAW_NAME = "dev_hrir_atmos"
        private const val ATMOS_DISPLAY_NAME = "Dolby Atmos (14-ch)"
        private const val OAL_DFLT_RAW_NAME = "dev_hrir_oal_dflt"
        private const val OAL_DFLT_DISPLAY_NAME = "OpenAL Soft Default (7-ch Symmetric)"
        private const val STORAGE_DIR_NAME = "devenv_hrir"

        private const val META_NAME = "name"
        private const val META_SAMPLE_RATE = "sampleRate"
        private const val META_ORIGINAL_SAMPLE_RATE = "originalSampleRate"
        private const val META_LAYOUT = "layout"
        private const val META_IMPULSE_LENGTH = "impulseLength"

        private fun bundledSortRank(rawName: String): Int = when (rawName) {
            DTS_RAW_NAME -> 0
            ATMOS_RAW_NAME -> 1
            OAL_DFLT_RAW_NAME -> 2
            else -> 3
        }

        internal fun formatBundledName(rawName: String): String {
            return when (rawName) {
                DTS_RAW_NAME -> DTS_DISPLAY_NAME
                ATMOS_RAW_NAME -> ATMOS_DISPLAY_NAME
                OAL_DFLT_RAW_NAME -> OAL_DFLT_DISPLAY_NAME
                else -> rawName.removePrefix(BUNDLED_RAW_PREFIX)
                    .split('_')
                    .filter { it.isNotEmpty() }
                    .joinToString(" ") { word ->
                        word.replaceFirstChar { ch -> ch.titlecase(Locale.US) }
                    }
                    .ifBlank { rawName }
            }
        }
    }
}
