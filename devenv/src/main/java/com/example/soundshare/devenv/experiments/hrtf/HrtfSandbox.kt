package com.example.soundshare.devenv.experiments.hrtf

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.soundshare.devenv.DevExperiment
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.TonalSurfaceCard
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlin.random.Random

/**
 * Headphone test bench for HRTF work: noise bursts rendered through an [HrtfRenderer] at a
 * direction set by sliders. Replace [SimpleBinauralRenderer] with a real HRTF to hear it.
 */
object HrtfSandbox {
    val experiment = DevExperiment(
        id = "hrtf-sandbox",
        title = "HRTF sandbox",
        summary = "Binaural rendering test bench (use headphones). Ships with a simple " +
            "spherical-head placeholder; plug a real HRTF into HrtfRenderer.",
        content = { Sandbox() },
    )
}

@Composable
private fun Sandbox() {
    val colors = SoundShareThemeTokens.colors
    val player = remember { HrtfPreviewPlayer(SimpleBinauralRenderer()) }
    var playing by remember { mutableStateOf(false) }
    var azimuth by remember { mutableFloatStateOf(0f) }
    var elevation by remember { mutableFloatStateOf(0f) }
    DisposableEffect(player) { onDispose { player.stop() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgCanvas)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Use headphones. Renderer: ${player.rendererName}",
            fontFamily = FontFamily.Monospace,
            color = colors.ledWarning,
        )
        TonalSurfaceCard {
            Text(
                "Azimuth ${azimuth.toInt()}°  (0 front, +90 right, -90 left)",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkPeak,
            )
            Slider(
                value = azimuth,
                onValueChange = { azimuth = it; player.azimuthDeg = it },
                valueRange = -180f..180f,
            )
            Text(
                "Elevation ${elevation.toInt()}°",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkPeak,
            )
            Slider(
                value = elevation,
                onValueChange = { elevation = it; player.elevationDeg = it },
                valueRange = -45f..45f,
            )
        }
        PrimaryActionButton(
            label = if (playing) "Stop" else "Play noise bursts",
            icon = if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
            onClick = {
                if (playing) player.stop() else player.start()
                playing = !playing
            },
        )
        Text(
            text = "The placeholder only models left/right (time and level differences), " +
                "so front/back and elevation sound alike. A measured HRTF adds those cues.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
        )
    }
}

/** Streams [renderer] output to the phone's audio output on its own thread. */
class HrtfPreviewPlayer(private val renderer: HrtfRenderer) {
    @Volatile var azimuthDeg: Float = 0f
    @Volatile var elevationDeg: Float = 0f
    @Volatile private var running = false
    private var thread: Thread? = null

    val rendererName: String get() = renderer::class.simpleName ?: "?"

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "dev-hrtf").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private fun loop() {
        val rate = renderer.sampleRate
        val minBytes = AudioTrack.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBytes, rate / 10 * 8))
            .build()
        val block = rate / 100 // 10 ms
        val mono = FloatArray(block)
        val left = FloatArray(block)
        val right = FloatArray(block)
        val out = FloatArray(block * 2)
        val rng = Random(1)
        val burst = rate / 4 // 250 ms on, 250 ms off
        var t = 0L
        renderer.reset()
        try {
            track.play()
            while (running) {
                for (i in 0 until block) {
                    val on = (t / burst) % 2 == 0L
                    mono[i] = if (on) (rng.nextFloat() * 2f - 1f) * 0.25f else 0f
                    t++
                }
                renderer.render(mono, azimuthDeg, elevationDeg, left, right)
                for (i in 0 until block) {
                    out[2 * i] = left[i]
                    out[2 * i + 1] = right[i]
                }
                track.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING)
            }
        } finally {
            track.stop()
            track.release()
        }
    }
}
