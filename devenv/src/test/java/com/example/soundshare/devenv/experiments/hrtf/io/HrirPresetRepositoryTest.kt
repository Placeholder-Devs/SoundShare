package com.example.soundshare.devenv.experiments.hrtf.io

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HrirPresetRepositoryTest {

    @Test
    fun discoversBundledDtsPresetAsDefaultAndImportsAndDeletesCustomWav() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = HrirPresetRepository(context)

        val defaultId = repo.defaultPresetId()
        assertEquals("bundled:dev_hrir_dts_spacious_earbuds", defaultId)

        val initialPresets = repo.listPresets()
        assertTrue(initialPresets.size >= 4)
        assertEquals(
            listOf(
                "bundled:dev_hrir_dts_spacious_earbuds",
                "bundled:dev_hrir_atmos",
                "bundled:dev_hrir_oal_dflt",
                SyntheticHrirGenerator.PRESET_ID,
            ),
            initialPresets.take(4).map { it.id },
        )
        assertEquals("DTS Sound Unbound — Spacious Earbuds", initialPresets[0].name)
        assertEquals("Dolby Atmos (14-ch)", initialPresets[1].name)
        assertEquals("OpenAL Soft Default (7-ch Symmetric)", initialPresets[2].name)
        assertTrue(initialPresets.take(4).all { it.isBundled })

        val dtsPack = repo.loadPack(defaultId).getOrThrow()
        assertEquals(48_000, dtsPack.sampleRate)
        assertEquals(HrirChannelLayout.HESUVI_14CH, dtsPack.layout)
        assertTrue(dtsPack.isBundled)

        val atmosPack = repo.loadPack("bundled:dev_hrir_atmos").getOrThrow()
        assertEquals("Dolby Atmos (14-ch)", atmosPack.name)
        assertEquals(48_000, atmosPack.sampleRate)
        assertEquals(HrirChannelLayout.HESUVI_14CH, atmosPack.layout)
        assertTrue(atmosPack.isBundled)

        val oalPack = repo.loadPack("bundled:dev_hrir_oal_dflt").getOrThrow()
        assertEquals("OpenAL Soft Default (7-ch Symmetric)", oalPack.name)
        assertEquals(48_000, oalPack.sampleRate)
        assertEquals(HrirChannelLayout.HESUVI_7CH_SYMMETRIC, oalPack.layout)
        assertTrue(oalPack.impulseLength >= 64)
        assertTrue(oalPack.isBundled)

        // Create a temporary 7-ch WAV file and import it via file:// URI through ContentResolver.
        val tempWav = File(context.cacheDir, "custom_test_hrir.wav")
        val ch7 = Array(7) { ch -> FloatArray(128).apply { this[10 + ch] = 0.8f } }
        tempWav.writeBytes(WavReaderTest.buildWav(48_000, ch7, WavReader.WAVE_FORMAT_IEEE_FLOAT, 32))

        val imported = repo.importWav(Uri.fromFile(tempWav).toString(), displayName = "Custom Test Room").getOrThrow()
        assertEquals("Custom Test Room", imported.name)
        assertEquals(HrirChannelLayout.HESUVI_7CH_SYMMETRIC, imported.layout)
        assertFalse(imported.isBundled)

        val afterImport = repo.listPresets()
        assertTrue(afterImport.any { it.id == imported.id && it.name == "Custom Test Room" && !it.isBundled })

        val reloaded = repo.loadPack(imported.id).getOrThrow()
        assertEquals(imported.id, reloaded.id)

        // Bundled presets cannot be deleted; custom presets can.
        assertFalse(repo.deletePreset(defaultId))
        assertTrue(repo.deletePreset(imported.id))
        assertFalse(repo.listPresets().any { it.id == imported.id })
    }
}
