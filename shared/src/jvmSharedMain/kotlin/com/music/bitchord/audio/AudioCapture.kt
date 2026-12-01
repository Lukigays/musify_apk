package com.music.bitchord.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Microphone capture returning mono 16-bit PCM tagged with the actual hardware
 * sample rate opened.
 */
expect class PcmRecorder() {

    val isAvailable: Boolean

    suspend fun record(
        durationMs: Int = CAPTURE_MS,
        onAmplitude: (Float) -> Unit = {},
        onElapsedMs: (Int) -> Unit = {},
        checkpointMs: Int = 0,
        onCheckpoint: ((PcmRecording) -> Unit)? = null,
    ): PcmRecording?

    /** Stops recording cleanly and hands back the audio captured so far. */
    fun finishCapture()

    /** Aborts recording immediately and discards the buffer (on sheet dismiss). */
    fun stop()
}

/** 14 seconds total — covers playing music, humming, whistling, or singing (~10–15 s). */
const val CAPTURE_MS: Int = 14_000

/** Progressive early check at 4.5 s so loud speaker music matches immediately. */
const val EARLY_CHECK_MS: Int = 4_500

/** Discards the initial hardware ramp-in / AGC settle window. */
const val LEAD_IN_TRIM_MS: Int = 300

const val TARGET_RMS: Double = 0.12
const val MAX_CAPTURE_GAIN: Double = 4.0
private const val SOFT_KNEE: Double = 0.9

/** 16 kHz mono 16-bit target processing rate expected by Shazam & ACRCloud. */
const val SAMPLE_RATE: Int = 16_000

fun PcmRecording.hasSignal(): Boolean {
    if (samples.isEmpty()) return false
    var sum = 0.0
    for (sample in samples) sum += abs(sample.toInt())
    val mean = sum / samples.size
    return mean > 240.0
}

fun amplitudeOf(samples: ShortArray, from: Int = 0, to: Int = samples.size): Float {
    if (to <= from) return 0f
    var sum = 0.0
    for (index in from until to) {
        val value = samples[index] / 32_768.0
        sum += value * value
    }
    return levelOfRms(sqrt(sum / (to - from)))
}

fun levelOfRms(rms: Double): Float {
    if (rms <= 1e-7) return 0f
    val db = 20.0 * log10(rms)
    return ((db - LEVEL_FLOOR_DB) / (LEVEL_CEILING_DB - LEVEL_FLOOR_DB)).toFloat().coerceIn(0f, 1f)
}

const val LEVEL_FLOOR_DB: Double = -55.0
const val LEVEL_CEILING_DB: Double = -18.0

fun PcmRecording.gainNormalized(
    targetRms: Double = TARGET_RMS,
    maxGain: Double = MAX_CAPTURE_GAIN,
): PcmRecording {
    if (samples.isEmpty()) return this
    var sum = 0.0
    for (sample in samples) {
        val value = sample / 32_768.0
        sum += value * value
    }
    val rms = sqrt(sum / samples.size)
    if (rms <= 1e-9) return this
    val gain = (targetRms / rms).coerceIn(1.0, maxGain)
    if (gain <= 1.001) return this
    val out = ShortArray(samples.size)
    for (index in samples.indices) {
        var value = samples[index] / 32_768.0 * gain
        val magnitude = abs(value)
        if (magnitude > SOFT_KNEE) {
            val sign = if (value < 0) -1.0 else 1.0
            value = sign * (SOFT_KNEE + (1.0 - SOFT_KNEE) * tanh((magnitude - SOFT_KNEE) / (1.0 - SOFT_KNEE)))
        }
        out[index] = (value.coerceIn(-1.0, 1.0) * 32_767.0).roundToInt().toShort()
    }
    return PcmRecording(out, sampleRate)
}

data class PcmRecording(
    val samples: ShortArray,
    val sampleRate: Int = SAMPLE_RATE,
) {
    val durationMs: Long get() = samples.size * 1_000L / sampleRate

    fun resampledTo(targetRate: Int): PcmRecording {
        if (targetRate <= 0 || sampleRate <= 0 || samples.isEmpty() || sampleRate == targetRate) {
            return this
        }
        val outputSize = ((samples.size.toLong() * targetRate + sampleRate / 2) / sampleRate)
            .toInt()
            .coerceAtLeast(1)
        val step = sampleRate.toDouble() / targetRate
        val cutoff = minOf(1.0, targetRate.toDouble() / sampleRate)
        val radius = 16.0 / cutoff
        val out = ShortArray(outputSize)
        for (index in out.indices) {
            val center = index * step
            val first = floor(center - radius).toInt()
            val last = ceil(center + radius).toInt()
            var sum = 0.0
            var weight = 0.0
            for (source in first..last) {
                if (source !in samples.indices) continue
                val distance = center - source
                val angle = PI * distance * cutoff
                val sinc = if (abs(angle) < 1e-9) 1.0 else sin(angle) / angle
                val window = 0.5 + 0.5 * cos(PI * distance / radius)
                val coefficient = sinc * window
                sum += samples[source] * coefficient
                weight += coefficient
            }
            out[index] = if (weight == 0.0) {
                0
            } else {
                (sum / weight).roundToInt().coerceIn(-32_768, 32_767).toShort()
            }
        }
        return PcmRecording(out, targetRate)
    }
}
