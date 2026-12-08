package com.example.soundshare.ui.party

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * Stitch-styled docked bottom bar showing queue count and next track, opening the Queue sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PartyDockedQueueBar(
    queue: List<PartyTrackUi>,
    currentTrackIndex: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val nextTrack = when {
        queue.isEmpty() -> null
        currentTrackIndex in 0 until queue.lastIndex -> queue[currentTrackIndex + 1]
        currentTrackIndex < 0 -> queue.firstOrNull()
        else -> null
    }
    val countText = when (queue.size) {
        0 -> stringResource(R.string.party_queue_bar_empty)
        1 -> stringResource(R.string.party_queue_bar_one)
        else -> stringResource(R.string.party_queue_bar_many, queue.size)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.toneBase,
    ) {
        Column {
            HairlineDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable(role = Role.Button, onClick = onClick)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = countText,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPeak,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        if (nextTrack != null) {
                            val cleanedNext = remember(nextTrack.id, nextTrack.title, nextTrack.artist, nextTrack.album) {
                                TrackMetadataFormatter.format(
                                    rawTitle = nextTrack.title,
                                    rawArtist = nextTrack.artist,
                                    rawAlbum = nextTrack.album,
                                )
                            }
                            Text(
                                text = stringResource(R.string.party_queue_next_fmt, cleanedNext.title),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.ExpandLess,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * Material3 [ModalBottomSheet] wrapper for the Party queue sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyQueueModalSheet(
    queue: List<PartyTrackUi>,
    currentTrackIndex: Int,
    isPlaying: Boolean,
    undoTrack: PartyTrackUi?,
    onDismiss: () -> Unit,
    onAddSongs: () -> Unit,
    onSelectTrack: (Int) -> Unit,
    onMoveTrack: (Int, Int) -> Unit,
    onRemoveTrack: (Int) -> Unit,
    onUndoRemove: () -> Unit,
    onUndoTimeout: () -> Unit,
    onSaveTrack: (Int) -> Unit,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = {
            onUndoTimeout()
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = colors.toneBase,
        contentColor = colors.inkPrimary,
        shape = SoundShareCorners.sheet,
        dragHandle = null,
    ) {
        PartyQueueSheetContent(
            queue = queue,
            currentTrackIndex = currentTrackIndex,
            isPlaying = isPlaying,
            undoTrack = undoTrack,
            onClose = {
                onUndoTimeout()
                onDismiss()
            },
            onAddSongs = onAddSongs,
            onSelectTrack = onSelectTrack,
            onMoveTrack = onMoveTrack,
            onRemoveTrack = onRemoveTrack,
            onUndoRemove = onUndoRemove,
            onUndoTimeout = onUndoTimeout,
            onSaveTrack = onSaveTrack,
            modifier = Modifier.heightIn(max = 580.dp),
            hapticEnabled = hapticEnabled,
        )
    }
}

/**
 * Stateless/reusable Queue sheet surface content (used inside [PartyQueueModalSheet],
 * `@Preview`, and Roborazzi snapshot tests).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PartyQueueSheetContent(
    queue: List<PartyTrackUi>,
    currentTrackIndex: Int,
    isPlaying: Boolean,
    undoTrack: PartyTrackUi?,
    onClose: () -> Unit,
    onAddSongs: () -> Unit,
    onSelectTrack: (Int) -> Unit,
    onMoveTrack: (Int, Int) -> Unit,
    onRemoveTrack: (Int) -> Unit,
    onUndoRemove: () -> Unit,
    onUndoTimeout: () -> Unit,
    onSaveTrack: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val snackbarHostState = remember { SnackbarHostState() }
    val undoLabel = stringResource(R.string.party_queue_undo)
    val cleanedUndoTitle = undoTrack?.let {
        TrackMetadataFormatter.format(it.title, it.artist, it.album).title
    }.orEmpty()
    val removedFormat = stringResource(R.string.party_queue_removed_fmt, cleanedUndoTitle)

    val latestUndoTrack by rememberUpdatedState(undoTrack)
    val latestOnUndoTimeout by rememberUpdatedState(onUndoTimeout)
    LaunchedEffect(undoTrack?.id) {
        val target = undoTrack ?: return@LaunchedEffect
        var resolved = false
        try {
            val result = snackbarHostState.showSnackbar(
                message = removedFormat,
                actionLabel = undoLabel,
                duration = SnackbarDuration.Short,
            )
            resolved = true
            if (target.id == latestUndoTrack?.id) {
                if (result == SnackbarResult.ActionPerformed) {
                    onUndoRemove()
                } else {
                    onUndoTimeout()
                }
            }
        } finally {
            // The sheet closed (or left composition) before Undo was tapped or timed out: the
            // removal still has to reach the engine, or the song stays in everyone's queue. A
            // newer removal restarting this effect is not this case: it already committed
            // this one, and latestUndoTrack is then the new track.
            if (!resolved && target.id == latestUndoTrack?.id) latestOnUndoTimeout()
        }
    }

    val titleText = when (queue.size) {
        0 -> stringResource(R.string.party_queue_bar_empty)
        1 -> stringResource(R.string.party_queue_bar_one)
        else -> stringResource(R.string.party_queue_bar_many, queue.size)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.toneBase,
        shape = SoundShareCorners.sheet,
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Drag handle
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .clip(SoundShareCorners.pill)
                            .background(colors.border),
                    )
                }

                // Header (FlowRow keeps title and controls non-truncating at 2x font scale)
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .align(Alignment.CenterVertically)
                            .padding(end = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = null,
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.inkPeak,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.align(Alignment.CenterVertically),
                    ) {
                        if (queue.isNotEmpty()) {
                            Surface(
                                shape = SoundShareCorners.pill,
                                color = colors.toneHighlight,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(SoundShareCorners.pill)
                                    .clickable(role = Role.Button) {
                                        if (hapticEnabled) {
                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        }
                                        onAddSongs()
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = colors.inkPeak,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.party_add_songs),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.inkPeak,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.party_queue_sheet_close),
                                tint = colors.inkSecondary,
                            )
                        }
                    }
                }

                HairlineDivider()

                if (queue.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(SoundShareCorners.inset)
                                .background(colors.toneHighlight),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = null,
                                tint = colors.inkPeak,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.party_queue_empty_host_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.inkPeak,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.party_queue_empty_host_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        SecondaryActionButton(
                            label = stringResource(R.string.party_add_songs),
                            icon = Icons.Rounded.Add,
                            onClick = onAddSongs,
                            hapticEnabled = hapticEnabled,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(
                            items = queue,
                            key = { _, item -> item.id },
                        ) { index, track ->
                            PartyQueueRow(
                                track = track,
                                index = index,
                                totalCount = queue.size,
                                isCurrent = index == currentTrackIndex,
                                isPlaying = isPlaying && index == currentTrackIndex,
                                hapticEnabled = hapticEnabled,
                                onSelect = { onSelectTrack(index) },
                                onMoveUp = { if (index > 0) onMoveTrack(index, index - 1) },
                                onMoveDown = { if (index < queue.lastIndex) onMoveTrack(index, index + 1) },
                                onDragSwap = onMoveTrack,
                                onRemove = { onRemoveTrack(index) },
                                onSave = { onSaveTrack(index) },
                            )
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(12.dp),
            ) { data ->
                Snackbar(
                    containerColor = colors.toneHighlight,
                    contentColor = colors.inkPeak,
                    actionContentColor = colors.inkPrimary,
                    shape = SoundShareCorners.inset,
                    action = data.visuals.actionLabel?.let { actionText ->
                        {
                            TextButton(onClick = { data.performAction() }) {
                                Text(
                                    text = actionText,
                                    color = colors.inkPeak,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    },
                ) {
                    Text(
                        text = data.visuals.message,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartyQueueRow(
    track: PartyTrackUi,
    index: Int,
    totalCount: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
    hapticEnabled: Boolean,
    onSelect: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDragSwap: (Int, Int) -> Unit,
    onRemove: () -> Unit,
    onSave: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val view = LocalView.current

    val currentIndexState = rememberUpdatedState(index)
    val totalCountState = rememberUpdatedState(totalCount)
    val cleanedTrack = remember(track.id, track.title, track.artist, track.album) {
        TrackMetadataFormatter.format(
            rawTitle = track.title,
            rawArtist = track.artist,
            rawAlbum = track.album,
        )
    }
    var rowHeightPx by remember { mutableFloatStateOf(160f) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }

    val rowBackground by animateColorAsState(
        targetValue = when {
            isDragging || isCurrent -> colors.toneHighlight
            else -> colors.toneRaised
        },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 180),
        label = "queue_row_bg",
    )
    val badgeScale by animateFloatAsState(
        targetValue = if (isCurrent && isPlaying && !reducedMotion) 1.05f else 1f,
        animationSpec = if (reducedMotion) snap() else tween(durationMillis = 180),
        label = "queue_badge_scale",
    )

    val dismissState = rememberSwipeToDismissBoxState()
    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
            if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            onRemove()
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        modifier = Modifier.clip(SoundShareCorners.inset),
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.toneRaised)
                    .background(colors.ledError.copy(alpha = 0.14f))
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(R.string.party_queue_remove, cleanedTrack.title),
                    tint = colors.ledError,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { size ->
                    if (size.height > 0) rowHeightPx = size.height.toFloat()
                }
                .graphicsLayer {
                    if (!reducedMotion && isDragging) {
                        translationY = dragOffsetY.coerceIn(-rowHeightPx * 0.45f, rowHeightPx * 0.45f)
                    }
                }
                .background(rowBackground)
                .clickable(role = Role.Button) {
                    if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSelect()
                }
                .padding(horizontal = 6.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Drag handle (vertical drag reorder)
            Box(
                modifier = Modifier
                    .width(30.dp)
                    .heightIn(min = 44.dp)
                    .pointerInput(track.id) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                isDragging = true
                                dragOffsetY = 0f
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            },
                            onDragEnd = {
                                isDragging = false
                                dragOffsetY = 0f
                            },
                            onDragCancel = {
                                isDragging = false
                                dragOffsetY = 0f
                            },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                dragOffsetY += dragAmount
                                val step = rowHeightPx.coerceAtLeast(96f)
                                val idx = currentIndexState.value
                                val max = totalCountState.value - 1
                                if (dragOffsetY > step * 0.65f && idx < max) {
                                    onDragSwap(idx, idx + 1)
                                    dragOffsetY -= step
                                    if (hapticEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                } else if (dragOffsetY < -step * 0.65f && idx > 0) {
                                    onDragSwap(idx, idx - 1)
                                    dragOffsetY += step
                                    if (hapticEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragIndicator,
                    contentDescription = null,
                    tint = if (isCurrent) colors.inkPrimary else colors.inkMuted,
                    modifier = Modifier.size(18.dp),
                )
            }

            // Artwork / playing state badge
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .graphicsLayer {
                        scaleX = badgeScale
                        scaleY = badgeScale
                    }
                    .clip(SoundShareCorners.inset)
                    .background(
                        when {
                            isCurrent && isPlaying -> colors.inkPrimary
                            isCurrent -> colors.toneBase
                            else -> colors.toneHighlight
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = when {
                        isCurrent && isPlaying -> Icons.Rounded.GraphicEq
                        isCurrent -> Icons.Rounded.Pause
                        else -> Icons.Rounded.MusicNote
                    },
                    contentDescription = null,
                    tint = when {
                        isCurrent && isPlaying -> colors.onPrimaryFill
                        isCurrent -> colors.inkPeak
                        else -> colors.inkMuted
                    },
                    modifier = Modifier.size(18.dp),
                )
            }

            // Track title, subtitle, and real status (Playing / Ready / Copying)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = cleanedTrack.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isCurrent) colors.inkPeak else colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildTrackSubtitle(track)
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val statusLabel = when {
                        isCurrent -> stringResource(R.string.party_queue_status_playing)
                        track.ready -> stringResource(R.string.party_queue_status_ready)
                        else -> stringResource(R.string.party_queue_status_copying)
                    }
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            isCurrent -> colors.inkPeak
                            track.ready -> colors.inkSecondary
                            else -> colors.ledWarning
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    if (track.durationText.isNotBlank()) {
                        Text(
                            text = track.durationText,
                            style = SoundShareThemeTokens.tabular.statSm,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    }
                }
            }

            // Accessible Up/Down reorder + Save controls
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.canSave && track.ready) {
                    val saveCd = stringResource(R.string.party_queue_save_track, cleanedTrack.title)
                    IconButton(
                        onClick = {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            }
                            onSave()
                        },
                        modifier = Modifier
                            .size(36.dp)
                            .semantics { contentDescription = saveCd },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bookmark,
                            contentDescription = null,
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                IconButton(
                    onClick = {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        }
                        onRemove()
                    },
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("party_queue_remove_${track.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.party_queue_remove, cleanedTrack.title),
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (totalCount > 1) {
                    IconButton(
                        onClick = {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            onMoveUp()
                        },
                        enabled = index > 0,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.party_queue_move_up, cleanedTrack.title),
                            tint = if (index > 0) colors.inkPrimary else colors.inkMuted.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            onMoveDown()
                        },
                        enabled = index < totalCount - 1,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.party_queue_move_down, cleanedTrack.title),
                            tint = if (index < totalCount - 1) colors.inkPrimary else colors.inkMuted.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun buildTrackSubtitle(track: PartyTrackUi): String {
    val cleaned = TrackMetadataFormatter.format(
        rawTitle = track.title,
        rawArtist = track.artist,
        rawAlbum = track.album,
    )
    val cleanArtist = cleaned.artist.takeIf { it.isNotBlank() }
    val cleanAlbum = TrackMetadataFormatter.sanitizeAlbum(track.album).takeIf {
        it.isNotBlank() && !it.equals(cleanArtist, ignoreCase = true)
    }
    return listOfNotNull(cleanArtist, cleanAlbum).joinToString(" · ")
}

@Preview(showBackground = true)
@Composable
private fun PartyQueueSheetPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        PartyQueueSheetContent(
            queue = listOf(
                PartyTrackUi(
                    id = "1",
                    title = "Singularity",
                    artist = "Jon Hopkins",
                    album = "Singularity",
                    durationMs = 389_000,
                    durationText = "6:29",
                    formatDesc = "FLAC Lossless",
                    ready = true,
                    canSave = true,
                ),
                PartyTrackUi(
                    id = "2",
                    title = "Blurred",
                    artist = "Kiasmos",
                    album = "Blurred EP",
                    durationMs = 304_000,
                    durationText = "5:04",
                    formatDesc = "FLAC Lossless",
                    ready = true,
                    canSave = true,
                ),
                PartyTrackUi(
                    id = "3",
                    title = "Kiara",
                    artist = "Bonobo",
                    album = "Black Sands",
                    durationMs = 230_000,
                    durationText = "3:50",
                    formatDesc = "MP3 Audio",
                    ready = false,
                    canSave = false,
                ),
            ),
            currentTrackIndex = 0,
            isPlaying = true,
            undoTrack = null,
            onClose = {},
            onAddSongs = {},
            onSelectTrack = {},
            onMoveTrack = { _, _ -> },
            onRemoveTrack = {},
            onUndoRemove = {},
            onUndoTimeout = {},
            onSaveTrack = {},
        )
    }
}
