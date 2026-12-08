package com.example.soundshare.devenv.experiments.hrtf.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.R
import com.example.soundshare.devenv.DevExperiment
import com.example.soundshare.devenv.experiments.hrtf.AcousticBand
import com.example.soundshare.devenv.experiments.hrtf.AcousticObjectEstimate
import com.example.soundshare.devenv.experiments.hrtf.AcousticRoomSnapshot
import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.BinauralTelemetry
import com.example.soundshare.devenv.experiments.hrtf.DolbyDecodeStatus
import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.HrirPresetInfo
import com.example.soundshare.devenv.experiments.hrtf.HrirSelfCheckReport
import com.example.soundshare.devenv.experiments.hrtf.LoadedSongInfo
import com.example.soundshare.devenv.experiments.hrtf.MediaTrackInfo
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrackingSource
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrajectory
import com.example.soundshare.devenv.experiments.hrtf.PlaybackPosition
import com.example.soundshare.devenv.experiments.hrtf.ui.room3d.Room3DFullscreenOverlay
import com.example.soundshare.devenv.experiments.hrtf.RoomViewMode
import com.example.soundshare.devenv.experiments.hrtf.SpatialMode
import com.example.soundshare.devenv.experiments.hrtf.SpatialPoint
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import com.example.soundshare.devenv.experiments.hrtf.TestSourcePattern
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.InsetWell
import com.example.soundshare.ui.components.PlaybackSeekBar
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareMotion
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import java.util.Locale
import kotlin.math.abs

object HrirLabExperiment {
    val experiment = DevExperiment(
        id = "hrtf-71-lab",
        title = "HRIR 7.1 Spatial Lab",
        summary = "7.1-to-binaural partitioned convolution bench with bundled DTS HRIR, " +
            "SAF WAV import, live L/R ILD verification, and tap-to-ping speaker map.",
        content = { HrirLabRoute() },
    )
}

@Composable
fun HrirLabRoute(
    controller: HrirLabController? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activeController = controller ?: remember(context) {
        HrirLabController.createDefault(context)
    }
    val state by activeController.state.collectAsStateWithLifecycle()

    DisposableEffect(activeController) {
        activeController.initialize()
        onDispose { activeController.release() }
    }

    val wavImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val name = resolveDisplayName(context, uri)
            activeController.importWav(uri.toString(), name)
        }
    }

    val audioFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val name = resolveDisplayName(context, uri)
            activeController.loadLocalAudio(uri.toString(), name)
        }
    }

    var show3DRoom by rememberSaveable { mutableStateOf(false) }

    HrirLabScreen(
        state = state,
        onTogglePlayStop = activeController::togglePlayStop,
        onToggleDryWetAB = activeController::toggleDryWetAB,
        onOpen3DRoom = { show3DRoom = true },
        onSelectMode = activeController::selectMode,
        onSelectPattern = activeController::selectSourcePattern,
        onSelectObjectTrajectory = activeController::setObjectTrajectory,
        onObjectSpeedChange = activeController::setObjectSpeed,
        onSelectObjectTone = activeController::setObjectTone,
        onManualObjectPositionChange = activeController::setManualObjectPosition,
        onSelectRoomViewMode = activeController::setRoomViewMode,
        onSpeakerTap = activeController::onSpeakerTap,
        onSpeakerLongPress = activeController::onSpeakerLongPress,
        onToggleTapAction = {
            val next = if (state.speakerTapAction == SpeakerTapAction.PING) {
                SpeakerTapAction.SOLO_MUTE
            } else {
                SpeakerTapAction.PING
            }
            activeController.setSpeakerTapAction(next)
        },
        onResetSoloMute = activeController::resetSoloMute,
        onToggleMixerExpanded = activeController::toggleMixerExpanded,
        onChannelGainChange = activeController::setChannelGainDb,
        onToggleSpeakerMute = activeController::toggleSpeakerMute,
        onToggleSpeakerSolo = activeController::toggleSpeakerSolo,
        onTriggerSpeakerPing = activeController::triggerSpeakerPing,
        onApplyMixerPreset = activeController::applyMixerPreset,
        onSelectPreset = activeController::selectPreset,
        onImportWavClick = {
            wavImportLauncher.launch(arrayOf("audio/*", "application/octet-stream"))
        },
        onDeletePreset = activeController::deletePreset,
        onRunSelfCheck = activeController::runSelfCheck,
        onLoadAudioFileClick = {
            audioFileLauncher.launch(
                arrayOf(
                    "audio/*",
                    "video/mp4",
                    "audio/mp4",
                    "audio/x-m4a",
                    "video/x-matroska",
                    "audio/x-matroska",
                    "application/octet-stream",
                ),
            )
        },
        onClearAudioFile = activeController::clearLocalAudio,
        onTogglePlayPause = activeController::togglePlayPause,
        onSeekToMs = activeController::seekToMs,
        onToggleLooping = activeController::toggleLooping,
        onSelectAudioTrack = activeController::selectAudioTrack,
        onSetSurround51Mapping = activeController::setSurround51Mapping,
        onHeadroomChange = activeController::setHeadroomDb,
        onLfeGainChange = activeController::setLfeGainDb,
        onRefreshHeadphoneStatus = activeController::refreshHeadphoneStatus,
        onDismissBanner = activeController::dismissBanner,
        modifier = modifier,
    )

    if (show3DRoom) {
        Room3DFullscreenOverlay(
            state = state,
            onDismiss = { show3DRoom = false },
            onTogglePlayStop = activeController::togglePlayStop,
            onTogglePlayPause = activeController::togglePlayPause,
            onSeekToMs = activeController::seekToMs,
            onToggleDryWetAB = activeController::toggleDryWetAB,
            onSelectRoomViewMode = activeController::setRoomViewMode,
            onCyclePreset = {
                val presets = state.presets
                if (presets.isNotEmpty()) {
                    val currentIdx = presets.indexOfFirst { it.id == state.selectedPresetId }
                    val nextIdx = if (currentIdx < 0) 0 else (currentIdx + 1) % presets.size
                    activeController.selectPreset(presets[nextIdx].id)
                }
            },
            onHeadroomChange = activeController::setHeadroomDb,
            onManualObjectPositionChange = activeController::setManualObjectPosition,
            onSpeakerTap = activeController::onSpeakerTap,
        )
    }
}

@Composable
fun HrirLabScreen(
    state: HrirLabState,
    onTogglePlayStop: () -> Unit,
    onToggleDryWetAB: () -> Unit,
    onSelectMode: (SpatialMode) -> Unit,
    onSelectPattern: (TestSourcePattern) -> Unit,
    onSelectObjectTrajectory: (ObjectTrajectory) -> Unit,
    onObjectSpeedChange: (Float) -> Unit,
    onSelectObjectTone: (Int) -> Unit,
    onManualObjectPositionChange: (Float, Float) -> Unit,
    onSelectRoomViewMode: (RoomViewMode) -> Unit,
    onSpeakerTap: (Speaker71) -> Unit,
    onSpeakerLongPress: (Speaker71) -> Unit,
    onToggleTapAction: () -> Unit,
    onResetSoloMute: () -> Unit,
    onToggleMixerExpanded: () -> Unit,
    onChannelGainChange: (Speaker71, Float) -> Unit,
    onToggleSpeakerMute: (Speaker71) -> Unit,
    onToggleSpeakerSolo: (Speaker71) -> Unit,
    onTriggerSpeakerPing: (Speaker71) -> Unit,
    onApplyMixerPreset: (MixerPreset) -> Unit,
    onSelectPreset: (String) -> Unit,
    onImportWavClick: () -> Unit,
    onDeletePreset: (String) -> Unit,
    onRunSelfCheck: () -> Unit,
    onLoadAudioFileClick: () -> Unit,
    onClearAudioFile: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onToggleLooping: () -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onSetSurround51Mapping: (Surround51Mapping) -> Unit,
    onHeadroomChange: (Float) -> Unit,
    onLfeGainChange: (Float) -> Unit,
    onRefreshHeadphoneStatus: () -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen3DRoom: () -> Unit = {},
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgCanvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacing.pageMargin, vertical = spacing.gap),
        verticalArrangement = Arrangement.spacedBy(spacing.gap),
    ) {
        if (!state.headphoneConnected) {
            InlineBanner(
                banner = InlineBannerModel(
                    message = stringResource(R.string.dev_hrir_headphone_advisory_title),
                    detail = stringResource(R.string.dev_hrir_headphone_advisory_detail),
                    tone = BannerTone.WARNING,
                    actionLabel = stringResource(R.string.dev_hrir_headphone_recheck),
                ),
                onAction = onRefreshHeadphoneStatus,
            )
        }

        if (state.banner != null) {
            InlineBanner(
                banner = state.banner,
                onDismiss = if (state.banner.dismissible) onDismissBanner else null,
            )
        }

        TransportAndModeSection(
            isPlaying = state.isPlaying,
            mode = state.params.mode,
            isDryBypass = state.isDryBypass,
            onTogglePlayStop = onTogglePlayStop,
            onToggleDryWetAB = onToggleDryWetAB,
            onSelectMode = onSelectMode,
            onOpen3DRoom = onOpen3DRoom,
        )

        SongPlayerAndPipelineSection(
            loadedSong = state.loadedSong,
            loadedAudioName = state.loadedAudioName,
            playbackPosition = state.playbackPosition,
            isPlaying = state.isPlaying,
            isLoadingSong = state.isLoadingSong,
            surround51Mapping = state.params.surround51Mapping,
            onLoadAudioFileClick = onLoadAudioFileClick,
            onClearAudioFile = onClearAudioFile,
            onTogglePlayPause = onTogglePlayPause,
            onSeekToMs = onSeekToMs,
            onToggleLooping = onToggleLooping,
            onSelectAudioTrack = onSelectAudioTrack,
            onSetSurround51Mapping = onSetSurround51Mapping,
        )

        val roomModeOptions = listOf(
            stringResource(R.string.dev_hrir_room_mode_objects),
            stringResource(R.string.dev_hrir_room_mode_surround_focus),
            stringResource(R.string.dev_hrir_room_mode_centroid),
            stringResource(R.string.dev_hrir_room_mode_drag_test),
        )

        HrirSpeakerMapCanvas(
            activeSpeakerMask = state.effectiveActiveSpeakerMask,
            mutedSpeakers = state.params.mutedSpeakers,
            soloSpeaker = state.params.soloSpeaker,
            pingedSpeaker = state.pingedSpeaker,
            onSpeakerTap = onSpeakerTap,
            onSpeakerLongPress = onSpeakerLongPress,
            channelRmsDb = state.telemetry.channelRmsDb,
            trackedObject = state.telemetry.trackedObject,
            roomSnapshot = state.telemetry.roomSnapshot,
            roomViewMode = state.roomViewMode,
            manualObjectPoint = state.manualObjectPoint,
            isInteractiveDragEnabled = state.isInteractiveDragEnabled,
            onObjectPositionChange = onManualObjectPositionChange,
            headerAction = {
                Open3DRoomPill(onClick = onOpen3DRoom)
            },
            subHeaderContent = {
                CompactRoomModeRow(
                    options = roomModeOptions,
                    selectedIndex = RoomViewMode.entries.indexOf(state.roomViewMode).coerceAtLeast(0),
                    onSelect = { index ->
                        RoomViewMode.entries.getOrNull(index)?.let(onSelectRoomViewMode)
                    },
                )
            },
            footerContent = {
                SpeakerMapFooter(
                    sourcePattern = state.sourcePattern,
                    hasLoadedAudio = state.loadedAudioName != null,
                    hasSoloOrMute = state.hasSoloOrMute,
                    tapAction = state.speakerTapAction,
                    isMovingObjectActive = state.isMovingObjectPatternActive,
                    isInteractiveDragEnabled = state.isInteractiveDragEnabled,
                    roomSnapshot = state.telemetry.roomSnapshot,
                    objectTrajectory = state.objectTrajectory,
                    objectSpeed = state.objectSpeed,
                    objectToneIndex = state.objectToneIndex,
                    manualObjectPoint = state.manualObjectPoint,
                    onSelectPattern = onSelectPattern,
                    onSelectObjectTrajectory = onSelectObjectTrajectory,
                    onObjectSpeedChange = onObjectSpeedChange,
                    onSelectObjectTone = onSelectObjectTone,
                    onResetSoloMute = onResetSoloMute,
                )
            },
        )

        LiveEarVerificationMeterSection(telemetry = state.telemetry)

        HrirChannelMixerPanel(
            channelGainsDb = state.params.channelGainsDb,
            mutedSpeakers = state.params.mutedSpeakers,
            soloSpeaker = state.params.soloSpeaker,
            channelRmsDb = state.telemetry.channelRmsDb,
            expanded = state.mixerExpanded,
            onToggleExpanded = onToggleMixerExpanded,
            onChannelGainChange = onChannelGainChange,
            onToggleMute = onToggleSpeakerMute,
            onToggleSolo = onToggleSpeakerSolo,
            onTriggerPing = onTriggerSpeakerPing,
            onApplyPreset = onApplyMixerPreset,
        )

        HrirProfileSection(
            presets = state.presets,
            selectedPresetId = state.selectedPresetId,
            isImportingWav = state.isImportingWav,
            selfCheckReport = state.selfCheckReport,
            hasActivePack = state.activePack != null,
            onSelectPreset = onSelectPreset,
            onImportWavClick = onImportWavClick,
            onDeletePreset = onDeletePreset,
            onRunSelfCheck = onRunSelfCheck,
        )

        AudioSourceAndMixSection(
            sourcePattern = state.sourcePattern,
            loadedAudioName = state.loadedAudioName,
            headroomDb = state.params.headroomDb,
            lfeGainDb = state.params.lfeGainDb,
            onLoadAudioFileClick = onLoadAudioFileClick,
            onClearAudioFile = onClearAudioFile,
            onHeadroomChange = onHeadroomChange,
            onLfeGainChange = onLfeGainChange,
        )

        DspTelemetrySection(
            telemetry = state.telemetry,
            activePack = state.activePack,
            isPlaying = state.isPlaying,
        )

        Spacer(modifier = Modifier.height(spacing.sm))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SongPlayerAndPipelineSection(
    loadedSong: LoadedSongInfo?,
    loadedAudioName: String?,
    playbackPosition: PlaybackPosition,
    isPlaying: Boolean,
    isLoadingSong: Boolean,
    surround51Mapping: Surround51Mapping,
    onLoadAudioFileClick: () -> Unit,
    onClearAudioFile: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onToggleLooping: () -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onSetSurround51Mapping: (Surround51Mapping) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val hasSong = loadedSong != null || !loadedAudioName.isNullOrBlank()

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dev_hrir_song_section_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPeak,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(spacing.sm))
            SecondaryActionButton(
                label = stringResource(R.string.dev_hrir_song_load_btn),
                icon = Icons.Rounded.AudioFile,
                enabled = !isLoadingSong,
                onClick = onLoadAudioFileClick,
            )
        }

        Spacer(modifier = Modifier.height(spacing.gap))

        if (isLoadingSong) {
            InsetWell {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = stringResource(R.string.dev_hrir_song_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                    )
                }
            }
        } else if (!hasSong) {
            InsetWell {
                Text(
                    text = stringResource(R.string.dev_hrir_song_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            val primaryTitle = loadedSong?.title?.takeIf { it.isNotBlank() }
                ?: loadedSong?.displayName?.takeIf { it.isNotBlank() }
                ?: loadedAudioName.orEmpty()
            val artist = loadedSong?.artist?.takeIf { it.isNotBlank() }

            InsetWell {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = primaryTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPeak,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (artist != null) {
                        Text(
                            text = artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (loadedSong != null) {
                        val badgeText = formatPipelineBadge(loadedSong)
                        Surface(
                            shape = SoundShareCorners.chip,
                            color = colors.bgRecessed,
                            border = BorderStroke(spacing.hairline, colors.border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = badgeText,
                                style = SoundShareThemeTokens.tabular.statSm,
                                color = colors.inkPrimary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            when (loadedSong?.dolbyStatus) {
                DolbyDecodeStatus.DOLBY_DOWNMIXED_TO_STEREO -> {
                    Spacer(modifier = Modifier.height(spacing.sm))
                    InlineBanner(
                        banner = InlineBannerModel(
                            message = stringResource(R.string.dev_hrir_dolby_downmix_warn_title),
                            detail = stringResource(R.string.dev_hrir_dolby_downmix_warn_detail),
                            tone = BannerTone.WARNING,
                        ),
                    )
                }
                DolbyDecodeStatus.DOLBY_CODEC_UNAVAILABLE -> {
                    Spacer(modifier = Modifier.height(spacing.sm))
                    InlineBanner(
                        banner = InlineBannerModel(
                            message = stringResource(R.string.dev_hrir_dolby_unavailable_title),
                            detail = stringResource(R.string.dev_hrir_dolby_unavailable_detail),
                            tone = BannerTone.WARNING,
                        ),
                    )
                }
                else -> {
                    if (loadedSong?.wasDownmixedByDevice == true) {
                        Spacer(modifier = Modifier.height(spacing.sm))
                        InlineBanner(
                            banner = InlineBannerModel(
                                message = stringResource(R.string.dev_hrir_song_downmix_warn_title),
                                detail = stringResource(R.string.dev_hrir_song_downmix_warn_detail),
                                tone = BannerTone.WARNING,
                            ),
                        )
                    }
                }
            }

            if (loadedSong != null && loadedSong.availableTracks.size > 1) {
                Spacer(modifier = Modifier.height(spacing.gap))
                Text(
                    text = stringResource(R.string.dev_hrir_song_tracks_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                )
                Spacer(modifier = Modifier.height(spacing.sm))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    loadedSong.availableTracks.forEachIndexed { idx, track ->
                        FilterChipButton(
                            label = formatTrackChipLabel(displayNumber = idx + 1, track = track),
                            selected = track.trackIndex == loadedSong.selectedTrackIndex,
                            onClick = { onSelectAudioTrack(track.trackIndex) },
                        )
                    }
                }
            }

            val is51Active = loadedSong != null &&
                loadedSong.decodedChannelCount in 5..6 &&
                !loadedSong.wasDownmixedByDevice
            if (is51Active) {
                Spacer(modifier = Modifier.height(spacing.gap))
                Text(
                    text = stringResource(R.string.dev_hrir_song_surround_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                )
                Spacer(modifier = Modifier.height(spacing.sm))
                val mappingOptions = listOf(
                    stringResource(R.string.dev_hrir_song_surround_spread),
                    stringResource(R.string.dev_hrir_song_surround_side),
                    stringResource(R.string.dev_hrir_song_surround_back),
                )
                SegmentedOptionRow(
                    options = mappingOptions,
                    selectedIndex = Surround51Mapping.entries.indexOf(surround51Mapping).coerceAtLeast(0),
                    onSelect = { index ->
                        Surround51Mapping.entries.getOrNull(index)?.let(onSetSurround51Mapping)
                    },
                )
            }

            Spacer(modifier = Modifier.height(spacing.gap))
            HairlineDivider()
            Spacer(modifier = Modifier.height(spacing.gap))

            val totalMs = (loadedSong?.durationMs?.takeIf { it > 0L } ?: playbackPosition.durationMs)
                .coerceAtLeast(0L)
            val clampedPosMs = if (totalMs > 0L) {
                playbackPosition.positionMs.coerceIn(0L, totalMs)
            } else {
                playbackPosition.positionMs.coerceAtLeast(0L)
            }
            val seekCd = stringResource(R.string.dev_hrir_song_seek_cd)
            PlaybackSeekBar(
                positionMs = clampedPosMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                durationMs = totalMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                onSeek = { targetMs -> onSeekToMs(targetMs.toLong()) },
                elapsedText = formatMmSs(clampedPosMs),
                durationText = if (totalMs > 0L) {
                    formatMmSs(totalMs)
                } else {
                    stringResource(R.string.dev_hrir_song_time_unknown)
                },
                enabled = totalMs > 0L,
                modifier = Modifier.semantics { contentDescription = seekCd },
            )

            Spacer(modifier = Modifier.height(spacing.sm))

            val isActivelyPlaying = isPlaying && !playbackPosition.isPaused
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrimaryActionButton(
                    label = stringResource(
                        if (isActivelyPlaying) R.string.dev_hrir_song_pause else R.string.dev_hrir_song_play,
                    ),
                    icon = if (isActivelyPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    onClick = onTogglePlayPause,
                    modifier = Modifier.weight(1f),
                )

                LoopTogglePill(
                    isLooping = playbackPosition.isLooping,
                    onClick = onToggleLooping,
                )
            }

            Spacer(modifier = Modifier.height(spacing.sm))

            SecondaryActionButton(
                label = stringResource(R.string.dev_hrir_song_clear_btn),
                icon = Icons.Rounded.Close,
                onClick = onClearAudioFile,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun LoopTogglePill(
    isLooping: Boolean,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current
    Surface(
        shape = SoundShareCorners.pill,
        color = if (isLooping) colors.toneHighlight else colors.bgRecessed,
        border = BorderStroke(
            width = 1.dp,
            color = if (isLooping) colors.ledSuccess else colors.border,
        ),
        modifier = Modifier
            .heightIn(min = spacing.primaryButtonHeight)
            .clip(SoundShareCorners.pill)
            .semantics { selected = isLooping }
            .clickable(role = Role.Switch) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Repeat,
                contentDescription = null,
                tint = if (isLooping) colors.ledSuccess else colors.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(
                    if (isLooping) R.string.dev_hrir_song_loop_on else R.string.dev_hrir_song_loop_off,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = if (isLooping) colors.inkPeak else colors.inkSecondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun formatPipelineBadge(song: LoadedSongInfo): String {
    val activeTrack = song.availableTracks.firstOrNull { it.trackIndex == song.selectedTrackIndex }
    val container = song.containerExt
        .takeIf { it.isNotBlank() }
        ?.uppercase(Locale.US)
        ?: stringResource(R.string.dev_hrir_song_unknown_container)
    val codec = activeTrack?.codecLabel?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.dev_hrir_song_unknown_codec)
    val sourceChannels = activeTrack?.inputChannelCount?.takeIf { it > 0 } ?: song.decodedChannelCount
    val channelLabel = formatChannelLayoutLabel(sourceChannels)
    val inputRate = activeTrack?.inputSampleRate?.takeIf { it > 0 } ?: song.decodedSampleRate

    if (song.dolbyStatus == DolbyDecodeStatus.DOLBY_MULTICHANNEL_NATIVE) {
        val dolbyFormat = if (song.isDolbyAtmosJoc) {
            stringResource(R.string.dev_hrir_dolby_atmos_joc)
        } else {
            stringResource(R.string.dev_hrir_dolby_eac3)
        }
        val nativeChannelsLabel = when {
            song.decodedChannelCount >= 7 -> stringResource(R.string.dev_hrir_dolby_native_71)
            song.decodedChannelCount in 5..6 -> stringResource(R.string.dev_hrir_dolby_native_51)
            else -> channelLabel
        }
        val decoder = song.decoderName?.takeIf { it.isNotBlank() }
        return if (decoder != null) {
            stringResource(
                R.string.dev_hrir_dolby_pipeline_fmt,
                container,
                dolbyFormat,
                nativeChannelsLabel,
                decoder,
            )
        } else {
            stringResource(
                R.string.dev_hrir_dolby_pipeline_no_decoder_fmt,
                container,
                dolbyFormat,
                nativeChannelsLabel,
            )
        }
    }

    return if (song.wasDownmixedByDevice) {
        val rateText = if (inputRate > 0 && inputRate != 48_000) {
            stringResource(R.string.dev_hrir_song_rate_resample_fmt, formatSampleRateKhz(inputRate))
        } else {
            stringResource(R.string.dev_hrir_song_rate_native)
        }
        stringResource(
            R.string.dev_hrir_song_pipeline_downmixed_fmt,
            container,
            codec,
            channelLabel,
            rateText,
        )
    } else if (inputRate > 0 && inputRate != 48_000) {
        stringResource(
            R.string.dev_hrir_song_pipeline_resampled_fmt,
            container,
            codec,
            channelLabel,
            formatSampleRateKhz(inputRate),
        )
    } else {
        stringResource(
            R.string.dev_hrir_song_pipeline_native_fmt,
            container,
            codec,
            channelLabel,
        )
    }
}

@Composable
private fun formatChannelLayoutLabel(channels: Int): String = when {
    channels >= 7 -> stringResource(R.string.dev_hrir_song_ch_seven_one_fmt, channels)
    channels in 5..6 -> stringResource(R.string.dev_hrir_song_ch_five_one_fmt, channels)
    channels == 2 -> stringResource(R.string.dev_hrir_song_ch_stereo)
    channels == 1 -> stringResource(R.string.dev_hrir_song_ch_mono)
    else -> stringResource(R.string.dev_hrir_song_ch_multi_fmt, channels)
}

@Composable
private fun formatTrackChipLabel(
    displayNumber: Int,
    track: MediaTrackInfo,
): String {
    val chShort = when {
        track.inputChannelCount >= 7 -> "7.1"
        track.inputChannelCount in 5..6 -> "5.1"
        track.inputChannelCount == 2 -> "2.0"
        track.inputChannelCount == 1 -> "1.0"
        else -> "${track.inputChannelCount}ch"
    }
    val lang = track.language?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
    return if (lang != null) {
        stringResource(
            R.string.dev_hrir_song_track_item_lang_fmt,
            displayNumber,
            chShort,
            track.codecLabel,
            lang,
        )
    } else {
        stringResource(
            R.string.dev_hrir_song_track_item_fmt,
            displayNumber,
            chShort,
            track.codecLabel,
        )
    }
}

private fun formatSampleRateKhz(hz: Int): String = when {
    hz <= 0 -> "48"
    hz % 1000 == 0 -> (hz / 1000).toString()
    else -> String.format(Locale.US, "%.1f", hz / 1000f)
}

@Composable
private fun formatMmSs(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return stringResource(R.string.dev_hrir_song_time_fmt, mins, secs)
}

@Composable
private fun TransportAndModeSection(
    isPlaying: Boolean,
    mode: SpatialMode,
    isDryBypass: Boolean,
    onTogglePlayStop: () -> Unit,
    onToggleDryWetAB: () -> Unit,
    onSelectMode: (SpatialMode) -> Unit,
    onOpen3DRoom: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    val modeOptions = listOf(
        stringResource(R.string.dev_hrir_mode_bypass),
        stringResource(R.string.dev_hrir_mode_virtual_stereo),
        stringResource(R.string.dev_hrir_mode_upmix_71),
        stringResource(R.string.dev_hrir_mode_native_71),
    )

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dev_hrir_transport_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPeak,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(spacing.sm))
            Open3DRoomPill(onClick = onOpen3DRoom)
        }
        Spacer(modifier = Modifier.height(spacing.gap))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrimaryActionButton(
                label = stringResource(
                    if (isPlaying) R.string.dev_hrir_stop else R.string.dev_hrir_play,
                ),
                icon = if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                onClick = onTogglePlayStop,
                modifier = Modifier.weight(1f),
            )

            val abCd = stringResource(R.string.dev_hrir_ab_toggle_cd)
            Surface(
                shape = SoundShareCorners.pill,
                color = if (isDryBypass) colors.bgRecessed else colors.toneHighlight,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isDryBypass) colors.ledWarning else colors.ledSuccess,
                ),
                modifier = Modifier
                    .heightIn(min = spacing.primaryButtonHeight)
                    .clip(SoundShareCorners.pill)
                    .clickable(role = Role.Button) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onToggleDryWetAB()
                    }
                    .semantics { contentDescription = abCd },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isDryBypass) colors.ledWarning else colors.ledSuccess),
                    )
                    Text(
                        text = stringResource(
                            if (isDryBypass) R.string.dev_hrir_ab_dry else R.string.dev_hrir_ab_wet,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPeak,
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(spacing.gap))

        SegmentedOptionRow(
            options = modeOptions,
            selectedIndex = SpatialMode.entries.indexOf(mode).coerceAtLeast(0),
            onSelect = { index ->
                SpatialMode.entries.getOrNull(index)?.let(onSelectMode)
            },
        )
    }
}

@Composable
private fun Open3DRoomPill(
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current
    Surface(
        shape = SoundShareCorners.pill,
        color = colors.toneHighlight,
        border = BorderStroke(spacing.hairline, colors.ledSuccess.copy(alpha = 0.45f)),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(SoundShareCorners.pill)
            .clickable(role = Role.Button) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ViewInAr,
                contentDescription = null,
                tint = colors.ledSuccess,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.dev_hrir_3d_open_room),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkPeak,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CompactRoomModeRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SoundShareCorners.pill,
        color = colors.bgRecessed,
        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, label ->
                val isSelected = index == selectedIndex
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(SoundShareCorners.pill)
                        .clickable(role = Role.Tab) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            onSelect(index)
                        }
                        .semantics { selected = isSelected },
                    shape = SoundShareCorners.pill,
                    color = if (isSelected) colors.toneHighlight else colors.bgRecessed,
                    border = if (isSelected) {
                        BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border)
                    } else {
                        null
                    },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 34.dp)
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isSelected) colors.inkPeak else colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerMapFooter(
    sourcePattern: TestSourcePattern,
    hasLoadedAudio: Boolean,
    hasSoloOrMute: Boolean,
    tapAction: SpeakerTapAction,
    isMovingObjectActive: Boolean,
    isInteractiveDragEnabled: Boolean,
    roomSnapshot: AcousticRoomSnapshot = AcousticRoomSnapshot(),
    objectTrajectory: ObjectTrajectory,
    objectSpeed: Float,
    objectToneIndex: Int,
    manualObjectPoint: SpatialPoint,
    onSelectPattern: (TestSourcePattern) -> Unit,
    onSelectObjectTrajectory: (ObjectTrajectory) -> Unit,
    onObjectSpeedChange: (Float) -> Unit,
    onSelectObjectTone: (Int) -> Unit,
    onResetSoloMute: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    // Single understated status row: Source status pill on left, concise hint or Reset on right.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoomMapSourceTruthPill(
            roomSnapshot = roomSnapshot,
            isInteractiveDragEnabled = isInteractiveDragEnabled,
            isMovingObjectActive = isMovingObjectActive,
        )

        Spacer(modifier = Modifier.width(spacing.sm))

        if (hasSoloOrMute) {
            Surface(
                shape = SoundShareCorners.pill,
                color = colors.bgRecessed,
                border = BorderStroke(spacing.hairline, colors.ledWarning.copy(alpha = 0.6f)),
                modifier = Modifier
                    .heightIn(min = 30.dp)
                    .clip(SoundShareCorners.pill)
                    .clickable(role = Role.Button, onClick = onResetSoloMute),
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.dev_hrir_reset_solo_mute),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.ledWarning,
                        maxLines = 1,
                    )
                }
            }
        } else {
            Text(
                text = stringResource(
                    if (isInteractiveDragEnabled) {
                        R.string.dev_hrir_moving_obj_drag_hint
                    } else if (tapAction == SpeakerTapAction.PING) {
                        R.string.dev_hrir_map_hint
                    } else {
                        R.string.dev_hrir_map_hint_solo_mode
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }

    Spacer(modifier = Modifier.height(spacing.sm))
    HairlineDivider()
    Spacer(modifier = Modifier.height(spacing.sm))

    // Clean single-line horizontally scrollable test-signal selector separated below the hairline divider.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TestSourcePattern.entries.forEach { pattern ->
            val selected = !hasLoadedAudio && sourcePattern == pattern
            FilterChipButton(
                label = patternLabel(pattern),
                selected = selected,
                onClick = { onSelectPattern(pattern) },
            )
        }
    }

    if (isMovingObjectActive) {
        Spacer(modifier = Modifier.height(spacing.gap))
        MovingObjectControlsWell(
            objectTrajectory = objectTrajectory,
            objectSpeed = objectSpeed,
            objectToneIndex = objectToneIndex,
            manualObjectPoint = manualObjectPoint,
            onSelectTrajectory = onSelectObjectTrajectory,
            onSpeedChange = onObjectSpeedChange,
            onSelectTone = onSelectObjectTone,
        )
    }
}

@Composable
private fun RoomMapSourceTruthPill(
    roomSnapshot: AcousticRoomSnapshot,
    isInteractiveDragEnabled: Boolean,
    isMovingObjectActive: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val isRealAtmos = roomSnapshot.trackingSource == ObjectTrackingSource.REAL_ATMOS_OAMD &&
        roomSnapshot.atmosDynamicObjectCount > 0
    val isTestVbap = !isRealAtmos && (isInteractiveDragEnabled || isMovingObjectActive)

    val containerColor = when {
        isRealAtmos -> colors.toneHighlight
        isTestVbap -> colors.toneRaised
        else -> colors.bgRecessed
    }
    val borderColor = when {
        isRealAtmos -> colors.ledSuccess.copy(alpha = 0.70f)
        isTestVbap -> colors.ledWarning.copy(alpha = 0.60f)
        else -> colors.border
    }
    val dotColor = when {
        isRealAtmos -> colors.ledSuccess
        isTestVbap -> colors.ledWarning
        else -> colors.inkMuted
    }
    val textColor = when {
        isRealAtmos -> colors.inkPeak
        isTestVbap -> colors.inkPrimary
        else -> colors.inkSecondary
    }
    val labelText = when {
        isRealAtmos -> stringResource(
            R.string.dev_hrir_atmos_source_oamd_fmt,
            roomSnapshot.atmosDynamicObjectCount,
        )
        isTestVbap -> stringResource(R.string.dev_hrir_atmos_source_test_vbap)
        else -> stringResource(R.string.dev_hrir_atmos_source_channel_estimate)
    }

    Surface(
        shape = SoundShareCorners.pill,
        color = containerColor,
        border = BorderStroke(spacing.hairline, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = labelText,
                style = SoundShareThemeTokens.tabular.statSm.copy(
                    fontSize = 11.sp,
                    fontWeight = if (isRealAtmos || isTestVbap) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MovingObjectControlsWell(
    objectTrajectory: ObjectTrajectory,
    objectSpeed: Float,
    objectToneIndex: Int,
    manualObjectPoint: SpatialPoint,
    onSelectTrajectory: (ObjectTrajectory) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onSelectTone: (Int) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    InsetWell {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dev_hrir_moving_obj_trajectory_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                )
                if (objectTrajectory == ObjectTrajectory.MANUAL_DRAG) {
                    Text(
                        text = stringResource(
                            R.string.dev_hrir_moving_obj_coords_fmt,
                            manualObjectPoint.x,
                            manualObjectPoint.y,
                        ),
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.ledWarning,
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                ObjectTrajectory.entries.forEach { trajectory ->
                    FilterChipButton(
                        label = trajectoryLabel(trajectory),
                        selected = objectTrajectory == trajectory,
                        onClick = { onSelectTrajectory(trajectory) },
                    )
                }
            }

            HairlineDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dev_hrir_moving_obj_speed_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (objectTrajectory == ObjectTrajectory.MANUAL_DRAG) {
                        colors.inkMuted
                    } else {
                        colors.inkPrimary
                    },
                )
                Text(
                    text = stringResource(R.string.dev_hrir_moving_obj_speed_fmt, objectSpeed),
                    style = SoundShareThemeTokens.tabular.statMd,
                    color = if (objectTrajectory == ObjectTrajectory.MANUAL_DRAG) {
                        colors.inkMuted
                    } else {
                        colors.inkPeak
                    },
                )
            }
            Slider(
                value = objectSpeed.coerceIn(
                    HrirLabController.OBJECT_SPEED_MIN,
                    HrirLabController.OBJECT_SPEED_MAX,
                ),
                onValueChange = onSpeedChange,
                valueRange = HrirLabController.OBJECT_SPEED_MIN..HrirLabController.OBJECT_SPEED_MAX,
                enabled = objectTrajectory != ObjectTrajectory.MANUAL_DRAG,
                colors = SliderDefaults.colors(
                    thumbColor = colors.inkPeak,
                    activeTrackColor = colors.inkPrimary,
                    inactiveTrackColor = colors.bgRecessed,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            HairlineDivider()

            Text(
                text = stringResource(R.string.dev_hrir_moving_obj_tone_label),
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
            )

            val toneLabels = listOf(
                stringResource(R.string.dev_hrir_moving_obj_tone_pink),
                stringResource(R.string.dev_hrir_moving_obj_tone_click),
                stringResource(R.string.dev_hrir_moving_obj_tone_synth),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                toneLabels.forEachIndexed { idx, label ->
                    FilterChipButton(
                        label = label,
                        selected = objectToneIndex == idx,
                        onClick = { onSelectTone(idx) },
                    )
                }
            }
        }
    }
}

@Composable
private fun trajectoryLabel(trajectory: ObjectTrajectory): String = when (trajectory) {
    ObjectTrajectory.MANUAL_DRAG -> stringResource(R.string.dev_hrir_moving_obj_drag)
    ObjectTrajectory.ORBIT_360 -> stringResource(R.string.dev_hrir_moving_obj_orbit)
    ObjectTrajectory.FIGURE_8 -> stringResource(R.string.dev_hrir_moving_obj_figure_8)
    ObjectTrajectory.FRONT_TO_BACK -> stringResource(R.string.dev_hrir_moving_obj_front_back)
    ObjectTrajectory.DIAGONAL_SWEEP -> stringResource(R.string.dev_hrir_moving_obj_diagonal)
}

@Composable
private fun FilterChipButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    Surface(
        shape = SoundShareCorners.chip,
        color = if (selected) colors.toneHighlight else colors.bgRecessed,
        border = BorderStroke(
            width = SoundShareThemeTokens.spacing.hairline,
            color = if (selected) colors.inkPrimary else colors.border,
        ),
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(SoundShareCorners.chip)
            .semantics { this.selected = selected }
            .clickable(role = Role.Tab) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) colors.inkPeak else colors.inkSecondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LiveEarVerificationMeterSection(
    telemetry: BinauralTelemetry,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    val ildText = when {
        telemetry.ildDb > 0.25f -> stringResource(
            R.string.dev_hrir_meter_ild_left_fmt,
            telemetry.ildDb,
        )
        telemetry.ildDb < -0.25f -> stringResource(
            R.string.dev_hrir_meter_ild_right_fmt,
            abs(telemetry.ildDb),
        )
        else -> stringResource(
            R.string.dev_hrir_meter_ild_center_fmt,
            abs(telemetry.ildDb),
        )
    }

    val ildColor = when {
        abs(telemetry.ildDb) > 1.0f -> colors.ledSuccess
        else -> colors.inkPeak
    }

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dev_hrir_meter_title),
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPeak,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.dev_hrir_meter_ild),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                Text(
                    text = ildText,
                    style = SoundShareThemeTokens.tabular.statMd,
                    color = ildColor,
                )
            }
        }

        Spacer(modifier = Modifier.height(spacing.sm))

        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            InsetWell(
                modifier = Modifier.padding(0.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EarLevelMeterRow(
                        earLabel = stringResource(R.string.dev_hrir_meter_left),
                        dbFs = telemetry.leftRmsDb,
                    )
                    EarLevelMeterRow(
                        earLabel = stringResource(R.string.dev_hrir_meter_right),
                        dbFs = telemetry.rightRmsDb,
                    )
                }
            }
        }
    }
}

@Composable
private fun EarLevelMeterRow(
    earLabel: String,
    dbFs: Float,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val normalized = ((dbFs - METER_FLOOR_DB) / -METER_FLOOR_DB).coerceIn(0f, 1f)
    val animatedFill by animateFloatAsState(
        targetValue = normalized,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 80),
        label = "ear_meter_$earLabel",
    )

    val barColor = when {
        dbFs > -1.0f -> colors.ledError
        dbFs > -6.0f -> colors.ledWarning
        dbFs > -55.0f -> colors.ledSuccess
        else -> colors.inkMuted
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = earLabel,
            style = SoundShareThemeTokens.tabular.statMd,
            color = colors.inkPeak,
            modifier = Modifier.width(16.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(8.dp)
                .clip(SoundShareCorners.pill)
                .background(colors.bgRecessed),
        ) {
            if (animatedFill > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(animatedFill)
                        .clip(SoundShareCorners.pill)
                        .background(barColor),
                )
            }
        }
        Text(
            text = stringResource(R.string.dev_hrir_meter_dbfs_fmt, dbFs.coerceAtLeast(METER_FLOOR_DB)),
            style = SoundShareThemeTokens.tabular.statSm,
            color = colors.inkSecondary,
            modifier = Modifier.width(74.dp),
        )
    }
}

@Composable
private fun HrirProfileSection(
    presets: List<HrirPresetInfo>,
    selectedPresetId: String?,
    isImportingWav: Boolean,
    selfCheckReport: HrirSelfCheckReport?,
    hasActivePack: Boolean,
    onSelectPreset: (String) -> Unit,
    onImportWavClick: () -> Unit,
    onDeletePreset: (String) -> Unit,
    onRunSelfCheck: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dev_hrir_profile_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPeak,
                modifier = Modifier.weight(1f),
            )
            SecondaryActionButton(
                label = stringResource(R.string.dev_hrir_import_wav),
                icon = Icons.Rounded.UploadFile,
                enabled = !isImportingWav,
                onClick = onImportWavClick,
            )
        }

        Spacer(modifier = Modifier.height(spacing.gap))

        if (presets.isEmpty()) {
            InsetWell {
                Text(
                    text = stringResource(R.string.dev_hrir_preset_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            InsetWell {
                presets.forEachIndexed { index, preset ->
                    if (index > 0) HairlineDivider()
                    PresetRow(
                        preset = preset,
                        isSelected = preset.id == selectedPresetId,
                        onSelect = { onSelectPreset(preset.id) },
                        onDelete = { onDeletePreset(preset.id) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(spacing.gap))

        SelfCheckBadgeWell(
            report = selfCheckReport,
            canRun = hasActivePack,
            onRunSelfCheck = onRunSelfCheck,
        )
    }
}

@Composable
private fun PresetRow(
    preset: HrirPresetInfo,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val layoutText = layoutLabel(preset.layout)
    val metaLine = stringResource(
        R.string.dev_hrir_preset_meta_fmt,
        layoutText,
        preset.originalSampleRate,
        preset.impulseLength,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(if (isSelected) colors.toneHighlight else colors.toneRaised)
            .clickable(role = Role.RadioButton, onClick = onSelect)
            .padding(start = 14.dp, end = if (preset.isBundled) 14.dp else 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (isSelected) colors.ledSuccess else colors.border),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = preset.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isSelected) colors.inkPeak else colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = stringResource(
                        if (preset.isBundled) R.string.dev_hrir_preset_bundled else R.string.dev_hrir_preset_custom,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                )
            }
            Text(
                text = metaLine,
                style = SoundShareThemeTokens.tabular.statSm,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!preset.isBundled) {
            val deleteCd = stringResource(R.string.dev_hrir_delete_preset_cd, preset.name)
            IconButton(
                onClick = onDelete,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = deleteCd },
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = colors.ledError,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelfCheckBadgeWell(
    report: HrirSelfCheckReport?,
    canRun: Boolean,
    onRunSelfCheck: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    InsetWell {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    val statusColor = when {
                        report == null -> colors.inkMuted
                        report.passed -> colors.ledSuccess
                        else -> colors.ledWarning
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Text(
                        text = stringResource(R.string.dev_hrir_self_check_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPeak,
                    )
                    Text(
                        text = when {
                            report == null -> stringResource(R.string.dev_hrir_self_check_pending)
                            report.passed -> stringResource(R.string.dev_hrir_self_check_pass)
                            else -> stringResource(R.string.dev_hrir_self_check_warn)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor,
                    )
                }

                Surface(
                    shape = SoundShareCorners.pill,
                    color = colors.bgElevated,
                    border = BorderStroke(spacing.hairline, colors.border),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clip(SoundShareCorners.pill)
                        .clickable(enabled = canRun, role = Role.Button, onClick = onRunSelfCheck),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = if (canRun) colors.inkPrimary else colors.inkMuted,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(R.string.dev_hrir_self_check_rerun),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (canRun) colors.inkPrimary else colors.inkMuted,
                        )
                    }
                }
            }

            if (report != null) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SelfCheckItemChip(
                        label = stringResource(R.string.dev_hrir_check_fl_l),
                        ok = report.flLeftIldDb > 0f,
                    )
                    SelfCheckItemChip(
                        label = stringResource(R.string.dev_hrir_check_fr_r),
                        ok = report.frRightIldDb > 0f,
                    )
                    SelfCheckItemChip(
                        label = stringResource(R.string.dev_hrir_check_crossfeed),
                        ok = report.crossfeedPresent,
                    )
                    SelfCheckItemChip(
                        label = stringResource(R.string.dev_hrir_check_front_rear),
                        ok = report.frontRearDistinct,
                    )
                    SelfCheckItemChip(
                        label = stringResource(R.string.dev_hrir_check_center_fmt, abs(report.centerDiffDb)),
                        ok = abs(report.centerDiffDb) <= 2.5f,
                    )
                }
                if (report.summary.isNotBlank()) {
                    Text(
                        text = report.summary,
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SelfCheckItemChip(
    label: String,
    ok: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val tint = if (ok) colors.ledSuccess else colors.ledWarning
    Surface(
        shape = SoundShareCorners.chip,
        color = colors.bgRecessed,
        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, tint.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = if (ok) Icons.Rounded.Check else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = SoundShareThemeTokens.tabular.statSm,
                color = colors.inkPrimary,
            )
        }
    }
}

@Composable
private fun AudioSourceAndMixSection(
    sourcePattern: TestSourcePattern,
    loadedAudioName: String?,
    headroomDb: Float,
    lfeGainDb: Float,
    onLoadAudioFileClick: () -> Unit,
    onClearAudioFile: () -> Unit,
    onHeadroomChange: (Float) -> Unit,
    onLfeGainChange: (Float) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.dev_hrir_source_mix_title),
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPeak,
        )
        Spacer(modifier = Modifier.height(spacing.gap))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (loadedAudioName != null) {
                        stringResource(R.string.dev_hrir_active_source_file_fmt, loadedAudioName)
                    } else {
                        stringResource(
                            R.string.dev_hrir_active_source_pattern_fmt,
                            patternLabel(sourcePattern),
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (loadedAudioName != null) {
                IconButton(
                    onClick = onClearAudioFile,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.dev_hrir_clear_audio_file),
                        tint = colors.inkSecondary,
                    )
                }
            }
            SecondaryActionButton(
                label = stringResource(R.string.dev_hrir_load_audio_file),
                icon = Icons.Rounded.AudioFile,
                onClick = onLoadAudioFileClick,
            )
        }

        Spacer(modifier = Modifier.height(spacing.gap))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        MixTrimSlider(
            label = stringResource(R.string.dev_hrir_headroom_label),
            value = headroomDb,
            valueRange = HrirLabController.HEADROOM_MIN_DB..HrirLabController.HEADROOM_MAX_DB,
            onValueChange = onHeadroomChange,
        )

        Spacer(modifier = Modifier.height(spacing.sm))

        MixTrimSlider(
            label = stringResource(R.string.dev_hrir_lfe_trim_label),
            value = lfeGainDb,
            valueRange = HrirLabController.LFE_MIN_DB..HrirLabController.LFE_MAX_DB,
            onValueChange = onLfeGainChange,
        )
    }
}

@Composable
private fun MixTrimSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
            )
            Text(
                text = stringResource(R.string.dev_hrir_db_value_fmt, value),
                style = SoundShareThemeTokens.tabular.statMd,
                color = colors.inkPeak,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = colors.inkPeak,
                activeTrackColor = colors.inkPrimary,
                inactiveTrackColor = colors.bgRecessed,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun DspTelemetrySection(
    telemetry: BinauralTelemetry,
    activePack: HrirPack?,
    isPlaying: Boolean,
) {
    val peakDisplay = telemetry.peakDbFs.coerceAtLeast(METER_FLOOR_DB)
    val overBudget = telemetry.blockComputeMicros > telemetry.blockBudgetMicros

    val headline = stringResource(
        R.string.dev_hrir_telemetry_headline_fmt,
        telemetry.blockComputeMicros,
        telemetry.blockBudgetMicros,
        peakDisplay,
    )

    val blockTone = when {
        overBudget -> LedStatus.ERROR
        isPlaying -> LedStatus.LIVE
        else -> LedStatus.IDLE
    }
    val peakTone = when {
        peakDisplay > -1.0f -> LedStatus.WARNING
        else -> LedStatus.IDLE
    }
    val limiterTone = when {
        telemetry.limiterActive -> LedStatus.WARNING
        isPlaying -> LedStatus.LIVE
        else -> LedStatus.IDLE
    }

    val hrirMetaValue = if (activePack != null) {
        val durationMs = activePack.impulseLength * 1000f / activePack.sampleRate.coerceAtLeast(1)
        stringResource(
            R.string.dev_hrir_telemetry_hrir_meta_fmt,
            layoutLabel(activePack.layout),
            durationMs,
        )
    } else {
        stringResource(R.string.dev_hrir_telemetry_none)
    }

    val rateValue = if (activePack != null) {
        stringResource(
            R.string.dev_hrir_telemetry_rate_fmt,
            activePack.sampleRate,
            activePack.originalSampleRate,
        )
    } else {
        stringResource(R.string.dev_hrir_telemetry_none)
    }

    val summary = TelemetrySummary(
        headline = headline,
        warningHighlight = telemetry.limiterActive || overBudget,
        metrics = listOf(
            TelemetryMetric(
                label = stringResource(R.string.dev_hrir_telemetry_block_time),
                value = stringResource(
                    R.string.dev_hrir_telemetry_block_value_fmt,
                    telemetry.blockComputeMicros,
                    telemetry.blockBudgetMicros,
                ),
                tone = blockTone,
            ),
            TelemetryMetric(
                label = stringResource(R.string.dev_hrir_telemetry_peak),
                value = stringResource(R.string.dev_hrir_telemetry_db_fmt, peakDisplay),
                tone = peakTone,
            ),
            TelemetryMetric(
                label = stringResource(R.string.dev_hrir_telemetry_limiter),
                value = stringResource(
                    if (telemetry.limiterActive) {
                        R.string.dev_hrir_telemetry_limiter_active
                    } else {
                        R.string.dev_hrir_telemetry_limiter_idle
                    },
                ),
                tone = limiterTone,
            ),
            TelemetryMetric(
                label = stringResource(R.string.dev_hrir_telemetry_hrir_meta),
                value = hrirMetaValue,
                tone = LedStatus.IDLE,
            ),
            TelemetryMetric(
                label = stringResource(R.string.dev_hrir_telemetry_hrir_rate),
                value = rateValue,
                tone = LedStatus.IDLE,
            ),
        ),
    )

    CollapsibleTelemetryStrip(
        telemetry = summary,
        initiallyExpanded = false,
    )
}

@Composable
private fun patternLabel(pattern: TestSourcePattern): String = when (pattern) {
    TestSourcePattern.WALK_71 -> stringResource(R.string.dev_hrir_pattern_walk)
    TestSourcePattern.ORBIT_360 -> stringResource(R.string.dev_hrir_pattern_orbit)
    TestSourcePattern.STEREO_CHORD -> stringResource(R.string.dev_hrir_pattern_stereo)
    TestSourcePattern.PING_ONLY -> stringResource(R.string.dev_hrir_pattern_ping)
    TestSourcePattern.MOVING_OBJECT -> stringResource(R.string.dev_hrir_pattern_moving_object)
}

@Composable
private fun layoutLabel(layout: HrirChannelLayout): String = when (layout) {
    HrirChannelLayout.HESUVI_14CH -> stringResource(R.string.dev_hrir_layout_14ch)
    HrirChannelLayout.HESUVI_7CH_SYMMETRIC -> stringResource(R.string.dev_hrir_layout_7ch)
    HrirChannelLayout.STEREO_2CH -> stringResource(R.string.dev_hrir_layout_2ch)
}

private fun resolveDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
}

private const val METER_FLOOR_DB = -60f

@Preview(showBackground = true)
@Composable
private fun HrirLabScreenDarkPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
        HrirLabScreen(
            state = previewSampleState(),
            onTogglePlayStop = {},
            onToggleDryWetAB = {},
            onSelectMode = {},
            onSelectPattern = {},
            onSelectObjectTrajectory = {},
            onObjectSpeedChange = {},
            onSelectObjectTone = {},
            onManualObjectPositionChange = { _, _ -> },
            onSelectRoomViewMode = {},
            onSpeakerTap = {},
            onSpeakerLongPress = {},
            onToggleTapAction = {},
            onResetSoloMute = {},
            onToggleMixerExpanded = {},
            onChannelGainChange = { _, _ -> },
            onToggleSpeakerMute = {},
            onToggleSpeakerSolo = {},
            onTriggerSpeakerPing = {},
            onApplyMixerPreset = {},
            onSelectPreset = {},
            onImportWavClick = {},
            onDeletePreset = {},
            onRunSelfCheck = {},
            onLoadAudioFileClick = {},
            onClearAudioFile = {},
            onTogglePlayPause = {},
            onSeekToMs = {},
            onToggleLooping = {},
            onSelectAudioTrack = {},
            onSetSurround51Mapping = {},
            onHeadroomChange = {},
            onLfeGainChange = {},
            onRefreshHeadphoneStatus = {},
            onDismissBanner = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun HrirLabScreenLightPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.LIGHT) {
        HrirLabScreen(
            state = previewSampleState(),
            onTogglePlayStop = {},
            onToggleDryWetAB = {},
            onSelectMode = {},
            onSelectPattern = {},
            onSelectObjectTrajectory = {},
            onObjectSpeedChange = {},
            onSelectObjectTone = {},
            onManualObjectPositionChange = { _, _ -> },
            onSelectRoomViewMode = {},
            onSpeakerTap = {},
            onSpeakerLongPress = {},
            onToggleTapAction = {},
            onResetSoloMute = {},
            onToggleMixerExpanded = {},
            onChannelGainChange = { _, _ -> },
            onToggleSpeakerMute = {},
            onToggleSpeakerSolo = {},
            onTriggerSpeakerPing = {},
            onApplyMixerPreset = {},
            onSelectPreset = {},
            onImportWavClick = {},
            onDeletePreset = {},
            onRunSelfCheck = {},
            onLoadAudioFileClick = {},
            onClearAudioFile = {},
            onTogglePlayPause = {},
            onSeekToMs = {},
            onToggleLooping = {},
            onSelectAudioTrack = {},
            onSetSurround51Mapping = {},
            onHeadroomChange = {},
            onLfeGainChange = {},
            onRefreshHeadphoneStatus = {},
            onDismissBanner = {},
        )
    }
}

private fun previewSampleState(): HrirLabState = HrirLabState(
    presets = listOf(
        HrirPresetInfo(
            id = "dev_hrir_dts_spacious_earbuds",
            name = "DTS Sound Unbound — Spacious Earbuds",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = 512,
            isBundled = true,
        ),
        HrirPresetInfo(
            id = "custom_room",
            name = "Studio Control Room",
            sampleRate = 48_000,
            originalSampleRate = 44_100,
            layout = HrirChannelLayout.HESUVI_7CH_SYMMETRIC,
            impulseLength = 768,
            isBundled = false,
        ),
    ),
    selectedPresetId = "dev_hrir_dts_spacious_earbuds",
    activePack = HrirPack(
        id = "dev_hrir_dts_spacious_earbuds",
        name = "DTS Sound Unbound — Spacious Earbuds",
        sampleRate = 48_000,
        originalSampleRate = 48_000,
        layout = HrirChannelLayout.HESUVI_14CH,
        impulseLength = 512,
        isBundled = true,
        leftEarFilters = emptyMap(),
        rightEarFilters = emptyMap(),
    ),
    isPlaying = true,
    loadedAudioName = "Surround_Demo_51.m4a",
    loadedSong = LoadedSongInfo(
        uriString = "content://media/external/audio/1",
        displayName = "Surround_Demo_51.m4a",
        title = "Spatial Demo (5.1 AAC)",
        artist = "SoundShare Test Bench",
        containerExt = "m4a",
        durationMs = 214_000L,
        availableTracks = listOf(
            MediaTrackInfo(0, "audio/mp4a-latm", "AAC", 2, 44_100, "eng"),
            MediaTrackInfo(1, "audio/eac3", "E-AC-3", 6, 48_000, "eng"),
        ),
        selectedTrackIndex = 1,
        decodedChannelCount = 6,
        decodedSampleRate = 48_000,
        wasDownmixedByDevice = false,
    ),
    playbackPosition = PlaybackPosition(
        positionMs = 64_000L,
        durationMs = 214_000L,
        isPaused = false,
        isLooping = true,
    ),
    params = BinauralParams(
        mode = SpatialMode.NATIVE_71_BINAURAL,
        headroomDb = -6f,
        lfeGainDb = -6f,
        mutedSpeakers = setOf(Speaker71.BR),
    ),
    headphoneConnected = false,
    telemetry = BinauralTelemetry(
        blockComputeMicros = 412,
        blockBudgetMicros = 5333,
        peakDbFs = -5.4f,
        leftRmsDb = -14.2f,
        rightRmsDb = -19.6f,
        ildDb = 5.4f,
        limiterActive = false,
        activeSpeakerMask = Speaker71.FL.maskBit,
        roomSnapshot = AcousticRoomSnapshot(
            objects = listOf(
                AcousticObjectEstimate(
                    band = AcousticBand.VOCAL_MID,
                    x = 0.0f,
                    y = 0.72f,
                    azimuthDeg = 0f,
                    energyDb = -14f,
                    spread = 0.2f,
                    velocity = 0.02f,
                    active = true,
                ),
                AcousticObjectEstimate(
                    band = AcousticBand.AIR_FX,
                    x = -0.82f,
                    y = -0.36f,
                    azimuthDeg = -114f,
                    energyDb = -18f,
                    spread = 0.35f,
                    velocity = 0.25f,
                    active = true,
                ),
                AcousticObjectEstimate(
                    band = AcousticBand.TRANSIENT,
                    x = 0.88f,
                    y = -0.03f,
                    azimuthDeg = 92f,
                    energyDb = -11f,
                    spread = 0.15f,
                    velocity = 0.08f,
                    active = true,
                ),
            ),
            lfeEnergyDb = -16f,
            diffuseBedRatio = 0.52f,
        ),
    ),
    selfCheckReport = HrirSelfCheckReport(
        passed = true,
        flLeftIldDb = 5.4f,
        frRightIldDb = 5.2f,
        centerDiffDb = 0.2f,
        crossfeedPresent = true,
        frontRearDistinct = true,
        summary = String.format(Locale.US, "FL +%.1f dB L · FR +%.1f dB R · FC Δ %.1f dB", 5.4f, 5.2f, 0.2f),
    ),
)
