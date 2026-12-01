package com.music.bitchord.ui.player

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `forVideoDuration extends synced selection to 45s and 60s around anchor`() {
        val lyrics = List(20) { idx ->
            LyricLine(
                timeMs = (idx + 1) * 4_000L,
                text = "Synced lyric line number ${idx + 1} with steady pacing",
            )
        }

        val request = quickLyricsShareRequest(
            song = song,
            lines = lyrics,
            subLines = null,
            artworkUrl = null,
            backdrop = null,
            durationMs = 95_000L,
            currentPositionMs = 17_000L,
        )

        assertNotNull(request)
        request!!
        assertTrue(request.fromQuickShare)
        assertEquals(20, request.allLines.size)

        val clip45 = request.forVideoDuration(45_000L)
        val clip45SpanMs = (clip45.lines.last().endMs!! - clip45.lines.first().startMs!!)
        assertTrue("expected >= 44s span, was $clip45SpanMs", clip45SpanMs >= 44_000L)

        val clip60 = request.forVideoDuration(60_000L)
        val clip60SpanMs = (clip60.lines.last().endMs!! - clip60.lines.first().startMs!!)
        assertTrue("expected >= 58s span, was $clip60SpanMs", clip60SpanMs >= 58_000L)
        assertTrue(clip60.lines.size > clip45.lines.size)
    }

    @Test
    fun `forVideoDuration walks backward near end of song so tail clips stay full`() {
        val lyrics = List(18) { idx ->
            LyricLine(timeMs = (idx + 1) * 4_000L, text = "Chorus phrase ${idx + 1}")
        }

        val request = quickLyricsShareRequest(
            song = song,
            lines = lyrics,
            subLines = null,
            artworkUrl = null,
            backdrop = null,
            durationMs = 80_000L,
            currentPositionMs = 69_000L,
        )!!

        val clip45 = request.forVideoDuration(45_000L)
        val spanMs = clip45.lines.last().endMs!! - clip45.lines.first().startMs!!
        assertTrue("tail clip should walk backward to reach ~45s, was $spanMs", spanMs >= 40_000L)
    }

    @Test
    fun `forVideoDuration expands unsynced line count proportionally for 45s and 60s`() {
        val lyrics = List(24) { idx ->
            LyricLine(timeMs = 0L, text = "Unsynced verse line ${idx + 1}")
        }

        val request = quickLyricsShareRequest(
            song = song,
            lines = lyrics,
            subLines = null,
            artworkUrl = null,
            backdrop = null,
            durationMs = 200_000L,
            currentPositionMs = 40_000L,
        )!!

        val clip15 = request.forVideoDuration(15_000L)
        val clip45 = request.forVideoDuration(45_000L)
        val clip60 = request.forVideoDuration(60_000L)

        assertTrue(clip45.lines.size > clip15.lines.size)
        assertTrue(clip60.lines.size > clip45.lines.size)
    }

    @Test
    fun `video pick budget extends beyond image card budget`() {
        assertEquals(250, SHARE_CARD_CHAR_BUDGET)
        assertTrue(SHARE_VIDEO_CHAR_BUDGET >= 900)
        assertFalse(fitsOnCard(240, "twenty more characters"))
        assertTrue(fitsInShareVideo(240, "twenty more characters"))
    }
}
