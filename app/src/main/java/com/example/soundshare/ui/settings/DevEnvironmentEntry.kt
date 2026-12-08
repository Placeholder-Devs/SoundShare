package com.example.soundshare.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * The hidden way into the developer workspace (devenv/ at the project root): tap the Settings
 * title [TAPS_TO_OPEN] times, each within [MAX_GAP_MS] of the last.
 *
 * The workspace is opened by class name, not by a compile-time reference, so this file never
 * depends on devenv/ code: if the workspace is renamed or removed, the app still builds and the
 * taps just do nothing. devenv/ must keep [ACTIVITY_CLASS] as its entry point (it is declared
 * in app/src/main/AndroidManifest.xml).
 */
object DevEnvironmentEntry {
    const val ACTIVITY_CLASS = "com.example.soundshare.devenv.DevEnvironmentActivity"
    const val TAPS_TO_OPEN = 5
    const val MAX_GAP_MS = 1_500L

    /** Counts title taps; returns true on the tap that should open the workspace. */
    class TapCounter(private val now: () -> Long = SystemClock::uptimeMillis) {
        private var count = 0
        private var lastMs = Long.MIN_VALUE / 2

        fun onTap(): Boolean {
            val t = now()
            count = if (t - lastMs <= MAX_GAP_MS) count + 1 else 1
            lastMs = t
            if (count >= TAPS_TO_OPEN) {
                count = 0
                return true
            }
            return false
        }
    }

    fun open(context: Context) {
        try {
            context.startActivity(
                Intent().setClassName(context, ACTIVITY_CLASS)
                    .addFlags(if (context is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: ActivityNotFoundException) {
            Log.w("SoundShareDev", "developer workspace not available: $e")
        } catch (e: SecurityException) {
            Log.w("SoundShareDev", "developer workspace not available: $e")
        }
    }
}

/** The Settings title's tap handler: opens the developer workspace on the 5th quick tap. */
@Composable
fun rememberDevEnvironmentTitleTap(): () -> Unit {
    val context = LocalContext.current
    val counter = remember { DevEnvironmentEntry.TapCounter() }
    return remember(context) {
        { if (counter.onTap()) DevEnvironmentEntry.open(context) }
    }
}
