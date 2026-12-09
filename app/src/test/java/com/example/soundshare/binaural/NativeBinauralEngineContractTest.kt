package com.example.soundshare.binaural

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NativeBinauralEngineContractTest {

    @Test
    fun jvmUnitTest_isAvailableIsFalseAndWrappersDegradeSafely() {
        assertFalse(NativeBinauralEngine.isAvailable())

        val callback = object : NativeBinauralEngine.Callback {
            override fun onBinauralEvent(
                kind: Int,
                a: Long,
                b: Long,
                text: String?,
                payload: ByteArray?,
            ) = Unit

            override fun onTelemetry(scalars: FloatArray, packedObjects: ByteArray?) = Unit
        }

        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE.toLong(), NativeBinauralEngine.create(callback))
        NativeBinauralEngine.destroy(0L)
        NativeBinauralEngine.destroy(1L)

        assertEquals(
            NativeBinauralEngine.ERR_NOT_AVAILABLE,
            NativeBinauralEngine.loadHrirPack(1L, "id", "name", ByteArray(0), NativeBinauralEngine.HESUVI_ORDER_AUTO),
        )
        assertEquals(
            NativeBinauralEngine.ERR_NOT_AVAILABLE,
            NativeBinauralEngine.setParams(
                1L,
                NativeBinauralEngine.MODE_NATIVE_71,
                NativeBinauralEngine.MAP_51_DUAL_SPREAD,
                false,
                false,
                -3f,
                0f,
                FloatArray(8),
                0,
                -1,
                0f,
            ),
        )
        assertEquals(0, NativeBinauralEngine.ATMOS_DECODER_PHONE_DOLBY)
        assertEquals(1, NativeBinauralEngine.ATMOS_DECODER_OPEN_JOC)
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.setMuteBed(1L, true))
        assertEquals(
            NativeBinauralEngine.ERR_NOT_AVAILABLE,
            NativeBinauralEngine.setAtmosDecoderPreference(1L, NativeBinauralEngine.ATMOS_DECODER_OPEN_JOC),
        )
        assertEquals(
            NativeBinauralEngine.ERR_NOT_AVAILABLE,
            NativeBinauralEngine.openMediaFd(1L, 0, "song.ec3", "ec3", -1),
        )
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.clearMediaSource(1L))
        assertEquals(
            NativeBinauralEngine.ERR_NOT_AVAILABLE,
            NativeBinauralEngine.setTestSource(1L, 0, 1, 0.5f, 0, 0f, 0f),
        )
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.triggerPing(1L, 0))
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.play(1L))
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.pause(1L))
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.resume(1L))
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.stop(1L))
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.seekMs(1L, 1234L))
        assertEquals(NativeBinauralEngine.ERR_NOT_AVAILABLE, NativeBinauralEngine.setLooping(1L, true))
    }
}
