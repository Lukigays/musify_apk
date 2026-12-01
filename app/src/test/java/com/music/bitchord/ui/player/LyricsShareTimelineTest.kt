package com.music.bitchord.ui.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import com.music.bitchord.data.model.Song
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

    @Test
    fun `outputDurationMs and source mapping scale accurately for slowed and sped up effects`() {
        val request = LyricsShareRequest(
            song = localSong,
            artworkUrl = null,
            lines = listOf(
                LyricsShareLine("First line", null, startMs = 20_000L, endMs = 35_000L),
                LyricsShareLine("Second line", null, startMs = 35_000L, endMs = 50_000L),
            ),
            durationMs = 211_000L,
            currentPositionMs = 22_000L,
        )

        val timeline = buildShareTimeline(request)!!
        assertEquals(30_000L, timeline.durationMs)

        // Slowed + Reverb (0.85x): 30s of source audio stretches to ~35,294ms output video.
        val slowedOutMs = timeline.outputDurationMs(ShareAudioEffect.SLOWED_REVERB.speed)
        assertEquals(35_294L, slowedOutMs)
        assertEquals(15_000L, timeline.sourceMsAtOutputMs(slowedOutMs / 2L, ShareAudioEffect.SLOWED_REVERB.speed))
        val slowedMidTrackMs = timeline.trackMsAtOutputUs((slowedOutMs / 2L) * 1000L, ShareAudioEffect.SLOWED_REVERB.speed)
        assertTrue("expected ~35000ms, got $slowedMidTrackMs", kotlin.math.abs(slowedMidTrackMs - 35_000L) <= 2L)

        // Sped Up (1.20x): 30s of source audio compresses to 25,000ms output video.
        val spedOutMs = timeline.outputDurationMs(ShareAudioEffect.SPED_UP.speed)
        assertEquals(25_000L, spedOutMs)
        assertEquals(15_000L, timeline.sourceMsAtOutputMs(12_500L, ShareAudioEffect.SPED_UP.speed))
        assertEquals(35_000L, timeline.trackMsAtOutputUs(12_500_000L, ShareAudioEffect.SPED_UP.speed))
    }

    @Test
    fun `buildShareTimeline respects extended targetDurationMs up to 60s for unsynced lyrics`() {
        val request = LyricsShareRequest(
            song = localSong,
            artworkUrl = null,
            lines = List(18) { idx -> LyricsShareLine("Verse line ${idx + 1}", null) },
            durationMs = 211_000L,
            currentPositionMs = 30_000L,
        )

        val timeline45 = buildShareTimeline(request, targetDurationMs = 45_000L)!!
        assertEquals(45_000L, timeline45.durationMs)
        assertEquals(listOf(30_000L to 75_000L), timeline45.segments)

        val timeline60 = buildShareTimeline(request, targetDurationMs = 60_000L)!!
        assertEquals(60_000L, timeline60.durationMs)
        assertEquals(listOf(30_000L to 90_000L), timeline60.segments)
    }

    @Test
    fun `ShareAudioEffect presets construct expected audio processors`() {
        assertTrue(buildShareAudioProcessors(ShareAudioEffect.ORIGINAL).isEmpty())

        val slowedReverb = buildShareAudioProcessors(ShareAudioEffect.SLOWED_REVERB)
        assertEquals(2, slowedReverb.size)
        assertTrue(slowedReverb[0] is SonicAudioProcessor)
        assertTrue(slowedReverb[1] is ShareReverbAudioProcessor)

        val slowedOnly = buildShareAudioProcessors(ShareAudioEffect.SLOWED)
        assertEquals(1, slowedOnly.size)
        assertTrue(slowedOnly[0] is SonicAudioProcessor)

        val reverbOnly = buildShareAudioProcessors(ShareAudioEffect.REVERB)
        assertEquals(1, reverbOnly.size)
        assertTrue(reverbOnly[0] is ShareReverbAudioProcessor)

        val spedUp = buildShareAudioProcessors(ShareAudioEffect.SPED_UP)
        assertEquals(2, spedUp.size)
        assertTrue(spedUp[0] is SonicAudioProcessor)
        assertTrue(spedUp[1] is ShareReverbAudioProcessor)

        val nightcore = buildShareAudioProcessors(ShareAudioEffect.NIGHTCORE)
        assertEquals(1, nightcore.size)
        assertTrue(nightcore[0] is SonicAudioProcessor)
    }

    @Test
    fun `ShareReverbAudioProcessor processes PCM_16BIT stereo frames cleanly`() {
        val processor = ShareReverbAudioProcessor(initialWetMix = 0.35f)
        val configured = processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_16BIT, configured.encoding)
        assertEquals(2, configured.channelCount)
        processor.flush()

        val frames = 1024
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val sample = if (i < 64) 12_000.toShort() else 0.toShort()
            input.putShort(sample)
            input.putShort(sample)
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.getOutput()
        assertEquals(frames * 4, output.remaining())
    }
}
