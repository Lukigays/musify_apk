package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Spatial / tonal character layered by [SoundStyleProcessor] alongside the
 * speed, pitch-link, and room-reverb settings of a [VarispeedPreset].
 */
enum class SoundStyleEffect {
    NONE,
    LO_FI,
    EIGHT_D,
    CONCERT,
}

/**
 * Bounds and slider increments for the real-time Varispeed + Room Reverb
 * processor ([RoomReverbProcessor] + Media3 pitch-linked `PlaybackParameters`).
 */
object VarispeedLayout {
    const val MIN_SPEED = 0.50f
    const val MAX_SPEED = 1.50f
    const val SPEED_STEP = 0.05f
    const val MIN_REVERB = 0.00f
    const val MAX_REVERB = 1.00f
    const val REVERB_STEP = 0.05f

    fun clampSpeed(speed: Float): Float =
        ((speed / SPEED_STEP).roundToInt() * SPEED_STEP)
            .takeIf { it.isFinite() }
            ?.coerceIn(MIN_SPEED, MAX_SPEED)
            ?: 1.0f

    fun clampRawSpeed(speed: Float): Float =
        speed.takeIf { it.isFinite() }?.coerceIn(MIN_SPEED, MAX_SPEED) ?: 1.0f

    fun clampReverb(reverb: Float): Float =
        reverb.takeIf { it.isFinite() }?.coerceIn(MIN_REVERB, MAX_REVERB) ?: 0f
}

/**
 * Curated listening sound styles (Normal, Sped up, Slowed + reverb, Nightcore,
 * Lo-fi, 8D, Concert) plus [SPED_UP_REVERB] compatibility and synthetic [CUSTOM].
 *
 * [CUSTOM] is derived automatically when the user adjusts speed, pitch lock, or
 * reverb away from a named preset — never stored separately so resetting the
 * sliders back to a preset's values cleanly re-selects that preset.
 */
enum class VarispeedPreset(
    val speed: Float,
    val pitchLinked: Boolean,
    val reverb: Float,
    val effect: SoundStyleEffect = SoundStyleEffect.NONE,
) {
    OFF(speed = 1.00f, pitchLinked = false, reverb = 0.00f),
    SPED_UP(speed = 1.15f, pitchLinked = true, reverb = 0.00f),
    SLOWED_REVERB(speed = 0.85f, pitchLinked = true, reverb = 0.35f),
    NIGHTCORE(speed = 1.22f, pitchLinked = true, reverb = 0.00f),
    LO_FI(speed = 0.94f, pitchLinked = true, reverb = 0.14f, effect = SoundStyleEffect.LO_FI),
    EIGHT_D(speed = 1.00f, pitchLinked = false, reverb = 0.22f, effect = SoundStyleEffect.EIGHT_D),
    CONCERT(speed = 1.00f, pitchLinked = false, reverb = 0.48f, effect = SoundStyleEffect.CONCERT),
    SPED_UP_REVERB(speed = 1.20f, pitchLinked = true, reverb = 0.22f),
    CUSTOM(speed = 1.00f, pitchLinked = false, reverb = 0.00f),
    ;

    companion object {
        private const val EPS = 0.005f

        /** Canonical Sound Style list displayed in the player & settings pickers. */
        val SOUND_STYLES: List<VarispeedPreset> = listOf(
            OFF,
            SPED_UP,
            SLOWED_REVERB,
            NIGHTCORE,
            LO_FI,
            EIGHT_D,
            CONCERT,
        )

        /** Alias kept for existing callers presenting named selectable presets. */
        val SELECTABLE: List<VarispeedPreset> = SOUND_STYLES

        private val MATCH_CANDIDATES: List<VarispeedPreset> = SOUND_STYLES + SPED_UP_REVERB

        fun matching(
            speed: Float,
            pitchLinked: Boolean,
            reverb: Float,
            effect: SoundStyleEffect = SoundStyleEffect.NONE,
        ): VarispeedPreset = MATCH_CANDIDATES.firstOrNull { preset ->
            preset.effect == effect &&
                abs(preset.speed - speed) < EPS &&
                preset.pitchLinked == pitchLinked &&
                abs(preset.reverb - reverb) < EPS
        } ?: CUSTOM
    }
}
