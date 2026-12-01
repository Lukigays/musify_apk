package com.music.bitchord.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ShazamFingerprintTest {

    @Test
    fun `notes with attacks produce peaks in bands`() {
        val signature = ShazamFingerprint.signature(onsetRichMixture())
        assertFalse(signature.isEmpty)
        assertTrue(signature.bands[ShazamFingerprint.Band.B250_520.ordinal].isNotEmpty())
        assertTrue(signature.bands[ShazamFingerprint.Band.B3500_5500.ordinal].isNotEmpty())
    }

    @Test
    fun `3 kHz burst lands in 1450-3500 Hz band`() {
        val samples = ShortArray(SAMPLE_RATE * 2)
        for (i in samples.indices) {
            val burst = if (i % 4_000 < 1_500) 9_000.0 else 0.0
            samples[i] = (burst * sin(2.0 * PI * 3_000.0 * i / SAMPLE_RATE)).toInt().toShort()
        }
        val signature = ShazamFingerprint.signature(samples)
        val band = signature.bands[ShazamFingerprint.Band.B1450_3500.ordinal]
        assertTrue(band.isNotEmpty())
        assertTrue(band.any { it.correctedBin in 24_000..25_200 })
    }

    @Test
    fun `silence produces empty signature`() {
        val signature = ShazamFingerprint.signature(ShortArray(SAMPLE_RATE * 5))
        assertTrue(signature.isEmpty)
        assertFalse(PcmRecording(ShortArray(SAMPLE_RATE * 5)).hasSignal())
    }

    @Test
    fun `uri encoding and decoding roundtrip preserves bands and rate`() {
        val signature = ShazamFingerprint.signature(onsetRichMixture())
        val uri = signature.toUri()
        assertTrue(uri.startsWith("data:audio/vnd.shazam.sig;base64,"))
        val decoded = ShazamFingerprint.decode(uri)
        assertEquals(signature.sampleRateHz, decoded.sampleRateHz)
        assertEquals(signature.bands.size, decoded.bands.size)
        for (index in signature.bands.indices) {
            assertEquals(signature.bands[index].size, decoded.bands[index].size)
        }
    }
}
