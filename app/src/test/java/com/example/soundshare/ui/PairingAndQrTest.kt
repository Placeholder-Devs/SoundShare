package com.example.soundshare.ui

import com.example.soundshare.ui.components.buildJoinUri
import com.example.soundshare.ui.components.generateQrBitmap
import com.example.soundshare.ui.components.parseJoinUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairingAndQrTest {

    @Test
    fun buildAndParseJoinUri_roundTripsPartyAndSurround() {
        val uri = buildJoinUri(
            mode = "surround",
            hostIpv4 = "192.168.1.42",
            code6 = "739204",
            hostName = "Living Room Pixel",
        )
        assertTrue(uri.startsWith("soundshare://join?v=1&m=surround&h=192.168.1.42&c=739204&n="))
        val parsed = parseJoinUri(uri)
        assertNotNull(parsed)
        assertEquals("surround", parsed!!.mode)
        assertEquals("192.168.1.42", parsed.hostIpv4)
        assertEquals("739204", parsed.code6)
        assertEquals("Living Room Pixel", parsed.hostName)
    }

    @Test
    fun parseJoinUri_rejectsInvalidCodesAndModes() {
        assertNull(parseJoinUri(null))
        assertNull(parseJoinUri("https://example.com"))
        assertNull(parseJoinUri("soundshare://join?v=1&m=direct&h=192.168.1.2&c=123456"))
        assertNull(parseJoinUri("soundshare://join?v=1&m=party&h=192.168.1.2&c=12345"))
        assertNull(parseJoinUri("soundshare://join?v=1&m=party&h=&c=123456"))
    }

    @Test
    fun generateQrBitmap_producesSquareBitmap() {
        val bmp = generateQrBitmap("soundshare://join?v=1&m=party&h=192.168.1.42&c=482917&n=Host", 256)
        assertNotNull(bmp)
        assertEquals(256, bmp!!.width)
        assertEquals(256, bmp.height)
    }
}
