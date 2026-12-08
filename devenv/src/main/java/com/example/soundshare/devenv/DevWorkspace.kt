package com.example.soundshare.devenv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.soundshare.R
import com.example.soundshare.devenv.experiments.UiPlayground
import com.example.soundshare.devenv.experiments.hrtf.HrtfSandbox
import com.example.soundshare.devenv.experiments.hrtf.ui.HrirLabExperiment
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/** One experiment in the workspace. Add new ones to [DevExperiments.all]. */
class DevExperiment(
    val id: String,
    val title: String,
    val summary: String,
    val content: @Composable () -> Unit,
)

/** Every experiment the workspace lists, in order. */
object DevExperiments {
    val all: List<DevExperiment> = listOf(
        UiPlayground.experiment,
        HrtfSandbox.experiment,
        HrirLabExperiment.experiment,
    )
}

/** The workspace: a list of experiments; tapping one opens it full screen. */
@Composable
fun DevWorkspace(onExit: () -> Unit) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val open = DevExperiments.all.firstOrNull { it.id == openId }
    val colors = SoundShareThemeTokens.colors

    BackHandler(enabled = open != null) { openId = null }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgCanvas)
            .safeDrawingPadding(),
    ) {
        DevHeader(
            title = open?.title ?: stringResource(R.string.dev_workspace_title),
            onBack = if (open != null) ({ openId = null }) else null,
            onExit = onExit,
        )
        if (open != null) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) { open.content() }
        } else {
            ExperimentList(onOpen = { openId = it.id })
        }
    }
}

private val Mono = FontFamily.Monospace

@Composable
private fun DevHeader(title: String, onBack: (() -> Unit)?, onExit: () -> Unit) {
    val colors = SoundShareThemeTokens.colors
    Column {
        HazardStripe()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.dev_back),
                        tint = colors.inkPrimary,
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontFamily = Mono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = colors.inkPeak,
                )
                Text(
                    text = stringResource(R.string.dev_workspace_subtitle),
                    fontFamily = Mono,
                    fontSize = 11.sp,
                    color = colors.ledWarning,
                )
            }
            IconButton(onClick = onExit) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.dev_exit),
                    tint = colors.inkPrimary,
                )
            }
        }
        HazardStripe()
    }
}

/** Yellow/black diagonal stripes: this is not shipped UI. */
@Composable
private fun HazardStripe() {
    val yellow = Color(0xFFF2C230)
    Canvas(modifier = Modifier.fillMaxWidth().height(6.dp)) {
        drawRect(Color(0xFF111111))
        val step = 14.dp.toPx()
        var x = -size.height
        while (x < size.width) {
            drawLine(
                color = yellow,
                start = Offset(x, size.height),
                end = Offset(x + size.height, 0f),
                strokeWidth = step / 2,
            )
            x += step
        }
    }
}

@Composable
private fun ExperimentList(onOpen: (DevExperiment) -> Unit) {
    val colors = SoundShareThemeTokens.colors
    val context = LocalContext.current
    val version = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(16.dp),
    ) {
        item {
            Text(
                text = stringResource(R.string.dev_workspace_intro, version),
                fontFamily = Mono,
                fontSize = 12.sp,
                color = colors.inkSecondary,
            )
        }
        items(DevExperiments.all, key = { it.id }) { exp ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                    .background(colors.toneBase, RoundedCornerShape(10.dp))
                    .clickable { onOpen(exp) }
                    .padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(colors.ledWarning, RoundedCornerShape(2.dp)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = exp.title,
                        fontFamily = Mono,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPeak,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = exp.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        }
    }
}
