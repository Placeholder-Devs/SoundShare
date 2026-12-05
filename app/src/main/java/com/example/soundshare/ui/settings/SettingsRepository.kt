package com.example.soundshare.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.example.soundshare.R
import com.example.soundshare.SettingsFragment
import com.example.soundshare.fileshare.NativeFileShareEngine
import com.example.soundshare.surround.NativeSurroundEngine
import com.example.soundshare.ui.state.SettingsUiState
import com.example.soundshare.ui.theme.SoundShareThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

data class SettingsSnapshot(
    val settings: SettingsUiState = SettingsUiState(),
    val defaultQualityPresetIndex: Int = SettingsRepository.DEFAULT_QUALITY_PRESET_INDEX,
)

/**
 * SharedPreferences("soundshare_settings") repository preserving every key and validation rule
 * from SettingsFragment.java plus new UI ergonomic/theme/preset preferences.
 */
class SettingsRepository(
    context: Context,
    @Volatile private var listener: SettingsFragment.OnSettingsChangedListener? = null,
) {
    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var suppressPrefsListener = false

    private val _snapshot = MutableStateFlow(readSnapshotFromPrefs())
    val snapshot: StateFlow<SettingsSnapshot> = _snapshot.asStateFlow()

    // Keep strong reference because SharedPreferences uses WeakHashMap internally.
    private val prefsChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (!suppressPrefsListener) {
                refreshFromPlatform()
            }
        }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefsChangeListener)
    }

    fun setOnSettingsChangedListener(onSettingsChangedListener: SettingsFragment.OnSettingsChangedListener?) {
        listener = onSettingsChangedListener
    }

    fun release() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefsChangeListener)
    }

    fun refreshFromPlatform() {
        val current = _snapshot.value.settings
        val fresh = readSnapshotFromPrefs()
        val preservedPortText = if (current.customPortError != null) {
            current.customPortText
        } else {
            fresh.settings.customPortText
        }
        _snapshot.value = fresh.copy(
            settings = fresh.settings.copy(
                customPortText = preservedPortText,
                customPortError = current.customPortError,
            ),
        )
    }

    fun updateClientName(rawName: String) {
        val trimmed = rawName.trim()
        writeSilently { putString(KEY_CLIENT_NAME, trimmed) }
        _snapshot.update { it.copy(settings = it.settings.copy(clientName = rawName)) }
        notifySettingChanged(KEY_CLIENT_NAME)
    }

    fun updateHandedness(isLeftHanded: Boolean) {
        val value = if (isLeftHanded) HANDEDNESS_LEFT else HANDEDNESS_RIGHT
        writeSilently { putString(KEY_UI_HANDEDNESS, value) }
        _snapshot.update { it.copy(settings = it.settings.copy(isLeftHanded = isLeftHanded)) }
        notifySettingChanged(KEY_UI_HANDEDNESS)
    }

    fun updateReachMode(enabled: Boolean) {
        writeSilently { putBoolean(KEY_UI_REACH_MODE, enabled) }
        _snapshot.update { it.copy(settings = it.settings.copy(reachMode = enabled)) }
        notifySettingChanged(KEY_UI_REACH_MODE)
    }

    fun updateThemeMode(mode: SoundShareThemeMode) {
        val serialized = when (mode) {
            SoundShareThemeMode.SYSTEM -> THEME_SYSTEM
            SoundShareThemeMode.LIGHT -> THEME_LIGHT
            SoundShareThemeMode.DARK -> THEME_DARK
        }
        writeSilently { putString(KEY_UI_THEME_MODE, serialized) }
        _snapshot.update { it.copy(settings = it.settings.copy(themeMode = mode)) }
        notifySettingChanged(KEY_UI_THEME_MODE)
    }

    fun updateHapticFeedback(enabled: Boolean) {
        writeSilently { putBoolean(KEY_HAPTIC_FEEDBACK, enabled) }
        _snapshot.update { it.copy(settings = it.settings.copy(hapticFeedback = enabled)) }
        notifySettingChanged(KEY_HAPTIC_FEEDBACK)
    }

    fun updateKeepScreenOn(enabled: Boolean) {
        writeSilently { putBoolean(KEY_KEEP_SCREEN_ON, enabled) }
        _snapshot.update { it.copy(settings = it.settings.copy(keepScreenOn = enabled)) }
        notifySettingChanged(KEY_KEEP_SCREEN_ON)
    }

    fun updateOnlineLyricsEnabled(enabled: Boolean) {
        suppressPrefsListener = true
        try {
            SettingsFragment.setOnlineLyricsEnabled(appContext, enabled)
        } finally {
            suppressPrefsListener = false
        }
        _snapshot.update { it.copy(settings = it.settings.copy(onlineLyricsEnabled = enabled)) }
        listener?.onSettingChanged(KEY_ONLINE_LYRICS)
    }

    fun updateBufferIndex(index: Int) {
        val clamped = index.coerceIn(0, BUFFER_VALUES.lastIndex)
        writeSilently { putInt(KEY_BUFFER_INDEX, clamped) }
        _snapshot.update {
            it.copy(
                settings = it.settings.copy(
                    bufferIndex = clamped,
                    bufferLabel = bufferLabelForIndex(clamped),
                ),
            )
        }
        notifySettingChanged(KEY_BUFFER_INDEX)
    }

    fun updateDefaultQualityPreset(presetIndex: Int) {
        val clamped = presetIndex.coerceIn(0, QUALITY_PRESET_MAX_INDEX)
        writeSilently { putInt(KEY_DEFAULT_QUALITY_PRESET, clamped) }
        _snapshot.update { it.copy(defaultQualityPresetIndex = clamped) }
        notifySettingChanged(KEY_DEFAULT_QUALITY_PRESET)
    }

    fun updateAutoPauseOnHeadset(enabled: Boolean) {
        writeSilently { putBoolean(KEY_AUTO_PAUSE_ON_HEADSET, enabled) }
        _snapshot.update { it.copy(settings = it.settings.copy(autoPauseOnHeadset = enabled)) }
        notifySettingChanged(KEY_AUTO_PAUSE_ON_HEADSET)
    }

    fun updatePerfMode(index: Int) {
        val clamped = index.coerceIn(0, PERF_MODES.lastIndex)
        writeSilently { putInt(KEY_PERF_MODE, clamped) }
        _snapshot.update {
            it.copy(
                settings = it.settings.copy(
                    perfModeIndex = clamped,
                    perfModeLabel = PERF_MODES[clamped],
                ),
            )
        }
        notifySettingChanged(KEY_PERF_MODE)
    }

    fun updateAudioGain(index: Int) {
        val clamped = index.coerceIn(0, GAIN_LABELS.lastIndex)
        writeSilently { putInt(KEY_AUDIO_GAIN, clamped) }
        _snapshot.update {
            it.copy(
                settings = it.settings.copy(
                    audioGainIndex = clamped,
                    audioGainLabel = GAIN_LABELS[clamped],
                ),
            )
        }
        notifySettingChanged(KEY_AUDIO_GAIN)
    }

    fun updateChannelMode(index: Int) {
        val clamped = index.coerceIn(0, CHANNEL_MODES.lastIndex)
        writeSilently { putInt(KEY_CHANNEL_MODE, clamped) }
        _snapshot.update {
            it.copy(
                settings = it.settings.copy(
                    channelModeIndex = clamped,
                    channelModeLabel = CHANNEL_MODES[clamped],
                ),
            )
        }
        notifySettingChanged(KEY_CHANNEL_MODE)
    }

    fun updateTcpNoDelay(enabled: Boolean) {
        writeSilently { putBoolean(KEY_TCP_NODELAY, enabled) }
        _snapshot.update { it.copy(settings = it.settings.copy(tcpNoDelay = enabled)) }
        notifySettingChanged(KEY_TCP_NODELAY)
    }

    fun updateSocketMultiplier(multiplier: Int) {
        val clamped = multiplier.coerceIn(MIN_SOCKET_MULTIPLIER, MAX_SOCKET_MULTIPLIER)
        writeSilently { putInt(KEY_SOCKET_MULTIPLIER, clamped) }
        _snapshot.update { it.copy(settings = it.settings.copy(socketMultiplier = clamped)) }
        notifySettingChanged(KEY_SOCKET_MULTIPLIER)
    }

    fun updateConnTimeoutSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(MIN_CONN_TIMEOUT_SEC, MAX_CONN_TIMEOUT_SEC)
        writeSilently { putInt(KEY_CONN_TIMEOUT, clamped) }
        _snapshot.update { it.copy(settings = it.settings.copy(connTimeoutSeconds = clamped)) }
        notifySettingChanged(KEY_CONN_TIMEOUT)
    }

    /**
     * Validates port input identically to SettingsFragment.java:
     * - Empty input clears inline error without overwriting the last valid saved port.
     * - Allowed ports (1025..65535 excluding 5001..5007 and 5010..5015) are saved immediately.
     * - Any other value shows an inline error naming reserved ports and NEVER saves.
     */
    fun updateCustomPortText(rawText: String) {
        val digitsOnly = rawText.filter { it.isDigit() }.take(5)
        val trimmed = digitsOnly.trim()
        if (trimmed.isEmpty()) {
            _snapshot.update {
                it.copy(
                    settings = it.settings.copy(
                        customPortText = digitsOnly,
                        customPortError = null,
                    ),
                )
            }
            return
        }

        val parsed = trimmed.toIntOrNull()
        if (parsed != null && isAllowedCustomPort(parsed)) {
            val previous = prefs.getInt(KEY_CUSTOM_PORT, DEFAULT_STREAM_PORT)
            if (previous != parsed) {
                writeSilently { putInt(KEY_CUSTOM_PORT, parsed) }
                notifySettingChanged(KEY_CUSTOM_PORT)
            }
            _snapshot.update {
                it.copy(
                    settings = it.settings.copy(
                        customPortText = digitsOnly,
                        customPortError = null,
                    ),
                )
            }
        } else {
            val errorText = appContext.getString(R.string.settings_port_error)
            _snapshot.update {
                it.copy(
                    settings = it.settings.copy(
                        customPortText = digitsOnly,
                        customPortError = errorText,
                    ),
                )
            }
        }
    }

    fun updateAutoReconnect(enabled: Boolean) {
        writeSilently { putBoolean(KEY_AUTO_RECONNECT, enabled) }
        _snapshot.update { it.copy(settings = it.settings.copy(autoReconnect = enabled)) }
        notifySettingChanged(KEY_AUTO_RECONNECT)
    }

    fun updateWakeLockEnabled(enabled: Boolean) {
        writeSilently { putBoolean(KEY_WAKELOCK_ENABLED, enabled) }
        _snapshot.update { it.copy(settings = it.settings.copy(wakeLockEnabled = enabled)) }
        notifySettingChanged(KEY_WAKELOCK_ENABLED)
    }

    fun resetToDefaults() {
        writeSilently { clear() }
        _snapshot.value = readSnapshotFromPrefs()
        notifySettingChanged("reset")
    }

    fun openBatterySettings(launcherContext: Context = appContext): Boolean {
        val isAppContext = launcherContext === appContext
        val flags = if (isAppContext) Intent.FLAG_ACTIVITY_NEW_TASK else 0
        try {
            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(flags)
            }
            launcherContext.startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", launcherContext.packageName, null),
            ).apply {
                addFlags(flags)
            }
            launcherContext.startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
        return false
    }

    private inline fun writeSilently(block: SharedPreferences.Editor.() -> Unit) {
        suppressPrefsListener = true
        try {
            prefs.edit().apply(block).apply()
        } finally {
            suppressPrefsListener = false
        }
    }

    private fun notifySettingChanged(key: String) {
        listener?.onSettingChanged(key)
        runCatching {
            val method = SettingsFragment::class.java.getDeclaredMethod("notifyChange", String::class.java)
            method.isAccessible = true
            method.invoke(null, key)
        }
    }

    private fun readSnapshotFromPrefs(): SettingsSnapshot {
        val bufferIdx = prefs.getInt(KEY_BUFFER_INDEX, 0).coerceIn(0, BUFFER_VALUES.lastIndex)
        val perfMode = prefs.getInt(KEY_PERF_MODE, 0).coerceIn(0, PERF_MODES.lastIndex)
        val audioGain = prefs.getInt(KEY_AUDIO_GAIN, 0).coerceIn(0, GAIN_LABELS.lastIndex)
        val channelMode = prefs.getInt(KEY_CHANNEL_MODE, 0).coerceIn(0, CHANNEL_MODES.lastIndex)
        val socketMul = prefs.getInt(KEY_SOCKET_MULTIPLIER, DEFAULT_SOCKET_MULTIPLIER)
            .coerceIn(MIN_SOCKET_MULTIPLIER, MAX_SOCKET_MULTIPLIER)
        val connTimeout = prefs.getInt(KEY_CONN_TIMEOUT, DEFAULT_CONN_TIMEOUT_SEC)
            .coerceIn(MIN_CONN_TIMEOUT_SEC, MAX_CONN_TIMEOUT_SEC)

        val savedPort = prefs.getInt(KEY_CUSTOM_PORT, DEFAULT_STREAM_PORT)
        val effectivePort = if (isAllowedCustomPort(savedPort)) savedPort else DEFAULT_STREAM_PORT

        val handedness = prefs.getString(KEY_UI_HANDEDNESS, HANDEDNESS_RIGHT)
        val isLeftHanded = handedness == HANDEDNESS_LEFT
        val reachMode = prefs.getBoolean(KEY_UI_REACH_MODE, true)
        val themeMode = when (prefs.getString(KEY_UI_THEME_MODE, THEME_SYSTEM)) {
            THEME_LIGHT -> SoundShareThemeMode.LIGHT
            THEME_DARK -> SoundShareThemeMode.DARK
            else -> SoundShareThemeMode.SYSTEM
        }
        val defaultPreset = prefs.getInt(KEY_DEFAULT_QUALITY_PRESET, DEFAULT_QUALITY_PRESET_INDEX)
            .coerceIn(0, QUALITY_PRESET_MAX_INDEX)

        val batteryExempt = isIgnoringBatteryOptimizations(appContext)
        val uiState = SettingsUiState(
            clientName = prefs.getString(KEY_CLIENT_NAME, "").orEmpty(),
            isLeftHanded = isLeftHanded,
            reachMode = reachMode,
            themeMode = themeMode,
            hapticFeedback = prefs.getBoolean(KEY_HAPTIC_FEEDBACK, true),
            keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false),
            batteryExempt = batteryExempt,
            batteryTip = manufacturerTip(),
            onlineLyricsEnabled = prefs.getBoolean(KEY_ONLINE_LYRICS, false),
            bufferIndex = bufferIdx,
            bufferLabel = bufferLabelForIndex(bufferIdx),
            autoPauseOnHeadset = prefs.getBoolean(KEY_AUTO_PAUSE_ON_HEADSET, true),
            perfModeIndex = perfMode,
            perfModeLabel = PERF_MODES[perfMode],
            audioGainIndex = audioGain,
            audioGainLabel = GAIN_LABELS[audioGain],
            channelModeIndex = channelMode,
            channelModeLabel = CHANNEL_MODES[channelMode],
            tcpNoDelay = prefs.getBoolean(KEY_TCP_NODELAY, true),
            socketMultiplier = socketMul,
            connTimeoutSeconds = connTimeout,
            customPortText = effectivePort.toString(),
            customPortError = null,
            autoReconnect = prefs.getBoolean(KEY_AUTO_RECONNECT, true),
            wakeLockEnabled = prefs.getBoolean(KEY_WAKELOCK_ENABLED, true),
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})",
            audioCapabilities = readAudioCapabilities(),
            appVersionText = buildVersionDiagnostics(appContext),
        )
        return SettingsSnapshot(
            settings = uiState,
            defaultQualityPresetIndex = defaultPreset,
        )
    }

    companion object {
        const val PREFS_NAME = SettingsFragment.PREFS_NAME

        // Existing 15 keys preserved 1:1 from SettingsFragment.java
        const val KEY_CLIENT_NAME = SettingsFragment.KEY_CLIENT_NAME
        const val KEY_ONLINE_LYRICS = SettingsFragment.KEY_ONLINE_LYRICS
        const val KEY_KEEP_SCREEN_ON = SettingsFragment.KEY_KEEP_SCREEN_ON
        const val KEY_HAPTIC_FEEDBACK = SettingsFragment.KEY_HAPTIC_FEEDBACK
        const val KEY_BUFFER_INDEX = SettingsFragment.KEY_BUFFER_INDEX
        const val KEY_AUTO_PAUSE_ON_HEADSET = SettingsFragment.KEY_AUTO_PAUSE_ON_HEADSET
        const val KEY_PERF_MODE = SettingsFragment.KEY_PERF_MODE
        const val KEY_AUDIO_GAIN = SettingsFragment.KEY_AUDIO_GAIN
        const val KEY_CHANNEL_MODE = SettingsFragment.KEY_CHANNEL_MODE
        const val KEY_TCP_NODELAY = SettingsFragment.KEY_TCP_NODELAY
        const val KEY_SOCKET_MULTIPLIER = SettingsFragment.KEY_SOCKET_MULTIPLIER
        const val KEY_CONN_TIMEOUT = SettingsFragment.KEY_CONN_TIMEOUT
        const val KEY_CUSTOM_PORT = SettingsFragment.KEY_CUSTOM_PORT
        const val KEY_AUTO_RECONNECT = SettingsFragment.KEY_AUTO_RECONNECT
        const val KEY_WAKELOCK_ENABLED = SettingsFragment.KEY_WAKELOCK_ENABLED

        // New UI keys in soundshare_settings
        const val KEY_UI_HANDEDNESS = "ui_handedness"
        const val KEY_UI_REACH_MODE = "ui_reach_mode"
        const val KEY_UI_THEME_MODE = "ui_theme_mode"
        const val KEY_DEFAULT_QUALITY_PRESET = "default_quality_preset"

        const val HANDEDNESS_RIGHT = "right"
        const val HANDEDNESS_LEFT = "left"
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"

        const val DEFAULT_STREAM_PORT = SettingsFragment.DEFAULT_STREAM_PORT
        const val DEFAULT_SOCKET_MULTIPLIER = 4
        const val MIN_SOCKET_MULTIPLIER = 1
        const val MAX_SOCKET_MULTIPLIER = 16
        const val DEFAULT_CONN_TIMEOUT_SEC = 3
        const val MIN_CONN_TIMEOUT_SEC = 1
        const val MAX_CONN_TIMEOUT_SEC = 10
        const val DEFAULT_QUALITY_PRESET_INDEX = 2
        const val QUALITY_PRESET_MAX_INDEX = 6

        val BUFFER_VALUES = intArrayOf(
            0, 32, 64, 128, 256, 512, 1024, 2048, 4096, 4800, 9600, 19200, 48000,
        )

        val PERF_MODES = listOf("Low latency", "None", "Power saving")
        val GAIN_LABELS = listOf("0 dB (Flat)", "+3 dB boost", "+6 dB boost", "+9 dB boost")
        val CHANNEL_MODES = listOf("Stereo (L/R)", "Mono downmix", "Inverted (R/L)")

        fun bufferLabelForIndex(index: Int): String {
            val safe = index.coerceIn(0, BUFFER_VALUES.lastIndex)
            val value = BUFFER_VALUES[safe]
            return if (value == 0) "Auto" else value.toString()
        }

        /** Matches NetUtils.isAllowedCustomPort(int) contract exactly. */
        fun isAllowedCustomPort(port: Int): Boolean {
            if (port < 1025 || port > 65535) return false
            return (port < 5001 || port > 5007) && (port < 5010 || port > 5015)
        }

        /** Matches BatteryOptHelper.isIgnoringOptimizations(Context). */
        fun isIgnoringBatteryOptimizations(context: Context): Boolean = try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        } catch (_: Throwable) {
            true
        }

        /** Matches BatteryOptHelper.manufacturerTip(). */
        fun manufacturerTip(): String {
            val m = (Build.MANUFACTURER ?: "").lowercase(Locale.ROOT)
            val b = (Build.BRAND ?: "").lowercase(Locale.ROOT)
            fun has(key: String) = m.contains(key) || b.contains(key)
            return when {
                has("xiaomi") || has("redmi") || has("poco") ->
                    "Settings → Apps → SoundShare → Battery saver → No restrictions, and enable Autostart."
                has("oppo") || has("realme") || has("oneplus") ->
                    "Settings → Apps → SoundShare → Battery → Allow background activity."
                has("vivo") || has("iqoo") ->
                    "Settings → Apps → SoundShare → Battery → Background power consumption → Allow."
                has("huawei") || has("honor") ->
                    "Settings → Battery → App launch → SoundShare → Manage manually (allow all)."
                has("samsung") ->
                    "Settings → Apps → SoundShare → Battery → Unrestricted, and remove it from Sleeping apps."
                else ->
                    "Settings → Apps → SoundShare → Battery → Unrestricted (or \"Don't optimise\")."
            }
        }

        fun readAudioCapabilities(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "Playback: up to 32-bit float / 192 kHz (if the device supports it). " +
                "Capture: system audio via MediaProjection, may be limited to 48 kHz / 16-bit."
        } else {
            "Playback: 16/24-bit PCM. Capture: system audio via MediaProjection, " +
                "may be limited to 48 kHz / 16-bit."
        }

        fun buildVersionDiagnostics(context: Context): String {
            var versionName = "1.0"
            var versionCode = 1L
            try {
                val pm = context.packageManager
                val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(context.packageName, 0)
                }
                if (!pi.versionName.isNullOrEmpty()) {
                    versionName = pi.versionName!!
                }
                versionCode = pi.longVersionCode
            } catch (_: PackageManager.NameNotFoundException) {
            }
            val nativeOk = runCatching {
                NativeSurroundEngine.isAvailable() && NativeFileShareEngine.isAvailable()
            }.getOrDefault(false)
            return "Version $versionName (build $versionCode), Android SDK ${Build.VERSION.SDK_INT}\n" +
                "Native audio engine: ${if (nativeOk) "available" else "unavailable"}"
        }
    }
}
