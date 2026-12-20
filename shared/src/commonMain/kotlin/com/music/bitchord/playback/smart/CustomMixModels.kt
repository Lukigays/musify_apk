package com.music.bitchord.playback.smart

import com.music.bitchord.data.model.Song
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToLong

/** High-level quick transition style presets modeled after DJ / Spotify Mix workflows. */
@Serializable
enum class MixPreset {
    AUTO,
    FADE,
    RISE,
    BLEND,
}

/** Volume curve envelope shapes for outgoing & incoming decks. */
@Serializable
enum class MixVolumeCurve {
    OVERLAP,
    SMOOTH_CROSSFADE,
    CUSTOM,
}

/** Bass-handover & EQ transition shapes during the overlap window. */
@Serializable
enum class MixEqMode {
    CENTRE_BASS_SWAP,
    END_BASS_SWAP,
    START_BASS_SWAP,
    THREE_BAND_FADE,
    QUICK_BASS_CUT,
    LONG_BASS_CUT,
    NONE,
}

/** Filter / effect sweeps applied across the transition. */
@Serializable
enum class MixEffectMode {
    NONE,
    LOW_PASS,
    HIGH_PASS,
    ECHO_OUT,
}

/** Playlist track ordering modes for DJ mixing. */
@Serializable
enum class PlaylistMixSort {
    DEFAULT,
    BPM,
    CAMELOT,
}

/**
 * Interactive control point along a deck's fader envelope inside the transition box.
 * [x] is normalized progression `0f..1f`; [y] is normalized gain `0f..1f`.
 */
@Serializable
data class MixCurveNode(
    val x: Float,
    val y: Float,
)

/**
 * User-customized Automix transition specification for a `(outId -> inId)` track pair.
 * Saved edits override the automatic planner's length, cue offsets, gain curves,
 * EQ bass-swap timing, and filter effects during both live playback and transition preview.
 */
@Serializable
data class CustomTransitionSpec(
    val outId: String,
    val inId: String,
    val bars: Int = 4,
    val outStartOffsetSec: Double = 0.0,
    val inCueOffsetSec: Double = 0.0,
    val preset: MixPreset = MixPreset.AUTO,
    val volumeCurve: MixVolumeCurve = MixVolumeCurve.OVERLAP,
    val eqMode: MixEqMode = MixEqMode.CENTRE_BASS_SWAP,
    val effectMode: MixEffectMode = MixEffectMode.NONE,
    val outNodes: List<MixCurveNode> = defaultOutNodes(preset, volumeCurve),
    val inNodes: List<MixCurveNode> = defaultInNodes(preset, volumeCurve),
    val updatedAtMs: Long = 0L,
) {
    fun pairKey(): String = pairKey(outId, inId)

    companion object {
        val ALLOWED_BARS = listOf(2, 4, 8, 16)

        fun pairKey(outId: String, inId: String): String = "$outId->$inId"
    }
}

/** Playlist-level Mix toggle, sorting preference, and per-pair custom transitions. */
@Serializable
data class CustomMixState(
    val transitions: Map<String, CustomTransitionSpec> = emptyMap(),
    val playlistMixEnabled: Map<String, Boolean> = emptyMap(),
    val playlistSort: Map<String, PlaylistMixSort> = emptyMap(),
)

fun defaultOutNodes(
    preset: MixPreset = MixPreset.AUTO,
    volumeCurve: MixVolumeCurve = MixVolumeCurve.OVERLAP,
): List<MixCurveNode> = when {
    volumeCurve == MixVolumeCurve.SMOOTH_CROSSFADE || preset == MixPreset.FADE -> listOf(
        MixCurveNode(0.0f, 1.0f),
        MixCurveNode(0.35f, 0.72f),
        MixCurveNode(0.70f, 0.28f),
        MixCurveNode(1.0f, 0.0f),
    )
    preset == MixPreset.RISE -> listOf(
        MixCurveNode(0.0f, 1.0f),
        MixCurveNode(0.45f, 0.96f),
        MixCurveNode(0.80f, 0.48f),
        MixCurveNode(1.0f, 0.0f),
    )
    preset == MixPreset.BLEND -> listOf(
        MixCurveNode(0.0f, 1.0f),
        MixCurveNode(0.35f, 0.94f),
        MixCurveNode(0.68f, 0.76f),
        MixCurveNode(1.0f, 0.0f),
    )
    else -> listOf(
        MixCurveNode(0.0f, 1.0f),
        MixCurveNode(0.35f, 0.92f),
        MixCurveNode(0.72f, 0.56f),
        MixCurveNode(1.0f, 0.0f),
    )
}

fun defaultInNodes(
    preset: MixPreset = MixPreset.AUTO,
    volumeCurve: MixVolumeCurve = MixVolumeCurve.OVERLAP,
): List<MixCurveNode> = when {
    volumeCurve == MixVolumeCurve.SMOOTH_CROSSFADE || preset == MixPreset.FADE -> listOf(
        MixCurveNode(0.0f, 0.0f),
        MixCurveNode(0.30f, 0.28f),
        MixCurveNode(0.65f, 0.72f),
        MixCurveNode(1.0f, 1.0f),
    )
    preset == MixPreset.RISE -> listOf(
        MixCurveNode(0.0f, 0.0f),
        MixCurveNode(0.22f, 0.62f),
        MixCurveNode(0.55f, 0.94f),
        MixCurveNode(1.0f, 1.0f),
    )
    preset == MixPreset.BLEND -> listOf(
        MixCurveNode(0.0f, 0.0f),
        MixCurveNode(0.32f, 0.78f),
        MixCurveNode(0.65f, 0.95f),
        MixCurveNode(1.0f, 1.0f),
    )
    else -> listOf(
        MixCurveNode(0.0f, 0.0f),
        MixCurveNode(0.28f, 0.56f),
        MixCurveNode(0.65f, 0.92f),
        MixCurveNode(1.0f, 1.0f),
    )
}

fun withAppliedMixPreset(spec: CustomTransitionSpec, preset: MixPreset): CustomTransitionSpec {
    val (curve, eq, effect) = when (preset) {
        MixPreset.AUTO -> Triple(MixVolumeCurve.OVERLAP, MixEqMode.CENTRE_BASS_SWAP, MixEffectMode.NONE)
        MixPreset.FADE -> Triple(MixVolumeCurve.SMOOTH_CROSSFADE, MixEqMode.CENTRE_BASS_SWAP, MixEffectMode.NONE)
        MixPreset.RISE -> Triple(MixVolumeCurve.OVERLAP, MixEqMode.END_BASS_SWAP, MixEffectMode.HIGH_PASS)
        MixPreset.BLEND -> Triple(MixVolumeCurve.OVERLAP, MixEqMode.THREE_BAND_FADE, MixEffectMode.LOW_PASS)
    }
    return spec.copy(
        preset = preset,
        volumeCurve = curve,
        eqMode = eq,
        effectMode = effect,
        outNodes = defaultOutNodes(preset, curve),
        inNodes = defaultInNodes(preset, curve),
    )
}

fun withAppliedVolumeCurve(spec: CustomTransitionSpec, curve: MixVolumeCurve): CustomTransitionSpec {
    if (curve == MixVolumeCurve.CUSTOM) {
        return spec.copy(volumeCurve = MixVolumeCurve.CUSTOM)
    }
    return spec.copy(
        volumeCurve = curve,
        outNodes = defaultOutNodes(spec.preset, curve),
        inNodes = defaultInNodes(spec.preset, curve),
    )
}

/** Evaluates [nodes] at normalized blend progress [progress] in `0f..1f` using cosine interpolation. */
fun sampleCurve(nodes: List<MixCurveNode>, progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    if (nodes.isEmpty()) return p
    val sorted = if (nodes.zipWithNext().all { (a, b) -> a.x <= b.x }) {
        nodes
    } else {
        nodes.sortedBy { it.x }
    }
    if (p <= sorted.first().x) return sorted.first().y.coerceIn(0f, 1f)
    if (p >= sorted.last().x) return sorted.last().y.coerceIn(0f, 1f)
    for (i in 0 until sorted.lastIndex) {
        val a = sorted[i]
        val b = sorted[i + 1]
        if (p <= b.x) {
            val span = (b.x - a.x).coerceAtLeast(1e-4f)
            val t = ((p - a.x) / span).coerceIn(0f, 1f)
            val smooth = (0.5 - 0.5 * cos(t.toDouble() * PI)).toFloat()
            return (a.y + (b.y - a.y) * smooth).coerceIn(0f, 1f)
        }
    }
    return sorted.last().y.coerceIn(0f, 1f)
}

fun sampleCurveArray(nodes: List<MixCurveNode>, samples: Int = 64): FloatArray {
    val count = samples.coerceAtLeast(2)
    return FloatArray(count) { i ->
        sampleCurve(nodes, i.toFloat() / (count - 1).toFloat())
    }
}

fun bassSwapFractionFor(eqMode: MixEqMode): Float = when (eqMode) {
    MixEqMode.CENTRE_BASS_SWAP -> 0.50f
    MixEqMode.START_BASS_SWAP -> 0.20f
    MixEqMode.END_BASS_SWAP -> 0.78f
    MixEqMode.THREE_BAND_FADE -> 0.50f
    MixEqMode.QUICK_BASS_CUT -> 0.50f
    MixEqMode.LONG_BASS_CUT -> 0.50f
    MixEqMode.NONE -> -1f
}

/** Parsed DJ Camelot key wheel position. */
data class CamelotKey(
    val number: Int,
    val isMinor: Boolean,
) {
    val code: String get() = "$number${if (isMinor) "A" else "B"}"
}

private val CAMELOT_PITCH_CLASSES = mapOf(
    "C" to 0, "C♯" to 1, "D♭" to 1, "D" to 2, "D♯" to 3, "E♭" to 3, "E" to 4, "F" to 5,
    "F♯" to 6, "G♭" to 6, "G" to 7, "G♯" to 8, "A♭" to 8, "A" to 9, "A♯" to 10, "B♭" to 10, "B" to 11,
)
private val MAJOR_CAMELOT = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)
private val MINOR_CAMELOT = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)

fun parseCamelotKey(key: String): CamelotKey? {
    val parts = key.trim().replace('#', '♯').replace('b', '♭').split(' ')
    if (parts.size != 2) return null
    val normalizedNote = parts[0].let { token ->
        if (token.isEmpty()) token else token[0].uppercaseChar() + token.drop(1)
    }
    val pitch = CAMELOT_PITCH_CLASSES[normalizedNote] ?: return null
    val minor = when (parts[1].lowercase()) {
        "minor" -> true
        "major" -> false
        else -> return null
    }
    val num = if (minor) MINOR_CAMELOT[pitch] else MAJOR_CAMELOT[pitch]
    return CamelotKey(num, minor)
}

/** Steps apart on the Camelot wheel (`0` = identical, `1` = harmonic +/-1 or relative major/minor). */
fun camelotDistance(a: CamelotKey, b: CamelotKey): Int {
    if (a == b) return 0
    val rawDiff = abs(a.number - b.number)
    val wheelDist = min(rawDiff, 12 - rawDiff)
    val ringPenalty = if (a.isMinor == b.isMinor) 0 else 1
    return wheelDist + ringPenalty
}

/** Smallest BPM gap considering direct, double-time, and half-time matches. */
fun effectiveBpmGap(bpmA: Double, bpmB: Double): Double {
    if (bpmA <= 0.0 || bpmB <= 0.0) return 999.0
    return minOf(
        abs(bpmA - bpmB),
        abs(bpmA - bpmB * 2.0),
        abs(bpmA - bpmB * 0.5),
    )
}

fun sortSongsByBpm(songs: List<Song>, bpmLookup: (Song) -> Double): List<Song> {
    if (songs.size <= 1) return songs
    val indexed = songs.withIndex().toList()
    val withBpm = indexed.filter { bpmLookup(it.value) > 0.0 }
        .sortedWith(compareBy<IndexedValue<Song>> { bpmLookup(it.value) }.thenBy { it.index })
    val withoutBpm = indexed.filter { bpmLookup(it.value) <= 0.0 }
    return (withBpm + withoutBpm).map { it.value }
}

/**
 * Greedily sequences analysed tracks into a smooth harmonic & tempo DJ flow
 * by minimizing Camelot wheel distance + effective BPM gap between consecutive songs.
 */
fun sortSongsByCamelot(songs: List<Song>, analysisLookup: (Song) -> TrackAnalysis): List<Song> {
    if (songs.size <= 1) return songs
    data class Entry(val song: Song, val analysis: TrackAnalysis, val key: CamelotKey?)
    val entries = songs.map { s ->
        val a = analysisLookup(s)
        Entry(s, a, parseCamelotKey(a.key))
    }
    val measured = entries.filter { it.key != null || (it.analysis.isUsable && it.analysis.bpm > 0.0) }.toMutableList()
    val unmeasured = entries.filterNot { it.key != null || (it.analysis.isUsable && it.analysis.bpm > 0.0) }
    if (measured.size <= 1) return songs

    // Start on the track with the highest confidence / lowest Camelot wheel index for deterministic sets.
    val first = measured.maxByOrNull { it.analysis.beatConfidence } ?: measured.first()
    measured.remove(first)
    val ordered = mutableListOf(first)

    while (measured.isNotEmpty()) {
        val current = ordered.last()
        val best = measured.minBy { candidate ->
            val keyScore = if (current.key != null && candidate.key != null) {
                camelotDistance(current.key, candidate.key) * 14.0
            } else {
                24.0
            }
            val bpmScore = if (current.analysis.bpm > 0.0 && candidate.analysis.bpm > 0.0) {
                effectiveBpmGap(current.analysis.bpm, candidate.analysis.bpm)
            } else {
                12.0
            }
            keyScore + bpmScore
        }
        measured.remove(best)
        ordered.add(best)
    }
    return (ordered + unmeasured).map { it.song }
}

/**
 * Full-track offset bounds for manual AutoMix position editing so users can drag outgoing/incoming
 * decks freely across the whole song (not just +/-18s around the auto anchor).
 */
data class MixPositionBounds(
    val anchorOutStartSec: Double,
    val anchorInStartSec: Double,
    val spanSec: Double,
    val maxOutStartSec: Double,
    val maxInStartSec: Double,
    val minOutOffsetSec: Double,
    val maxOutOffsetSec: Double,
    val minInOffsetSec: Double,
    val maxInOffsetSec: Double,
)

/**
 * Normalizes the automatic anchor when [TransitionPlanner] fell back to `0.0` or `outDurationSec`
 * due to speech/live/short-track guards so manual positioning starts at a sane near-end cue.
 */
fun resolveBaseTransitionAnchor(
    planBlocked: Boolean,
    planTransitionStartSec: Double,
    outDurationSec: Double,
    spanSec: Double,
): Double {
    val safeOutDur = outDurationSec.coerceAtLeast(4.0)
    val safeSpan = spanSec.coerceIn(2.0, (safeOutDur * 0.45).coerceAtLeast(2.0))
    val maxStart = (safeOutDur - safeSpan - 0.2).coerceAtLeast(0.5)
    return if (!planBlocked && planTransitionStartSec in 0.5..maxStart) {
        planTransitionStartSec
    } else {
        (safeOutDur - safeSpan - 2.0).coerceIn(0.5.coerceAtMost(maxStart), maxStart)
    }
}

/**
 * Computes offset limits allowing outgoing blend start across `0.5 .. (outDurationSec - spanSec - 0.2)`
 * and incoming cue across `0.0 .. (inDurationSec - spanSec * tempoRatio - 0.2)`.
 */
fun computeMixPositionBounds(
    outDurationSec: Double,
    inDurationSec: Double,
    anchorOutStartSec: Double,
    anchorInStartSec: Double,
    spanSec: Double,
    tempoRatio: Double = 1.0,
): MixPositionBounds {
    val safeOutDur = outDurationSec.coerceAtLeast(4.0)
    val safeInDur = inDurationSec.coerceAtLeast(4.0)
    val safeRatio = tempoRatio.takeIf { it > 0.5 } ?: 1.0
    val safeSpan = spanSec.coerceIn(1.5, (safeOutDur - 0.7).coerceAtLeast(1.5))
    val minOutStart = 0.5.coerceAtMost((safeOutDur - safeSpan - 0.2).coerceAtLeast(0.5))
    val maxOutStart = (safeOutDur - safeSpan - 0.2).coerceAtLeast(minOutStart)
    val clampedAnchorOut = anchorOutStartSec.coerceIn(minOutStart, maxOutStart)
    val inSpan = (safeSpan * safeRatio).coerceAtMost((safeInDur - 0.2).coerceAtLeast(1.0))
    val maxInStart = (safeInDur - inSpan - 0.2).coerceAtLeast(0.0)
    val clampedAnchorIn = anchorInStartSec.coerceIn(0.0, maxInStart)
    return MixPositionBounds(
        anchorOutStartSec = clampedAnchorOut,
        anchorInStartSec = clampedAnchorIn,
        spanSec = safeSpan,
        maxOutStartSec = maxOutStart,
        maxInStartSec = maxInStart,
        minOutOffsetSec = minOutStart - clampedAnchorOut,
        maxOutOffsetSec = maxOutStart - clampedAnchorOut,
        minInOffsetSec = -clampedAnchorIn,
        maxInOffsetSec = maxInStart - clampedAnchorIn,
    )
}

/** Snaps a candidate offset onto the nearest musical beat relative to [anchorStartSec], clamped to `[minOffset..maxOffset]`. */
fun snapOffsetToBeat(
    anchorStartSec: Double,
    candidateOffsetSec: Double,
    beatSec: Double,
    minOffsetSec: Double,
    maxOffsetSec: Double,
): Double {
    val clamped = candidateOffsetSec.coerceIn(minOffsetSec, maxOffsetSec)
    if (beatSec <= 0.05) return clamped
    val absolute = anchorStartSec + clamped
    val snapped = ((absolute / beatSec).roundToLong()) * beatSec
    return (snapped - anchorStartSec).coerceIn(minOffsetSec, maxOffsetSec)
}

