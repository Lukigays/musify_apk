package com.music.bitchord.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.SoundStyleEffect
import com.music.bitchord.playback.VarispeedLayout
import com.music.bitchord.playback.VarispeedPreset
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.player.ThinSlider
import dev.chrisbanes.haze.HazeState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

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
 * Normal, Sped up, Slowed + reverb, Nightcore, Lo-fi, 8D, and Concert,
 * with a fine-tune slider view reachable via the subtle header sliders icon.
 */
@Composable
fun SoundStyleDialog(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activePreset by AppSettings.varispeedPreset.collectAsStateWithLifecycle()
    val speed by AppSettings.playbackSpeed.collectAsStateWithLifecycle()
    val pitchLinked by AppSettings.pitchLinkedSpeed.collectAsStateWithLifecycle()
    val reverb by AppSettings.roomReverb.collectAsStateWithLifecycle()
    val effect by AppSettings.soundStyleEffect.collectAsStateWithLifecycle()
    val bitPerfectReady by BitPerfectOutput.ready.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var fineTuning by remember { mutableStateOf(false) }

    val isModified = abs(speed - 1f) >= 0.005f ||
        pitchLinked ||
        reverb >= 0.005f ||
        effect != SoundStyleEffect.NONE

    AudioPopupCard(
        hazeState = hazeState,
        title = stringResource(if (fineTuning) R.string.audio_effects_menu else R.string.sound_style),
        subtitle = null,
        doneLabel = stringResource(R.string.ok),
        onDismiss = onDismiss,
        modifier = modifier,
        showHeaderRule = true,
        headerLeading = if (fineTuning) {
            {
                IconButton(
                    onClick = { fineTuning = false },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = SfIcons.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            null
        },
        headerTrailing = if (!fineTuning) {
            {
                IconButton(
                    onClick = { fineTuning = true },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = SfIcons.Sliders,
                        contentDescription = stringResource(R.string.audio_effects_menu),
                        tint = Color.White.copy(
                            alpha = if (activePreset == VarispeedPreset.CUSTOM) 1f else 0.58f,
                        ),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            null
        },
    ) {
        if (!fineTuning) {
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
                if (bitPerfectReady && isModified) {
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
        } else {
            FineTuneAudioEffectsContent(
                speed = speed,
                pitchLinked = pitchLinked,
                reverb = reverb,
                isModified = isModified,
                bitPerfectReady = bitPerfectReady,
            )
        }
    }
}

@Composable
private fun FineTuneAudioEffectsContent(
    speed: Float,
    pitchLinked: Boolean,
    reverb: Float,
    isModified: Boolean,
    bitPerfectReady: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.playback_speed),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = String.format(Locale.ROOT, "%.2fx", speed),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White.copy(alpha = 0.9f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DialogStepButton(
                label = "−",
                contentDescription = stringResource(R.string.less),
                enabled = speed > VarispeedLayout.MIN_SPEED + 0.005f,
            ) {
                AppSettings.setPlaybackSpeed(VarispeedLayout.clampSpeed(speed - VarispeedLayout.SPEED_STEP))
            }
            val speedRange = VarispeedLayout.MAX_SPEED - VarispeedLayout.MIN_SPEED
            ThinSlider(
                value = ((speed - VarispeedLayout.MIN_SPEED) / speedRange).coerceIn(0f, 1f),
                onValueChange = { fraction ->
                    val raw = VarispeedLayout.MIN_SPEED + fraction * speedRange
                    val snapped = (raw * 100f).roundToInt() / 100f
                    AppSettings.setPlaybackSpeed(snapped)
                },
                idleHeight = 6.dp,
                activeHeight = 10.dp,
                activeColor = Color.White.copy(alpha = 0.92f),
                inactiveColor = Color.White.copy(alpha = 0.24f),
                modifier = Modifier.weight(1f),
            )
            DialogStepButton(
                label = "+",
                contentDescription = stringResource(R.string.more),
                enabled = speed < VarispeedLayout.MAX_SPEED - 0.005f,
            ) {
                AppSettings.setPlaybackSpeed(VarispeedLayout.clampSpeed(speed + VarispeedLayout.SPEED_STEP))
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { AppSettings.setPitchLinkedSpeed(!pitchLinked) }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.pitch_linked_speed),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            IosSwitch(
                checked = pitchLinked,
                onCheckedChange = AppSettings::setPitchLinkedSpeed,
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.room_reverb),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${(reverb * 100f).roundToInt()}%",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White.copy(alpha = 0.9f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DialogStepButton(
                label = "−",
                contentDescription = stringResource(R.string.less),
                enabled = reverb > 0.005f,
            ) {
                AppSettings.setRoomReverb(
                    (((reverb - VarispeedLayout.REVERB_STEP) * 20f).roundToInt() / 20f).coerceIn(0f, 1f),
                )
            }
            ThinSlider(
                value = reverb.coerceIn(0f, 1f),
                onValueChange = { fraction ->
                    val snapped = (fraction * 100f).roundToInt() / 100f
                    AppSettings.setRoomReverb(snapped)
                },
                idleHeight = 6.dp,
                activeHeight = 10.dp,
                activeColor = Color.White.copy(alpha = 0.92f),
                inactiveColor = Color.White.copy(alpha = 0.24f),
                modifier = Modifier.weight(1f),
            )
            DialogStepButton(
                label = "+",
                contentDescription = stringResource(R.string.more),
                enabled = reverb < 0.995f,
            ) {
                AppSettings.setRoomReverb(
                    (((reverb + VarispeedLayout.REVERB_STEP) * 20f).roundToInt() / 20f).coerceIn(0f, 1f),
                )
            }
        }

        if (bitPerfectReady) {
            Text(
                text = stringResource(R.string.bit_perfect_bypassed_footer),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                ),
                color = Color.White.copy(alpha = 0.62f),
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        if (isModified) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.reset_audio_effects),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Color(0xFFFF6961),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { AppSettings.resetAudioEffects() }
                    .padding(vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun DialogStepButton(
    label: String,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(34.dp)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.26f),
        )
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
