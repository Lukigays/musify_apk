package com.music.bitchord.playback

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.ui.player.enrichLyricsWithWordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLyricsStateTest {

    @Test
    fun `findActiveLyricIndex returns minus one for unsynced or before first timestamp`() {
        val unsynced = listOf(
            LyricLine(0L, "Line one"),
            LyricLine(0L, "Line two"),
        )
        assertEquals(-1, findActiveLyricIndex(unsynced, 5_000L))

        val synced = listOf(
            LyricLine(12_000L, "Tell me you love me"),
            LyricLine(16_000L, "That's all that I need to hear"),
        )
        assertEquals(-1, findActiveLyricIndex(synced, 4_000L))
    }

    @Test
    fun `findActiveLyricIndex skips instrumental gap lines cleanly`() {
        val lines = listOf(
            LyricLine(10_000L, "Verse one"),
            LyricLine(14_000L, ""),
            LyricLine(20_000L, "Chorus"),
        )
        assertEquals(0, findActiveLyricIndex(lines, 15_000L))
        assertEquals(2, findActiveLyricIndex(lines, 20_000L))
    }

    @Test
    fun `enrichLyricsWithWordTiming populates words for line-synced lyrics and preserves explicit syllable words`() {
        val explicitWord = LyricWord(startMs = 20_000L, endMs = 20_600L, text = "Chorus")
        val lines = listOf(
            LyricLine(10_000L, "Tell me you love me"),
            LyricLine(20_000L, "Chorus", words = listOf(explicitWord)),
        )
        val enriched = enrichLyricsWithWordTiming(lines, durationMs = 30_000L)
        assertEquals(5, enriched[0].words.size)
        assertTrue(enriched[0].words.first().startMs >= 10_000L)
        assertTrue(enriched[0].words.last().endMs <= 20_000L)
        assertEquals(listOf(explicitWord), enriched[1].words)
    }
}
