package com.music.bitchord.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

class MelodyContourTest {

    @Test
    fun `a hummed arpeggio produces the steps that were hummed`() {
        val contour = MelodyContours.extract(notes(60, 64, 67, 72), SAMPLE_RATE)
        assertFalse("no pitch was tracked", contour.isEmpty)
        assertTrue("too few voiced frames: ${contour.voicedFrames}", contour.voicedFrames > 10)
        val expected = MelodyContour(listOf(4, 3, 5))
        assertTrue(
            "steps were ${contour.intervals}, not $expected",
            MelodyContours.similarity(contour, expected) >= 0.8f,
        )
    }

    @Test
    fun `the same tune an octave lower has the same steps`() {
        val high = MelodyContours.extract(notes(60, 64, 67, 72), SAMPLE_RATE)
        val low = MelodyContours.extract(notes(48, 52, 55, 60), SAMPLE_RATE)
        assertFalse(low.isEmpty)
        assertEquals(high.intervals, low.intervals)
    }

    @Test
    fun `silence produces an empty contour`() {
        val contour = MelodyContours.extract(ShortArray(SAMPLE_RATE * 2), SAMPLE_RATE)
        assertTrue(contour.isEmpty)
    }

    @Test
    fun `melody store remembers and recalls offline contours`() {
        val temp = File.createTempFile("melody-store", ".json")
        temp.delete()
        try {
            val store = MelodySignatureStore(temp)
            val song = RecognizedSong(title = "Test Song", artist = "Test Artist")
            val contour = MelodyContours.extract(notes(60, 62, 64, 67), SAMPLE_RATE)
            store.remember(song, contour)
            assertEquals(1, store.size)

            val reloaded = MelodySignatureStore(temp)
            val query = MelodyContours.extract(notes(65, 67, 69, 72), SAMPLE_RATE)
            val hits = reloaded.recall(query)
            assertEquals(listOf(song), hits)

            reloaded.clear()
            assertEquals(0, reloaded.size)
        } finally {
            temp.delete()
        }
    }

    private fun notes(vararg midiNotes: Int, noteMs: Int = 350): ShortArray {
        val perNote = SAMPLE_RATE * noteMs / 1_000
        val out = ShortArray(midiNotes.size * perNote)
        var phase = 0.0
        for ((index, midi) in midiNotes.withIndex()) {
            val hz = 440.0 * 2.0.pow((midi - 69) / 12.0)
            val start = index * perNote
            for (i in 0 until perNote) {
                phase += 2.0 * PI * hz / SAMPLE_RATE
                out[start + i] = (10_000.0 * sin(phase)).roundToInt().toShort()
            }
        }
        return out
    }
}
