package com.music.bitchord.audio

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Key- and octave-invariant representation of a hummed, whistled, or sung
 * melody as semitone steps between sustained voiced notes.
 */
data class MelodyContour(
    val intervals: List<Int>,
    val voicedFrames: Int = intervals.size,
) {
    val isEmpty: Boolean get() = intervals.isEmpty()

    companion object {
        val EMPTY = MelodyContour(emptyList(), 0)
    }
}

/**
 * Pure-Kotlin YIN pitch tracker + Dynamic Time Warping contour comparator.
 */
object MelodyContours {

    const val MIN_HZ: Double = 60.0
    const val MAX_HZ: Double = 1_000.0
    const val FRAME_MS: Int = 64
    const val HOP_MS: Int = 32
    const val YIN_THRESHOLD: Double = 0.16
    const val SILENCE_RMS: Double = 0.004
    const val MAX_INTERVALS: Int = 256
    const val STABLE_FRAMES: Int = 2
    const val MATCH_THRESHOLD: Float = 0.72f

    fun extract(samples: ShortArray, sampleRate: Int): MelodyContour {
        if (samples.isEmpty() || sampleRate <= 0) return MelodyContour.EMPTY
        val frame = (sampleRate.toLong() * FRAME_MS / 1_000L).toInt().coerceAtLeast(64)
        val hop = (sampleRate.toLong() * HOP_MS / 1_000L).toInt().coerceAtLeast(1)
        val minLag = (sampleRate / MAX_HZ).toInt().coerceAtLeast(2)
        val maxLag = (sampleRate / MIN_HZ).toInt().coerceAtMost(frame - 2)
        if (maxLag <= minLag || samples.size < frame) return MelodyContour.EMPTY

        val frames = ArrayList<Double>()
        var start = 0
        while (start + frame <= samples.size) {
            val hz = pitchAt(samples, start, frame, sampleRate, minLag, maxLag)
            if (hz > 0.0) frames.add(midiOf(hz))
            start += hop
        }
        val pitches = sustained(frames)
        if (pitches.size < 3) return MelodyContour(emptyList(), frames.size)

        val median = pitches.sorted()[pitches.size / 2]
        val intervals = ArrayList<Int>(MAX_INTERVALS)
        var previous: Int? = null
        for (pitch in pitches) {
            val relative = (pitch - median).roundToInt()
            if (relative == previous) continue
            if (previous != null) {
                val step = (relative - previous).coerceIn(-12, 12)
                if (abs(step) != 12) intervals.add(step)
            }
            previous = relative
            if (intervals.size >= MAX_INTERVALS) break
        }
        return MelodyContour(intervals.toList(), frames.size)
    }

    private fun sustained(frames: List<Double>): List<Double> {
        if (frames.isEmpty()) return frames
        val kept = ArrayList<Double>(frames.size)
        var index = 0
        while (index < frames.size) {
            val note = frames[index].roundToInt()
            var run = 1
            while (index + run < frames.size && frames[index + run].roundToInt() == note) run++
            if (run >= STABLE_FRAMES) for (offset in 0 until run) kept.add(frames[index + offset])
            index += run
        }
        return kept
    }

    fun similarity(first: MelodyContour, second: MelodyContour): Float {
        val a = first.intervals
        val b = second.intervals
        if (a.isEmpty() || b.isEmpty()) return 0f
        val rows = a.size + 1
        val columns = b.size + 1
        var previous = FloatArray(columns) { Float.MAX_VALUE }
        var current = FloatArray(columns)
        previous[0] = 0f
        for (i in 1 until rows) {
            current[0] = Float.MAX_VALUE
            for (j in 1 until columns) {
                val cost = abs(a[i - 1] - b[j - 1]).coerceAtMost(12) / 12f
                val best = minOf(previous[j], previous[j - 1], current[j - 1])
                current[j] = if (best == Float.MAX_VALUE) Float.MAX_VALUE else cost + best
            }
            val swap = previous
            previous = current
            current = swap
        }
        val distance = previous[columns - 1]
        if (!distance.isFinite()) return 0f
        val score = 1f - distance / maxOf(a.size, b.size).toFloat()
        val lengthShare = minOf(a.size, b.size).toFloat() / maxOf(a.size, b.size).toFloat()
        return (score * (0.8f + 0.2f * lengthShare)).coerceIn(0f, 1f)
    }

    fun matches(
        first: MelodyContour,
        second: MelodyContour,
        threshold: Float = MATCH_THRESHOLD,
    ): Boolean = similarity(first, second) >= threshold

    private fun pitchAt(
        samples: ShortArray,
        offset: Int,
        frame: Int,
        sampleRate: Int,
        minLag: Int,
        maxLag: Int,
    ): Double {
        var energy = 0.0
        for (index in 0 until frame) {
            val value = samples[offset + index] / 32_768.0
            energy += value * value
        }
        if (sqrt(energy / frame) < SILENCE_RMS) return 0.0

        val difference = DoubleArray(maxLag + 1)
        var running = 0.0
        for (lag in 1..maxLag) {
            var sum = 0.0
            val limit = frame - lag
            var index = 0
            while (index < limit) {
                val delta = (samples[offset + index] - samples[offset + index + lag]).toDouble()
                sum += delta * delta
                index++
            }
            running += sum
            difference[lag] = if (running <= 0.0) 1.0 else sum * lag / running
        }

        var lag = minLag
        var chosen = -1
        while (lag <= maxLag) {
            if (difference[lag] < YIN_THRESHOLD) {
                while (lag + 1 <= maxLag && difference[lag + 1] < difference[lag]) lag++
                chosen = lag
                break
            }
            lag++
        }
        if (chosen < 0) {
            var lowest = 1.0
            var at = -1
            for (candidate in minLag..maxLag) {
                if (difference[candidate] < lowest) {
                    lowest = difference[candidate]
                    at = candidate
                }
            }
            if (at < 0 || lowest > 0.3) return 0.0
            chosen = at
        }

        val left = difference[(chosen - 1).coerceAtLeast(0)]
        val middle = difference[chosen]
        val right = difference[(chosen + 1).coerceAtMost(maxLag)]
        val denominator = left - 2.0 * middle + right
        val shift = if (abs(denominator) < 1e-12) 0.0 else (0.5 * (left - right) / denominator).coerceIn(-0.5, 0.5)
        val period = chosen + shift
        if (period <= 0.0) return 0.0
        val hz = sampleRate / period
        return if (hz < MIN_HZ || hz > MAX_HZ) 0.0 else hz
    }

    private fun midiOf(hz: Double): Double = 69.0 + 12.0 * log2(hz / 440.0)
}
