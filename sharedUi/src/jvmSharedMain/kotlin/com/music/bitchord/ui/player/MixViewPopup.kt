package com.music.bitchord.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.data.settings.MixDeck
import com.music.bitchord.data.settings.MixTransitionView
import com.music.bitchord.playback.smart.CustomTransitionSpec
import com.music.bitchord.playback.smart.MixCurveNode
import com.music.bitchord.playback.smart.MixEffectMode
import com.music.bitchord.playback.smart.MixEqMode
import com.music.bitchord.playback.smart.MixPreset
import com.music.bitchord.playback.smart.MixVolumeCurve
import com.music.bitchord.playback.smart.bassSwapFractionFor
import com.music.bitchord.playback.smart.computeMixPositionBounds
import com.music.bitchord.playback.smart.sampleCurveArray
import com.music.bitchord.playback.smart.snapOffsetToBeat
import com.music.bitchord.playback.smart.withAppliedMixPreset
import com.music.bitchord.playback.smart.withAppliedVolumeCurve
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.theme.stableStatusBarInsets
import com.music.bitchord.ui.utils.containSheetGestures
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private val ScreenBgColor = Color(0xFF131313)
private val BoxBgColor = Color(0xFF212121)
private val PillBgColor = Color(0xFF2B2B2B)
private val StopPillColor = Color(0xFF3C3D3D)
private val ControlSurface = Color(0xFF1D1D1F)
private val SecondaryText = Color(0xFFA7A7A7)
private val ContentMaxWidth = 540.dp

/** Spotify Mix box & deck proportions matching the target layout. */
private val DecksHeight = 308.dp
private val BoxHeight = 292.dp
private val TopLineY = 20.dp
private val TopDeckTop = 26.dp
private val DeckHeight = 114.dp
private val SeamY = 148.dp
private val BottomDeckTop = 154.dp
private val BottomFloor = 268.dp

/** Authentic 3-band DJ waveform colors: royal blue lows, warm amber mids, cream highs. */
private val LowColor = Color(0xFF1F42EE)
private val MidColor = Color(0xFFC46A22)
private val HighColor = Color(0xFFF2E0C6)

private val FrameColor = Color(0xFF3AA7E8)
private val OutFaderColor = Color(0xFFF2C230)
private val InFaderColor = Color(0xFF56C9FF)
private val PlayheadGreen = Color(0xFF34C968)
private val SpotifyGreen = Color(0xFF1ED760)

private const val ContextFraction = 0.1818f
private const val BoxStart = ContextFraction / (1f + 2f * ContextFraction)
private const val BoxEnd = 1f - BoxStart
private const val SilentAlpha = 0.16f

private enum class MixToolDrawer { NONE, VOLUME, EQ, EFFECTS }

/**
 * Full-screen Spotify-Mix-style DJ editor & Automix dual-deck mixer:
 * - Clean full-bleed dark `#131313` canvas with top & bottom track headers (art, title, artist, BPM, Camelot badge, duration)
 * - Dual-deck 3-band waveforms with central rounded transition frame, cyan mix envelope, vertical green playhead,
 *   centered Play/Stop pill on the deck seam, and `N bars ▾` duration selector pill
 * - Freely slide either track across its full duration by dragging waveforms or swiping across either track header
 * - True full-overlap "mix campur" default blending both tracks simultaneously, plus Fade / Rise / Blend / Custom EQ & FX
 */
@Composable
internal fun MixViewPopup(
    view: MixTransitionView?,
    visible: Boolean,
    live: Boolean,
    @Suppress("UNUSED_PARAMETER") hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val liveProgress by PlayerSettings.smartMixProgress.collectAsStateWithLifecycle()
    val previewActive by PlayerPlatform.host.transitionPreviewActive.collectAsStateWithLifecycle()
    val previewLoading by PlayerPlatform.host.transitionPreviewLoading.collectAsStateWithLifecycle()
    val previewProgress by PlayerPlatform.host.transitionPreviewProgress.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(visible) { shown = visible }
    val screenAlpha by animateFloatAsState(if (shown) 1f else 0f, tween(180), label = "mixScreenAlpha")

    val baseView = view ?: PlaceholderView
    val pairKey = "${baseView.outgoing.videoId}->${baseView.incoming.videoId}"
    val initialSpec = remember(pairKey, baseView.customSpec?.updatedAtMs) {
        val inferredBars = if (baseView.beats > 0) {
            CustomTransitionSpec.ALLOWED_BARS.minByOrNull { abs(it * 4 - baseView.beats) } ?: 8
        } else {
            8
        }
        baseView.customSpec ?: CustomTransitionSpec(
            outId = baseView.outgoing.videoId,
            inId = baseView.incoming.videoId,
            bars = inferredBars,
        )
    }

    var draft by remember(pairKey, baseView.customSpec?.updatedAtMs) { mutableStateOf(initialSpec) }
    var edited by remember(pairKey, baseView.customSpec?.updatedAtMs) { mutableStateOf(false) }
    var activeDrawer by remember(pairKey) { mutableStateOf(MixToolDrawer.NONE) }
    var showBarsMenu by remember(pairKey) { mutableStateOf(false) }
    var snapToBeat by remember(pairKey) { mutableStateOf(true) }
    var activeScrubDeck by remember(pairKey) { mutableStateOf<Int?>(null) } // 1 = top, 2 = bottom
    var outWaveOverride by remember(pairKey) { mutableStateOf<MixWaveSlice?>(null) }
    var inWaveOverride by remember(pairKey) { mutableStateOf<MixWaveSlice?>(null) }
    var outWaveLoading by remember(pairKey) { mutableStateOf(false) }
    var inWaveLoading by remember(pairKey) { mutableStateOf(false) }

    LaunchedEffect(activeScrubDeck) {
        if (activeScrubDeck != null) {
            delay(1_100L)
            activeScrubDeck = null
        }
    }

    val hasIds = baseView.outgoing.videoId.isNotBlank() && baseView.incoming.videoId.isNotBlank()
    val effectiveBeatSec = remember(baseView) {
        baseView.beatSeconds.takeIf { it > 0.0 }
            ?: if (baseView.outgoing.bpm > 0.0) 60.0 / baseView.outgoing.bpm else 0.5
    }
    val baseOutOffset = baseView.customSpec?.outStartOffsetSec ?: 0.0
    val baseInOffset = baseView.customSpec?.inCueOffsetSec ?: 0.0
    val baseBars = baseView.customSpec?.bars ?: initialSpec.bars

    val outDurSec = (baseView.outgoing.durationMs / 1000.0).takeIf { it > 0.0 } ?: (baseView.outEnd + 10.0)
    val inDurSec = (baseView.incoming.durationMs / 1000.0).takeIf { it > 0.0 } ?: (baseView.inEnd + 10.0)
    val maxMixSpan = (minOf(outDurSec, inDurSec) * 0.85).coerceAtLeast(3.0)
    val baseSpan = (baseView.outEnd - baseView.outStart).coerceAtLeast(1.0)
    val effectiveSpan = if (!edited && baseView.customSpec == null) {
        baseSpan
    } else {
        (draft.bars * 4 * effectiveBeatSec).coerceIn(2.0, maxMixSpan)
    }
    val effectiveRatio = baseView.tempoRatio.takeIf { it > 0.5 } ?: 1.0
    val positionBounds = remember(
        outDurSec,
        inDurSec,
        baseView.outStart,
        baseView.inStart,
        baseOutOffset,
        baseInOffset,
        effectiveSpan,
        effectiveRatio,
    ) {
        computeMixPositionBounds(
            outDurationSec = outDurSec,
            inDurationSec = inDurSec,
            anchorOutStartSec = baseView.outStart - baseOutOffset,
            anchorInStartSec = baseView.inStart - baseInOffset,
            spanSec = effectiveSpan,
            tempoRatio = effectiveRatio,
        )
    }
    val clampedOutOffset = draft.outStartOffsetSec.coerceIn(positionBounds.minOutOffsetSec, positionBounds.maxOutOffsetSec)
    val clampedInOffset = draft.inCueOffsetSec.coerceIn(positionBounds.minInOffsetSec, positionBounds.maxInOffsetSec)
    val deltaOut = clampedOutOffset - baseOutOffset
    val deltaIn = clampedInOffset - baseInOffset
    val effectiveOutStart = (positionBounds.anchorOutStartSec + clampedOutOffset)
        .coerceIn(0.5.coerceAtMost(positionBounds.maxOutStartSec), positionBounds.maxOutStartSec)
    val effectiveOutEnd = (effectiveOutStart + positionBounds.spanSec).coerceAtMost(outDurSec)
    val effectiveInStart = (positionBounds.anchorInStartSec + clampedInOffset)
        .coerceIn(0.0, positionBounds.maxInStartSec)
    val effectiveInEnd = (effectiveInStart + positionBounds.spanSec * effectiveRatio).coerceAtMost(inDurSec)

    val displayOutDeck = remember(baseView.outgoing, outWaveOverride, outWaveLoading) {
        val base = baseView.outgoing
        val ov = outWaveOverride
        if (ov != null && ov.videoId == base.videoId && ov.low.isNotEmpty()) {
            base.withWave(ov.low, ov.mid, ov.high, ov.fromSec, ov.toSec).withDecoding(outWaveLoading)
        } else {
            base.withDecoding(base.decoding || outWaveLoading)
        }
    }
    val displayInDeck = remember(baseView.incoming, inWaveOverride, inWaveLoading) {
        val base = baseView.incoming
        val ov = inWaveOverride
        if (ov != null && ov.videoId == base.videoId && ov.low.isNotEmpty()) {
            base.withWave(ov.low, ov.mid, ov.high, ov.fromSec, ov.toSec).withDecoding(inWaveLoading)
        } else {
            base.withDecoding(base.decoding || inWaveLoading)
        }
    }

    val contextOutSec = positionBounds.spanSec * ContextFraction
    val neededOutFrom = (effectiveOutStart - contextOutSec - 0.5).coerceAtLeast(0.0)
    val neededOutTo = (effectiveOutEnd + contextOutSec + 0.5).coerceAtMost(outDurSec)
    val outWaveCovered = displayOutDeck.low.isNotEmpty() &&
        displayOutDeck.waveStart <= neededOutFrom + 0.35 &&
        displayOutDeck.waveEnd >= neededOutTo - 0.35

    val contextInSec = contextOutSec * effectiveRatio
    val neededInFrom = (effectiveInStart - contextInSec - 0.5).coerceAtLeast(0.0)
    val neededInTo = (effectiveInEnd + contextInSec + 0.5).coerceAtMost(inDurSec)
    val inWaveCovered = displayInDeck.low.isNotEmpty() &&
        displayInDeck.waveStart <= neededInFrom + 0.35 &&
        displayInDeck.waveEnd >= neededInTo - 0.35

    LaunchedEffect(
        pairKey,
        hasIds,
        outWaveCovered,
        neededOutFrom.roundToInt(),
        neededOutTo.roundToInt(),
        baseView.outgoing.decoding,
        baseView.outgoing.low.size,
    ) {
        if (!hasIds || outWaveCovered) return@LaunchedEffect
        if (baseView.outgoing.decoding && baseView.outgoing.low.isEmpty()) return@LaunchedEffect
        delay(120)
        outWaveLoading = true
        val sliceFrom = (effectiveOutStart - 30.0).coerceAtLeast(0.0)
        val sliceTo = (effectiveOutEnd + 30.0).coerceAtMost(outDurSec)
        val loaded = PlayerPlatform.host.loadMixWaveSlice(
            videoId = baseView.outgoing.videoId,
            sourceUri = baseView.outgoing.sourceUri,
            durationMs = baseView.outgoing.durationMs,
            fromSec = sliceFrom,
            toSec = sliceTo,
        )
        if (loaded != null && loaded.low.isNotEmpty()) {
            outWaveOverride = loaded
        }
        outWaveLoading = false
    }

    LaunchedEffect(
        pairKey,
        hasIds,
        inWaveCovered,
        neededInFrom.roundToInt(),
        neededInTo.roundToInt(),
        baseView.incoming.decoding,
        baseView.incoming.low.size,
    ) {
        if (!hasIds || inWaveCovered) return@LaunchedEffect
        if (baseView.incoming.decoding && baseView.incoming.low.isEmpty()) return@LaunchedEffect
        delay(120)
        inWaveLoading = true
        val sliceFrom = (effectiveInStart - 30.0 * effectiveRatio).coerceAtLeast(0.0)
        val sliceTo = (effectiveInEnd + 30.0 * effectiveRatio).coerceAtMost(inDurSec)
        val loaded = PlayerPlatform.host.loadMixWaveSlice(
            videoId = baseView.incoming.videoId,
            sourceUri = baseView.incoming.sourceUri,
            durationMs = baseView.incoming.durationMs,
            fromSec = sliceFrom,
            toSec = sliceTo,
        )
        if (loaded != null && loaded.low.isNotEmpty()) {
            inWaveOverride = loaded
        }
        inWaveLoading = false
    }

    val useCustomCurveVisual = edited ||
        draft.volumeCurve == MixVolumeCurve.CUSTOM ||
        draft.preset != MixPreset.AUTO ||
        baseView.customSpec != null
    val effectiveView = remember(
        baseView,
        displayOutDeck,
        displayInDeck,
        draft,
        effectiveOutStart,
        effectiveOutEnd,
        effectiveInStart,
        effectiveInEnd,
        useCustomCurveVisual,
    ) {
        if (!useCustomCurveVisual && draft.bars == baseBars && abs(deltaOut) < 0.01 && abs(deltaIn) < 0.01) {
            baseView.withDecks(displayOutDeck, displayInDeck)
        } else {
            val fOut = if (useCustomCurveVisual) sampleCurveArray(draft.outNodes, 64) else baseView.fadeOut
            val fIn = if (useCustomCurveVisual) sampleCurveArray(draft.inNodes, 64) else baseView.fadeIn
            val beats = if (effectiveBeatSec > 0.0) (effectiveSpan / effectiveBeatSec).roundToInt() else draft.bars * 4
            val marks = if (effectiveBeatSec > 0.0) {
                val count = (effectiveSpan / effectiveBeatSec).toInt().coerceIn(2, 64)
                FloatArray(count) { i -> (i.toFloat() / count.toFloat()) }
            } else {
                baseView.beatMarks
            }
            MixTransitionView(
                outgoing = displayOutDeck,
                incoming = displayInDeck,
                outStart = effectiveOutStart,
                outEnd = effectiveOutEnd,
                inStart = effectiveInStart,
                inEnd = effectiveInEnd,
                beats = beats,
                beatMarks = marks,
                fadeOut = fOut,
                fadeIn = fIn,
                bassSwapAt = bassSwapFractionFor(draft.eqMode),
                beatSeconds = effectiveBeatSec,
                customSpec = draft,
                tempoRatio = effectiveRatio,
            )
        }
    }

    LaunchedEffect(draft, effectiveOutStart, effectiveOutEnd, effectiveInStart, effectiveInEnd, previewActive) {
        if (previewActive) {
            PlayerPlatform.host.updateTransitionPreview(
                draft = draft,
                outStart = effectiveOutStart,
                outEnd = effectiveOutEnd,
                inStart = effectiveInStart,
                inEnd = effectiveInEnd,
            )
        }
    }

    val savedToast = stringResource(Res.string.mix_saved)
    val isFlatOverlapEnvelope = draft.volumeCurve == MixVolumeCurve.OVERLAP &&
        draft.preset != MixPreset.FADE &&
        draft.preset != MixPreset.RISE
    val showFaderOverlay = activeDrawer == MixToolDrawer.VOLUME || !isFlatOverlapEnvelope

    if (!visible && screenAlpha <= 0.01f) return

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (visible) Modifier.containSheetGestures() else Modifier)
            .background(ScreenBgColor.copy(alpha = screenAlpha))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = {},
            )
            .windowInsetsPadding(WindowInsets.safeDrawing.union(stableStatusBarInsets())),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = ContentMaxWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TopActionBar(
                hasIds = hasIds,
                canSave = edited && hasIds,
                canReset = (baseView.customSpec != null || edited) && hasIds,
                liveIndicatorText = when (activeScrubDeck) {
                    1 -> "${formatSecTimestamp(effectiveOutStart)} – ${formatSecTimestamp(effectiveOutEnd)}"
                    2 -> "${formatSecTimestamp(effectiveInStart)} – ${formatSecTimestamp(effectiveInEnd)}"
                    else -> null
                },
                onClose = onDismiss,
                onReset = {
                    PlayerPlatform.host.resetCustomTransition(baseView.outgoing.videoId, baseView.incoming.videoId)
                    draft = CustomTransitionSpec(
                        outId = baseView.outgoing.videoId,
                        inId = baseView.incoming.videoId,
                        bars = initialSpec.bars,
                    )
                    outWaveOverride = null
                    inWaveOverride = null
                    edited = false
                },
                onSave = {
                    PlayerPlatform.host.saveCustomTransition(draft)
                    edited = false
                    PlayerPlatform.host.showMessage(savedToast)
                },
            )

            Spacer(Modifier.weight(0.55f, fill = true))

            val sweep = rememberSkeletonSweep(
                effectiveView.outgoing.analysing ||
                    effectiveView.incoming.analysing ||
                    effectiveView.outgoing.decoding ||
                    effectiveView.incoming.decoding,
            )

            DeckHeader(
                deck = effectiveView.outgoing,
                sweep = sweep,
                trackDurationSec = outDurSec,
                windowStartSec = effectiveOutStart,
                minStartSec = positionBounds.anchorOutStartSec + positionBounds.minOutOffsetSec,
                maxStartSec = positionBounds.maxOutStartSec,
                onScrubToStart = { targetStart ->
                    activeScrubDeck = 1
                    val candidateOffset = targetStart - positionBounds.anchorOutStartSec
                    val nextOffset = if (snapToBeat) {
                        snapOffsetToBeat(
                            anchorStartSec = positionBounds.anchorOutStartSec,
                            candidateOffsetSec = candidateOffset,
                            beatSec = effectiveBeatSec,
                            minOffsetSec = positionBounds.minOutOffsetSec,
                            maxOffsetSec = positionBounds.maxOutOffsetSec,
                        )
                    } else {
                        candidateOffset.coerceIn(positionBounds.minOutOffsetSec, positionBounds.maxOutOffsetSec)
                    }
                    draft = draft.copy(outStartOffsetSec = nextOffset)
                    edited = true
                },
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            Spacer(Modifier.height(14.dp))

            InteractiveMixDecks(
                pairKey = pairKey,
                view = effectiveView,
                draft = draft,
                live = live,
                liveProgress = liveProgress,
                previewActive = previewActive,
                previewLoading = previewLoading,
                previewProgress = previewProgress,
                previewSupported = hasIds && PlayerPlatform.host.customTransitionPreviewSupported,
                showFaderCurves = showFaderOverlay,
                showCurveHandles = activeDrawer == MixToolDrawer.VOLUME || draft.volumeCurve == MixVolumeCurve.CUSTOM,
                sweep = sweep,
                showBarsMenu = showBarsMenu,
                onToggleBarsMenu = { showBarsMenu = !showBarsMenu },
                onSelectBars = { chosen ->
                    draft = draft.copy(bars = chosen)
                    edited = true
                    showBarsMenu = false
                },
                onSlideOut = { deltaSec ->
                    activeScrubDeck = 1
                    draft = draft.copy(
                        outStartOffsetSec = (draft.outStartOffsetSec + deltaSec)
                            .coerceIn(positionBounds.minOutOffsetSec, positionBounds.maxOutOffsetSec),
                    )
                    edited = true
                },
                onSlideOutFinished = {
                    if (snapToBeat && effectiveBeatSec > 0.0) {
                        val snapped = snapOffsetToBeat(
                            anchorStartSec = positionBounds.anchorOutStartSec,
                            candidateOffsetSec = draft.outStartOffsetSec,
                            beatSec = effectiveBeatSec,
                            minOffsetSec = positionBounds.minOutOffsetSec,
                            maxOffsetSec = positionBounds.maxOutOffsetSec,
                        )
                        draft = draft.copy(outStartOffsetSec = snapped)
                    }
                },
                onSlideIn = { deltaSec ->
                    activeScrubDeck = 2
                    draft = draft.copy(
                        inCueOffsetSec = (draft.inCueOffsetSec + deltaSec)
                            .coerceIn(positionBounds.minInOffsetSec, positionBounds.maxInOffsetSec),
                    )
                    edited = true
                },
                onSlideInFinished = {
                    if (snapToBeat && effectiveBeatSec > 0.0) {
                        val snapped = snapOffsetToBeat(
                            anchorStartSec = positionBounds.anchorInStartSec,
                            candidateOffsetSec = draft.inCueOffsetSec,
                            beatSec = effectiveBeatSec,
                            minOffsetSec = positionBounds.minInOffsetSec,
                            maxOffsetSec = positionBounds.maxInOffsetSec,
                        )
                        draft = draft.copy(inCueOffsetSec = snapped)
                    }
                },
                onUpdateNodes = { isOut, nodes ->
                    draft = if (isOut) {
                        draft.copy(volumeCurve = MixVolumeCurve.CUSTOM, outNodes = nodes)
                    } else {
                        draft.copy(volumeCurve = MixVolumeCurve.CUSTOM, inNodes = nodes)
                    }
                    edited = true
                },
                onTogglePreview = {
                    PlayerPlatform.host.toggleTransitionPreview(
                        view = effectiveView,
                        draft = draft,
                        outStart = effectiveOutStart,
                        outEnd = effectiveOutEnd,
                        inStart = effectiveInStart,
                        inEnd = effectiveInEnd,
                    )
                },
            )

            Spacer(Modifier.height(14.dp))

            DeckHeader(
                deck = effectiveView.incoming,
                sweep = sweep,
                trackDurationSec = inDurSec,
                windowStartSec = effectiveInStart,
                minStartSec = 0.0,
                maxStartSec = positionBounds.maxInStartSec,
                onScrubToStart = { targetStart ->
                    activeScrubDeck = 2
                    val candidateOffset = targetStart - positionBounds.anchorInStartSec
                    val nextOffset = if (snapToBeat) {
                        snapOffsetToBeat(
                            anchorStartSec = positionBounds.anchorInStartSec,
                            candidateOffsetSec = candidateOffset,
                            beatSec = effectiveBeatSec,
                            minOffsetSec = positionBounds.minInOffsetSec,
                            maxOffsetSec = positionBounds.maxInOffsetSec,
                        )
                    } else {
                        candidateOffset.coerceIn(positionBounds.minInOffsetSec, positionBounds.maxInOffsetSec)
                    }
                    draft = draft.copy(inCueOffsetSec = nextOffset)
                    edited = true
                },
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            Spacer(Modifier.weight(0.65f, fill = true))

            AnimatedVisibility(visible = activeDrawer != MixToolDrawer.NONE) {
                ToolDrawerOptions(
                    drawer = activeDrawer,
                    draft = draft,
                    onSelectVolume = { curve ->
                        draft = withAppliedVolumeCurve(draft, curve)
                        edited = true
                    },
                    onSelectEq = { eq ->
                        draft = draft.copy(eqMode = eq)
                        edited = true
                    },
                    onSelectEffect = { fx ->
                        draft = draft.copy(effectMode = fx)
                        edited = true
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            ToolSelectorRow(
                draft = draft,
                activeDrawer = activeDrawer,
                snapToBeat = snapToBeat,
                onSelectDrawer = { target ->
                    activeDrawer = if (activeDrawer == target) MixToolDrawer.NONE else target
                },
                onToggleSnap = { snapToBeat = !snapToBeat },
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            Spacer(Modifier.height(8.dp))

            PresetRow(
                activePreset = draft.preset,
                onSelect = { preset ->
                    draft = withAppliedMixPreset(draft, preset)
                    edited = true
                },
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            )
        }
    }
}

@Composable
private fun TopActionBar(
    hasIds: Boolean,
    canSave: Boolean,
    canReset: Boolean,
    liveIndicatorText: String?,
    onClose: () -> Unit,
    onReset: () -> Unit,
    onSave: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.09f))
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(Res.string.mix_cancel),
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }

        Spacer(Modifier.weight(1f))

        AnimatedVisibility(
            visible = liveIndicatorText != null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(240)),
        ) {
            Text(
                text = liveIndicatorText.orEmpty(),
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(PillBgColor)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        Spacer(Modifier.weight(1f))

        if (canReset) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.09f))
                    .clickable(onClick = onReset),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(Res.string.mix_reset),
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(16.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
        }

        Text(
            text = stringResource(Res.string.mix_save),
            color = if (canSave) Color.Black else Color.White.copy(alpha = 0.55f),
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(if (canSave) SpotifyGreen else PillBgColor)
                .clickable(enabled = hasIds, onClick = onSave)
                .padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

private val PlaceholderDeck = MixDeck(
    title = "",
    artist = "",
    artworkUrl = null,
    bpm = 0.0,
    key = "",
    durationMs = 0L,
    waveStart = 0.0,
    waveEnd = 0.0,
    analysing = true,
)
private val PlaceholderView = MixTransitionView(
    outgoing = PlaceholderDeck,
    incoming = PlaceholderDeck,
    outStart = 0.0,
    outEnd = 1.0,
    inStart = 0.0,
    inEnd = 1.0,
    beats = 0,
    beatMarks = FloatArray(0),
    fadeOut = FloatArray(0),
    fadeIn = FloatArray(0),
)

@Composable
private fun rememberSkeletonSweep(active: Boolean): State<Float> {
    if (!active) return remember { mutableStateOf(0f) }
    return rememberInfiniteTransition(label = "mixSkeleton").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing)),
        label = "mixSkeletonSweep",
    )
}

private val SkeletonBase = Color.White.copy(alpha = 0.08f)
private val SkeletonHighlight = Color.White.copy(alpha = 0.18f)

private fun skeletonBrush(width: Float, sweep: Float): Brush {
    val band = width * 0.5f
    val startX = -band + sweep * (width + band * 2)
    return Brush.horizontalGradient(
        colors = listOf(SkeletonBase, SkeletonHighlight, SkeletonBase),
        startX = startX,
        endX = startX + band,
    )
}

@Composable
private fun SkeletonBlock(sweep: State<Float>, modifier: Modifier, shape: Shape = RoundedCornerShape(4.dp)) {
    Box(
        modifier
            .clip(shape)
            .drawBehind { drawRect(skeletonBrush(size.width, sweep.value)) },
    )
}

@Composable
private fun DeckHeader(
    deck: MixDeck,
    sweep: State<Float>,
    trackDurationSec: Double,
    windowStartSec: Double,
    minStartSec: Double,
    maxStartSec: Double,
    onScrubToStart: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val unknown = deck.title.isEmpty() && deck.analysing
    val currentDur by rememberUpdatedState(trackDurationSec.coerceAtLeast(1.0))
    val currentStart by rememberUpdatedState(windowStartSec)
    val currentMin by rememberUpdatedState(minStartSec)
    val currentMax by rememberUpdatedState(maxStartSec.coerceAtLeast(minStartSec))
    val currentOnScrub by rememberUpdatedState(onScrubToStart)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var pointerId = down.id
                    var dragging = false
                    var startTrackSec = currentStart
                    var totalDx = 0f
                    var totalDy = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId }
                            ?: event.changes.firstOrNull()
                            ?: break
                        pointerId = change.id
                        if (!change.pressed) break
                        val delta = change.positionChange()
                        if (!dragging) {
                            totalDx += delta.x
                            totalDy += delta.y
                            if (abs(totalDx) > touchSlop && abs(totalDx) >= abs(totalDy) * 0.8f) {
                                dragging = true
                                startTrackSec = currentStart
                                change.consume()
                            } else if (abs(totalDy) > touchSlop * 1.4f) {
                                break
                            }
                        } else {
                            totalDx += delta.x
                            change.consume()
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val deltaSec = (totalDx / w) * currentDur
                            val target = (startTrackSec + deltaSec).coerceIn(currentMin, currentMax)
                            currentOnScrub(target)
                        }
                    }
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (unknown) {
            SkeletonBlock(sweep, Modifier.size(44.dp), RoundedCornerShape(6.dp))
        } else {
            AsyncImage(
                model = deck.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (unknown) {
                SkeletonBlock(sweep, Modifier.fillMaxWidth(0.58f).height(15.dp))
                Spacer(Modifier.height(6.dp))
                SkeletonBlock(sweep, Modifier.fillMaxWidth(0.36f).height(12.dp))
            } else {
                Text(
                    text = deck.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = deck.artist,
                    color = SecondaryText,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        if (deck.analysing && deck.bpm <= 0.0 && deck.key.isBlank()) {
            Column(horizontalAlignment = Alignment.End) {
                SkeletonBlock(sweep, Modifier.width(48.dp).height(13.dp))
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SkeletonBlock(sweep, Modifier.width(24.dp).height(14.dp))
                    if (deck.durationMs > 0L) {
                        Spacer(Modifier.width(6.dp))
                        Text(formatDeckDuration(deck.durationMs), color = SecondaryText, fontSize = 13.sp)
                    }
                }
            }
        } else {
            DeckNumbers(deck)
        }
    }
}

private fun formatSecTimestamp(sec: Double): String {
    val whole = sec.roundToInt().coerceAtLeast(0)
    return String.format(Locale.ROOT, "%d:%02d", whole / 60, whole % 60)
}

@Composable
private fun DeckNumbers(deck: MixDeck) {
    Column(horizontalAlignment = Alignment.End) {
        if (deck.bpm > 0) {
            Text(
                text = stringResource(Res.string.mix_view_bpm, deck.bpm.roundToInt()),
                color = Color.White.copy(alpha = 0.94f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(4.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            camelotOf(deck.key)?.let { camelot ->
                Text(
                    text = camelot.code,
                    color = Color(0xFF101010),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(camelot.color)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = formatDeckDuration(deck.durationMs),
                color = SecondaryText,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun InteractiveMixDecks(
    pairKey: String,
    view: MixTransitionView,
    draft: CustomTransitionSpec,
    live: Boolean,
    liveProgress: Float,
    previewActive: Boolean,
    previewLoading: Boolean,
    previewProgress: Float,
    previewSupported: Boolean,
    showFaderCurves: Boolean,
    showCurveHandles: Boolean,
    sweep: State<Float>,
    showBarsMenu: Boolean,
    onToggleBarsMenu: () -> Unit,
    onSelectBars: (Int) -> Unit,
    onSlideOut: (Double) -> Unit,
    onSlideOutFinished: () -> Unit,
    onSlideIn: (Double) -> Unit,
    onSlideInFinished: () -> Unit,
    onUpdateNodes: (Boolean, List<MixCurveNode>) -> Unit,
    onTogglePreview: () -> Unit,
) {
    val density = LocalDensity.current
    val outSpan = (view.outEnd - view.outStart).coerceAtLeast(1.0)
    val inSpan = (view.inEnd - view.inStart).coerceAtLeast(1.0)

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(DecksHeight),
        ) {
            val width = maxWidth
            val widthPx = with(density) { width.toPx() }
            val topLinePx = with(density) { TopLineY.toPx() }
            val topDeckPx = with(density) { TopDeckTop.toPx() }
            val deckHeightPx = with(density) { DeckHeight.toPx() }
            val seamPx = with(density) { SeamY.toPx() }
            val bottomDeckPx = with(density) { BottomDeckTop.toPx() }
            val bottomFloorPx = with(density) { BottomFloor.toPx() }

            val panelStart = width * BoxStart
            val panelWidth = width * (BoxEnd - BoxStart)
            val boxLeftPx = widthPx * BoxStart
            val boxRightPx = widthPx * BoxEnd
            val boxWidthPx = (boxRightPx - boxLeftPx).coerceAtLeast(1f)
            val pxPerSecOut = widthPx / (outSpan * (1f + 2f * ContextFraction)).toFloat()
            val pxPerSecIn = widthPx / (inSpan * (1f + 2f * ContextFraction)).toFloat()

            val currentShowCurveHandles by rememberUpdatedState(showCurveHandles)
            val currentDraft by rememberUpdatedState(draft)
            val currentPxPerSecOut by rememberUpdatedState(pxPerSecOut)
            val currentPxPerSecIn by rememberUpdatedState(pxPerSecIn)
            val currentOnSlideOut by rememberUpdatedState(onSlideOut)
            val currentOnSlideOutFinished by rememberUpdatedState(onSlideOutFinished)
            val currentOnSlideIn by rememberUpdatedState(onSlideIn)
            val currentOnSlideInFinished by rememberUpdatedState(onSlideInFinished)
            val currentOnUpdateNodes by rememberUpdatedState(onUpdateNodes)

            // Center dark transition box
            Box(
                Modifier
                    .offset(x = panelStart, y = 0.dp)
                    .width(panelWidth)
                    .height(BoxHeight)
                    .clip(RoundedCornerShape(14.dp))
                    .background(BoxBgColor),
            )

            // Dual-deck waveforms, beat grid, cyan frame, optional fader curves & playhead
            Canvas(Modifier.fillMaxSize()) {
                clipRect(boxLeftPx, topLinePx, boxRightPx, bottomFloorPx) {
                    view.beatMarks.forEachIndexed { index, mark ->
                        val x = boxLeftPx + boxWidthPx * mark
                        drawLine(
                            color = Color.White.copy(alpha = if (index % 4 == 0) 0.13f else 0.05f),
                            start = Offset(x, topLinePx),
                            end = Offset(x, bottomFloorPx),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                }

                drawDeckWaveform(
                    view = view,
                    outgoing = true,
                    top = topDeckPx,
                    height = deckHeightPx,
                    sweep = sweep,
                )
                drawDeckWaveform(
                    view = view,
                    outgoing = false,
                    top = bottomDeckPx,
                    height = deckHeightPx,
                    sweep = sweep,
                )

                val frameStroke = Stroke(width = 1.8.dp.toPx(), join = StrokeJoin.Round)
                val topFrame = Path().apply {
                    moveTo(boxLeftPx, topLinePx)
                    lineTo(boxRightPx, topLinePx)
                    lineTo(boxRightPx, seamPx)
                }
                val bottomFrame = Path().apply {
                    moveTo(boxLeftPx, bottomFloorPx)
                    lineTo(boxLeftPx, seamPx)
                    lineTo(boxRightPx, seamPx)
                }
                drawPath(topFrame, FrameColor, style = frameStroke)
                drawPath(bottomFrame, FrameColor, style = frameStroke)

                if (showFaderCurves) {
                    drawFaderCurve(
                        curve = view.fadeOut,
                        boxLeft = boxLeftPx,
                        boxWidth = boxWidthPx,
                        top = topLinePx,
                        floor = seamPx,
                        color = OutFaderColor,
                    )
                    drawFaderCurve(
                        curve = view.fadeIn,
                        boxLeft = boxLeftPx,
                        boxWidth = boxWidthPx,
                        top = seamPx,
                        floor = bottomFloorPx,
                        color = InFaderColor,
                    )
                }

                if (showCurveHandles) {
                    drawNodes(
                        nodes = draft.outNodes,
                        boxLeft = boxLeftPx,
                        boxWidth = boxWidthPx,
                        top = topLinePx,
                        floor = seamPx,
                        color = OutFaderColor,
                    )
                    drawNodes(
                        nodes = draft.inNodes,
                        boxLeft = boxLeftPx,
                        boxWidth = boxWidthPx,
                        top = seamPx,
                        floor = bottomFloorPx,
                        color = InFaderColor,
                    )
                }

                if (live || previewActive) {
                    val activeP = if (previewActive) previewProgress else liveProgress
                    val x = size.width * (BoxStart + (BoxEnd - BoxStart) * activeP.coerceIn(0f, 1f))
                    val lineColor = if (previewActive) PlayheadGreen else Color.White.copy(alpha = 0.92f)
                    drawLine(
                        color = lineColor,
                        start = Offset(x, topLinePx - 8.dp.toPx()),
                        end = Offset(x, bottomFloorPx + 8.dp.toPx()),
                        strokeWidth = 2.2.dp.toPx(),
                    )
                }
            }

            // Interactive gesture surface:
            // - Dragging curve dots adjusts custom fade curves
            // - Dragging horizontally anywhere on top/bottom deck slides that track cleanly
            //   (1:1 precision on slow drags, smooth velocity boost for long jumps)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(BoxHeight)
                    .align(Alignment.TopStart)
                    .pointerInput(pairKey, boxLeftPx, boxWidthPx, topLinePx, seamPx, bottomFloorPx) {
                        val hitR = 24.dp.toPx()
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var curveTarget: Pair<Boolean, Int>? = null
                            if (currentShowCurveHandles) {
                                var bestDist = hitR
                                val activeDraft = currentDraft
                                fun scan(nodes: List<MixCurveNode>, isOut: Boolean, top: Float, floor: Float) {
                                    nodes.forEachIndexed { idx, node ->
                                        if (idx == 0 || idx == nodes.lastIndex) return@forEachIndexed
                                        val nx = boxLeftPx + boxWidthPx * node.x
                                        val ny = floor - (floor - top) * node.y
                                        val d = hypot(down.position.x - nx, down.position.y - ny)
                                        if (d < bestDist) {
                                            bestDist = d
                                            curveTarget = isOut to idx
                                        }
                                    }
                                }
                                scan(activeDraft.outNodes, true, topLinePx, seamPx)
                                scan(activeDraft.inNodes, false, seamPx, bottomFloorPx)
                            }

                            val isOutgoingDeck = down.position.y < seamPx
                            var dragging = false
                            var totalDx = 0f
                            var totalDy = 0f
                            var pointerId = down.id

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                pointerId = change.id
                                if (!change.pressed) {
                                    if (dragging && curveTarget == null) {
                                        if (isOutgoingDeck) currentOnSlideOutFinished() else currentOnSlideInFinished()
                                    }
                                    break
                                }
                                val delta = change.positionChange()
                                if (!dragging) {
                                    totalDx += delta.x
                                    totalDy += delta.y
                                    if (curveTarget != null) {
                                        if (hypot(totalDx, totalDy) > touchSlop) {
                                            dragging = true
                                            change.consume()
                                        }
                                    } else if (abs(totalDx) > touchSlop && abs(totalDx) >= abs(totalDy) * 0.75f) {
                                        dragging = true
                                        change.consume()
                                        if (isOutgoingDeck) {
                                            currentOnSlideOut((-totalDx / currentPxPerSecOut).toDouble())
                                        } else {
                                            currentOnSlideIn((-totalDx / currentPxPerSecIn).toDouble())
                                        }
                                    } else if (abs(totalDy) > touchSlop * 1.5f) {
                                        break
                                    }
                                } else {
                                    change.consume()
                                    val target = curveTarget
                                    if (target != null) {
                                        val isOut = target.first
                                        val idx = target.second
                                        val list = (if (isOut) currentDraft.outNodes else currentDraft.inNodes).toMutableList()
                                        if (idx in 1 until list.lastIndex) {
                                            val vertSpan = (if (isOut) seamPx - topLinePx else bottomFloorPx - seamPx).coerceAtLeast(1f)
                                            val dxNorm = delta.x / boxWidthPx
                                            val dyNorm = -delta.y / vertSpan
                                            val minX = (list[idx - 1].x + 0.05f).coerceAtMost(0.92f)
                                            val maxX = (list[idx + 1].x - 0.05f).coerceAtLeast(minX)
                                            val cur = list[idx]
                                            list[idx] = MixCurveNode(
                                                x = (cur.x + dxNorm).coerceIn(minX, maxX),
                                                y = (cur.y + dyNorm).coerceIn(0f, 1f),
                                            )
                                            currentOnUpdateNodes(isOut, list)
                                        }
                                    } else {
                                        val boost = 1f + ((abs(delta.x) - 10f).coerceAtLeast(0f) / 20f).coerceIn(0f, 3.5f)
                                        val effectiveDx = delta.x * boost
                                        if (isOutgoingDeck) {
                                            currentOnSlideOut((-effectiveDx / currentPxPerSecOut).toDouble())
                                        } else {
                                            currentOnSlideIn((-effectiveDx / currentPxPerSecIn).toDouble())
                                        }
                                    }
                                }
                            }
                        }
                    },
            )

            // Center Stop / Play pill straddling the seam just like Spotify Mix
            if (previewSupported) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = SeamY - 17.dp)
                        .size(width = 54.dp, height = 34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(StopPillColor)
                        .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(17.dp))
                        .clickable(onClick = onTogglePreview),
                    contentAlignment = Alignment.Center,
                ) {
                    if (previewLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                    } else {
                        Icon(
                            imageVector = if (previewActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(if (previewActive) 19.dp else 22.dp),
                        )
                    }
                }
            }

            // Single centered `8 bars ▾` pill straddling the bottom border of the grey box
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .clip(RoundedCornerShape(16.dp))
                    .background(PillBgColor)
                    .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                    .clickable(onClick = onToggleBarsMenu)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(Res.string.mix_view_bars, draft.bars),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        AnimatedVisibility(visible = showBarsMenu) {
            Row(
                modifier = Modifier.padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CustomTransitionSpec.ALLOWED_BARS.forEach { barOption ->
                    val selected = draft.bars == barOption
                    Text(
                        text = stringResource(Res.string.mix_view_bars, barOption),
                        color = if (selected) Color.Black else Color.White,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) SpotifyGreen else PillBgColor)
                            .clickable { onSelectBars(barOption) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolSelectorRow(
    draft: CustomTransitionSpec,
    activeDrawer: MixToolDrawer,
    snapToBeat: Boolean,
    onSelectDrawer: (MixToolDrawer) -> Unit,
    onToggleSnap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolChip(
            icon = Icons.Rounded.Tune,
            title = stringResource(Res.string.mix_volume),
            selected = activeDrawer == MixToolDrawer.VOLUME,
            customized = draft.volumeCurve != MixVolumeCurve.OVERLAP,
            onClick = { onSelectDrawer(MixToolDrawer.VOLUME) },
            modifier = Modifier.weight(1f),
        )
        ToolChip(
            icon = Icons.Rounded.Equalizer,
            title = stringResource(Res.string.mix_eq),
            selected = activeDrawer == MixToolDrawer.EQ,
            customized = draft.eqMode != MixEqMode.CENTRE_BASS_SWAP,
            onClick = { onSelectDrawer(MixToolDrawer.EQ) },
            modifier = Modifier.weight(1f),
        )
        ToolChip(
            icon = Icons.Rounded.GraphicEq,
            title = stringResource(Res.string.mix_effects),
            selected = activeDrawer == MixToolDrawer.EFFECTS,
            customized = draft.effectMode != MixEffectMode.NONE,
            onClick = { onSelectDrawer(MixToolDrawer.EFFECTS) },
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (snapToBeat) SpotifyGreen.copy(alpha = 0.22f) else ControlSurface)
                .border(
                    width = 0.8.dp,
                    color = if (snapToBeat) SpotifyGreen.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(12.dp),
                )
                .clickable(onClick = onToggleSnap),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = stringResource(Res.string.mix_snap_beat),
                tint = if (snapToBeat) SpotifyGreen else Color.White.copy(alpha = 0.65f),
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

@Composable
private fun ToolChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    selected: Boolean,
    customized: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color.White.copy(alpha = 0.16f) else ControlSurface)
            .border(
                width = 0.8.dp,
                color = if (selected) SpotifyGreen.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.08f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected || customized) SpotifyGreen else Color.White.copy(alpha = 0.88f),
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = title,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ToolDrawerOptions(
    drawer: MixToolDrawer,
    draft: CustomTransitionSpec,
    onSelectVolume: (MixVolumeCurve) -> Unit,
    onSelectEq: (MixEqMode) -> Unit,
    onSelectEffect: (MixEffectMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ControlSurface)
            .border(0.8.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(vertical = 4.dp),
    ) {
        when (drawer) {
            MixToolDrawer.VOLUME -> MixVolumeCurve.entries.forEach { option ->
                DrawerOptionRow(
                    label = volumeLabel(option),
                    selected = draft.volumeCurve == option,
                    onClick = { onSelectVolume(option) },
                )
            }
            MixToolDrawer.EQ -> MixEqMode.entries.forEach { option ->
                DrawerOptionRow(
                    label = eqLabel(option),
                    selected = draft.eqMode == option,
                    onClick = { onSelectEq(option) },
                )
            }
            MixToolDrawer.EFFECTS -> MixEffectMode.entries.forEach { option ->
                DrawerOptionRow(
                    label = effectLabel(option),
                    selected = draft.effectMode == option,
                    onClick = { onSelectEffect(option) },
                )
            }
            MixToolDrawer.NONE -> Unit
        }
    }
}

@Composable
private fun DrawerOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (selected) SpotifyGreen else Color.White.copy(alpha = 0.88f),
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = SpotifyGreen,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

@Composable
private fun PresetRow(
    activePreset: MixPreset,
    onSelect: (MixPreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MixPreset.entries.forEach { preset ->
            val selected = preset == activePreset
            Row(
                modifier = Modifier
                    .weight(if (preset == MixPreset.AUTO) 1.28f else 1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) Color.White else PillBgColor)
                    .clickable { onSelect(preset) }
                    .padding(horizontal = 8.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (preset == MixPreset.AUTO) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (selected) Color.Black else Color.White,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = presetLabel(preset),
                    color = if (selected) Color.Black else Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun presetLabel(preset: MixPreset): String = stringResource(
    when (preset) {
        MixPreset.AUTO -> Res.string.mix_preset_auto
        MixPreset.FADE -> Res.string.mix_preset_fade
        MixPreset.RISE -> Res.string.mix_preset_rise
        MixPreset.BLEND -> Res.string.mix_preset_blend
    },
)

@Composable
private fun volumeLabel(curve: MixVolumeCurve): String = stringResource(
    when (curve) {
        MixVolumeCurve.OVERLAP -> Res.string.mix_curve_overlap
        MixVolumeCurve.SMOOTH_CROSSFADE -> Res.string.mix_curve_smooth
        MixVolumeCurve.CUSTOM -> Res.string.mix_curve_custom
    },
)

@Composable
private fun eqLabel(eq: MixEqMode): String = stringResource(
    when (eq) {
        MixEqMode.CENTRE_BASS_SWAP -> Res.string.mix_eq_centre_swap
        MixEqMode.END_BASS_SWAP -> Res.string.mix_eq_end_swap
        MixEqMode.START_BASS_SWAP -> Res.string.mix_eq_start_swap
        MixEqMode.THREE_BAND_FADE -> Res.string.mix_eq_three_band
        MixEqMode.QUICK_BASS_CUT -> Res.string.mix_eq_quick_cut
        MixEqMode.LONG_BASS_CUT -> Res.string.mix_eq_long_cut
        MixEqMode.NONE -> Res.string.mix_eq_none
    },
)

@Composable
private fun effectLabel(fx: MixEffectMode): String = stringResource(
    when (fx) {
        MixEffectMode.NONE -> Res.string.mix_fx_none
        MixEffectMode.LOW_PASS -> Res.string.mix_fx_lowpass
        MixEffectMode.HIGH_PASS -> Res.string.mix_fx_highpass
        MixEffectMode.ECHO_OUT -> Res.string.mix_fx_echo
    },
)

private fun DrawScope.drawFaderCurve(
    curve: FloatArray,
    boxLeft: Float,
    boxWidth: Float,
    top: Float,
    floor: Float,
    color: Color,
) {
    if (curve.isEmpty()) return
    val line = Path()
    curve.forEachIndexed { index, level ->
        val x = boxLeft + boxWidth * index / (curve.size - 1).coerceAtLeast(1)
        val y = floor - (floor - top) * level
        if (index == 0) line.moveTo(x, y) else line.lineTo(x, y)
    }
    drawPath(line, color, style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round))
}

private fun DrawScope.drawNodes(
    nodes: List<MixCurveNode>,
    boxLeft: Float,
    boxWidth: Float,
    top: Float,
    floor: Float,
    color: Color,
) {
    val r = 5.5.dp.toPx()
    nodes.forEachIndexed { idx, node ->
        if (idx == 0 || idx == nodes.lastIndex) return@forEachIndexed
        val cx = boxLeft + boxWidth * node.x
        val cy = floor - (floor - top) * node.y
        drawCircle(color = Color.Black, radius = r + 1.8.dp.toPx(), center = Offset(cx, cy))
        drawCircle(color = color, radius = r, center = Offset(cx, cy))
    }
}

private fun DrawScope.drawDeckWaveform(
    view: MixTransitionView,
    outgoing: Boolean,
    top: Float,
    height: Float,
    sweep: State<Float>,
) {
    val deck = if (outgoing) view.outgoing else view.incoming
    val boxLeft = size.width * BoxStart
    val boxRight = size.width * BoxEnd
    val boxWidth = boxRight - boxLeft
    val centre = top + height / 2f
    val half = height / 2f * 0.88f
    val fader = if (outgoing) view.fadeOut else view.fadeIn

    val bins = deck.low.size
    val (blendStart, blendEnd) = if (outgoing) view.outStart to view.outEnd else view.inStart to view.inEnd
    val context = (blendEnd - blendStart) * ContextFraction
    val shownStart = blendStart - context
    val shownEnd = blendEnd + context
    val pxPerSecond = (size.width / ((blendEnd - blendStart) + 2 * context)).toFloat()
    val overlapsShown = bins > 0 && deck.waveEnd > deck.waveStart &&
        deck.waveEnd > shownStart + 0.05 && deck.waveStart < shownEnd - 0.05
    if (overlapsShown) {
        val secondsPerBin = (deck.waveEnd - deck.waveStart) / bins
        val column = (secondsPerBin * pxPerSecond).toFloat()
        val swap = view.bassSwapAt
        for (bin in 0 until bins) {
            val x = ((deck.waveStart + bin * secondsPerBin - shownStart) * pxPerSecond).toFloat()
            if (x + column < 0f || x > size.width) continue
            val mid = x + column / 2f
            val inBlend = mid in boxLeft..boxRight
            val blend = ((mid - boxLeft) / boxWidth).coerceIn(0f, 1f)
            val silent = if (outgoing) mid > boxRight else mid < boxLeft
            val alpha = when {
                silent -> SilentAlpha
                inBlend -> 0.74f + 0.26f * sample(fader, blend)
                else -> 1f
            }
            val lowsOn = when {
                swap < 0f || !inBlend -> true
                outgoing -> blend < swap
                else -> blend >= swap
            }
            val width = column + 0.6f
            if (lowsOn) bar(x, width, centre, deck.low[bin] * half, LowColor.copy(alpha = alpha))
            bar(x, width, centre, deck.mid[bin] * half, MidColor.copy(alpha = alpha))
            bar(x, width, centre, deck.high[bin] * half, HighColor.copy(alpha = alpha))
        }
    } else if (deck.analysing || deck.decoding) {
        drawWaveSkeleton(centre, half, sweep.value)
    } else {
        drawLine(
            color = MidColor.copy(alpha = 0.35f),
            start = Offset(0f, centre),
            end = Offset(size.width, centre),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

private fun DrawScope.drawWaveSkeleton(centre: Float, half: Float, sweep: Float) {
    val brush = skeletonBrush(size.width, sweep)
    val column = 2.dp.toPx()
    val step = 4.dp.toPx()
    val corner = CornerRadius(column / 2f)
    var index = 0
    var x = 0f
    while (x < size.width) {
        val shape = 0.22f + 0.5f * abs(sin(index * 0.37f) * cos(index * 0.113f))
        val extent = half * shape
        drawRoundRect(brush, topLeft = Offset(x, centre - extent), size = Size(column, extent * 2f), cornerRadius = corner)
        x += step
        index++
    }
}

private fun DrawScope.bar(x: Float, width: Float, centre: Float, extent: Float, color: Color) {
    if (extent <= 0.3f) return
    drawRect(color, topLeft = Offset(x, centre - extent), size = Size(width, extent * 2f))
}

private fun sample(curve: FloatArray, at: Float): Float {
    if (curve.isEmpty()) return 1f
    val position = at * (curve.size - 1)
    val index = position.toInt().coerceIn(0, curve.size - 1)
    val next = (index + 1).coerceAtMost(curve.size - 1)
    return curve[index] + (curve[next] - curve[index]) * (position - index)
}

private fun formatDeckDuration(ms: Long): String {
    if (ms <= 0L) return ""
    val seconds = ms / 1000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

private class Camelot(val code: String, val color: Color)

private val PitchClasses = mapOf(
    "C" to 0, "C♯" to 1, "D♭" to 1, "D" to 2, "D♯" to 3, "E♭" to 3, "E" to 4, "F" to 5,
    "F♯" to 6, "G♭" to 6, "G" to 7, "G♯" to 8, "A♭" to 8, "A" to 9, "A♯" to 10, "B♭" to 10, "B" to 11,
)
private val MajorCamelot = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)
private val MinorCamelot = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)
private val CamelotHues = floatArrayOf(165f, 135f, 100f, 55f, 30f, 10f, 345f, 310f, 280f, 245f, 215f, 190f)

private fun camelotOf(key: String): Camelot? {
    val parts = key.trim().replace('#', '♯').replace('b', '♭').split(' ')
    if (parts.size != 2) return null
    val pitch = PitchClasses[parts[0].replaceFirstChar { it.uppercase() }] ?: return null
    val minor = when (parts[1].lowercase(Locale.ROOT)) {
        "minor" -> true
        "major" -> false
        else -> return null
    }
    val number = if (minor) MinorCamelot[pitch] else MajorCamelot[pitch]
    val hue = CamelotHues[number - 1]
    val color = if (minor) Color.hsv(hue, 0.36f, 0.88f) else Color.hsv(hue, 0.68f, 0.85f)
    return Camelot("$number${if (minor) "A" else "B"}", color)
}

object MixViewRequest {
    var open by mutableStateOf(false)
    var customView by mutableStateOf<MixTransitionView?>(null)
    var openedFromPlayer by mutableStateOf(false)
    var playerOverlayMounted by mutableStateOf(false)

    fun openCustom(view: MixTransitionView, fromPlayer: Boolean = false) {
        customView = view
        openedFromPlayer = fromPlayer && playerOverlayMounted
        open = true
    }

    fun close() {
        open = false
    }
}

private const val PREVIEW_WAIT_MS = 2_500L

@Composable
internal fun MixViewOverlay(hazeState: HazeState) {
    val blend by PlayerSettings.smartMixView.collectAsStateWithLifecycle()
    val preview by PlayerSettings.smartMixPreview.collectAsStateWithLifecycle()
    var held by remember { mutableStateOf<MixTransitionView?>(null) }
    var heldBlend by remember { mutableStateOf(false) }
    var heldCustom by remember { mutableStateOf<MixTransitionView?>(null) }
    val open = MixViewRequest.open
    val customView = MixViewRequest.customView
    val fromPlayerCustom = customView != null && MixViewRequest.openedFromPlayer
    val currentBlend = blend
    val currentPreview = preview
    LaunchedEffect(open, customView) {
        PlayerSettings.setMixViewOpen(open && customView == null)
    }
    DisposableEffect(Unit) {
        MixViewRequest.playerOverlayMounted = true
        onDispose {
            MixViewRequest.playerOverlayMounted = false
            PlayerSettings.setMixViewOpen(false)
            PlayerPlatform.host.stopTransitionPreview()
        }
    }
    LaunchedEffect(customView, MixViewRequest.openedFromPlayer, currentBlend, currentPreview, open) {
        if (customView != null) {
            if (open && MixViewRequest.openedFromPlayer) {
                heldCustom = customView
            }
            return@LaunchedEffect
        }
        when {
            !open -> {
                PlayerPlatform.host.stopTransitionPreview()
                delay(240)
                held = null
                heldBlend = false
                heldCustom = null
                MixViewRequest.openedFromPlayer = false
            }
            currentBlend != null -> {
                held = currentBlend
                heldBlend = true
            }
            heldBlend -> Unit
            currentPreview != null -> held = currentPreview
        }
    }
    LaunchedEffect(open, customView) {
        if (!open && heldCustom != null) {
            PlayerPlatform.host.stopTransitionPreview()
            delay(240)
            heldCustom = null
            MixViewRequest.customView = null
            MixViewRequest.openedFromPlayer = false
        } else if (open && customView == null && heldCustom != null) {
            heldCustom = null
        }
    }
    val unavailable = stringResource(Res.string.automix_overview_unavailable)
    LaunchedEffect(open, customView, held == null) {
        if (!open || customView != null || held != null) return@LaunchedEffect
        delay(PREVIEW_WAIT_MS)
        if (MixViewRequest.open && MixViewRequest.customView == null && held == null) {
            MixViewRequest.open = false
            PlayerPlatform.host.showMessage(unavailable)
        }
    }
    val activeCustom = fromPlayerCustom || (!open && heldCustom != null)
    if (customView != null && !MixViewRequest.openedFromPlayer && heldCustom == null) return
    val shownView = if (activeCustom) heldCustom ?: customView else held
    val shownVisible = if (activeCustom) open && fromPlayerCustom else open && customView == null
    PlayerBackHandler(enabled = shownVisible) { MixViewRequest.close() }
    if (!shownVisible && shownView == null) return
    MixViewPopup(
        view = shownView,
        visible = shownVisible,
        live = !activeCustom && currentBlend != null,
        hazeState = hazeState,
        onDismiss = { MixViewRequest.close() },
    )
}

/**
 * Hosts the Spotify-Mix transition editor when opened for any `(outSong, inSong)` pair
 * outside Now Playing (for example from a Playlist row's transition edit chip).
 */
@Composable
fun CustomPairMixOverlay(hazeState: HazeState) {
    val customView = MixViewRequest.customView
    val open = MixViewRequest.open && customView != null && !MixViewRequest.openedFromPlayer
    var held by remember { mutableStateOf<MixTransitionView?>(null) }
    LaunchedEffect(customView, open, MixViewRequest.openedFromPlayer) {
        if (open && customView != null) {
            held = customView
        } else if (!MixViewRequest.open && !MixViewRequest.openedFromPlayer) {
            PlayerPlatform.host.stopTransitionPreview()
            delay(240)
            held = null
            MixViewRequest.customView = null
        }
    }
    PlayerBackHandler(enabled = open) { MixViewRequest.close() }
    if (!open && held == null) return
    MixViewPopup(
        view = held,
        visible = open,
        live = false,
        hazeState = hazeState,
        onDismiss = { MixViewRequest.close() },
    )
}
