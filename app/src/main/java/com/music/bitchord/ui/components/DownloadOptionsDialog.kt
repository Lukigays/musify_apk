package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.music.bitchord.R
import com.music.bitchord.data.settings.DownloadFormat
import com.music.bitchord.playback.VarispeedPreset
import dev.chrisbanes.haze.HazeState

/**
 * Apple-style download configuration dialog shown in its own [Dialog] window so
 * it always appears on top of every surface — including Now Playing, Queue,
 * Track/Browse action menus, and bottom sheets — without requiring the user
 * to back out to Home first.
 *
 * Lets the listener choose:
 * - Output file format (`Original`, `MP3`, `M4A`, `FLAC`, `WAV`)
 * - Offline `Sound style` (`Normal`, `Sped up`, `Slowed + reverb`, `Nightcore`,
 *   `Lo-fi`, `8D`, `Concert`)
 * - Save destination (`Phone (Music/Musify)` vs `Musify app only`)
 * - Whether to ask before downloading next time
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadOptionsDialog(
    targetTitle: String,
    trackCount: Int,
    @Suppress("UNUSED_PARAMETER") hazeState: HazeState? = null,
    initialFormat: DownloadFormat,
    initialStyle: VarispeedPreset,
    initialSaveToDevice: Boolean,
    initialAskEveryTime: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (
        format: DownloadFormat,
        style: VarispeedPreset,
        saveToDevice: Boolean,
        askEveryTime: Boolean,
    ) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current

    var selectedFormat by remember(initialFormat) { mutableStateOf(initialFormat) }
    var selectedStyle by remember(initialStyle) {
        mutableStateOf(
            if (initialStyle in VarispeedPreset.SOUND_STYLES) initialStyle else VarispeedPreset.OFF,
        )
    }
    var saveToDevice by remember(initialSaveToDevice) { mutableStateOf(initialSaveToDevice) }
    var askEveryTime by remember(initialAskEveryTime) { mutableStateOf(initialAskEveryTime) }

    val shape = RoundedCornerShape(ALERT_CORNER)
    val subtitle = if (trackCount > 1) {
        if (targetTitle.isNotBlank()) {
            "$targetTitle · ${pluralStringResource(R.plurals.song_count_plural, trackCount, trackCount)}"
        } else {
            pluralStringResource(R.plurals.song_count_plural, trackCount, trackCount)
        }
    } else {
        targetTitle
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }

        Box(
            modifier = modifier
                .fillMaxSize()
                .background(SCRIM_COLOR)
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onDismiss,
                )
                .safeDrawingPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 340.dp)
                    .fillMaxWidth()
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(
                        width = 0.5.dp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                        shape = shape,
                    )
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {},
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 15.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.download_options_title),
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 17.sp,
                            fontWeight = FontWeight.W600,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            modifier = Modifier.padding(top = 3.dp),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.sp,
                                lineHeight = 17.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                AlertRule()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.download_format),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.W600,
                            ),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                        )
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DownloadFormat.entries.forEach { format ->
                                val active = format == selectedFormat
                                OptionPill(
                                    label = format.dialogChipLabel(),
                                    selected = active,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedFormat = format
                                    },
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        val formatNote = if (
                            selectedFormat == DownloadFormat.ORIGINAL &&
                            selectedStyle != VarispeedPreset.OFF
                        ) {
                            stringResource(R.string.download_original_with_style_note)
                        } else {
                            selectedFormat.localizedDetail()
                        }
                        Text(
                            text = formatNote,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                        )
                    }

                    AlertRule()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.download_save_to),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.W600,
                            ),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                        )
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OptionPill(
                                label = stringResource(R.string.download_save_to_phone),
                                selected = saveToDevice,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    saveToDevice = true
                                },
                            )
                            OptionPill(
                                label = stringResource(R.string.download_save_in_app_only),
                                selected = !saveToDevice,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    saveToDevice = false
                                },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(
                                if (saveToDevice) R.string.download_save_to_phone_desc
                                else R.string.download_save_in_app_only_desc,
                            ),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                        )
                    }

                    AlertRule()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.sound_style),
                            modifier = Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.W600,
                            ),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                        )
                        Spacer(Modifier.height(4.dp))
                        VarispeedPreset.SOUND_STYLES.forEachIndexed { index, style ->
                            if (index > 0) AlertRule(Modifier.padding(start = 16.dp))
                            val checked = style == selectedStyle
                            val rowSource = remember { MutableInteractionSource() }
                            val pressed by rowSource.collectIsPressedAsState()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = ACTION_HEIGHT)
                                    .background(
                                        if (pressed) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                                        else Color.Transparent,
                                    )
                                    .clickable(
                                        indication = null,
                                        interactionSource = rowSource,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            selectedStyle = style
                                        },
                                    )
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = style.soundStyleTitle(),
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 15.sp,
                                            fontWeight = if (checked) FontWeight.W600 else FontWeight.W400,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = style.soundStyleDescription(),
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontSize = 12.sp,
                                            lineHeight = 15.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (checked) {
                                    Spacer(Modifier.width(8.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = stringResource(R.string.enabled),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }

                    AlertRule()

                    val toggleSource = remember { MutableInteractionSource() }
                    val togglePressed by toggleSource.collectIsPressedAsState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = ACTION_HEIGHT)
                            .background(
                                if (togglePressed) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                                else Color.Transparent,
                            )
                            .clickable(
                                indication = null,
                                interactionSource = toggleSource,
                                onClick = { askEveryTime = !askEveryTime },
                            )
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.download_ask_every_time),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (askEveryTime) {
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = stringResource(R.string.enabled),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                AlertRule()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                ) {
                    Box(Modifier.weight(1f)) {
                        AlertAction(
                            label = stringResource(R.string.cancel),
                            emphasised = false,
                            onClick = onDismiss,
                        )
                    }
                    Box(
                        Modifier
                            .width(0.5.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)),
                    )
                    Box(Modifier.weight(1f)) {
                        AlertAction(
                            label = stringResource(R.string.download),
                            emphasised = true,
                            onClick = {
                                onConfirm(selectedFormat, selectedStyle, saveToDevice, askEveryTime)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val pillShape = RoundedCornerShape(10.dp)
    val bg = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    }
    val border = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    }
    Box(
        modifier = Modifier
            .clip(pillShape)
            .background(bg)
            .border(1.dp, border, pillShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.W600 else FontWeight.W500,
            ),
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
internal fun DownloadFormat.dialogChipLabel(): String = when (this) {
    DownloadFormat.ORIGINAL -> stringResource(R.string.download_format_original)
    DownloadFormat.MP3 -> "MP3"
    DownloadFormat.M4A -> "M4A"
    DownloadFormat.FLAC -> "FLAC"
    DownloadFormat.WAV -> "WAV"
}

@Composable
internal fun DownloadFormat.localizedLabel(): String = when (this) {
    DownloadFormat.ORIGINAL -> stringResource(R.string.download_format_original)
    DownloadFormat.MP3 -> "MP3"
    DownloadFormat.M4A -> "M4A (AAC)"
    DownloadFormat.FLAC -> "FLAC"
    DownloadFormat.WAV -> "WAV"
}

@Composable
internal fun DownloadFormat.localizedDetail(): String = when (this) {
    DownloadFormat.ORIGINAL -> stringResource(R.string.download_format_original_detail)
    DownloadFormat.MP3 -> stringResource(R.string.download_format_mp3_detail)
    DownloadFormat.M4A -> stringResource(R.string.download_format_m4a_detail)
    DownloadFormat.FLAC -> stringResource(R.string.download_format_flac_detail)
    DownloadFormat.WAV -> stringResource(R.string.download_format_wav_detail)
}
