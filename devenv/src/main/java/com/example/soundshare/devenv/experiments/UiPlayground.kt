package com.example.soundshare.devenv.experiments

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.soundshare.devenv.DevExperiment
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.PhoneChipRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.TonalSurfaceCard
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * The app's shared components rendered under a switchable theme: a place to try UI changes
 * (copy a component here, change it, compare) before they go into the real screens.
 */
object UiPlayground {
    val experiment = DevExperiment(
        id = "ui-playground",
        title = "UI playground",
        summary = "The app's buttons, banners and chips under light / dark / reduced motion. " +
            "Copy a component here to restyle it side by side.",
        content = { Playground() },
    )
}

@Composable
private fun Playground() {
    var modeIndex by rememberSaveable { mutableIntStateOf(2) }
    var reducedMotion by rememberSaveable { mutableStateOf(false) }
    val mode = listOf(SoundShareThemeMode.SYSTEM, SoundShareThemeMode.LIGHT, SoundShareThemeMode.DARK)[modeIndex]

    SoundShareTheme(themeMode = mode, reducedMotion = reducedMotion) {
        val colors = SoundShareThemeTokens.colors
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgCanvas)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TonalSurfaceCard {
                Text("Theme", style = MaterialTheme.typography.titleMedium, color = colors.inkPeak)
                SegmentedOptionRow(
                    options = listOf("System", "Light", "Dark"),
                    selectedIndex = modeIndex,
                    onSelect = { modeIndex = it },
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Reduced motion",
                        modifier = Modifier.weight(1f),
                        color = colors.inkPrimary,
                    )
                    Switch(checked = reducedMotion, onCheckedChange = { reducedMotion = it })
                }
            }

            Text("Buttons", style = MaterialTheme.typography.titleMedium, color = colors.inkPeak)
            PrimaryActionButton(label = "Primary action", icon = Icons.Rounded.PlayArrow, onClick = {})
            PrimaryActionButton(label = "Busy", busy = true, onClick = {})
            PrimaryActionButton(
                label = "Disabled",
                enabled = false,
                disabledReason = "Shown under a disabled primary button.",
                onClick = {},
            )
            SecondaryActionButton(label = "Secondary action", onClick = {}, modifier = Modifier.fillMaxWidth())

            Text("Banners", style = MaterialTheme.typography.titleMedium, color = colors.inkPeak)
            BannerTone.entries.forEach { tone ->
                InlineBanner(
                    banner = InlineBannerModel(
                        message = "${tone.name.lowercase().replaceFirstChar { it.uppercase() }} banner",
                        detail = "Detail line under the message.",
                        tone = tone,
                        dismissible = true,
                    ),
                    onDismiss = {},
                )
            }

            Text("Phone chips", style = MaterialTheme.typography.titleMedium, color = colors.inkPeak)
            PhoneChipRow(
                phones = listOf(
                    PhoneChipModel(1, "Galaxy S26 Ultra", LedStatus.LIVE, "Host · This phone"),
                    PhoneChipModel(2, "Galaxy S21 FE", LedStatus.LIVE, "FL"),
                    PhoneChipModel(3, "Pixel 8", LedStatus.WARNING, null),
                ),
            )
        }
    }
}
