package com.example.soundshare.ui.direct

import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.DirectDuplexUiState
import com.example.soundshare.ui.state.DirectReceiveUiState
import com.example.soundshare.ui.state.DirectSendUiState
import com.example.soundshare.ui.state.InlineBannerModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectViewModelTest {

    private class FakeDirectBridge : DirectBridge {
        var startedPreset: Int? = null
        var stopCastingCalled = false
        var sendPlayPauseCalled = false
        var retryConsentCalled = false
        var scanStreamCalled = false
        var receivingIp: String? = null
        var stopReceivingCalled = false
        var receivePlayPauseCalled = false
        var receivePrevCalled = false
        var receiveNextCalled = false
        var scanDuplexCalled = false
        var hostDuplexCalled = false
        var joinDuplexIp: String? = null
        var stopDuplexCalled = false
        var duplexPlayPauseCalled = false
        var duplexPrevCalled = false
        var duplexNextCalled = false
        var sentChat: Pair<DirectChatMode, String>? = null

        override fun startCasting(presetIndex: Int) { startedPreset = presetIndex }
        override fun stopCasting() { stopCastingCalled = true }
        override fun toggleSendPlayPause() { sendPlayPauseCalled = true }
        override fun retryMediaProjectionConsent() { retryConsentCalled = true }
        override fun scanForStreamHost() { scanStreamCalled = true }
        override fun startReceiving(hostIp: String) { receivingIp = hostIp }
        override fun stopReceiving() { stopReceivingCalled = true }
        override fun toggleReceivePlayPause() { receivePlayPauseCalled = true }
        override fun skipReceivePrev() { receivePrevCalled = true }
        override fun skipReceiveNext() { receiveNextCalled = true }
        override fun scanForDuplexHost() { scanDuplexCalled = true }
        override fun startDuplexHost() { hostDuplexCalled = true }
        override fun joinDuplex(hostIp: String) { joinDuplexIp = hostIp }
        override fun stopDuplex() { stopDuplexCalled = true }
        override fun toggleDuplexPlayPause() { duplexPlayPauseCalled = true }
        override fun skipDuplexPrev() { duplexPrevCalled = true }
        override fun skipDuplexNext() { duplexNextCalled = true }
        override fun sendChatMessage(mode: DirectChatMode, message: String) {
            sentChat = mode to message
        }
    }

    @Test
    fun sendFlow_selectPresetAndStartCastingDelegatesToBridge() {
        val bridge = FakeDirectBridge()
        val vm = DirectViewModel(bridge)

        vm.selectQualityPreset(5)
        vm.startCasting()
        assertEquals(5, bridge.startedPreset)

        vm.stopCasting()
        vm.toggleSendPlayPause()
        vm.retrySendConsent()
        assertTrue(bridge.stopCastingCalled)
        assertTrue(bridge.sendPlayPauseCalled)
        assertTrue(bridge.retryConsentCalled)
    }

    @Test
    fun sendFlow_dismissConsentErrorAndLiveBanner() {
        val vm = DirectViewModel()
        val banner = InlineBannerModel("Casting needs permission to capture audio", tone = BannerTone.ERROR)
        vm.updateSendState(DirectSendUiState.Idle(consentError = banner))

        vm.dismissSendConsentError()
        assertNull((vm.sendState.value as DirectSendUiState.Idle).consentError)

        val liveBanner = InlineBannerModel("96 kHz fallback", tone = BannerTone.WARNING, dismissible = true)
        vm.updateSendState(
            DirectSendUiState.Live(
                deviceIp = "192.168.1.42",
                presetLabel = "Balanced",
                connectionStatus = "Live",
                receiverCount = 1,
                banners = listOf(liveBanner),
            ),
        )
        vm.dismissSendBanner(liveBanner)
        assertTrue((vm.sendState.value as DirectSendUiState.Live).banners.isEmpty())
    }

    @Test
    fun receiveFlow_sanitizesIpAndDelegatesActions() {
        val bridge = FakeDirectBridge()
        val vm = DirectViewModel(bridge)

        vm.updateReceiveHostIp("192.168.1.42abc!")
        assertEquals("192.168.1.42", (vm.receiveState.value as DirectReceiveUiState.Idle).hostIpInput)

        vm.scanForStreamHost()
        assertTrue((vm.receiveState.value as DirectReceiveUiState.Idle).isScanning)
        assertTrue(bridge.scanStreamCalled)

        vm.startReceiving()
        assertEquals("192.168.1.42", bridge.receivingIp)

        vm.toggleReceivePlayPause()
        vm.skipReceivePrev()
        vm.skipReceiveNext()
        vm.stopReceiving()
        assertTrue(bridge.receivePlayPauseCalled)
        assertTrue(bridge.receivePrevCalled)
        assertTrue(bridge.receiveNextCalled)
        assertTrue(bridge.stopReceivingCalled)
    }

    @Test
    fun duplexFlow_hostJoinAndRemoteControlsDelegate() {
        val bridge = FakeDirectBridge()
        val vm = DirectViewModel(bridge)

        vm.updateDuplexHostIp("10.0.0.12xyz")
        assertEquals("10.0.0.12", (vm.duplexState.value as DirectDuplexUiState.Idle).hostIpInput)

        vm.scanForDuplexHost()
        assertTrue(bridge.scanDuplexCalled)

        vm.startDuplexHost()
        assertTrue(bridge.hostDuplexCalled)

        vm.joinDuplex()
        assertEquals("10.0.0.12", bridge.joinDuplexIp)

        vm.toggleDuplexPlayPause()
        vm.skipDuplexPrev()
        vm.skipDuplexNext()
        vm.stopDuplex()
        assertTrue(bridge.duplexPlayPauseCalled)
        assertTrue(bridge.duplexPrevCalled)
        assertTrue(bridge.duplexNextCalled)
        assertTrue(bridge.stopDuplexCalled)
    }

    @Test
    fun chatFlow_sendTrimsAndMarkReadClearsUnreadCounts() {
        val bridge = FakeDirectBridge()
        val vm = DirectViewModel(bridge)

        vm.sendChatMessage(DirectChatMode.SEND, "   ")
        assertNull(bridge.sentChat)

        vm.sendChatMessage(DirectChatMode.RECEIVE, "  Hello room  ")
        assertEquals(DirectChatMode.RECEIVE to "Hello room", bridge.sentChat)

        vm.updateSendState(
            DirectSendUiState.Live("192.168.1.42", "Balanced", "Live", 1, unreadChatCount = 4),
        )
        vm.updateReceiveState(
            DirectReceiveUiState.Live("192.168.1.42", "Connected", true, unreadChatCount = 2),
        )
        vm.updateDuplexState(
            DirectDuplexUiState.Live(true, "192.168.1.88", "Connected", true, unreadChatCount = 5),
        )

        vm.markChatRead(DirectChatMode.SEND)
        vm.markChatRead(DirectChatMode.RECEIVE)
        vm.markChatRead(DirectChatMode.DUPLEX)

        assertEquals(0, (vm.sendState.value as DirectSendUiState.Live).unreadChatCount)
        assertEquals(0, (vm.receiveState.value as DirectReceiveUiState.Live).unreadChatCount)
        assertEquals(0, (vm.duplexState.value as DirectDuplexUiState.Live).unreadChatCount)
        assertFalse((vm.receiveState.value as DirectReceiveUiState.Live).isConnected.not())
    }
}
