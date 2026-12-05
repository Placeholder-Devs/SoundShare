package com.example.soundshare.ui.state

import com.example.soundshare.ui.theme.SoundShareThemeMode

data class SettingsUiState(
    val clientName: String = "",
    val isLeftHanded: Boolean = false,
    val reachMode: Boolean = true,
    val themeMode: SoundShareThemeMode = SoundShareThemeMode.SYSTEM,
    val hapticFeedback: Boolean = true,
    val keepScreenOn: Boolean = false,
    val batteryExempt: Boolean = true,
    val batteryTip: String = "",
    val onlineLyricsEnabled: Boolean = false,
    val bufferIndex: Int = 0,
    val bufferLabel: String = "Auto",
    val autoPauseOnHeadset: Boolean = true,
    val perfModeIndex: Int = 0,
    val perfModeLabel: String = "Low latency",
    val audioGainIndex: Int = 0,
    val audioGainLabel: String = "0 dB (Flat)",
    val channelModeIndex: Int = 0,
    val channelModeLabel: String = "Stereo (L/R)",
    val tcpNoDelay: Boolean = true,
    val socketMultiplier: Int = 4,
    val connTimeoutSeconds: Int = 3,
    val customPortText: String = "5000",
    val customPortError: String? = null,
    val autoReconnect: Boolean = true,
    val wakeLockEnabled: Boolean = true,
    val deviceModel: String = "",
    val audioCapabilities: String = "",
    val appVersionText: String = "",
)
