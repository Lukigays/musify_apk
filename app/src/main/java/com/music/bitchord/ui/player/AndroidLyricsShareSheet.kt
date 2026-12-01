package com.music.bitchord.ui.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.music.bitchord.R
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.canvas.CanvasSource
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.replay.ShareAction
import com.music.bitchord.ui.replay.cacheForSharing
import com.music.bitchord.ui.replay.saveToGallery
import com.music.bitchord.ui.replay.sendIntent
import com.music.bitchord.ui.replay.year.BestPartStart
import com.music.bitchord.ui.replay.year.BestParts
import com.music.bitchord.ui.screens.SegmentedControl
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * The picked lines, drawn, with live synced audio preview and Video / Image
 * export in Glass, Classic, or Quote card styles.
 *
 * Built on [PlayerDrawer] rather than on a `ModalBottomSheet` for the same reason
 * as every other sheet in this package: it is inside the player, which is itself
 * already a modal sheet, and nesting the two leaves the inner one with nothing
 * to be modal over.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun AndroidLyricsShareSheet(
    hazeState: HazeState,
    request: LyricsShareRequest,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()

    var image by remember(request) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    var silentWarning by remember(request) { mutableStateOf(false) }
    var saved by remember(request) { mutableStateOf(false) }

    // Default to 9:16 vertical story with frosted glass style & blurred cover backdrop.
    var story by remember(request) { mutableStateOf(true) }
    var style by remember(request) { mutableStateOf(LyricsCardStyle.GLASS) }
    val showLogo by AppSettings.lyricsCardLogo.collectAsStateWithLifecycle()

    var clips by remember(request) {
        mutableStateOf(
            CanvasRepository.cached(request.song)?.let { mapOf(it.source to it) }.orEmpty(),
        )
    }
    LaunchedEffect(request) {
        clips = clips + runCatching { CanvasRepository.shareClipsFor(request.song) }.getOrDefault(emptyMap())
    }

    var bestPartMs by remember(request) { mutableStateOf<Long?>(null) }
    var audioSources by remember(request) { mutableStateOf<List<ShareAudioSource>>(emptyList()) }
    LaunchedEffect(request) {
        if (shareTimeline(request.lines) == null && request.currentPositionMs <= 0L) {
            bestPartMs = withTimeoutOrNull(3_000L) {
                runCatching {
                    BestParts.startFor(context.applicationContext, request.song)
                        .takeIf { it.source != BestPartStart.Source.FALLBACK }
                        ?.startMs
                }.getOrNull()
            }
        }
        audioSources = runCatching { resolveShareAudioSources(context, request.song) }.getOrDefault(emptyList())
    }

    var background by remember(request) { mutableStateOf(ShareBackground.COVER_BLUR) }
    var asVideo by remember(request) { mutableStateOf(true) }
    var previewMuted by remember(request) { mutableStateOf(false) }

    val durationOptions = remember(request) {
        when {
            request.allLines.isEmpty() -> emptyList()
            request.fromQuickShare -> listOf<Int?>(15, 30, 45, 60)
            else -> listOf<Int?>(null, 15, 30, 45, 60)
        }
    }
    var selectedDurationSec by remember(request) {
        mutableStateOf<Int?>(
            when {
                request.allLines.isEmpty() -> null
                request.fromQuickShare -> DEFAULT_QUICK_CLIP_SEC
                else -> null
            },
        )
    }
    var audioEffect by remember(request) {
        mutableStateOf(ShareAudioEffect.fromVarispeedPreset(AppSettings.varispeedPreset.value))
    }

    val videoPossible = remember(request, bestPartMs, clips) {
        clips.isNotEmpty() || buildShareTimeline(request, bestPartMs) != null
    }
    val isVideo = asVideo && videoPossible
    val targetDurationMs = selectedDurationSec?.let { it * 1_000L }
    val activeRequest = remember(request, isVideo, targetDurationMs) {
        when {
            !isVideo -> if (request.fromQuickShare) request else request.forImageCard()
            targetDurationMs != null && request.allLines.isNotEmpty() ->
                request.forVideoDuration(targetDurationMs)
            else -> request
        }
    }
    val timeline = remember(activeRequest, bestPartMs, targetDurationMs) {
        buildShareTimeline(activeRequest, bestPartMs, targetDurationMs)
    }

    // If user switches to Image while on a motion-only Canvas clip, fall back to Cover Blur.
    LaunchedEffect(isVideo) {
        if (!isVideo && background.source != null) {
            background = ShareBackground.COVER_BLUR
        }
    }

    val clip = background.source?.takeIf { isVideo }?.let(clips::get)?.let { found ->
        if (story) found.copy(url = found.portraitUrl ?: found.url) else found
    }

    var saving by remember(request) { mutableStateOf(false) }
    var exporting by remember(request) { mutableStateOf(false) }
    var exported by remember(request) { mutableStateOf<Pair<Any, ShareVideoExportResult>?>(null) }

    // Live audio preview synced to the share timeline with active audio effect;
    // released during export so hardware audio decoders stay free for Transformer.
    var previewPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var previewReverb by remember { mutableStateOf<ShareReverbAudioProcessor?>(null) }
    var sourceIndex by remember(audioSources, timeline) { mutableIntStateOf(0) }
    DisposableEffect(audioSources, sourceIndex, timeline, isVideo, exporting) {
        val src = audioSources.getOrNull(sourceIndex)
        if (!isVideo || exporting || timeline == null || src == null) {
            previewPlayer = null
            previewReverb = null
            onDispose { }
        } else {
            val reverb = ShareReverbAudioProcessor(audioEffect.reverb)
            val renderers = object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    ctx: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): AudioSink = DefaultAudioSink.Builder(ctx)
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(false)
                    .setAudioProcessors(arrayOf(reverb))
                    .build()
            }
            val player = ExoPlayer.Builder(context, renderers).build().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    false,
                )
                val mediaSources = timeline.segments.map { (start, end) ->
                    DefaultMediaSourceFactory(src.factory).createMediaSource(
                        MediaItem.Builder()
                            .setUri(src.uri)
                            .apply { src.mimeType?.let(::setMimeType) }
                            .setClippingConfiguration(
                                MediaItem.ClippingConfiguration.Builder()
                                    .setStartPositionMs(start)
                                    .setEndPositionMs(end)
                                    .build(),
                            )
                            .build(),
                    )
                }
                setMediaSources(mediaSources, true)
                repeatMode = Player.REPEAT_MODE_ALL
                volume = if (previewMuted) 0f else 1f
                playbackParameters = audioEffect.playbackParameters
                playWhenReady = true
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (sourceIndex + 1 < audioSources.size) {
                            sourceIndex += 1
                        }
                    }
                })
                prepare()
            }
            previewReverb = reverb
            previewPlayer = player
            onDispose {
                previewPlayer = null
                previewReverb = null
                player.release()
            }
        }
    }
    LaunchedEffect(previewPlayer, previewMuted) {
        previewPlayer?.volume = if (previewMuted) 0f else 1f
    }
    LaunchedEffect(previewPlayer, previewReverb, audioEffect) {
        previewReverb?.wetMix = audioEffect.reverb
        previewPlayer?.playbackParameters = audioEffect.playbackParameters
    }

    var painter by remember(request) { mutableStateOf<LyricsCardPainter?>(null) }
    LaunchedEffect(activeRequest, style, story, showLogo, background, isVideo) {
        image = null
        painter = null
        failed = false
        saved = false
        silentWarning = false
        runCatching {
            val paint = lyricsCardPainter(
                context = context,
                card = activeRequest,
                story = story,
                showLogo = showLogo,
                transparent = clip != null,
                style = style,
                blurredCoverBackdrop = background.blurredCover,
            )
            image = withContext(Dispatchers.Default) { paint.render(null) }
            painter = paint
        }.onFailure { failed = true }
    }

    suspend fun videoFile(): ShareVideoExportResult? {
        val look = listOf(
            style,
            background,
            clip,
            story,
            showLogo,
            audioEffect,
            targetDurationMs,
            activeRequest,
            timeline?.segments,
        )
        exported?.takeIf { it.first == look && it.second.file.exists() }?.let { return it.second }
        exporting = true
        return try {
            val overlay = lyricsCardPainter(
                context = context,
                card = activeRequest,
                story = story,
                showLogo = showLogo,
                transparent = true,
                style = style,
                blurredCoverBackdrop = background.blurredCover,
            )
            exportLyricsVideo(
                context = context,
                request = activeRequest,
                clip = clip,
                painter = overlay,
                portrait = story,
                blurredCoverBackdrop = background.blurredCover,
                effect = audioEffect,
                targetDurationMs = targetDurationMs,
                resolvedAudioSources = audioSources,
                precomputedBestPartMs = bestPartMs,
            )?.also { exported = look to it }
        } finally {
            exporting = false
        }
    }

    PlayerDrawer(
        hazeState = hazeState,
        title = stringResource(R.string.lyrics_share_title),
        onDismiss = onDismiss,
        modifier = modifier,
        titleGap = 2.dp,
        maxHeight = (LocalConfiguration.current.screenHeightDp * DRAWER_SCREEN_SHARE).dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.lyrics_share_description),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
            )

            // Video / Image format switch
            SegmentedControl(
                options = listOf(
                    stringResource(R.string.lyrics_share_video),
                    stringResource(R.string.lyrics_share_image),
                ),
                selectedIndex = if (asVideo && videoPossible) 0 else 1,
                onSelect = {
                    haptics.play(Haptic.Tap)
                    asVideo = it == 0
                },
                disabled = if (videoPossible) emptySet() else setOf(0),
            )

            // Card template switch: Glass (iOS frosted player) / Classic (Spotify card) / Quote
            SegmentedControl(
                options = LyricsCardStyle.entries.map { stringResource(it.label) },
                selectedIndex = LyricsCardStyle.entries.indexOf(style).coerceAtLeast(0),
                onSelect = {
                    haptics.play(Haptic.Tap)
                    style = LyricsCardStyle.entries[it]
                },
            )

            // Backdrop switch: Blurred Cover / Player Gradient (+ Canvas clips in Video mode)
            val choices = remember(isVideo, clips) {
                ShareBackground.entries.filter { bg ->
                    if (!isVideo) bg.source == null
                    else bg != ShareBackground.OTHER || CanvasSource.OTHER in clips
                }
            }
            SegmentedControl(
                options = choices.map { stringResource(it.label) },
                selectedIndex = choices.indexOf(background).coerceAtLeast(0),
                onSelect = {
                    haptics.play(Haptic.Tap)
                    background = choices[it]
                },
                disabled = choices.withIndex()
                    .filter { (_, choice) -> choice.source != null && choice.source !in clips }
                    .mapTo(HashSet()) { it.index },
            )

            val bitmap = image
            val ratio = bitmap?.let { it.width.toFloat() / it.height } ?: (9f / 16f)
            val previewH = (LocalConfiguration.current.screenHeightDp * PREVIEW_SCREEN_SHARE).dp
            val preview = Modifier
                .fillMaxWidth(0.92f)
                .wrapContentWidth()
                .height(previewH)
                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(18.dp))
            if (bitmap == null) {
                Box(
                    modifier = preview.background(Color.White.copy(alpha = 0.06f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.5.dp,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            } else {
                Box(modifier = preview, contentAlignment = Alignment.Center) {
                    if (clip != null) {
                        CanvasArtworkPlayer(
                            canvas = clip,
                            isPlaying = true,
                            modifier = Modifier.matchParentSize().blur(PREVIEW_BLUR),
                        )
                        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = CLIP_SCRIM)))
                    }
                    CardPreview(
                        painter = painter,
                        card = bitmap,
                        timeline = timeline.takeIf { isVideo },
                        previewPlayer = previewPlayer,
                        speed = audioEffect.speed,
                        modifier = Modifier.matchParentSize(),
                    )
                    if (isVideo && timeline != null && !exporting) {
                        val durationText = formatClipDuration(timeline.outputDurationMs(audioEffect.speed))
                        val badgeLabel = if (audioEffect == ShareAudioEffect.ORIGINAL) {
                            durationText
                        } else {
                            "$durationText · ${stringResource(audioEffect.label)}"
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                    }
                    if (isVideo && timeline != null && audioSources.isNotEmpty() && !exporting) {
                        MutePreviewButton(
                            muted = previewMuted,
                            onClick = {
                                haptics.play(Haptic.Tap)
                                previewMuted = !previewMuted
                            },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(10.dp),
                        )
                    }
                    if (exporting) ExportSpinner()
                }
            }

            if (isVideo) {
                if (durationOptions.size >= 2) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.lyrics_share_duration_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        SegmentedControl(
                            options = durationOptions.map { sec ->
                                if (sec == null) {
                                    stringResource(R.string.lyrics_share_duration_picked)
                                } else {
                                    stringResource(R.string.lyrics_share_duration_seconds, sec)
                                }
                            },
                            selectedIndex = durationOptions.indexOf(selectedDurationSec).coerceAtLeast(0),
                            onSelect = { index ->
                                haptics.play(Haptic.Tap)
                                selectedDurationSec = durationOptions[index]
                            },
                        )
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.lyrics_share_effect_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    AudioEffectStrip(
                        selected = audioEffect,
                        onSelect = { chosen ->
                            haptics.play(Haptic.Tap)
                            audioEffect = chosen
                        },
                    )
                }
            }

            ShareAction(
                label = stringResource(if (story) R.string.lyrics_share_story_revert else R.string.lyrics_share_story),
                icon = if (story) Icons.Rounded.Image else ImageVector.vectorResource(R.drawable.ic_instagram),
                accent = false,
                enabled = image != null,
                plainFill = PlainFill,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    haptics.play(Haptic.Tap)
                    story = !story
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PlainFill)
                    .toggleable(
                        value = showLogo,
                        role = Role.Switch,
                        onValueChange = {
                            haptics.play(Haptic.Tap)
                            AppSettings.setLyricsCardLogo(it)
                        },
                    )
                    .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.lyrics_share_show_logo),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                IosSwitch(checked = showLogo, onCheckedChange = null)
            }

            if (failed) {
                Text(
                    text = stringResource(R.string.couldnt_draw_picture),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            } else if (silentWarning) {
                Text(
                    text = stringResource(R.string.lyrics_share_exported_silent),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShareAction(
                    label = stringResource(R.string.save),
                    icon = Icons.Rounded.Download,
                    accent = false,
                    enabled = image != null && !exporting && !saving,
                    plainFill = PlainFill,
                    modifier = Modifier.weight(1f),
                    saved = saved,
                    savedLabel = stringResource(R.string.saved_bang),
                    busy = saving,
                    busyLabel = stringResource(R.string.lyrics_share_saving),
                    onClick = {
                        val drawn = image
                        if (drawn != null) {
                            haptics.play(Haptic.Tap)
                            saved = false
                            silentWarning = false
                            saving = true
                            scope.launch {
                                val done = try {
                                    if (isVideo) {
                                        val result = videoFile()
                                        if (result != null && !result.hasAudio) {
                                            silentWarning = true
                                        }
                                        result != null && saveVideoToGallery(context, result.file, request.song.title)
                                    } else {
                                        saveToGallery(context, drawn, request.song.title, LYRICS_FILE_PREFIX)
                                    }
                                } finally {
                                    saving = false
                                }
                                if (!done) failed = true
                                saved = done
                            }
                        }
                    },
                )
                ShareAction(
                    label = stringResource(R.string.share),
                    icon = Icons.Rounded.IosShare,
                    accent = true,
                    enabled = image != null && !exporting && !saving,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val drawn = image
                        if (drawn != null) {
                            haptics.play(Haptic.Tap)
                            silentWarning = false
                            scope.launch {
                                val send = if (isVideo) {
                                    videoFile()?.let { result ->
                                        if (!result.hasAudio) silentWarning = true
                                        shareVideoIntent(context, result.file)
                                    }
                                } else {
                                    cacheForSharing(context, drawn, LYRICS_FILE_NAME)?.let(::sendIntent)
                                }
                                if (send == null) {
                                    failed = true
                                    saved = false
                                } else {
                                    context.startActivity(
                                        Intent.createChooser(send, context.getString(R.string.share_your_lyrics)),
                                    )
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

private const val LYRICS_FILE_NAME = "lyrics.png"

private enum class ShareBackground(
    @param:StringRes val label: Int,
    val source: CanvasSource?,
    val blurredCover: Boolean = false,
) {
    COVER_BLUR(R.string.lyrics_share_cover_blur, null, blurredCover = true),
    GRADIENT(R.string.lyrics_share_gradient, null, blurredCover = false),
    APPLE(R.string.lyrics_share_apple_canvas, CanvasSource.APPLE),
    SPOTIFY(R.string.lyrics_share_spotify_canvas, CanvasSource.SPOTIFY),
    OTHER(R.string.lyrics_share_canvas, CanvasSource.OTHER),
}

@Composable
private fun MutePreviewButton(
    muted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(if (muted) R.string.lyrics_share_unmute_preview else R.string.lyrics_share_mute_preview)
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (muted) SfIcons.VolumeOff else SfIcons.VolumeUp,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** Over the preview while the video is being made. */
@Composable
private fun ExportSpinner() {
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(Color.Black.copy(alpha = 0.35f)),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(26.dp),
            strokeWidth = 2.5.dp,
            color = Color.White.copy(alpha = 0.85f),
        )
    }
}

@Composable
private fun AudioEffectStrip(
    selected: ShareAudioEffect,
    onSelect: (ShareAudioEffect) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        items(ShareAudioEffect.entries) { effect ->
            val isSelected = effect == selected
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (isSelected) Color.White else PlainFill)
                    .clickable(role = Role.Button) { onSelect(effect) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(effect.label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) Color(0xFF121212) else Color.White.copy(alpha = 0.9f),
                    maxLines = 1,
                )
            }
        }
    }
}

private fun formatClipDuration(durationMs: Long): String {
    val totalSec = ((durationMs + 499L) / 1000L).coerceAtLeast(1L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.ROOT, "%d:%02d", mins, secs)
}

@Composable
private fun CardPreview(
    painter: LyricsCardPainter?,
    card: Bitmap,
    timeline: ShareTimeline?,
    previewPlayer: Player?,
    speed: Float = 1.0f,
    modifier: Modifier,
) {
    val description = stringResource(R.string.your_lyrics_card)
    if (painter == null || timeline == null) {
        Image(bitmap = card.asImageBitmap(), contentDescription = description, modifier = modifier)
        return
    }
    val segmentOffsetsMs = remember(timeline) {
        buildList {
            var offset = 0L
            timeline.segments.forEach { (start, end) ->
                add(offset)
                offset += (end - start).coerceAtLeast(0L)
            }
        }
    }
    val outputDurationMs = remember(timeline, speed) { timeline.outputDurationMs(speed) }
    var sourceMs by remember(painter, timeline) { mutableLongStateOf(0L) }
    var videoMs by remember(painter, timeline) { mutableLongStateOf(0L) }
    LaunchedEffect(painter, timeline, previewPlayer, speed, outputDurationMs) {
        val loopLength = (outputDurationMs + PREVIEW_REST_MS).coerceAtLeast(1L)
        val safeSpeed = speed.takeIf { it.isFinite() && it > 0.05f } ?: 1f
        var fallbackStart = withFrameMillis { it }
        while (true) {
            withFrameMillis { now ->
                val player = previewPlayer
                if (player != null && player.playbackState == Player.STATE_READY && player.isPlaying) {
                    val idx = player.currentMediaItemIndex.coerceIn(0, timeline.segments.lastIndex)
                    val (segStart, segEnd) = timeline.segments[idx]
                    val segLen = (segEnd - segStart).coerceAtLeast(1L)
                    val pos = player.currentPosition.coerceIn(0L, segLen)
                    val src = segmentOffsetsMs.getOrElse(idx) { 0L } + pos
                    sourceMs = src
                    val vid = (src / safeSpeed.toDouble()).toLong().coerceAtLeast(0L)
                    videoMs = vid
                    fallbackStart = now - vid
                } else {
                    val vid = (now - fallbackStart) % loopLength
                    videoMs = vid
                    sourceMs = timeline.sourceMsAtOutputMs(vid, safeSpeed)
                }
            }
        }
    }
    Canvas(modifier.semantics { contentDescription = description }) {
        val at = timeline.trackMsAt(sourceMs * 1000L)
        val scale = size.width / painter.width
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.scale(scale, scale)
            painter.drawOn(
                canvas = native,
                positionMs = at,
                outputMs = videoMs,
                clipDurationMs = timeline.durationMs,
                syntheticWindows = timeline.windows.takeIf { timeline.isSynthetic },
                timelineMs = sourceMs,
            )
            native.restore()
        }
    }
}

private const val DEFAULT_QUICK_CLIP_SEC = 30
private const val DRAWER_SCREEN_SHARE = 0.92f
private const val PREVIEW_SCREEN_SHARE = 0.34f
private const val PREVIEW_REST_MS = 1_200L
private const val CLIP_SCRIM = 0.4f
private val PREVIEW_BLUR = 10.dp
private val PlainFill = Color.White.copy(alpha = 0.10f)
private const val LYRICS_FILE_PREFIX = "musify-lyrics"
