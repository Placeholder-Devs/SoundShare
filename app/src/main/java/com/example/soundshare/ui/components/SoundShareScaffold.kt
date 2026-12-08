package com.example.soundshare.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.party.LocalHasRootAmbientBackdrop
import com.example.soundshare.ui.party.LocalHasRootMediaBar
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens

@Composable
fun HairlineDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = SoundShareThemeTokens.spacing.hairline,
        color = SoundShareThemeTokens.colors.border,
    )
}

/**
 * Single-elevation focal block (#121516 in dark mode, warm tonal step in light mode)
 * with flat tonal elevation instead of heavy concentric borders.
 */
@Composable
fun SurfaceSection(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SoundShareCorners.surface,
        color = colors.toneBase,
        border = BorderStroke(
            SoundShareThemeTokens.spacing.hairline,
            colors.border.copy(alpha = if (colors.isDark) 0.28f else 0.45f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content,
        )
    }
}

/**
 * Tonal recessed step (#181C1E in dark mode) replacing nested hairline boxes.
 */
@Composable
fun InsetWell(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(SoundShareCorners.inset)
            .background(colors.toneRaised),
        content = content,
    )
}

/**
 * Top 20% chrome: only system back button, title, optional status readout, and optional overflow.
 * Never places Stop, Leave, or Chat in top corners (ui_ux.md §4).
 */
@Composable
fun SoundShareTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    trailingStatus: String? = null,
    onOverflowClick: (() -> Unit)? = null,
    containerColor: Color = SoundShareThemeTokens.colors.bgCanvas,
    /** Taps on the title itself, with no visible feedback (e.g. a hidden gesture). */
    onTitleTap: (() -> Unit)? = null,
) {
    val colors = SoundShareThemeTokens.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = colors.inkPrimary,
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = colors.inkPeak,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (onTitleTap != null) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onTitleTap,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .semantics { heading() },
            )
            if (!trailingStatus.isNullOrBlank()) {
                Text(
                    text = trailingStatus,
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            if (onOverflowClick != null) {
                IconButton(
                    onClick = onOverflowClick,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.cd_more_options),
                        tint = colors.inkPrimary,
                    )
                }
            }
        }
        HairlineDivider()
    }
}

/**
 * Full-screen 100dvh-locked shell splitting Reading Zone (top ~55%) and Thumb Zone (bottom ~45%).
 * Respects Reach Mode by adding breathing space above primary thumb controls when content is short.
 */
@Composable
fun SoundShareSessionFrame(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    trailingStatus: String? = null,
    onOverflowClick: (() -> Unit)? = null,
    backdrop: (@Composable BoxScope.() -> Unit)? = null,
    bottomBar: @Composable (() -> Unit)? = null,
    readingContent: @Composable ColumnScope.() -> Unit,
    thumbContent: @Composable ColumnScope.() -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val ergonomics = SoundShareThemeTokens.ergonomics
    val hasRootBackdrop = LocalHasRootAmbientBackdrop.current
    val hasRootBottomBar = LocalHasRootMediaBar.current

    Box(modifier = modifier.fillMaxSize()) {
        if (backdrop != null) {
            backdrop()
        } else if (!hasRootBackdrop) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.bgCanvas),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    if (hasRootBottomBar) {
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                        )
                    } else {
                        WindowInsets.safeDrawing
                    },
                ),
        ) {
            SoundShareTopBar(
                title = title,
                onBack = onBack,
                trailingStatus = trailingStatus,
                onOverflowClick = onOverflowClick,
                containerColor = if (backdrop != null || hasRootBackdrop) {
                    Color.Transparent
                } else {
                    colors.bgCanvas
                },
            )

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val isLandscapeSplit = maxWidth > maxHeight && maxWidth >= 540.dp
            if (isLandscapeSplit) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = spacing.pageMargin),
                ) {
                    val readingPane: @Composable RowScope.() -> Unit = {
                        Column(
                            modifier = Modifier
                                .weight(1.15f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(
                                    top = spacing.gap,
                                    bottom = spacing.gap,
                                    end = if (ergonomics.isLeftHanded) 0.dp else spacing.gap,
                                    start = if (ergonomics.isLeftHanded) spacing.gap else 0.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(spacing.gap),
                        ) {
                            readingContent()
                        }
                    }
                    val thumbPane: @Composable RowScope.() -> Unit = {
                        Column(
                            modifier = Modifier
                                .weight(0.85f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(
                                    top = spacing.gap,
                                    bottom = spacing.gap,
                                    start = if (ergonomics.isLeftHanded) 0.dp else spacing.gap,
                                    end = if (ergonomics.isLeftHanded) spacing.gap else 0.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(spacing.gap),
                            content = thumbContent,
                        )
                    }
                    val verticalDivider: @Composable () -> Unit = {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .width(spacing.hairline)
                                .background(colors.border),
                        )
                    }

                    if (ergonomics.isLeftHanded) {
                        thumbPane()
                        verticalDivider()
                        readingPane()
                    } else {
                        readingPane()
                        verticalDivider()
                        thumbPane()
                    }
                }
            } else {
                val maxThumbHeight = (maxHeight * 0.56f).coerceAtLeast(220.dp)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = spacing.pageMargin),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(top = spacing.gap, bottom = spacing.gap),
                        verticalArrangement = Arrangement.spacedBy(spacing.gap),
                    ) {
                        if (ergonomics.reachMode) {
                            Spacer(modifier = Modifier.height(spacing.xs))
                        }
                        readingContent()
                    }

                    HairlineDivider()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = maxThumbHeight)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = spacing.gap),
                        verticalArrangement = Arrangement.spacedBy(spacing.gap),
                        content = thumbContent,
                    )
                }
            }
        }

        if (bottomBar != null) {
            bottomBar()
        }
        }
    }
}

/**
 * Docked 64dp Session Bar shown at the bottom of Home and Settings while a session is alive.
 * Mirrors stop button to the far side away from the user's preferred thumb.
 */
@Composable
fun SessionBar(
    session: SessionBarModel,
    modeIcon: ImageVector,
    onOpenSession: () -> Unit,
    onStopSession: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val leftHanded = SoundShareThemeTokens.ergonomics.isLeftHanded

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.bgSurface,
        border = BorderStroke(spacing.hairline, colors.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = spacing.sessionBarHeight)
                .clickable(role = Role.Button, onClick = onOpenSession)
                .padding(horizontal = spacing.pageMargin, vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.gap),
        ) {
            val stopButton: @Composable () -> Unit = {
                Surface(
                    shape = SoundShareCorners.pill,
                    color = colors.bgElevated,
                    border = BorderStroke(1.dp, colors.ledError.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .heightIn(min = spacing.minTouchTarget)
                        .clip(SoundShareCorners.pill)
                        .clickable(role = Role.Button, onClick = onStopSession),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.StopCircle,
                            contentDescription = null,
                            tint = colors.ledError,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.session_bar_stop),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.ledError,
                        )
                    }
                }
            }

            val infoRow: @Composable RowScope.() -> Unit = {
                Icon(
                    imageVector = modeIcon,
                    contentDescription = null,
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPeak,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = session.statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (leftHanded) {
                stopButton()
                infoRow()
            } else {
                infoRow()
                stopButton()
            }
        }
    }
}
