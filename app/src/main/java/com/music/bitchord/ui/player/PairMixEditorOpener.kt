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
import com.music.bitchord.playback.smart.AudioDecoder
import com.music.bitchord.playback.smart.CrossfadeMode
import com.music.bitchord.playback.smart.CustomMixStore
import com.music.bitchord.playback.smart.CustomTransitionSpec
import com.music.bitchord.playback.smart.LocalAudioSource
import com.music.bitchord.playback.smart.MixWaveform
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TrackFeatures
import com.music.bitchord.playback.smart.TransitionTrackInfo
import com.music.bitchord.playback.smart.bassSwapFractionFor
import com.music.bitchord.playback.smart.computeMixPositionBounds
import com.music.bitchord.playback.smart.defaultInNodes
import com.music.bitchord.playback.smart.defaultOutNodes
import com.music.bitchord.playback.smart.planTransition
import com.music.bitchord.playback.smart.resolveBaseTransitionAnchor
import com.music.bitchord.playback.smart.sampleCurveArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Loads analyses and 3-band waveforms for any `(outSong, inSong)` pair from a playlist
 * or queue and opens the shared Spotify-Mix-style [MixViewOverlay] editor even when those
 * tracks are not currently playing in the active queue.
 */
object PairMixEditorOpener {

    private const val INITIAL_WAVE_PAD_SEC = 25.0
    private const val WAVE_CACHE_MAX_TRACKS = 12

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var openJob: Job? = null
    private val knownSongs = ConcurrentHashMap<String, Song>()
    private val waveSliceCache = object : LinkedHashMap<String, MixWaveSlice>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MixWaveSlice>?): Boolean =
            size > WAVE_CACHE_MAX_TRACKS
    }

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

    fun openPair(context: Context, outSong: Song, inSong: Song, fromPlayer: Boolean = false) {
        val appContext = context.applicationContext
        if (outSong.videoId.isNotBlank()) knownSongs[outSong.videoId] = outSong
        if (inSong.videoId.isNotBlank()) knownSongs[inSong.videoId] = inSong
        openJob?.cancel()
        openJob = scope.launch {
            val store = AnalysisStore { appContext.filesDir }
            var (outAnalysis, inAnalysis) = withContext(Dispatchers.IO) {
                val a = store.load(outSong.videoId) ?: TrackAnalysis(trackId = outSong.videoId)
                val b = store.load(inSong.videoId) ?: TrackAnalysis(trackId = inSong.videoId)
                a to b
            }

            val saved = CustomMixStore.getTransition(outSong.videoId, inSong.videoId)
            var outWave: MixWaveform.Bands? = null
            var inWave: MixWaveform.Bands? = null
            var outAnalysing = !outAnalysis.isUsable
            var inAnalysing = !inAnalysis.isUsable
            var outDecoding = true
            var inDecoding = true

            fun currentView(): MixTransitionView = buildTransitionView(
                outSong = outSong,
                inSong = inSong,
                outAnalysis = outAnalysis,
                inAnalysis = inAnalysis,
                saved = saved,
                outWave = outWave,
                inWave = inWave,
                outAnalysing = outAnalysing,
                inAnalysing = inAnalysing,
                outDecoding = outDecoding,
                inDecoding = inDecoding,
            )

            fun publishIfOpen() {
                if (MixViewRequest.open && MixViewRequest.customView != null) {
                    MixViewRequest.customView = currentView()
                }
            }

            MixViewRequest.openCustom(currentView(), fromPlayer = fromPlayer)

            coroutineScope {
                val outJob = async {
                    if (!outAnalysis.isUsable) {
                        val quick = withContext(Dispatchers.IO) { analyzeQuick(appContext, outSong, outAnalysis) }
                        if (quick != null) outAnalysis = quick
                        outAnalysing = false
                        publishIfOpen()
                    }
                    val view = currentView()
                    outWave = withContext(Dispatchers.IO) {
                        decodeWave(appContext, outSong, view.outgoing.waveStart, view.outgoing.waveEnd)
                    }
                    outDecoding = false
                    publishIfOpen()
                }
                val inJob = async {
                    if (!inAnalysis.isUsable) {
                        val quick = withContext(Dispatchers.IO) { analyzeQuick(appContext, inSong, inAnalysis) }
                        if (quick != null) inAnalysis = quick
                        inAnalysing = false
                        publishIfOpen()
                    }
                    val view = currentView()
                    inWave = withContext(Dispatchers.IO) {
                        decodeWave(appContext, inSong, view.incoming.waveStart, view.incoming.waveEnd)
                    }
                    inDecoding = false
                    publishIfOpen()
                }
                outJob.await()
                inJob.await()
            }
        }
    }

    private fun buildTransitionView(
        outSong: Song,
        inSong: Song,
        outAnalysis: TrackAnalysis,
        inAnalysis: TrackAnalysis,
        saved: CustomTransitionSpec?,
        outWave: MixWaveform.Bands?,
        inWave: MixWaveform.Bands?,
        outAnalysing: Boolean,
        inAnalysing: Boolean,
        outDecoding: Boolean,
        inDecoding: Boolean,
    ): MixTransitionView {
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

        val beatSec = basePlan.beatSeconds.takeIf { it > 0.0 }
            ?: if (outAnalysis.isUsable && outAnalysis.bpm > 0.0) 60.0 / outAnalysis.bpm else 0.5
        val inferredBars = CustomTransitionSpec.ALLOWED_BARS
            .minByOrNull { abs(it - (basePlan.fadeSeconds / (beatSec * 4.0)).roundToInt().coerceAtLeast(8)) }
            ?: 8
        val bars = saved?.bars ?: inferredBars
        val maxSpan = (minOf(outDurSec, inDurSec) * 0.85).coerceAtLeast(3.0)
        val span = (bars * 4 * beatSec).coerceIn(2.0, maxSpan)
        val defaultOutStart = resolveBaseTransitionAnchor(
            planBlocked = basePlan.blocked,
            planTransitionStartSec = basePlan.transitionStart,
            outDurationSec = outDurSec,
            spanSec = span,
        )
        val ratio = basePlan.incomingPlaybackRate / basePlan.outgoingPlaybackRate.coerceAtLeast(0.01)
        val bounds = computeMixPositionBounds(
            outDurationSec = outDurSec,
            inDurationSec = inDurSec,
            anchorOutStartSec = defaultOutStart,
            anchorInStartSec = basePlan.incomingCueTime,
            spanSec = span,
            tempoRatio = ratio,
        )
        val outOffset = (saved?.outStartOffsetSec ?: 0.0).coerceIn(bounds.minOutOffsetSec, bounds.maxOutOffsetSec)
        val inOffset = (saved?.inCueOffsetSec ?: 0.0).coerceIn(bounds.minInOffsetSec, bounds.maxInOffsetSec)
        val outStart = bounds.anchorOutStartSec + outOffset
        val outEnd = (outStart + bounds.spanSec).coerceAtMost(outDurSec - 0.15)
        val inStart = bounds.anchorInStartSec + inOffset
        val inEnd = inStart + (outEnd - outStart) * ratio

        val padSec = (outEnd - outStart) * 0.24 + INITIAL_WAVE_PAD_SEC
        val outFrom = (outStart - padSec).coerceAtLeast(0.0)
        val outTo = (outEnd + padSec).coerceAtMost(outDurSec)
        val inFrom = (inStart - padSec * ratio).coerceAtLeast(0.0)
        val inTo = (inEnd + padSec * ratio).coerceAtMost(inDurSec)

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

        val outDeck = MixDeck(
            title = outSong.title,
            artist = outSong.artist,
            artworkUrl = outSong.thumbnailUrl,
            bpm = if (outAnalysis.isUsable) outAnalysis.bpm else 0.0,
            key = if (outAnalysis.isUsable) outAnalysis.key else "",
            durationMs = outDurMs,
            waveStart = outFrom,
            waveEnd = outTo,
            analysing = outAnalysing,
            decoding = outDecoding,
            videoId = outSong.videoId,
            sourceUri = outSong.localUri.orEmpty().ifBlank { outSong.localPath.orEmpty() },
        ).let { deck ->
            if (outWave != null) deck.withWave(outWave.low, outWave.mid, outWave.high, outFrom, outTo) else deck
        }

        val inDeck = MixDeck(
            title = inSong.title,
            artist = inSong.artist,
            artworkUrl = inSong.thumbnailUrl,
            bpm = if (inAnalysis.isUsable) inAnalysis.bpm else 0.0,
            key = if (inAnalysis.isUsable) inAnalysis.key else "",
            durationMs = inDurMs,
            waveStart = inFrom,
            waveEnd = inTo,
            analysing = inAnalysing,
            decoding = inDecoding,
            videoId = inSong.videoId,
            sourceUri = inSong.localUri.orEmpty().ifBlank { inSong.localPath.orEmpty() },
        ).let { deck ->
            if (inWave != null) deck.withWave(inWave.low, inWave.mid, inWave.high, inFrom, inTo) else deck
        }

        return MixTransitionView(
            outgoing = outDeck,
            incoming = inDeck,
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
                bars = bars.coerceIn(2, 32),
            ),
            tempoRatio = ratio,
        )
    }

    private suspend fun analyzeQuick(
        context: Context,
        song: Song,
        fallback: TrackAnalysis,
    ): TrackAnalysis? {
        val durationSec = song.durationMillis().takeIf { it > 0L }?.div(1000.0)
            ?: fallback.duration.takeIf { it > 0.0 }
            ?: openDataSource(context, song)?.use { AudioDecoder.containerDurationSeconds(it) }
            ?: 180.0
        val src = openDataSource(context, song) ?: return null
        val decoded = try {
            AudioDecoder.decodeRegion(src, 0.0, durationSec.coerceAtMost(90.0))
        } finally {
            runCatching { src.close() }
        } ?: return null
        val (pcm, _) = decoded
        val decodedSec = if (pcm.sampleRate > 0) pcm.samples.size / pcm.sampleRate else 0.0
        if (decodedSec < 12.0) return null
        val samples = if (abs(pcm.sampleRate - TrackFeatures.sampleRate) > 1.0) {
            TrackFeatures.resample(pcm.samples, pcm.sampleRate, TrackFeatures.sampleRate) ?: return null
        } else {
            pcm.samples
        }
        val features = TrackFeatures.analyze(samples, decodedSec) ?: return null
        if (features.bpm <= 0.0) return null
        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = song.videoId,
            duration = durationSec,
            contentEndTime = features.contentEndTime.takeIf { it > 0.0 } ?: durationSec,
            bpm = features.bpm,
            beatInterval = features.beatInterval,
            beatConfidence = features.beatConfidence,
            downbeats = features.downbeats,
            firstBeat = features.firstBeat,
            key = features.key,
            keyConfidence = features.keyConfidence,
            audibleStartTime = features.audibleStartTime,
            pickupTime = features.pickupTime,
            introEndTime = features.introEndTime,
            mixInTime = features.mixInTime,
            mixOutTime = features.mixOutTime,
            mixInCandidates = features.mixInCandidates,
            mixOutCandidates = features.mixOutCandidates,
        )
    }

    private suspend fun decodeWave(context: Context, song: Song, fromSec: Double, toSec: Double): MixWaveform.Bands? {
        val span = (toSec - fromSec).coerceAtLeast(0.5)
        val bins = (span * 36.0).toInt().coerceIn(64, 2_800)
        val src = openDataSource(context, song) ?: return null
        return try {
            MixWaveform.build(src, fromSec, toSec, bins)
        } finally {
            runCatching { src.close() }
        }
    }

    /**
     * Decodes (or serves from cache) a 3-band waveform slice covering `[fromSec..toSec]`
     * anywhere across a track so dragging positions beyond the initial window never blanks out.
     */
    suspend fun loadWaveSlice(
        context: Context,
        videoId: String,
        sourceUri: String,
        durationMs: Long,
        fromSec: Double,
        toSec: Double,
    ): MixWaveSlice? = withContext(Dispatchers.IO) {
        if (videoId.isBlank() || toSec <= fromSec) return@withContext null
        val safeFrom = fromSec.coerceAtLeast(0.0)
        val safeTo = if (durationMs > 0L) {
            toSec.coerceAtMost(durationMs / 1000.0).coerceAtLeast(safeFrom + 1.0)
        } else {
            toSec.coerceAtLeast(safeFrom + 1.0)
        }
        val key = "$videoId|${safeFrom.toInt()}|${safeTo.toInt()}"
        synchronized(waveSliceCache) {
            waveSliceCache.values.firstOrNull { cached ->
                cached.videoId == videoId &&
                    cached.fromSec <= safeFrom + 1.0 &&
                    cached.toSec >= safeTo - 1.0
            }?.let { return@withContext it }
            waveSliceCache[key]?.let { return@withContext it }
        }

        val known = knownSongs[videoId]
        val lookupSong = when {
            known != null && (!known.localUri.isNullOrBlank() || !known.localPath.isNullOrBlank()) -> known
            sourceUri.isNotBlank() -> Song(
                videoId = videoId,
                title = known?.title.orEmpty(),
                artist = known?.artist.orEmpty(),
                thumbnailUrl = known?.thumbnailUrl,
                localUri = sourceUri,
            )
            known != null -> known
            else -> Song(videoId = videoId, title = "", artist = "", thumbnailUrl = null)
        }

        val bands = decodeWave(context.applicationContext, lookupSong, safeFrom, safeTo)
            ?: return@withContext null
        if (bands.low.isEmpty()) return@withContext null
        MixWaveSlice(
            videoId = videoId,
            fromSec = safeFrom,
            toSec = safeTo,
            low = bands.low,
            mid = bands.mid,
            high = bands.high,
        ).also { slice ->
            synchronized(waveSliceCache) {
                waveSliceCache[key] = slice
            }
        }
    }

    private suspend fun openDataSource(context: Context, song: Song): MediaDataSource? {
        val candidates = listOfNotNull(
            song.localPath?.takeIf { it.isNotBlank() }?.let { Uri.fromFile(java.io.File(it)) },
            song.localUri?.takeIf { it.isNotBlank() }?.let(Uri::parse),
            runCatching { Downloads.verifiedSavedUri(song.videoId)?.let(Uri::parse) }.getOrNull(),
            runCatching { Downloads.savedUri(context, song.videoId) }.getOrNull(),
        )
        for (uri in candidates) {
            if (LocalAudioSource.isLocal(uri)) {
                LocalAudioSource.open(context.contentResolver, uri)?.let { return it }
            }
        }
        if (song.videoId.isBlank()) return null
        val urisToCheck = buildList {
            song.localUri?.takeIf { it.startsWith("bitchord://") }?.let { add(Uri.parse(it)) }
            add(Uri.parse("bitchord://watch?v=${song.videoId}"))
        }
        for (watch in urisToCheck) {
            val renditions = AudioCache.renditionsOf(watch).filter { it.cachedPrefix > 0L }
            val best = renditions.filter { it.isComplete }.minByOrNull { it.contentLength }
                ?: renditions.maxByOrNull { it.cachedPrefix }
                ?: continue
            return AudioCache.renditionDataSource(watch, best)
        }
        return null
    }
}
