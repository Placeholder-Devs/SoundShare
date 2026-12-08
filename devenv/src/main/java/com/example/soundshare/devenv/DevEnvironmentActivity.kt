package com.example.soundshare.devenv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode

/**
 * Entry point of the developer workspace. Opened from the app's Settings screen by tapping the
 * "Settings" title 5 times (app/.../ui/settings/DevEnvironmentEntry.kt opens this class by
 * name, and app/src/main/AndroidManifest.xml declares it): keep this class name and package.
 * Everything else in devenv/ is free to change.
 */
class DevEnvironmentActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
                DevWorkspace(onExit = ::finish)
            }
        }
    }
}
