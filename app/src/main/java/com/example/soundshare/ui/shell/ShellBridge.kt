package com.example.soundshare.ui.shell

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.soundshare.R
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.AppDestination
import com.example.soundshare.ui.state.NearbyHostItem
import com.example.soundshare.ui.state.SessionBarModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Bridge between the Compose navigation shell / Home screen and the real Android/JNI engines
 * (MainActivity, FileShareController, SurroundService).
 */
interface ShellBridge {
    val activeSession: StateFlow<SessionBarModel?>

    /**
     * Scans local Wi-Fi for nearby hosts (merging UDP 5007 Party/Direct and UDP 5013 Surround
     * when available in the host activity/service).
     */
    suspend fun scanNearbyHosts(): List<NearbyHostItem>

    /**
     * Returns IPv4 addresses currently assigned to this device so self-hosted broadcasts
     * can be excluded from Nearby discovery results.
     */
    fun ownDeviceIps(): Set<String> = emptySet()

    fun startPartyHost()
    fun joinParty(hostIp: String, code6: String)

    fun startSurroundHost()
    fun joinSurround(hostIp: String, code6: String)
    fun openBinaural() {}

    fun startDirectSend()
    fun joinDirectReceive(hostIp: String)
    fun openDirectDuplex(hostIp: String? = null)

    /**
     * Stops whichever session is currently running and returns true once it has stopped
     * (or no session was running), so another mode can safely start.
     */
    suspend fun stopActiveSession(): Boolean

    /**
     * Requests stopping the active session asynchronously (e.g., from the docked SessionBar).
     */
    fun stopActiveSessionAsync()
}

/**
 * Safe default bridge for Compose previews and unit tests.
 */
open class NoOpShellBridge(
    initialSession: SessionBarModel? = null,
) : ShellBridge {
    override val activeSession: StateFlow<SessionBarModel?> = MutableStateFlow(initialSession)

    override suspend fun scanNearbyHosts(): List<NearbyHostItem> = emptyList()
    override fun startPartyHost() {}
    override fun joinParty(hostIp: String, code6: String) {}
    override fun startSurroundHost() {}
    override fun joinSurround(hostIp: String, code6: String) {}
    override fun startDirectSend() {}
    override fun joinDirectReceive(hostIp: String) {}
    override fun openDirectDuplex(hostIp: String?) {}
    override suspend fun stopActiveSession(): Boolean = true
    override fun stopActiveSessionAsync() {}
}

@StringRes
fun modeDisplayNameRes(mode: ActiveMode): Int = when (mode) {
    ActiveMode.PARTY -> R.string.mode_party
    ActiveMode.SURROUND -> R.string.mode_surround
    ActiveMode.BINAURAL -> R.string.binaural_screen_title
    ActiveMode.DIRECT_SEND -> R.string.mode_direct_send
    ActiveMode.DIRECT_RECEIVE -> R.string.mode_direct_receive
    ActiveMode.DIRECT_DUPLEX -> R.string.mode_direct_duplex
    ActiveMode.NONE -> R.string.home_title
}

fun modeIcon(mode: ActiveMode): ImageVector = when (mode) {
    ActiveMode.PARTY -> Icons.Rounded.MusicNote
    ActiveMode.SURROUND -> Icons.Rounded.SurroundSound
    ActiveMode.BINAURAL -> Icons.Rounded.Headphones
    ActiveMode.DIRECT_SEND -> Icons.Rounded.Cast
    ActiveMode.DIRECT_RECEIVE -> Icons.Rounded.Headphones
    ActiveMode.DIRECT_DUPLEX -> Icons.Rounded.SwapHoriz
    ActiveMode.NONE -> Icons.Rounded.MusicNote
}

fun ActiveMode.toDestination(): AppDestination = when (this) {
    ActiveMode.PARTY -> AppDestination.PARTY
    ActiveMode.SURROUND -> AppDestination.SURROUND
    ActiveMode.BINAURAL -> AppDestination.BINAURAL
    ActiveMode.DIRECT_SEND -> AppDestination.DIRECT_SEND
    ActiveMode.DIRECT_RECEIVE -> AppDestination.DIRECT_RECEIVE
    ActiveMode.DIRECT_DUPLEX -> AppDestination.DIRECT_DUPLEX
    ActiveMode.NONE -> AppDestination.HOME
}
