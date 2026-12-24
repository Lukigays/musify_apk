package com.music.bitchord.playback.smart

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CustomMixModelsTest {

    @Test
    fun `sampleCurve interpolates endpoints and custom nodes cleanly`() {
        val nodes = listOf(
            MixCurveNode(0f, 1f),
            MixCurveNode(0.5f, 0.8f),
            MixCurveNode(1f, 0f),
        )
        assertEquals(1f, sampleCurve(nodes, 0f), 0.001f)
        assertEquals(0.8f, sampleCurve(nodes, 0.5f), 0.001f)
        assertEquals(0f, sampleCurve(nodes, 1f), 0.001f)
        val midEarly = sampleCurve(nodes, 0.25f)
        assertTrue(midEarly in 0.8f..1f)
    }

    @Test
    fun `preset templates configure distinct curves EQ and effects`() {
        val base = CustomTransitionSpec(outId = "a", inId = "b")
        val fade = withAppliedMixPreset(base, MixPreset.FADE)
        assertEquals(MixVolumeCurve.SMOOTH_CROSSFADE, fade.volumeCurve)

        val rise = withAppliedMixPreset(base, MixPreset.RISE)
        assertEquals(MixEqMode.END_BASS_SWAP, rise.eqMode)
        assertEquals(MixEffectMode.HIGH_PASS, rise.effectMode)
        assertEquals(0.78f, bassSwapFractionFor(rise.eqMode), 0.01f)

        val blend = withAppliedMixPreset(base, MixPreset.BLEND)
        assertEquals(MixEqMode.THREE_BAND_FADE, blend.eqMode)
        assertEquals(MixEffectMode.LOW_PASS, blend.effectMode)

        // Default Mix/Overlap sustains high level across the mix window instead of a narrow fade.
        assertEquals(8, base.bars)
        assertTrue(32 in CustomTransitionSpec.ALLOWED_BARS)
        assertTrue(sampleCurve(base.outNodes, 0.5f) >= 0.95f)
        assertTrue(sampleCurve(base.inNodes, 0.5f) >= 0.95f)
    }

    @Test
    fun `camelot parser and sorting group harmonically compatible tracks`() {
        val k1 = parseCamelotKey("F minor")
        val k2 = parseCamelotKey("C minor")
        val k3 = parseCamelotKey("F# major")
        assertNotNull(k1)
        assertNotNull(k2)
        assertNotNull(k3)
        assertEquals("4A", k1.code)
        assertEquals("5A", k2.code)
        assertEquals("2B", k3.code)
        assertEquals(1, camelotDistance(k1, k2))
        assertTrue(camelotDistance(k1, k3) > 1)

        val s1 = Song(videoId = "s1", title = "One", artist = "Artist", thumbnailUrl = null)
        val s2 = Song(videoId = "s2", title = "Two", artist = "Artist", thumbnailUrl = null)
        val s3 = Song(videoId = "s3", title = "Three", artist = "Artist", thumbnailUrl = null)
        val analyses = mapOf(
            "s1" to TrackAnalysis(trackId = "s1", bpm = 128.0, key = "F minor", beatConfidence = 0.9, duration = 200.0),
            "s2" to TrackAnalysis(trackId = "s2", bpm = 96.0, key = "F# major", beatConfidence = 0.5, duration = 200.0),
            "s3" to TrackAnalysis(trackId = "s3", bpm = 127.0, key = "C minor", beatConfidence = 0.7, duration = 200.0),
        )
        val camelotSorted = sortSongsByCamelot(listOf(s1, s2, s3)) { analyses[it.videoId] ?: TrackAnalysis() }
        assertEquals(listOf("s1", "s3", "s2"), camelotSorted.map { it.videoId })

        val bpmSorted = sortSongsByBpm(listOf(s1, s2, s3)) { analyses[it.videoId]?.bpm ?: 0.0 }
        assertEquals(listOf("s2", "s3", "s1"), bpmSorted.map { it.videoId })
    }

    @Test
    fun `position bounds allow full-track placement and anchor resolves blocked fallback`() {
        val anchorBlocked = resolveBaseTransitionAnchor(
            planBlocked = true,
            planTransitionStartSec = 0.0,
            outDurationSec = 240.0,
            spanSec = 10.0,
        )
        assertEquals(228.0, anchorBlocked, 0.01)

        val anchorShortBlocked = resolveBaseTransitionAnchor(
            planBlocked = true,
            planTransitionStartSec = 180.0,
            outDurationSec = 180.0,
            spanSec = 10.0,
        )
        assertEquals(168.0, anchorShortBlocked, 0.01)

        val bounds = computeMixPositionBounds(
            outDurationSec = 240.0,
            inDurationSec = 210.0,
            anchorOutStartSec = anchorBlocked,
            anchorInStartSec = 12.0,
            spanSec = 10.0,
            tempoRatio = 1.0,
        )
        assertTrue(bounds.anchorOutStartSec + bounds.minOutOffsetSec <= 0.51)
        assertTrue(bounds.anchorOutStartSec + bounds.maxOutOffsetSec >= 229.7)
        assertTrue(bounds.anchorInStartSec + bounds.minInOffsetSec <= 0.01)
        assertTrue(bounds.anchorInStartSec + bounds.maxInOffsetSec >= 199.7)

        val snapped = snapOffsetToBeat(
            anchorStartSec = 100.0,
            candidateOffsetSec = 1.38,
            beatSec = 0.5,
            minOffsetSec = -50.0,
            maxOffsetSec = 50.0,
        )
        assertEquals(1.5, snapped, 0.001)
    }
}
