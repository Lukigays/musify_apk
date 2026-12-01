package com.music.bitchord.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class AudioRateMappingTest {

    @Test
    fun `resampling 48 kHz to 16 kHz preserves one second duration`() {
        val source = PcmRecording(ShortArray(48_000) { index ->
            (12_000.0 * sin(2.0 * PI * 1_000.0 * index / 48_000.0)).toInt().toShort()
        }, sampleRate = 48_000)

        val target = source.resampledTo(SAMPLE_RATE)

        assertEquals(SAMPLE_RATE, target.sampleRate)
        assertEquals(16_000, target.samples.size)
        assertEquals(1_000L, target.durationMs)
    }

    @Test
    fun `48 kHz fingerprint maps 3 kHz burst to 3 kHz band`() {
        val samples = ShortArray(48_000 * 2) { index ->
            val burst = if (index % 4_000 < 1_500) 9_000.0 else 0.0
            (burst * sin(2.0 * PI * 3_000.0 * index / 48_000.0)).toInt().toShort()
        }

        val signature = ShazamFingerprint.signature(samples, sampleRateHz = 48_000)
        val band = signature.bands[ShazamFingerprint.Band.B1450_3500.ordinal]

        assertTrue(band.isNotEmpty())
        assertTrue(band.any { it.correctedBin in 7_900..8_500 })
    }

    @Test
    fun `resampling 48 kHz attenuates 12 kHz alias above new nyquist`() {
        val tone12k = ShortArray(48_000) { index ->
            (9_000.0 * sin(2.0 * PI * 12_000.0 * index / 48_000.0)).toInt().toShort()
        }
        val resampled = PcmRecording(tone12k, 48_000).resampledTo(SAMPLE_RATE)
        val rms = sqrt(resampled.samples.sumOf { (it / 32_768.0) * (it / 32_768.0) } / resampled.samples.size)
        assertTrue("aliased 12 kHz signal RMS was $rms", rms < 0.01)
    }
}
