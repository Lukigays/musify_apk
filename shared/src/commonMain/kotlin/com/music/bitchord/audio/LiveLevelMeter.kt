package com.music.bitchord.audio

/**
 * Smooths live microphone levels (0..1 on the dBFS meter scale) so both quiet
 * humming and loud speaker playback drive a responsive, jitter-free waveform.
 */
class LiveLevelMeter(
    private val attack: Float = 0.6f,
    private val release: Float = 0.14f,
    private val sensitivity: Float = 1.5f,
    private val peakDecay: Float = 0.96f,
    private val noiseFloor: Float = 0.05f,
) {
    var value: Float = 0f
        private set

    private var peak: Float = noiseFloor

    fun accept(level: Float): Float {
        val reading = level.coerceIn(0f, 1f)
        peak = maxOf(reading, maxOf(peak * peakDecay, noiseFloor))
        val target = (reading / peak * sensitivity).coerceIn(0f, 1f)
        val share = if (target > value) attack else release
        value += (target - value) * share
        return value
    }

    fun reset() {
        value = 0f
        peak = noiseFloor
    }
}
