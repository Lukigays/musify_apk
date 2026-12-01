package com.music.bitchord.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LiveLevelMeterTest {

    @Test
    fun `quiet capture draws well above floor`() {
        val level = levelOfRms(0.02)
        assertTrue("quiet capture scored $level", level > 0.45f && level < 0.75f)
    }

    @Test
    fun `close voice saturates cleanly at 1`() {
        assertEquals(1f, levelOfRms(0.2), 0.0001f)
        assertEquals(1f, levelOfRms(1.0), 0.0001f)
    }

    @Test
    fun `silence stays at zero`() {
        assertEquals(0f, levelOfRms(0.0), 0f)
        assertEquals(0f, levelOfRms(0.0004), 0f)
    }

    @Test
    fun `meter smooths and resets`() {
        val meter = LiveLevelMeter()
        val samples = ShortArray(SAMPLE_RATE / 10) { index ->
            (0.02 * 32_767.0 * sin(2.0 * PI * 220.0 * index / SAMPLE_RATE)).toInt().toShort()
        }
        val amp = amplitudeOf(samples)
        assertTrue(amp > 0.4f)
        assertTrue(meter.accept(amp) > 0f)
        meter.reset()
        assertEquals(0f, meter.value, 0f)
    }
}
