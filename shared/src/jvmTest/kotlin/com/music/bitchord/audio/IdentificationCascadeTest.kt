package com.music.bitchord.audio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentificationCascadeTest {

    private val song = RecognizedSong(title = "Yellow", artist = "Coldplay")
    private val recording = PcmRecording(ShortArray(SAMPLE_RATE / 2) { 1_000 }, SAMPLE_RATE)
    private val contour = MelodyContour(listOf(2, 2, 3))

    @Test
    fun `stages run in order and first answer wins`() = runBlocking {
        val calls = mutableListOf<String>()
        val stages = mutableListOf<RecognitionStage>()
        val cascade = IdentificationCascade(
            fingerprint = { calls += "fingerprint"; Result.success(null) },
            acrCloud = { calls += "acrcloud"; Result.success(null) },
            melody = { calls += "melody"; null },
            lyrics = {
                calls += "lyrics"
                Result.success(LyricPhrase(heard = "look how they shine for you", query = "look how they shine for you"))
            },
            onStage = { stages += it },
        )

        val result = cascade.identify(recording) { contour }

        assertEquals(listOf("fingerprint", "acrcloud", "melody", "lyrics"), calls)
        assertEquals(
            listOf(
                RecognitionStage.FINGERPRINT,
                RecognitionStage.ACRCLOUD,
                RecognitionStage.MELODY,
                RecognitionStage.LYRICS,
            ),
            stages,
        )
        assertTrue(result is RecognitionResult.Match)
        assertEquals(RecognitionStage.LYRICS, (result as RecognitionResult.Match).stage)
        assertEquals("look how they shine for you", result.song.title)
    }

    @Test
    fun `fingerprint match skips acrcloud and remembers melody`() = runBlocking {
        var remembered: Pair<RecognizedSong, MelodyContour>? = null
        var acrCalled = false
        val cascade = IdentificationCascade(
            fingerprint = { Result.success(song) },
            acrCloud = { acrCalled = true; Result.success(null) },
            remember = { s, c -> remembered = s to c },
        )

        val result = cascade.identify(recording) { contour }

        assertTrue(!acrCalled)
        assertEquals(RecognitionResult.Match(song, RecognitionStage.FINGERPRINT), result)
        assertEquals(song to contour, remembered)
    }
}
