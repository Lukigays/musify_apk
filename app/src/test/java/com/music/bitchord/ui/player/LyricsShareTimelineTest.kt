package com.music.bitchord.ui.player

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsShareTimelineTest {

    private val localSong = Song(
        videoId = "content://media/external/audio/media/42",
        title = "All I Need To Hear",
        artist = "The 1975",
        thumbnailUrl = null,
        durationText = "3:31",
    )

    @Test
    fun `synced lines produce exact timeline with isSynthetic false`() {
        val request = LyricsShareRequest(
            song = localSong,
            artworkUrl = null,
            lines = listOf(
                LyricsShareLine("Tell me you love me", null, startMs = 45_000L, endMs = 49_000L),
                LyricsShareLine("That's all that I need to hear", null, startMs = 49_000L, endMs = 54_000L),
            ),
            durationMs = 211_000L,
            currentPositionMs = 46_000L,
        )

        val timeline = buildShareTimeline(request)

        assertNotNull(timeline)
        timeline!!
        assertFalse(timeline.isSynthetic)
        assertEquals(listOf(45_000L to 54_000L), timeline.segments)
        assertEquals(9_000L, timeline.durationMs)
        assertEquals(2, timeline.windows.size)
        assertEquals(47_500L, timeline.trackMsAt(2_500_000L))
    }

    @Test
    fun `unsynced lines synthesize proportional teleprompter timeline anchored at playhead`() {
        val request = LyricsShareRequest(
            song = localSong,
            artworkUrl = null,
            lines = listOf(
                LyricsShareLine("Short line", null),
                LyricsShareLine("A much longer second line with more words to sing across", null),
                LyricsShareLine("Final phrase", null),
            ),
            durationMs = 211_000L,
            currentPositionMs = 60_000L,
        )

        val timeline = buildShareTimeline(request, bestPartStartMs = 30_000L)

        assertNotNull(timeline)
        timeline!!
        assertTrue(timeline.isSynthetic)
        assertEquals(1, timeline.segments.size)
        assertEquals(60_000L, timeline.segments.first().first)
        assertEquals(timeline.durationMs, timeline.segments.first().second - timeline.segments.first().first)
        assertEquals(3, timeline.windows.size)

        // Longer middle line receives more display duration than short first/third lines.
        val firstSpan = timeline.windows[0].toUs - timeline.windows[0].fromUs
        val middleSpan = timeline.windows[1].toUs - timeline.windows[1].fromUs
        assertTrue(middleSpan > firstSpan)
        assertEquals(0L, timeline.windows.first().fromUs)
        assertEquals(timeline.durationMs * 1000L, timeline.windows.last().toUs)
    }

    @Test
    fun `unsynced timeline clamps cleanly within song duration when started near end`() {
        val request = LyricsShareRequest(
            song = localSong,
            artworkUrl = null,
            lines = List(5) { idx -> LyricsShareLine("Verse line ${idx + 1}", null) },
            durationMs = 40_000L,
            currentPositionMs = 38_000L,
        )

        val timeline = buildShareTimeline(request)

        assertNotNull(timeline)
        timeline!!
        assertTrue(timeline.isSynthetic)
        val (start, end) = timeline.segments.single()
        assertTrue(start >= 0L)
        assertTrue(end <= 40_000L)
    }

    @Test
    fun `empty or gap-only lines return null timeline`() {
        val request = LyricsShareRequest(
            song = localSong,
            artworkUrl = null,
            lines = listOf(LyricsShareLine("", null, isGap = true)),
        )

        assertNull(buildShareTimeline(request))
    }
}
