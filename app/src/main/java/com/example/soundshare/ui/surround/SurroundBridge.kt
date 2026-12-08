package com.example.soundshare.ui.surround

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.soundshare.surround.NativeSurroundEngine
import com.example.soundshare.surround.SurroundCalibration
import com.example.soundshare.surround.SurroundDeviceCache
import com.example.soundshare.surround.SurroundMicCalibrator
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.surround.SurroundService
import com.example.soundshare.surround.SurroundUi
import com.example.soundshare.ui.state.SurroundCodecMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.Locale

/**
 * Immutable snapshot of facts observed from [SurroundService] and [SurroundDeviceCache].
 */
data class SurroundEngineSnapshot(
    val available: Boolean = false,
    val phase: Int = SurroundUi.PHASE_IDLE,
    val serviceMode: Int = 0,
    val hasEngine: Boolean = false,
    val engineState: Int = SurroundProtocol.STATE_IDLE,
    val lastError: Int = SurroundProtocol.OK,
    val message: String = "",
    val hostIp: String = "",
    val pairingCode: String? = null,
    val hostName: String = "",
    val hostMode: Int = SurroundProtocol.MODE_PCM24,
    val hostFlags: Int = 0,
    val hostStreamInfo: String = "",
    val hostStreamingElapsedMs: Long = 0L,
    /** A file is playing on the host (pause/restart apply). */
    val hostHasFile: Boolean = false,
    val hostPaused: Boolean = false,
    val hostPositionMs: Long = 0L,
    /** 0 = the file declares no length. */
    val hostDurationMs: Long = 0L,
    val rosterIds: List<Int> = emptyList(),
    val rosterRoles: List<Int> = emptyList(),
    val rosterNames: List<String> = emptyList(),
    val calId: Int = 0,
    val calRoles: List<Int> = emptyList(),
    val calMessage: String = "",
    val calLines: List<String> = emptyList(),
    val role: Int = SurroundProtocol.ROLE_STANDBY,
    val roleOffsetUs: Int = 0,
    val nudgeUs: Int = 0,
    val deviceLatencyUs: Int = 0,
    val hasCachedDeviceLatency: Boolean = false,
    val discoveredHosts: List<SurroundProtocol.DiscoveredHost> = emptyList(),
    val telemetry: List<Long>? = null,
    val peerDiagnosis: String = "",
    val peerStreamingElapsedMs: Long = 0L,
    val defaultDeviceName: String = "",
)

/**
 * Abstraction over [SurroundService] and [SurroundDeviceCache] so [SurroundViewModel]
 * remains pure and fully testable without loading `libsoundshare_jni.so`.
 */
interface SurroundBridge {
    val snapshots: StateFlow<SurroundEngineSnapshot>

    fun bind() {}
    fun unbind() {}

    fun startHost(
        hostName: String,
        codecMode: SurroundCodecMode,
        bassMgmt: Boolean,
        virtual51: Boolean,
    ): Int

    fun startPeer(deviceName: String): Int
    fun stopSession()

    fun hostRotateCode(): Int
    fun hostRestart(): Int
    fun hostSetSourceUri(uri: Uri, mimeType: String?, displayName: String?, atmos: Boolean): Int
    fun hostReopenSource(atmos: Boolean): Int
    fun hostSetPaused(paused: Boolean): Int = SurroundProtocol.ERR_INVALID_STATE
    fun hostRestartSource(atmos: Boolean): Int = SurroundProtocol.ERR_INVALID_STATE
    fun clearSourceMessage()
    fun hostStartCalibration(peerId: Int): Int
    fun hostKick(peerId: Int): Int

    fun startDiscovery(timeoutMs: Int): Int
    fun connect(ip: String, code6: String): Int
    fun disconnect(): Int
    fun requestRole(role: Int): Int
    fun setOffsets(nudgeUs: Int, deviceLatencyUs: Int): Int
    fun requestCalibration(): Int

    fun getCachedNudgeUs(): Int
    fun setCachedNudgeUs(nudgeUs: Int): Int
    fun getCachedDeviceLatencyUs(): Int
    fun setCachedDeviceLatencyUs(latencyUs: Int): Int
    fun setPreferredRole(role: Int)
}

/**
 * Production [SurroundBridge] backed by [SurroundService], [SurroundDeviceCache],
 * and [SurroundMicCalibrator].
 */
class ServiceSurroundBridge(context: Context) : SurroundBridge, SurroundService.Listener {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = SurroundDeviceCache.forContext(appContext)
    private val deviceKey = SurroundDeviceCache.deviceKey(Build.MANUFACTURER, Build.MODEL)
    private val mic = SurroundMicCalibrator(appContext)

    private val available = NativeSurroundEngine.isAvailable()

    private val _snapshots = MutableStateFlow(
        SurroundEngineSnapshot(
            available = available,
            nudgeUs = cache.getNudgeUs(deviceKey),
            deviceLatencyUs = cache.getDeviceLatencyUs(deviceKey),
            hasCachedDeviceLatency = cache.hasDeviceLatency(deviceKey),
            defaultDeviceName = resolveDeviceName(),
        ),
    )
    override val snapshots: StateFlow<SurroundEngineSnapshot> = _snapshots.asStateFlow()

    private var service: SurroundService? = null
    private var bound = false
    private var active = false
    private var ticking = false
    private data class PendingPick(
        val uri: Uri,
        val mimeType: String?,
        val displayName: String?,
        val atmos: Boolean,
    )

    private var pendingPick: PendingPick? = null

    private var hostStreamStartedAtMs = 0L
    private var peerStreamStartedAtMs = 0L
    private var capturingCalId = 0
    private var capturingStartNs = 0L
    private var capturingDurationMs = 0

    private val telemetryBuffer = LongArray(SurroundProtocol.TELEMETRY_SLOTS)

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? SurroundService.LocalBinder)?.service() ?: return
            service = svc
            svc.addListener(this@ServiceSurroundBridge)
            val pick = pendingPick
            pendingPick = null
            if (pick != null) {
                hostSetSourceUri(pick.uri, pick.mimeType, pick.displayName, pick.atmos)
            }
            emitSnapshot()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service?.removeListener(this@ServiceSurroundBridge)
            service = null
            emitSnapshot()
        }

        override fun onBindingDied(name: ComponentName?) {
            service?.removeListener(this@ServiceSurroundBridge)
            service = null
            if (bound) {
                try {
                    appContext.unbindService(this)
                } catch (_: IllegalArgumentException) {
                }
                bound = false
                mainHandler.post {
                    if (active && !bound) {
                        bound = appContext.bindService(
                            Intent(appContext, SurroundService::class.java),
                            this,
                            0,
                        )
                    }
                    emitSnapshot()
                }
            }
            emitSnapshot()
        }
    }

    private val telemetryTick = object : Runnable {
        override fun run() {
            if (!ticking) return
            emitSnapshot()
            mainHandler.postDelayed(this, TELEMETRY_PERIOD_MS)
        }
    }

    override fun bind() {
        active = true
        if (!available) {
            emitSnapshot()
            return
        }
        if (!bound) {
            bound = appContext.bindService(
                Intent(appContext, SurroundService::class.java),
                conn,
                0,
            )
        }
        if (!ticking) {
            ticking = true
            mainHandler.post(telemetryTick)
        }
        emitSnapshot()
    }

    override fun unbind() {
        active = false
        ticking = false
        mainHandler.removeCallbacks(telemetryTick)
        abandonCapture()
        service?.removeListener(this)
        if (bound) {
            try {
                appContext.unbindService(conn)
            } catch (_: IllegalArgumentException) {
            }
            bound = false
        }
        service = null
    }

    override fun onSurroundUpdate() {
        emitSnapshot()
    }

    override fun onCalibrationArm(calId: Int, captureStartNs: Long, durationMs: Int): Boolean {
        if (!active) return false
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val svc = service ?: return false
        capturingCalId = calId
        capturingStartNs = captureStartNs
        capturingDurationMs = durationMs
        mic.start(calId, captureStartNs, durationMs) { id, pcm, firstNs ->
            svc.submitCalibration(id, pcm, firstNs)
            mainHandler.post {
                if (capturingCalId == id) capturingCalId = 0
                emitSnapshot()
            }
        }
        return true
    }

    private fun abandonCapture() {
        val id = capturingCalId
        if (id == 0) return
        capturingCalId = 0
        mic.cancel()
        service?.submitCalibration(id, ShortArray(0), 0L)
    }

    override fun startHost(
        hostName: String,
        codecMode: SurroundCodecMode,
        bassMgmt: Boolean,
        virtual51: Boolean,
    ): Int {
        val name = hostName.trim().ifEmpty { resolveDeviceName() }
        val rc = SurroundService.start(
            appContext,
            SurroundService.MODE_HOST,
            name,
            codecMode.wireValue,
            SurroundProtocol.hostFlags(bassMgmt, virtual51),
        )
        if (rc == SurroundProtocol.OK && !bound && active) {
            bound = appContext.bindService(Intent(appContext, SurroundService::class.java), conn, 0)
        }
        emitSnapshot()
        return rc
    }

    override fun startPeer(deviceName: String): Int {
        val name = deviceName.trim().ifEmpty { resolveDeviceName() }
        val rc = SurroundService.start(appContext, SurroundService.MODE_PEER, name, 0, 0)
        if (rc == SurroundProtocol.OK && !bound && active) {
            bound = appContext.bindService(Intent(appContext, SurroundService::class.java), conn, 0)
        }
        emitSnapshot()
        return rc
    }

    override fun stopSession() {
        abandonCapture()
        val svc = service
        if (svc != null) {
            svc.stopSession()
        } else {
            SurroundService.stop(appContext)
        }
        emitSnapshot()
    }

    override fun hostRotateCode(): Int =
        service?.hostRotateCode() ?: SurroundProtocol.ERR_INVALID_STATE

    override fun hostRestart(): Int =
        service?.hostRestart() ?: SurroundProtocol.ERR_INVALID_STATE

    override fun hostSetSourceUri(uri: Uri, mimeType: String?, displayName: String?, atmos: Boolean): Int {
        val svc = service
        if (svc == null) {
            pendingPick = PendingPick(uri, mimeType, displayName, atmos)
            return SurroundProtocol.OK
        }
        val problem = SurroundUi.sourceProblem(mimeType, displayName)
        if (problem != null) {
            svc.setSourceMessage(problem)
            emitSnapshot()
            return SurroundProtocol.ERR_UNSUPPORTED
        }
        return svc.hostSetSourceFile(uri, displayName, atmos)
    }

    override fun hostReopenSource(atmos: Boolean): Int {
        val svc = service ?: return SurroundProtocol.OK
        return svc.hostReopenSource(atmos)
    }

    override fun hostSetPaused(paused: Boolean): Int {
        val rc = service?.hostSetPaused(paused) ?: SurroundProtocol.ERR_INVALID_STATE
        emitSnapshot()
        return rc
    }

    override fun hostRestartSource(atmos: Boolean): Int {
        val rc = service?.hostRestartSource(atmos) ?: SurroundProtocol.ERR_INVALID_STATE
        emitSnapshot()
        return rc
    }

    override fun clearSourceMessage() {
        service?.setSourceMessage("")
        emitSnapshot()
    }

    override fun hostStartCalibration(peerId: Int): Int =
        service?.hostStartCalibration(peerId) ?: SurroundProtocol.ERR_INVALID_STATE

    override fun hostKick(peerId: Int): Int =
        service?.hostKick(peerId) ?: SurroundProtocol.ERR_INVALID_STATE

    override fun startDiscovery(timeoutMs: Int): Int =
        service?.startDiscovery(timeoutMs) ?: SurroundProtocol.ERR_INVALID_STATE

    override fun connect(ip: String, code6: String): Int =
        service?.connect(ip, code6) ?: SurroundProtocol.ERR_INVALID_STATE

    override fun disconnect(): Int =
        service?.disconnect() ?: SurroundProtocol.ERR_INVALID_STATE

    override fun requestRole(role: Int): Int =
        service?.requestRole(role) ?: SurroundProtocol.ERR_INVALID_STATE

    override fun setOffsets(nudgeUs: Int, deviceLatencyUs: Int): Int {
        val svc = service ?: return SurroundProtocol.OK
        return if (svc.hasEngine() && svc.mode() == SurroundService.MODE_PEER) {
            svc.setOffsets(nudgeUs, deviceLatencyUs)
        } else {
            SurroundProtocol.OK
        }
    }

    override fun requestCalibration(): Int =
        service?.requestCalibration() ?: SurroundProtocol.ERR_INVALID_STATE

    override fun getCachedNudgeUs(): Int = cache.getNudgeUs(deviceKey)

    override fun setCachedNudgeUs(nudgeUs: Int): Int =
        cache.setNudgeUs(deviceKey, nudgeUs.toLong()).also { emitSnapshot() }

    override fun getCachedDeviceLatencyUs(): Int = cache.getDeviceLatencyUs(deviceKey)

    override fun setCachedDeviceLatencyUs(latencyUs: Int): Int =
        cache.setDeviceLatencyUs(deviceKey, latencyUs.toLong()).also { emitSnapshot() }

    override fun setPreferredRole(role: Int) {
        cache.setPreferredRole(role)
    }

    private fun emitSnapshot() {
        val svc = service
        val phase = svc?.sessionPhase()
            ?: if (SurroundService.isActive()) SurroundUi.PHASE_STARTING else SurroundUi.PHASE_IDLE
        val hasEngine = svc?.hasEngine() == true
        val svcMode = svc?.mode() ?: 0
        val st = svc?.state() ?: SurroundProtocol.STATE_IDLE
        val nowMs = SystemClock.elapsedRealtime()

        val hostStreaming = svcMode == SurroundService.MODE_HOST &&
            (st == SurroundProtocol.STATE_HOST_STREAMING || st == SurroundProtocol.STATE_HOST_CALIBRATING)
        if (hostStreaming && hostStreamStartedAtMs == 0L) {
            hostStreamStartedAtMs = nowMs
        } else if (!hostStreaming) {
            hostStreamStartedAtMs = 0L
        }

        val peerStreaming = svcMode == SurroundService.MODE_PEER &&
            (st == SurroundProtocol.STATE_STREAMING || st == SurroundProtocol.STATE_CALIBRATING)
        if (peerStreaming && peerStreamStartedAtMs == 0L) {
            peerStreamStartedAtMs = nowMs
        } else if (!peerStreaming) {
            peerStreamStartedAtMs = 0L
        }

        val telemetryList: List<Long>? = if (svc != null && hasEngine &&
            svc.getTelemetry(telemetryBuffer) == SurroundProtocol.OK
        ) {
            telemetryBuffer.toList()
        } else {
            null
        }

        val rosterIdsList = svc?.rosterIds()?.toList() ?: emptyList()
        val rosterRolesList = svc?.rosterRoles()?.toList() ?: emptyList()
        val rosterNamesList = svc?.rosterNames()?.toList() ?: emptyList()

        val isCalibrating = st == SurroundProtocol.STATE_HOST_CALIBRATING || st == SurroundProtocol.STATE_CALIBRATING
        val calRolesList = if (isCalibrating) {
            if (svcMode == SurroundService.MODE_HOST) {
                rosterRolesList.filter { it in 0..5 }.distinct()
            } else {
                val r = svc?.role() ?: SurroundProtocol.ROLE_STANDBY
                if (r in 0..5) listOf(r) else emptyList()
            }
        } else {
            emptyList()
        }

        val calMsg = if (capturingCalId != 0) {
            SurroundCalibration.progress(System.nanoTime(), capturingStartNs, capturingDurationMs)
        } else {
            svc?.calibrationMessage().orEmpty()
        }

        val peerDiag = if (svc != null && telemetryList != null) {
            svc.peerDiagnosis(telemetryBuffer)
        } else {
            ""
        }

        val playback = if (svc != null && svcMode == SurroundService.MODE_HOST && hasEngine) {
            svc.hostPlayback()
        } else {
            null
        }
        _snapshots.value = SurroundEngineSnapshot(
            available = available,
            phase = phase,
            serviceMode = svcMode,
            hasEngine = hasEngine,
            engineState = st,
            lastError = svc?.lastError() ?: SurroundProtocol.OK,
            message = svc?.message().orEmpty(),
            hostIp = if (svcMode == SurroundService.MODE_HOST && hasEngine) getLocalIpAddress(appContext) else "",
            pairingCode = svc?.pairingCode(),
            hostName = svc?.hostName().orEmpty(),
            hostMode = svc?.hostMode() ?: SurroundProtocol.MODE_PCM24,
            hostFlags = svc?.hostFlags() ?: 0,
            hostStreamInfo = if (svc != null && svcMode == SurroundService.MODE_HOST && hasEngine) {
                svc.hostStreamInfo()
            } else {
                ""
            },
            hostStreamingElapsedMs = if (hostStreamStartedAtMs == 0L) 0L else nowMs - hostStreamStartedAtMs,
            hostHasFile = playback != null,
            hostPaused = playback?.get(0) == 1L,
            hostPositionMs = playback?.get(1) ?: 0L,
            hostDurationMs = playback?.get(2) ?: 0L,
            rosterIds = rosterIdsList,
            rosterRoles = rosterRolesList,
            rosterNames = rosterNamesList,
            calId = svc?.calibrationId() ?: 0,
            calRoles = calRolesList,
            calMessage = calMsg,
            calLines = svc?.calibrationLines() ?: emptyList(),
            role = svc?.role() ?: SurroundProtocol.ROLE_STANDBY,
            roleOffsetUs = svc?.roleOffsetUs() ?: 0,
            nudgeUs = cache.getNudgeUs(deviceKey),
            deviceLatencyUs = cache.getDeviceLatencyUs(deviceKey),
            hasCachedDeviceLatency = cache.hasDeviceLatency(deviceKey),
            discoveredHosts = svc?.discovered() ?: emptyList(),
            telemetry = telemetryList,
            peerDiagnosis = peerDiag,
            peerStreamingElapsedMs = if (peerStreamStartedAtMs == 0L) 0L else nowMs - peerStreamStartedAtMs,
            defaultDeviceName = resolveDeviceName(),
        )
    }

    private fun resolveDeviceName(): String {
        return try {
            val n = Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
            if (!n.isNullOrBlank()) n.trim() else Build.MODEL
        } catch (_: RuntimeException) {
            Build.MODEL
        }
    }

    private companion object {
        const val TELEMETRY_PERIOD_MS = 500L
        val EXCLUDED_IFACE_PREFIXES = arrayOf(
            "rmnet", "ccmni", "tun", "ppp", "v4-", "clat", "dummy", "ipsec", "r_rmnet", "ifb",
            "seth_", "sipa_",
        )
        val PREFERRED_IFACE_PREFIXES = arrayOf(
            "wlan", "ap", "swlan", "softap", "eth", "rndis", "usb", "bt-pan",
        )

        fun getLocalIpAddress(ctx: Context): String {
            try {
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                if (cm != null) {
                    for (net in cm.allNetworks) {
                        val caps = cm.getNetworkCapabilities(net) ?: continue
                        val isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        if (!isLan) continue
                        val lp = cm.getLinkProperties(net) ?: continue
                        for (la in lp.linkAddresses) {
                            val a = la.address
                            if (a is Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress) {
                                val h = a.hostAddress
                                if (h != null && !h.startsWith("192.0.0.")) return h
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }

            var bestIp = ""
            var bestRank = Int.MAX_VALUE
            try {
                for (ni in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!ni.isUp || ni.isLoopback) continue
                    val name = ni.name?.lowercase(Locale.ROOT).orEmpty()
                    if (EXCLUDED_IFACE_PREFIXES.any { name.startsWith(it) }) continue
                    val group = PREFERRED_IFACE_PREFIXES.indexOfFirst { name.startsWith(it) }
                        .let { if (it >= 0) it else PREFERRED_IFACE_PREFIXES.size }
                    for (a in Collections.list(ni.inetAddresses)) {
                        if (a !is Inet4Address || a.isLoopbackAddress || a.isLinkLocalAddress) continue
                        val h = a.hostAddress ?: continue
                        if (h.startsWith("192.0.0.")) continue
                        val sitePenalty = if (a.isSiteLocalAddress) 0 else 1
                        val rank = group * 2 + sitePenalty
                        if (rank < bestRank) {
                            bestRank = rank
                            bestIp = h
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return bestIp
        }
    }
}
