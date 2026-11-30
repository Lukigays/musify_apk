package com.music.bitchord.ui.player

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.MixDeck
import com.music.bitchord.data.settings.MixTransitionView
import com.music.bitchord.download.Downloads
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.smart.AnalysisStore
import com.music.bitchord.playback.smart.CrossfadeMode
import com.music.bitchord.playback.smart.CustomMixStore
import com.music.bitchord.playback.smart.CustomTransitionSpec
import com.music.bitchord.playback.smart.LocalAudioSource
import com.music.bitchord.playback.smart.MixWaveform
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TransitionTrackInfo
import com.music.bitchord.playback.smart.bassSwapFractionFor
import com.music.bitchord.playback.smart.defaultInNodes
import com.music.bitchord.playback.smart.defaultOutNodes
import com.music.bitchord.playback.smart.planTransition
import com.music.bitchord.playback.smart.sampleCurveArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Loads analyses and 3-band waveforms for any `(outSong, inSong)` pair from a playlist
 * and opens the shared Spotify-Mix-style [MixViewOverlay] editor even when those tracks
 * are not currently playing in the active queue.
 */
object PairMixEditorOpener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var openJob: Job? = null

    fun loadPlaylistAnalyses(context: Context, songs: List<Song>): Map<String, TrackAnalysis> {
        val store = AnalysisStore { context.applicationContext.filesDir }
        return buildMap {
            for (song in songs) {
                val id = song.videoId
                if (id.isNotBlank() && !containsKey(id)) {
                    store.load(id)?.let { put(id, it) }
                }
            }
        }
    }

    fun openPair(context: Context, outSong: Song, inSong: Song) {
        val appContext = context.applicationContext
        openJob?.cancel()
        openJob = scope.launch {
            val store = AnalysisStore { appContext.filesDir }
            val (outAnalysis, inAnalysis) = withContext(Dispatchers.IO) {
                val a = store.load(outSong.videoId) ?: TrackAnalysis(trackId = outSong.videoId)
                val b = store.load(inSong.videoId) ?: TrackAnalysis(trackId = inSong.videoId)
                a to b
            }

            val outDurMs = outSong.durationMillis().takeIf { it > 0L }
                ?: (outAnalysis.duration * 1000.0).toLong().takeIf { it > 0L }
                ?: 180_000L
            val inDurMs = inSong.durationMillis().takeIf { it > 0L }
                ?: (inAnalysis.duration * 1000.0).toLong().takeIf { it > 0L }
                ?: 180_000L
            val outDurSec = outDurMs / 1000.0
            val inDurSec = inDurMs / 1000.0

            val basePlan = planTransition(
                analysis = outAnalysis,
                nextAnalysis = inAnalysis,
                currentTrack = TransitionTrackInfo(outSong.videoId, outDurMs, outSong.title, outSong.artist),
                nextTrack = TransitionTrackInfo(inSong.videoId, inDurMs, inSong.title, inSong.artist),
                currentTime = 0.0,
                duration = outDurSec,
                fadeSeconds = 8.0,
                mode = CrossfadeMode.SMART,
                advanced = true,
            )

            val saved = CustomMixStore.getTransition(outSong.videoId, inSong.videoId)
            val beatSec = basePlan.beatSeconds.takeIf { it > 0.0 }
                ?: if (outAnalysis.isUsable && outAnalysis.bpm > 0.0) 60.0 / outAnalysis.bpm else 0.5
            val bars = saved?.bars ?: ((basePlan.fadeSeconds / (beatSec * 4.0)).roundToInt().coerceIn(2, 16))
            val span = ((saved?.bars ?: bars) * 4 * beatSec).coerceIn(2.0, (outDurSec * 0.45).coerceAtLeast(3.0))
            val defaultOutStart = if (basePlan.transitionStart > 0.5) basePlan.transitionStart else (outDurSec - span - 2.0).coerceAtLeast(1.0)
            val outStart = (defaultOutStart + (saved?.outStartOffsetSec ?: 0.0))
                .coerceIn(1.0, (outDurSec - span - 0.3).coerceAtLeast(1.0))
            val outEnd = (outStart + span).coerceAtMost(outDurSec - 0.15)
            val ratio = basePlan.incomingPlaybackRate / basePlan.outgoingPlaybackRate.coerceAtLeast(0.01)
            val inStart = (basePlan.incomingCueTime + (saved?.inCueOffsetSec ?: 0.0))
                .coerceIn(0.0, (inDurSec - 2.0).coerceAtLeast(0.0))
            val inEnd = inStart + (outEnd - outStart) * ratio

            val contextSec = (outEnd - outStart) * 0.24
            val outFrom = (outStart - contextSec).coerceAtLeast(0.0)
            val outTo = outEnd + contextSec
            val inFrom = (inStart - contextSec * ratio).coerceAtLeast(0.0)
            val inTo = inEnd + contextSec * ratio

            val outNodes = saved?.outNodes ?: defaultOutNodes()
            val inNodes = saved?.inNodes ?: defaultInNodes()
            val fadeOut = sampleCurveArray(outNodes, 64)
            val fadeIn = sampleCurveArray(inNodes, 64)

            val beatMarks = if (beatSec > 0.0) {
                val anchor = outAnalysis.downbeats.lastOrNull { it <= outStart } ?: outStart
                val first = anchor + ceil((outStart - anchor) / beatSec) * beatSec
                val s = (outEnd - outStart).coerceAtLeast(0.1)
                generateSequence(first) { it + beatSec }
                    .takeWhile { it <= outEnd + 1e-6 }
                    .map { ((it - outStart) / s).toFloat() }
                    .toList()
                    .toFloatArray()
            } else {
                FloatArray(0)
            }

            val initial = MixTransitionView(
                outgoing = MixDeck(
                    title = outSong.title,
                    artist = outSong.artist,
                    artworkUrl = outSong.thumbnailUrl,
                    bpm = if (outAnalysis.isUsable) outAnalysis.bpm else 0.0,
                    key = if (outAnalysis.isUsable) outAnalysis.key else "",
                    durationMs = outDurMs,
                    waveStart = outFrom,
                    waveEnd = outTo,
                    decoding = true,
                    videoId = outSong.videoId,
                ),
                incoming = MixDeck(
                    title = inSong.title,
                    artist = inSong.artist,
                    artworkUrl = inSong.thumbnailUrl,
                    bpm = if (inAnalysis.isUsable) inAnalysis.bpm else 0.0,
                    key = if (inAnalysis.isUsable) inAnalysis.key else "",
                    durationMs = inDurMs,
                    waveStart = inFrom,
                    waveEnd = inTo,
                    decoding = true,
                    videoId = inSong.videoId,
                ),
                outStart = outStart,
                outEnd = outEnd,
                inStart = inStart,
                inEnd = inEnd,
                beats = ((outEnd - outStart) / beatSec).roundToInt(),
                beatMarks = beatMarks,
                fadeOut = fadeOut,
                fadeIn = fadeIn,
                bassSwapAt = saved?.let { bassSwapFractionFor(it.eqMode) } ?: 0.5f,
                beatSeconds = beatSec,
                customSpec = saved ?: CustomTransitionSpec(
                    outId = outSong.videoId,
                    inId = inSong.videoId,
                    bars = bars.coerceIn(2, 16),
                ),
                tempoRatio = ratio,
            )

            MixViewRequest.openCustom(initial)

            val (outWave, inWave) = withContext(Dispatchers.IO) {
                coroutineScope {
                    val w1 = async { decodeWave(appContext, outSong, outFrom, outTo) }
                    val w2 = async { decodeWave(appContext, inSong, inFrom, inTo) }
                    w1.await() to w2.await()
                }
            }
            if (MixViewRequest.open && MixViewRequest.customView != null) {
                MixViewRequest.customView = initial.withDecks(
                    outgoing = if (outWave != null) {
                        initial.outgoing.withWave(outWave.low, outWave.mid, outWave.high, outFrom, outTo).withDecoding(false)
                    } else {
                        initial.outgoing.withDecoding(false)
                    },
                    incoming = if (inWave != null) {
                        initial.incoming.withWave(inWave.low, inWave.mid, inWave.high, inFrom, inTo).withDecoding(false)
                    } else {
                        initial.incoming.withDecoding(false)
                    },
                )
            }
        }
    }

    private suspend fun decodeWave(context: Context, song: Song, fromSec: Double, toSec: Double): MixWaveform.Bands? {
        val bins = ((toSec - fromSec) * 40.0).toInt().coerceIn(64, 2_400)
        val src = openDataSource(context, song) ?: return null
        return try {
            MixWaveform.build(src, fromSec, toSec, bins)
        } finally {
            runCatching { src.close() }
        }
    }

    private suspend fun openDataSource(context: Context, song: Song): MediaDataSource? {
        val local = song.localPath?.takeIf { it.isNotBlank() }?.let { Uri.fromFile(java.io.File(it)) }
            ?: song.localUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
            ?: runCatching { Downloads.savedUri(context, song.videoId) }.getOrNull()
        if (local != null && LocalAudioSource.isLocal(local)) {
            LocalAudioSource.open(context.contentResolver, local)?.let { return it }
        }
        if (song.videoId.isBlank()) return null
        val watch = Uri.parse("bitchord://watch?v=${song.videoId}")
        val renditions = AudioCache.renditionsOf(watch)
        val best = renditions.maxByOrNull { it.cachedPrefix } ?: return null
        return AudioCache.renditionDataSource(watch, best)
    }
}
