package com.music.bitchord.ui.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.MixTransitionView
import com.music.bitchord.playback.TransitionFilterProcessor
import com.music.bitchord.playback.smart.CustomTransitionSpec
import com.music.bitchord.playback.smart.MixEffectMode
import com.music.bitchord.playback.smart.MixEqMode
import com.music.bitchord.playback.smart.sampleCurve
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Dual-ExoPlayer live loop audition engine for the Spotify-Mix-style Transition Editor.
 *
 * Loads both outgoing and incoming tracks off the main playback queue (zero scrobble/history
 * side effects), renders the exact live gain curves, tempo ratio, EQ bass-swap cuts, and
 * low/high-pass/echo effects using [TransitionFilterProcessor], and drives the synchronized
 * playhead across [MixTransitionView] so users can hear edits immediately before saving.
 */
@UnstableApi
object TransitionPreviewPlayer {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    /** Wired by MainActivity to pause/resume main PlaybackService without audio overlap. */
    @Volatile
    var mainPlaybackHooks: MainPlaybackHooks? = null

    interface MainPlaybackHooks {
        fun isMainPlaying(): Boolean
        fun pauseMain()
        fun resumeMain()
    }

    private var previewJob: Job? = null
    private var outPlayer: ExoPlayer? = null
    private var inPlayer: ExoPlayer? = null
    private var outFilter: TransitionFilterProcessor? = null
    private var inFilter: TransitionFilterProcessor? = null
    private var wasMainPlaying = false

    @Volatile private var liveDraft: CustomTransitionSpec? = null
    @Volatile private var liveOutStart = 0.0
    @Volatile private var liveOutEnd = 8.0
    @Volatile private var liveInStart = 0.0
    @Volatile private var liveInEnd = 8.0
    @Volatile private var liveTempoRatio = 1.0

    fun toggle(
        context: Context,
        view: MixTransitionView,
        draft: CustomTransitionSpec,
        outStart: Double,
        outEnd: Double,
        inStart: Double,
        inEnd: Double,
    ) {
        if (_active.value || _loading.value) {
            stop()
            return
        }
        start(context.applicationContext, view, draft, outStart, outEnd, inStart, inEnd)
    }

    fun updateLive(
        draft: CustomTransitionSpec,
        outStart: Double,
        outEnd: Double,
        inStart: Double,
        inEnd: Double,
    ) {
        liveDraft = draft
        liveOutStart = outStart
        liveOutEnd = outEnd
        liveInStart = inStart
        liveInEnd = inEnd
    }

    fun stop() {
        previewJob?.cancel()
        previewJob = null
        releasePlayers()
        _loading.value = false
        _active.value = false
        _progress.value = 0f
        if (wasMainPlaying) {
            wasMainPlaying = false
            runCatching { mainPlaybackHooks?.resumeMain() }
        }
    }

    private fun start(
        appContext: Context,
        view: MixTransitionView,
        draft: CustomTransitionSpec,
        outStart: Double,
        outEnd: Double,
        inStart: Double,
        inEnd: Double,
    ) {
        val outId = view.outgoing.videoId.ifBlank { draft.outId }
        val inId = view.incoming.videoId.ifBlank { draft.inId }
        if (outId.isBlank() || inId.isBlank()) return

        updateLive(draft, outStart, outEnd, inStart, inEnd)
        liveTempoRatio = view.tempoRatio.takeIf { it > 0.5 } ?: 1.0
        _loading.value = true
        _progress.value = 0f

        wasMainPlaying = mainPlaybackHooks?.isMainPlaying() == true
        if (wasMainPlaying) {
            runCatching { mainPlaybackHooks?.pauseMain() }
        }

        previewJob?.cancel()
        previewJob = scope.launch {
            try {
                val outSong = Song(
                    videoId = outId,
                    title = view.outgoing.title,
                    artist = view.outgoing.artist,
                    thumbnailUrl = view.outgoing.artworkUrl,
                    durationText = formatMsForSong(view.outgoing.durationMs),
                )
                val inSong = Song(
                    videoId = inId,
                    title = view.incoming.title,
                    artist = view.incoming.artist,
                    thumbnailUrl = view.incoming.artworkUrl,
                    durationText = formatMsForSong(view.incoming.durationMs),
                )
                val (outSources, inSources) = withContext(Dispatchers.IO) {
                    coroutineScope {
                        val a = async { runCatching { resolveShareAudioSources(appContext, outSong) }.getOrDefault(emptyList()) }
                        val b = async { runCatching { resolveShareAudioSources(appContext, inSong) }.getOrDefault(emptyList()) }
                        a.await() to b.await()
                    }
                }
                val outSrc = outSources.firstOrNull()
                val inSrc = inSources.firstOrNull()
                if (outSrc == null || inSrc == null) {
                    stop()
                    return@launch
                }

                val oFilter = TransitionFilterProcessor()
                val iFilter = TransitionFilterProcessor()
                val oPlayer = buildPreviewPlayer(appContext, oFilter, outSrc)
                val iPlayer = buildPreviewPlayer(appContext, iFilter, inSrc)
                outFilter = oFilter
                inFilter = iFilter
                outPlayer = oPlayer
                inPlayer = iPlayer

                if (!awaitReady(oPlayer, 7_000L) || !awaitReady(iPlayer, 7_000L)) {
                    stop()
                    return@launch
                }

                _loading.value = false
                _active.value = true

                // Loop seamlessly across [outStart - 0.35s .. outEnd + 0.55s] while the blend spans [outStart..outEnd].
                while (isActive) {
                    val preRoll = 0.35
                    val postRoll = 0.55
                    val oStart = liveOutStart
                    val oEnd = liveOutEnd.coerceAtLeast(oStart + 0.5)
                    val iStart = liveInStart
                    val startFrom = (oStart - preRoll).coerceAtLeast(0.0)

                    oFilter.open()
                    oFilter.parkEcho()
                    iFilter.open()
                    iFilter.parkEcho()

                    oPlayer.volume = 1f
                    iPlayer.volume = 0f
                    oPlayer.playbackParameters = PlaybackParameters.DEFAULT
                    iPlayer.playbackParameters = PlaybackParameters(liveTempoRatio.toFloat().coerceIn(0.85f, 1.18f), 1f)

                    oPlayer.seekTo((startFrom * 1000.0).roundToLong())
                    iPlayer.seekTo((iStart * 1000.0).roundToLong())
                    iPlayer.playWhenReady = false
                    oPlayer.playWhenReady = true

                    var activeLoopOutStart = oStart
                    var activeLoopInStart = iStart
                    var lastSeenOut = oStart
                    var outMovedAt = 0L
                    var lastSeenIn = iStart
                    var inMovedAt = 0L
                    var incomingStarted = false
                    while (isActive) {
                        var oSec = oPlayer.currentPosition / 1000.0
                        val oNow = liveOutStart
                        val oStop = liveOutEnd.coerceAtLeast(oNow + 0.5)
                        val iNow = liveInStart
                        val blendSpan = (oStop - oNow).coerceAtLeast(0.5)
                        val nowMs = System.currentTimeMillis()

                        if (abs(oNow - activeLoopOutStart) > 0.25) {
                            if (abs(oNow - lastSeenOut) > 0.05) {
                                lastSeenOut = oNow
                                outMovedAt = nowMs
                            }
                            if (nowMs - outMovedAt >= 110L) {
                                if (incomingStarted) {
                                    val elapsedInBlend = ((iPlayer.currentPosition / 1000.0 - activeLoopInStart) / liveTempoRatio)
                                        .coerceIn(0.0, blendSpan)
                                    activeLoopOutStart = oNow
                                    oSec = oNow + elapsedInBlend
                                    oPlayer.seekTo((oSec * 1000.0).roundToLong())
                                } else {
                                    break
                                }
                            }
                        } else {
                            lastSeenOut = oNow
                        }
                        if (incomingStarted && abs(iNow - activeLoopInStart) > 0.25) {
                            if (abs(iNow - lastSeenIn) > 0.05) {
                                lastSeenIn = iNow
                                inMovedAt = nowMs
                            }
                            if (nowMs - inMovedAt >= 110L) {
                                activeLoopInStart = iNow
                                val elapsedInBlend = (oSec - oNow).coerceAtLeast(0.0) * liveTempoRatio
                                iPlayer.seekTo(((iNow + elapsedInBlend) * 1000.0).roundToLong())
                            }
                        } else {
                            lastSeenIn = iNow
                        }

                        if (oSec < oNow) {
                            _progress.value = 0f
                            oPlayer.volume = 1f
                            iPlayer.volume = 0f
                            oFilter.open()
                            iFilter.open()
                        } else if (oSec <= oStop) {
                            if (!incomingStarted) {
                                activeLoopInStart = iNow
                                val elapsedInBlend = (oSec - oNow).coerceAtLeast(0.0) * liveTempoRatio
                                iPlayer.seekTo(((iNow + elapsedInBlend) * 1000.0).roundToLong())
                                iPlayer.playWhenReady = true
                                incomingStarted = true
                            }
                            val p = ((oSec - oNow) / blendSpan).toFloat().coerceIn(0f, 1f)
                            _progress.value = p
                            val spec = liveDraft ?: draft
                            val outGain = sampleCurve(spec.outNodes, p)
                            val inGain = sampleCurve(spec.inNodes, p)
                            val trim = headroom(outGain, inGain)
                            oPlayer.volume = (outGain * trim).coerceIn(0f, 1f)
                            iPlayer.volume = (inGain * trim).coerceIn(0f, 1f)
                            applyPreviewFilters(spec, p, blendSpan, oFilter, iFilter)
                        } else {
                            // Brief post-roll of incoming track alone before looping.
                            _progress.value = 1f
                            oPlayer.volume = 0f
                            iPlayer.volume = 1f
                            oFilter.parkEcho()
                            iFilter.open()
                            if (oSec >= oStop + postRoll) break
                        }
                        delay(16L)
                    }
                    oPlayer.playWhenReady = false
                    iPlayer.playWhenReady = false
                    delay(120L)
                }
            } finally {
                if (_active.value || _loading.value) {
                    releasePlayers()
                    _loading.value = false
                    _active.value = false
                    _progress.value = 0f
                }
            }
        }
    }

    private fun applyPreviewFilters(
        spec: CustomTransitionSpec,
        progress: Float,
        blendSpanSec: Double,
        oFilter: TransitionFilterProcessor,
        iFilter: TransitionFilterProcessor,
    ) {
        val p = progress.toDouble().coerceIn(0.0, 1.0)
        var outLp = TransitionFilterProcessor.OPEN_HZ
        var outHp = TransitionFilterProcessor.OFF_HZ
        var inHp = TransitionFilterProcessor.OFF_HZ

        when (spec.eqMode) {
            MixEqMode.NONE -> Unit
            MixEqMode.CENTRE_BASS_SWAP,
            MixEqMode.START_BASS_SWAP,
            MixEqMode.END_BASS_SWAP,
            MixEqMode.QUICK_BASS_CUT,
            MixEqMode.LONG_BASS_CUT,
            MixEqMode.THREE_BAND_FADE,
            -> {
                val width = when (spec.eqMode) {
                    MixEqMode.QUICK_BASS_CUT -> 0.08
                    MixEqMode.LONG_BASS_CUT -> 0.56
                    else -> 0.16
                }
                val center = when (spec.eqMode) {
                    MixEqMode.START_BASS_SWAP -> 0.20
                    MixEqMode.END_BASS_SWAP -> 0.78
                    else -> 0.50
                }
                val from = (center - width * 0.5).coerceIn(0.0, 0.92)
                val handover = ((p - from) / width).coerceIn(0.0, 1.0)
                outHp = maxOf(outHp, glide(10.0, 200.0, handover).toFloat())
                inHp = maxOf(inHp, glide(10.0, 200.0, 1.0 - handover).toFloat())
                if (spec.eqMode == MixEqMode.THREE_BAND_FADE) {
                    outLp = minOf(outLp, glide(20_000.0, 1_800.0, p * p).toFloat())
                    inHp = maxOf(inHp, glide(950.0, 10.0, (p / 0.65).coerceIn(0.0, 1.0)).toFloat())
                }
            }
        }

        when (spec.effectMode) {
            MixEffectMode.NONE -> oFilter.parkEcho()
            MixEffectMode.LOW_PASS -> {
                oFilter.parkEcho()
                outLp = minOf(outLp, glide(7_000.0, 320.0, p.pow(0.42)).toFloat())
            }
            MixEffectMode.HIGH_PASS -> {
                oFilter.parkEcho()
                outHp = maxOf(outHp, glide(200.0, 1_500.0, p.pow(1.2)).toFloat())
            }
            MixEffectMode.ECHO_OUT -> {
                val beatSec = (blendSpanSec / (spec.bars * 4).coerceAtLeast(1)).coerceIn(0.25, 1.2).toFloat()
                val echoAt = 0.78
                val echoFrom = (echoAt - 0.12).coerceAtLeast(0.0)
                if (p >= echoFrom) {
                    val send = if (p >= echoAt) 0f else ((p - echoFrom) / (echoAt - echoFrom)).toFloat()
                    val dry = (1.0 - ((p - echoAt) / 0.08).coerceIn(0.0, 1.0)).toFloat()
                    oFilter.setEcho(beatSec, send, dry)
                } else {
                    oFilter.parkEcho()
                }
            }
        }

        oFilter.setCutoffs(outLp, outHp)
        iFilter.setCutoffs(TransitionFilterProcessor.OPEN_HZ, inHp)
    }

    private fun glide(from: Double, to: Double, amount: Double): Double =
        from * (to / from).pow(amount.coerceIn(0.0, 1.0))

    private fun headroom(a: Float, b: Float): Float {
        val sum = a + b
        return if (sum <= 1f) 1f else 1f / sqrt(sum)
    }

    private fun buildPreviewPlayer(
        context: Context,
        filter: TransitionFilterProcessor,
        source: ShareAudioSource,
    ): ExoPlayer {
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                ctx: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(ctx)
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(filter))
                .build()
        }
        val mediaItem = MediaItem.Builder()
            .setUri(source.uri)
            .apply { source.mimeType?.let(::setMimeType) }
            .build()
        val attrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()
        return ExoPlayer.Builder(context, renderers)
            .setLooper(Looper.getMainLooper())
            .setMediaSourceFactory(DefaultMediaSourceFactory(source.factory))
            .setAudioAttributes(attrs, false)
            .build().apply {
                repeatMode = Player.REPEAT_MODE_OFF
                playWhenReady = false
                setMediaItem(mediaItem)
                prepare()
            }
    }

    private suspend fun awaitReady(player: ExoPlayer, timeoutMs: Long): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val state = player.playbackState
            if (state == Player.STATE_READY) return true
            if (state == Player.STATE_ENDED) return false
            if (player.playerError != null) return false
            delay(40L)
        }
        return player.playbackState == Player.STATE_READY
    }

    private fun releasePlayers() {
        val mainHandler = Handler(Looper.getMainLooper())
        val releaseBlock = {
            runCatching { outPlayer?.stop(); outPlayer?.release() }
            runCatching { inPlayer?.stop(); inPlayer?.release() }
            outPlayer = null
            inPlayer = null
            outFilter = null
            inFilter = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseBlock()
        } else {
            mainHandler.post(releaseBlock)
        }
    }

    private fun formatMsForSong(ms: Long): String? {
        if (ms <= 0L) return null
        val totalSec = ms / 1000L
        return "${totalSec / 60L}:${(totalSec % 60L).toString().padStart(2, '0')}"
    }
}
