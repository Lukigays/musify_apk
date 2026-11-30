package com.music.bitchord.ui.player

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickLyricsShareTest {

    private val song = Song(
        videoId = "dQw4w9WgXcQ",
        title = "The Night We Met",
        artist = "Lord Huron",
        thumbnailUrl = null,
        durationText = "3:28",
    )

    @Test
    fun `synced lyrics pick active verse near current position within char budget`() {
        val lyrics = listOf(
            LyricLine(5_000L, "I am not the only traveler"),
            LyricLine(10_000L, "Who has not repaid his debt"),
            LyricLine(16_000L, "I've been searching for a trail to follow again"),
            LyricLine(22_000L, "Take me back to the night we met"),
            LyricLine(28_000L, "And then I can tell myself"),
            LyricLine(34_000L, "What the hell I'm supposed to do"),
        )

        val request = quickLyricsShareRequest(
            song = song,
            lines = lyrics,
            subLines = null,
            artworkUrl = null,
            backdrop = null,
            durationMs = 208_000L,
            currentPositionMs = 22_500L,
        )

        assertNotNull(request)
        request!!
        assertEquals(208_000L, request.durationMs)
        assertEquals(22_500L, request.currentPositionMs)
        assertTrue(request.lines.any { it.text == "Take me back to the night we met" })
        assertTrue(request.lines.sumOf { it.text.length } <= SHARE_CARD_CHAR_BUDGET)
        assertTrue(request.lines.all { it.startMs != null && it.endMs != null })
        assertTrue(request.lines.first().timing?.isWordSynced == true)
    }

    @Test
    fun `unsynced lyrics pick proportionally around playhead`() {
        val lyrics = List(10) { idx ->
            LyricLine(timeMs = 0L, text = "Line number ${idx + 1} of the verse")
        }

        val request = quickLyricsShareRequest(
            song = song,
            lines = lyrics,
            subLines = null,
            artworkUrl = null,
            backdrop = null,
            durationMs = 200_000L,
            currentPositionMs = 120_000L,
        )

        assertNotNull(request)
        request!!
        assertEquals("Line number 7 of the verse", request.lines.first().text)
        assertTrue(request.lines.all { it.startMs == null && it.endMs == null })
    }

    @Test
    fun `returns null when lyrics contain no non-blank lines`() {
        val lyrics = listOf(LyricLine(0L, ""), LyricLine(5_000L, "   "))

        val request = quickLyricsShareRequest(
            song = song,
            lines = lyrics,
            subLines = null,
            artworkUrl = null,
            backdrop = null,
            durationMs = 120_000L,
            currentPositionMs = 10_000L,
        )

        assertNull(request)
    }
}
