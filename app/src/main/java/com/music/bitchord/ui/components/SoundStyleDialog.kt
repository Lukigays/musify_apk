package com.music.bitchord.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.VarispeedPreset
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.ui.icons.SfIcons
import dev.chrisbanes.haze.HazeState

@StringRes
fun VarispeedPreset.soundStyleTitleRes(): Int = when (this) {
    VarispeedPreset.OFF -> R.string.sound_style_normal
    VarispeedPreset.SPED_UP -> R.string.sound_style_sped_up
    VarispeedPreset.SLOWED_REVERB -> R.string.sound_style_slowed_reverb
    VarispeedPreset.NIGHTCORE -> R.string.sound_style_nightcore
    VarispeedPreset.LO_FI -> R.string.sound_style_lofi
    VarispeedPreset.EIGHT_D -> R.string.sound_style_8d
    VarispeedPreset.CONCERT -> R.string.sound_style_concert
    VarispeedPreset.SPED_UP_REVERB -> R.string.audio_effect_sped_up_reverb
    VarispeedPreset.CUSTOM -> R.string.sound_style_custom
}

@StringRes
fun VarispeedPreset.soundStyleDescriptionRes(): Int = when (this) {
    VarispeedPreset.OFF -> R.string.sound_style_normal_desc
    VarispeedPreset.SPED_UP -> R.string.sound_style_sped_up_desc
    VarispeedPreset.SLOWED_REVERB -> R.string.sound_style_slowed_reverb_desc
    VarispeedPreset.NIGHTCORE -> R.string.sound_style_nightcore_desc
    VarispeedPreset.LO_FI -> R.string.sound_style_lofi_desc
    VarispeedPreset.EIGHT_D -> R.string.sound_style_8d_desc
    VarispeedPreset.CONCERT -> R.string.sound_style_concert_desc
    VarispeedPreset.SPED_UP_REVERB -> R.string.sound_style_sped_up_desc
    VarispeedPreset.CUSTOM -> R.string.audio_effects_subtitle_idle
}

@Composable
fun VarispeedPreset.soundStyleTitle(): String = stringResource(soundStyleTitleRes())

@Composable
fun VarispeedPreset.soundStyleDescription(): String = stringResource(soundStyleDescriptionRes())

/**
 * Frosted dark-glass Sound Style selector dialog over the player:
 * Normal, Sped up, Slowed + reverb, Nightcore, Lo-fi, 8D, and Concert.
 */
@Composable
fun SoundStyleDialog(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activePreset by AppSettings.varispeedPreset.collectAsStateWithLifecycle()
    val bitPerfectReady by BitPerfectOutput.ready.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current

    AudioPopupCard(
        hazeState = hazeState,
        title = stringResource(R.string.sound_style),
        subtitle = null,
        doneLabel = stringResource(R.string.ok),
        onDismiss = onDismiss,
        modifier = modifier,
        showHeaderRule = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
        ) {
            VarispeedPreset.SOUND_STYLES.forEach { preset ->
                SoundStyleRow(
                    title = preset.soundStyleTitle(),
                    description = preset.soundStyleDescription(),
                    selected = preset == activePreset,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        AppSettings.applyVarispeedPreset(preset)
                    },
                )
            }
            if (bitPerfectReady && activePreset != VarispeedPreset.OFF) {
                Text(
                    text = stringResource(R.string.bit_perfect_bypassed_footer),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                    ),
                    color = Color.White.copy(alpha = 0.62f),
                    modifier = Modifier.padding(start = 48.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SoundStyleRow(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                when {
                    pressed -> Color.White.copy(alpha = 0.09f)
                    else -> Color.Transparent
                },
            )
            .clickable(
                indication = null,
                interactionSource = interactionSource,
                onClick = onClick,
            )
            .padding(start = 14.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(34.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (selected) {
                Icon(
                    imageVector = SfIcons.Check,
                    contentDescription = stringResource(R.string.selected),
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    lineHeight = 20.sp,
                ),
                color = Color.White,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                ),
                color = Color.White.copy(alpha = 0.66f),
            )
        }
    }
}
