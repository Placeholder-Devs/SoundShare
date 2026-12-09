package com.example.soundshare.binaural

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.soundshare.FileQueueItem
import com.example.soundshare.ui.binaural.AtmosDecoderPreference
import com.example.soundshare.ui.binaural.BinauralSharedMediaState
import com.example.soundshare.ui.binaural.DolbyDecodeStatus
import com.example.soundshare.ui.binaural.HrirChannelLayout
import com.example.soundshare.ui.binaural.HrirPresetInfo
import com.example.soundshare.ui.binaural.MixerQuickPreset
import com.example.soundshare.ui.binaural.Speaker71
import com.example.soundshare.ui.state.PartyLyricsUi
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BinauralControllerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "hrir_presets").deleteRecursively()
        context.getSharedPreferences("binaural_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun toggleMuteBed_isGatedByCanMuteBed() {
        val fakeBridge = FakeBinauralEngineBridge(isAvailable = true)
        val controller = newController(fakeBridge)
        controller.initialize()

        assertFalse(controller.uiState.value.canMuteBed)
        assertFalse(controller.uiState.value.muteBedChannels)

        // When canMuteBed is false (non-Atmos or idle), toggleMuteBed must be a no-op
        controller.toggleMuteBed()
        assertFalse(controller.uiState.value.muteBedChannels)
        assertTrue(fakeBridge.muteBedCalls.isEmpty())

        // Simulate native EV_TRACK_INFO enabling Atmos JOC with canMuteBed = true
        val dolbyCode = DolbyDecodeStatus.DOLBY_OPENJOC_71.ordinal.toLong()
        val b = dolbyCode or (8L shl 8) or (48_000L shl 16) or (1L shl 40) or (1L shl 41)
        fakeBridge.callback?.onBinauralEvent(
            NativeBinauralEngine.EV_TRACK_INFO,
            0L,
            b,
            "Dolby Atmos E-AC-3 JOC\nopenjoc-7.1",
            null,
        )

        assertTrue(controller.uiState.value.canMuteBed)
        assertTrue(controller.uiState.value.isAtmosStream)

        // Now toggleMuteBed activates and forwards to native
        controller.toggleMuteBed()
        assertTrue(controller.uiState.value.muteBedChannels)
        assertTrue(controller.uiState.value.params.muteBedChannels)
        assertEquals(listOf(true), fakeBridge.muteBedCalls)

        // Toggle back off
        controller.toggleMuteBed()
        assertFalse(controller.uiState.value.muteBedChannels)
        assertEquals(listOf(true, false), fakeBridge.muteBedCalls)

        controller.release()
    }

    @Test
    fun liveTierSwitch_updatesDecoderNameWithoutOverwritingUserSpatialMode() {
        val fakeBridge = FakeBinauralEngineBridge(isAvailable = true)
        val controller = newController(fakeBridge)
        controller.initialize()

        // Initial Tier 1 OEM Dolby 7.1 with OAMD tap (canMuteBed = true)
        val tier1Status = DolbyDecodeStatus.DOLBY_MULTICHANNEL_NATIVE.ordinal.toLong()
        val bTier1 = tier1Status or (8L shl 8) or (48_000L shl 16) or (1L shl 40) or (1L shl 41)
        fakeBridge.callback?.onBinauralEvent(
            NativeBinauralEngine.EV_TRACK_INFO,
            0L,
            bTier1,
            "Dolby Digital Plus JOC (Atmos)\nDolby OEM 7.1",
            null,
        )
        assertEquals("Dolby OEM 7.1", controller.uiState.value.loadedSong?.decoderName)
        assertEquals(DolbyDecodeStatus.DOLBY_MULTICHANNEL_NATIVE, controller.uiState.value.loadedSong?.dolbyStatus)
        assertTrue(controller.uiState.value.canMuteBed)

        // User chooses Virtual Stereo manually, then toggles Mute Bed -> switches to Tier 2 OpenJOC
        controller.setSpatialMode(com.example.soundshare.ui.binaural.SpatialMode.VIRTUAL_STEREO)
        controller.toggleMuteBed()

        val tier2Status = DolbyDecodeStatus.DOLBY_OPENJOC_71.ordinal.toLong()
        val bTier2 = tier2Status or (8L shl 8) or (48_000L shl 16) or (1L shl 40) or (1L shl 41)
        fakeBridge.callback?.onBinauralEvent(
            NativeBinauralEngine.EV_TRACK_INFO,
            0L,
            bTier2,
            "Dolby Atmos (E-AC-3 JOC 7.1)\nOpenJOC Objects-Only",
            null,
        )
        assertEquals("OpenJOC Objects-Only", controller.uiState.value.loadedSong?.decoderName)
        assertEquals(DolbyDecodeStatus.DOLBY_OPENJOC_71, controller.uiState.value.loadedSong?.dolbyStatus)
        assertEquals(
            com.example.soundshare.ui.binaural.SpatialMode.VIRTUAL_STEREO,
            controller.uiState.value.params.mode,
        )

        controller.release()
    }

    @Test
    fun toggleWetDry_updatesBypassAndPushesParams() {
        val fakeBridge = FakeBinauralEngineBridge(isAvailable = true)
        val controller = newController(fakeBridge)
        controller.initialize()

        assertFalse(controller.uiState.value.params.bypass)
        controller.toggleWetDry()
        assertTrue(controller.uiState.value.params.bypass)
        assertTrue(fakeBridge.lastBypass == true)

        controller.toggleWetDry()
        assertFalse(controller.uiState.value.params.bypass)
        assertTrue(fakeBridge.lastBypass == false)

        controller.release()
    }

    @Test
    fun selectPreset_loadsBundledBytesIntoNativeEngine() {
        val fakeBridge = FakeBinauralEngineBridge(isAvailable = true)
        val controller = newController(fakeBridge)
        controller.initialize()

        val presets = controller.uiState.value.presets
        assertEquals(3, presets.size)
        assertEquals(HrirPresetRepository.ID_DTS, controller.uiState.value.selectedPresetId)

        controller.selectPreset(HrirPresetRepository.ID_ATMOS)
        assertEquals(HrirPresetRepository.ID_ATMOS, controller.uiState.value.selectedPresetId)
        assertEquals("Dolby Atmos", controller.uiState.value.activePresetName)
        assertTrue(fakeBridge.loadedPackIds.contains(HrirPresetRepository.ID_ATMOS))

        controller.selectPreset(HrirPresetRepository.ID_OAL)
        assertEquals(HrirPresetRepository.ID_OAL, controller.uiState.value.selectedPresetId)
        assertEquals("OpenAL Soft Default", controller.uiState.value.activePresetName)
        assertTrue(fakeBridge.loadedPackIds.contains(HrirPresetRepository.ID_OAL))

        controller.release()
    }

    @Test
    fun skipRustState_degradesCleanlyWithoutCrashing() {
        val unavailableBridge = FakeBinauralEngineBridge(isAvailable = false)
        val fakeService = FakeServiceController()
        val controller = newController(unavailableBridge, serviceController = fakeService)
        controller.initialize()

        assertFalse(controller.uiState.value.isNativeEngineAvailable)
        // Bundled presets are still discovered in pure Kotlin!
        assertEquals(3, controller.uiState.value.presets.size)

        controller.togglePlayPause()
        assertFalse(controller.uiState.value.isPlaying)
        assertFalse(fakeService.started)
        assertNotNull(controller.uiState.value.errorMessage)

        controller.clearError()
        assertNull(controller.uiState.value.errorMessage)

        controller.selectPreset(HrirPresetRepository.ID_ATMOS)
        assertEquals(HrirPresetRepository.ID_ATMOS, controller.uiState.value.selectedPresetId)
        assertEquals(0, unavailableBridge.createCount)

        controller.release()
    }

    @Test
    fun repository_importsAndDeletesCustomWavPreset() {
        val fakeBridge = FakeBinauralEngineBridge(isAvailable = true)
        val repo = HrirPresetRepository(context, ioDispatcher = Dispatchers.Unconfined)
        val controller = BinauralController(
            context = context,
            repository = repo,
            engineBridge = fakeBridge,
            serviceController = FakeServiceController(),
            mediaAccess = FakeMediaAccess(),
            headphoneChecker = { true },
            ioDispatcher = Dispatchers.Unconfined,
            workDispatcher = Dispatchers.Unconfined,
        )
        controller.initialize()

        val tempWav = File(context.cacheDir, "custom_room_hrir.wav")
        tempWav.writeBytes(buildValid14ChWavBytes(sampleRate = 48_000, frames = 128))

        controller.importHrirWav(Uri.fromFile(tempWav), "My Studio Room")
        val customPreset = controller.uiState.value.presets.firstOrNull { !it.isBundled }
        assertNotNull(customPreset)
        assertEquals("My Studio Room", customPreset!!.name)
        assertEquals(HrirChannelLayout.HESUVI_14CH, customPreset.layout)
        assertEquals(customPreset.id, controller.uiState.value.selectedPresetId)

        controller.deleteCustomPreset(customPreset.id)
        assertFalse(controller.uiState.value.presets.any { it.id == customPreset.id })
        assertEquals(HrirPresetRepository.ID_DTS, controller.uiState.value.selectedPresetId)

        controller.release()
    }

    @Test
    fun mixerAndModalActions_updateUiStateCleanly() {
        val fakeBridge = FakeBinauralEngineBridge(isAvailable = true)
        val controller = newController(fakeBridge)
        controller.initialize()

        controller.open3DRoom()
        assertTrue(controller.uiState.value.is3DRoomOpen)
        controller.close3DRoom()
        assertFalse(controller.uiState.value.is3DRoomOpen)

        controller.openSettings()
        assertTrue(controller.uiState.value.isSettingsOpen)
        controller.closeSettings()
        assertFalse(controller.uiState.value.isSettingsOpen)

        controller.applyMixerPreset(MixerQuickPreset.SURROUNDS_PLUS_6)
        assertEquals(6f, controller.uiState.value.params.mixer.gainDbFor(Speaker71.SL), 1e-4f)
        assertEquals(0f, controller.uiState.value.params.mixer.gainDbFor(Speaker71.FL), 1e-4f)

        controller.applyMixerPreset(MixerQuickPreset.FRONTS)
        assertTrue(Speaker71.BL in controller.uiState.value.params.mixer.muted)
        assertFalse(Speaker71.FL in controller.uiState.value.params.mixer.muted)

        controller.release()
    }

    @Test
    fun bassBoost_clampsPushesToNativeAndPersists() {
        val firstBridge = FakeBinauralEngineBridge(isAvailable = true)
        val firstController = newController(firstBridge)
        assertEquals(0f, firstController.uiState.value.params.bassBoostDb, 0f)
        firstController.initialize()

        firstController.setBassBoostDb(6f)
        assertEquals(6f, firstController.uiState.value.params.bassBoostDb, 0f)
        assertEquals(6f, firstBridge.lastBassBoostDb!!, 0f)

        firstController.setBassBoostDb(40f)
        assertEquals(BinauralController.BASS_BOOST_MAX_DB, firstController.uiState.value.params.bassBoostDb, 0f)
        firstController.setBassBoostDb(-5f)
        assertEquals(0f, firstController.uiState.value.params.bassBoostDb, 0f)

        firstController.setBassBoostDb(9f)
        firstController.release()

        val secondBridge = FakeBinauralEngineBridge(isAvailable = true)
        val secondController = newController(secondBridge)
        assertEquals(9f, secondController.uiState.value.params.bassBoostDb, 0f)
        secondController.initialize()
        assertEquals(9f, secondBridge.lastBassBoostDb!!, 0f)
        secondController.release()
    }

    @Test
    fun atmosDecoderPreference_defaultsToPhoneDolby_persistsAndPushesToNative() {
        val firstBridge = FakeBinauralEngineBridge(isAvailable = true)
        val firstController = newController(firstBridge)
        assertEquals(AtmosDecoderPreference.PHONE_DOLBY, firstController.uiState.value.atmosDecoderPreference)

        firstController.initialize()
        assertEquals(AtmosDecoderPreference.PHONE_DOLBY, firstController.uiState.value.atmosDecoderPreference)
        assertEquals(
            NativeBinauralEngine.ATMOS_DECODER_PHONE_DOLBY,
            firstBridge.atmosDecoderPreferenceCalls.last(),
        )

        // Switch to OpenJOC -> updates UI state, pushes 1 to native, and persists
        firstController.setAtmosDecoderPreference(AtmosDecoderPreference.OPEN_JOC)
        assertEquals(AtmosDecoderPreference.OPEN_JOC, firstController.uiState.value.atmosDecoderPreference)
        assertEquals(
            NativeBinauralEngine.ATMOS_DECODER_OPEN_JOC,
            firstBridge.atmosDecoderPreferenceCalls.last(),
        )
        firstController.release()

        // New controller instance loads persisted OPEN_JOC immediately and pushes code 1 on initialize()
        val secondBridge = FakeBinauralEngineBridge(isAvailable = true)
        val secondController = newController(secondBridge)
        assertEquals(AtmosDecoderPreference.OPEN_JOC, secondController.uiState.value.atmosDecoderPreference)

        secondController.initialize()
        assertTrue(secondBridge.createCount > 0)
        assertEquals(
            NativeBinauralEngine.ATMOS_DECODER_OPEN_JOC,
            secondBridge.atmosDecoderPreferenceCalls.last(),
        )

        // Switching back to PHONE_DOLBY persists 0 and updates native engine
        secondController.setAtmosDecoderPreference(AtmosDecoderPreference.PHONE_DOLBY)
        assertEquals(AtmosDecoderPreference.PHONE_DOLBY, secondController.uiState.value.atmosDecoderPreference)
        assertEquals(
            NativeBinauralEngine.ATMOS_DECODER_PHONE_DOLBY,
            secondBridge.atmosDecoderPreferenceCalls.last(),
        )
        secondController.release()

        val thirdBridge = FakeBinauralEngineBridge(isAvailable = true)
        val thirdController = newController(thirdBridge)
        assertEquals(AtmosDecoderPreference.PHONE_DOLBY, thirdController.uiState.value.atmosDecoderPreference)
        thirdController.release()
    }

    private fun newController(
        bridge: BinauralEngineBridge,
        serviceController: BinauralServiceController = FakeServiceController(),
    ): BinauralController {
        val repo = HrirPresetRepository(context, ioDispatcher = Dispatchers.Unconfined)
        return BinauralController(
            context = context,
            repository = repo,
            engineBridge = bridge,
            serviceController = serviceController,
            mediaAccess = FakeMediaAccess(),
            headphoneChecker = { true },
            ioDispatcher = Dispatchers.Unconfined,
            workDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun buildValid14ChWavBytes(sampleRate: Int, frames: Int): ByteArray {
        val channels = 14
        val blockAlign = channels * 2
        val dataSize = frames * blockAlign
        val byteRate = sampleRate * blockAlign
        val totalSize = 44 + dataSize
        return ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(StandardCharsets.US_ASCII))
            putInt(totalSize - 8)
            put("WAVE".toByteArray(StandardCharsets.US_ASCII))
            put("fmt ".toByteArray(StandardCharsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16)
            put("data".toByteArray(StandardCharsets.US_ASCII))
            putInt(dataSize)
            for (i in 0 until frames * channels) {
                putShort(0)
            }
        }.array()
    }

    private class FakeBinauralEngineBridge(
        override val isAvailable: Boolean,
    ) : BinauralEngineBridge {
        var createCount = 0
        var callback: NativeBinauralEngine.Callback? = null
        val loadedPackIds = mutableListOf<String>()
        val muteBedCalls = mutableListOf<Boolean>()
        val atmosDecoderPreferenceCalls = mutableListOf<Int>()
        var lastBypass: Boolean? = null
        var lastBassBoostDb: Float? = null

        override fun create(cb: NativeBinauralEngine.Callback): Long {
            if (!isAvailable) return NativeBinauralEngine.ERR_NOT_AVAILABLE.toLong()
            createCount++
            callback = cb
            return 1L
        }

        override fun destroy(handle: Long) = Unit

        override fun loadHrirPack(
            handle: Long,
            id: String,
            name: String,
            wavBytes: ByteArray,
            orderHint: Int,
        ): Int {
            loadedPackIds.add(id)
            return NativeBinauralEngine.OK
        }

        override fun setParams(
            handle: Long,
            mode: Int,
            map51: Int,
            bypass: Boolean,
            muteBed: Boolean,
            headroomDb: Float,
            lfeGainDb: Float,
            chGains8: FloatArray,
            muteMask: Int,
            soloIdx: Int,
            bassBoostDb: Float,
        ): Int {
            lastBypass = bypass
            lastBassBoostDb = bassBoostDb
            return NativeBinauralEngine.OK
        }

        override fun setMuteBed(handle: Long, muteBed: Boolean): Int {
            muteBedCalls.add(muteBed)
            return NativeBinauralEngine.OK
        }

        override fun setAtmosDecoderPreference(handle: Long, pref: Int): Int {
            atmosDecoderPreferenceCalls.add(pref)
            return NativeBinauralEngine.OK
        }

        override fun openMediaFd(
            handle: Long,
            detachedFd: Int,
            displayName: String?,
            extHint: String?,
            requestedTrackIndex: Int,
        ): Int = NativeBinauralEngine.OK

        override fun clearMediaSource(handle: Long): Int = NativeBinauralEngine.OK

        override fun setTestSource(
            handle: Long,
            patternId: Int,
            trajectoryId: Int,
            speed: Float,
            toneIdx: Int,
            manualX: Float,
            manualY: Float,
        ): Int = NativeBinauralEngine.OK

        override fun triggerPing(handle: Long, speakerIdx: Int): Int = NativeBinauralEngine.OK
        override fun play(handle: Long): Int = NativeBinauralEngine.OK
        override fun pause(handle: Long): Int = NativeBinauralEngine.OK
        override fun resume(handle: Long): Int = NativeBinauralEngine.OK
        override fun stop(handle: Long): Int = NativeBinauralEngine.OK
        override fun seekMs(handle: Long, posMs: Long): Int = NativeBinauralEngine.OK
        override fun setLooping(handle: Long, loop: Boolean): Int = NativeBinauralEngine.OK
    }

    private class FakeServiceController : BinauralServiceController {
        var started = false
        override fun start(title: String, subtitle: String, playing: Boolean): Int {
            started = true
            return NativeBinauralEngine.OK
        }
        override fun stop() {
            started = false
        }
        override fun updateMetadata(title: String, subtitle: String, albumArt: Bitmap?, playing: Boolean) = Unit
        override fun addActionListener(listener: BinauralService.ActionListener) = Unit
        override fun removeActionListener(listener: BinauralService.ActionListener) = Unit
    }

    private class FakeMediaAccess : BinauralMediaAccess {
        override suspend fun extractMetadata(
            uri: Uri,
            explicitDisplayName: String?,
        ): BinauralMetadataHelper.ExtractedMedia {
            val title = explicitDisplayName ?: "Sample Track"
            val item = FileQueueItem("id1", title, "Artist", "Album", 0L, "audio/mp4", 120_000, "2:00", "", uri, null, true)
            return BinauralMetadataHelper.ExtractedMedia(
                sharedMedia = BinauralSharedMediaState(trackId = "id1", title = title, artist = "Artist", album = "Album"),
                displayName = title,
                durationMs = 120_000L,
                containerExt = "m4a",
                queueItem = item,
            )
        }

        override fun openDetachedFd(uri: Uri): Int = 42

        override fun fetchLyrics(
            queueItem: FileQueueItem,
            trackDurationMs: Long,
            currentPositionMs: () -> Long,
            currentlyVisible: () -> Boolean,
            onLyricsUpdated: (PartyLyricsUi) -> Unit,
        ) = Unit

        override fun enableOnlineLyricsAndRetry(
            queueItem: FileQueueItem,
            trackDurationMs: Long,
            currentPositionMs: () -> Long,
            currentlyVisible: () -> Boolean,
            onLyricsUpdated: (PartyLyricsUi) -> Unit,
        ) = Unit
    }
}
