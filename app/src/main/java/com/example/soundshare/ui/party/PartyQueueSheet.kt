package com.example.soundshare.ui.party

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.QueueMusic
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.LedIndicatorDot
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * Stitch-styled docked bottom bar showing queue count and next track, opening the Queue sheet.
 */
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
        color = colors.bgSurface,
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
                        imageVector = Icons.Rounded.QueueMusic,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = countText,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPeak,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (nextTrack != null) {
                        Text(
                            text = stringResource(R.string.party_queue_next_fmt, nextTrack.title),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.ExpandLess,
                    contentDescription = null,
                    tint = colors.inkMuted,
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
) {
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = {
            onUndoTimeout()
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = colors.bgSurface,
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
        )
    }
}

/**
 * Stateless/reusable Queue sheet surface content (used inside [PartyQueueModalSheet],
 * `@Preview`, and Roborazzi snapshot tests).
 */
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
) {
    val colors = SoundShareThemeTokens.colors
    val snackbarHostState = remember { SnackbarHostState() }
    val undoLabel = stringResource(R.string.party_queue_undo)
    val removedFormat = stringResource(R.string.party_queue_removed_fmt, undoTrack?.title.orEmpty())

    LaunchedEffect(undoTrack?.id) {
        val target = undoTrack ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = removedFormat,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Short,
        )
        if (target.id == undoTrack.id) {
            if (result == SnackbarResult.ActionPerformed) {
                onUndoRemove()
            } else {
                onUndoTimeout()
            }
        }
    }

    val titleText = when (queue.size) {
        0 -> stringResource(R.string.party_queue_bar_empty)
        1 -> stringResource(R.string.party_queue_bar_one)
        else -> stringResource(R.string.party_queue_bar_many, queue.size)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.bgSurface,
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

                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QueueMusic,
                            contentDescription = null,
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.inkPeak,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Surface(
                            shape = SoundShareCorners.pill,
                            color = colors.bgElevated,
                            border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(SoundShareCorners.pill)
                                .clickable(role = Role.Button, onClick = onAddSongs),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = colors.inkPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.party_add_songs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                )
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
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.party_queue_empty_host_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPeak,
                        )
                        SecondaryActionButton(
                            label = stringResource(R.string.party_add_songs),
                            icon = Icons.Rounded.Add,
                            onClick = onAddSongs,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 24.dp),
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
                                onSelect = { onSelectTrack(index) },
                                onMoveUp = { if (index > 0) onMoveTrack(index, index - 1) },
                                onMoveDown = { if (index < queue.lastIndex) onMoveTrack(index, index + 1) },
                                onDragSwap = onMoveTrack,
                                onRemove = { onRemoveTrack(index) },
                                onSave = { onSaveTrack(index) },
                            )
                            if (index < queue.lastIndex) {
                                HairlineDivider()
                            }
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
                    containerColor = colors.bgElevated,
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

@Composable
private fun PartyQueueRow(
    track: PartyTrackUi,
    index: Int,
    totalCount: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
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
    var rowHeightPx by remember { mutableStateOf(160f) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }

    val dismissState = rememberSwipeToDismissBoxState()
    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            onRemove()
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.bgRecessed)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(R.string.party_queue_remove, track.title),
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
                .background(
                    when {
                        isDragging -> colors.bgElevated
                        isCurrent -> colors.bgElevated.copy(alpha = 0.72f)
                        else -> colors.bgSurface
                    },
                )
                .clickable(role = Role.Button, onClick = onSelect)
                .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Drag handle (vertical drag reorder)
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .pointerInput(track.id) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                isDragging = true
                                dragOffsetY = 0f
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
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
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                } else if (dragOffsetY < -step * 0.65f && idx > 0) {
                                    onDragSwap(idx, idx - 1)
                                    dragOffsetY += step
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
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

            // Artwork placeholder
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(SoundShareCorners.inset)
                    .background(colors.bgRecessed),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = if (isCurrent) colors.inkPeak else colors.inkMuted,
                    modifier = Modifier.size(18.dp),
                )
            }

            // Track title, subtitle, and real status (Playing / Ready / Copying)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = track.title,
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val statusLed = when {
                        isCurrent && isPlaying -> LedStatus.LIVE
                        isCurrent -> LedStatus.IDLE
                        track.ready -> LedStatus.LIVE
                        else -> LedStatus.WARNING
                    }
                    val statusLabel = when {
                        isCurrent -> stringResource(R.string.party_queue_status_playing)
                        track.ready -> stringResource(R.string.party_queue_status_ready)
                        else -> stringResource(R.string.party_queue_status_copying)
                    }
                    LedIndicatorDot(status = statusLed)
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isCurrent) colors.inkPeak else colors.inkSecondary,
                        maxLines = 1,
                    )
                    Text(
                        text = track.durationText,
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkMuted,
                        maxLines = 1,
                    )
                }
            }

            // Accessible Up/Down reorder + Save controls
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.canSave && track.ready) {
                    val saveCd = stringResource(R.string.party_queue_save_track, track.title)
                    IconButton(
                        onClick = onSave,
                        modifier = Modifier
                            .size(40.dp)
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
                if (totalCount > 1) {
                    IconButton(
                        onClick = onMoveUp,
                        enabled = index > 0,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.party_queue_move_up, track.title),
                            tint = if (index > 0) colors.inkPrimary else colors.inkMuted.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = onMoveDown,
                        enabled = index < totalCount - 1,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.party_queue_move_down, track.title),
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
    val cleanArtist = track.artist.takeIf {
        it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true)
    }
    return listOfNotNull(
        cleanArtist,
        track.formatDesc.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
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
