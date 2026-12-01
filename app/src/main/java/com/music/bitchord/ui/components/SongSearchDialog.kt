package com.music.bitchord.ui.components

import android.content.Intent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.audio.AcrCloudConfig
import com.music.bitchord.audio.CAPTURE_MS
import com.music.bitchord.audio.LiveLevelMeter
import com.music.bitchord.audio.RecognitionResult
import com.music.bitchord.audio.RecognitionStage
import com.music.bitchord.audio.SongRecognition
import com.music.bitchord.audio.SungLyrics
import com.music.bitchord.audio.speechToText
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

enum class SongSearchTab { SONG, VOICE }

private val SheetBackground = Color(0xFF161618)
private val SwitcherWell = Color(0xFF1C1C1E)
private val SelectedPill = Color(0xFF2C2C2E)
private val MutedText = Color(0xFF9A9AA0)
private val AccentCoral = Color(0xFFFC3C44)

private const val GOOGLE_MUSIC_SEARCH_ACTION = "com.google.android.googlequicksearchbox.MUSIC_SEARCH"
private const val MIN_EARLY_MATCH_MS = 4_000

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SongSearchDialog(
    onDismiss: () -> Unit,
    onQuery: (String) -> Unit,
    onPausePlayback: () -> Unit = {},
    initialTab: SongSearchTab = SongSearchTab.SONG,
) {
    val context = LocalContext.current
    val speech = remember { speechToText() }
    val recognition = remember { SongRecognition() }

    val acrCloudHost by AppSettings.acrCloudHost.collectAsStateWithLifecycle()
    val acrCloudAccessKey by AppSettings.acrCloudAccessKey.collectAsStateWithLifecycle()
    val acrCloudAccessSecret by AppSettings.acrCloudAccessSecret.collectAsStateWithLifecycle()
    val acrCloudEnabled by AppSettings.acrCloudEnabled.collectAsStateWithLifecycle()
    val acrCloudReady = acrCloudEnabled && AppSettings.hasValidAcrCloudConfig
    val acrCloud = remember(acrCloudReady, acrCloudHost, acrCloudAccessKey, acrCloudAccessSecret) {
        if (acrCloudReady) {
            AcrCloudConfig(host = acrCloudHost, accessKey = acrCloudAccessKey, accessSecret = acrCloudAccessSecret)
        } else {
            null
        }
    }

    val googleHumIntent = remember(context) {
        Intent(GOOGLE_MUSIC_SEARCH_ACTION).takeIf {
            it.resolveActivity(context.packageManager) != null
        }
    }

    var tab by remember { mutableStateOf(initialTab) }
    var listening by remember { mutableStateOf(false) }
    var matching by remember { mutableStateOf(false) }
    var elapsedMs by remember { mutableIntStateOf(0) }
    var stage by remember { mutableStateOf(RecognitionStage.FINGERPRINT) }
    var level by remember { mutableFloatStateOf(0f) }
    var heard by remember { mutableStateOf("") }
    var matchedResult by remember { mutableStateOf<RecognitionResult.Match?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val meter = remember { LiveLevelMeter() }

    fun submitVoiceAndClose(rawText: String) {
        val cleaned = SungLyrics.searchPhrase(rawText) ?: rawText.trim()
        if (cleaned.isNotEmpty()) onQuery(cleaned)
        onDismiss()
    }

    LaunchedEffect(tab, attempt, acrCloud) {
        listening = true
        matching = false
        elapsedMs = 0
        stage = RecognitionStage.FINGERPRINT
        level = 0f
        heard = ""
        matchedResult = null
        problem = null

        val levels = Channel<Float>(Channel.CONFLATED)
        meter.reset()
        val levelPump = launch {
            for (value in levels) {
                level = meter.accept(value)
                delay(40)
            }
        }
        val publishLevel: (Float) -> Unit = { value -> levels.trySend(value) }

        onPausePlayback()
        runCatching { speech.cancel() }
        runCatching { recognition.stop() }
        try {
            when (tab) {
                SongSearchTab.VOICE -> {
                    if (!speech.isAvailable) {
                        problem = context.getString(R.string.voice_no_recognizer)
                        return@LaunchedEffect
                    }
                    val text = speech.listen(
                        onPartial = { heard = it },
                        onRms = publishLevel,
                    )
                    if (text.isNullOrBlank()) {
                        problem = context.getString(R.string.voice_nothing_heard)
                    } else {
                        submitVoiceAndClose(text)
                    }
                }

                SongSearchTab.SONG -> when (
                    val result = recognition.listen(
                        acrCloud = acrCloud,
                        onAmplitude = publishLevel,
                        onElapsedMs = { ms -> elapsedMs = ms },
                        onCaptureComplete = { matching = true },
                        onStage = { started -> stage = started },
                    )
                ) {
                    is RecognitionResult.Match -> {
                        matchedResult = result
                        onQuery(result.song.searchQuery)
                    }

                    is RecognitionResult.NoMatch -> problem =
                        result.hint ?: context.getString(R.string.song_no_match)

                    RecognitionResult.Silent -> problem = context.getString(R.string.song_silent)
                    RecognitionResult.Unsupported -> problem = context.getString(R.string.song_mic_unavailable)
                    is RecognitionResult.Failed -> problem = result.reason
                }
            }
        } finally {
            levelPump.cancel()
            levels.close()
            listening = false
            matching = false
            level = 0f
            meter.reset()
            runCatching { recognition.stop() }
            runCatching { speech.cancel() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { recognition.stop() }
            runCatching { speech.cancel() }
        }
    }

    val shape = RoundedCornerShape(28.dp)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 440.dp)
                        .navigationBarsPadding()
                        .clip(shape)
                        .background(SheetBackground.copy(alpha = 0.98f))
                        .border(1.dp, Color.White.copy(alpha = 0.09f), shape)
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() },
                            onClick = {},
                        )
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TabSwitcher(
                        tab = tab,
                        onTab = { chosen ->
                            if (chosen != tab) {
                                tab = chosen
                                attempt++
                            }
                        },
                    )

                    Spacer(Modifier.height(16.dp))

                    val match = matchedResult
                    if (match != null) {
                        MatchedSongCard(
                            match = match,
                            onViewResults = onDismiss,
                            onTryAnother = {
                                matchedResult = null
                                attempt++
                            },
                        )
                    } else {
                        val captureProgress = if (tab == SongSearchTab.SONG && listening && !matching) {
                            (elapsedMs.toFloat() / CAPTURE_MS.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        FlowingWaveform(
                            level = level,
                            listening = listening,
                            progress = captureProgress,
                            isSongMode = tab == SongSearchTab.SONG,
                        )
                        Spacer(Modifier.height(12.dp))

                        val status = problem ?: when {
                            matching -> when (stage) {
                                RecognitionStage.ACRCLOUD -> stringResource(R.string.song_matching_acrcloud)
                                RecognitionStage.MELODY -> stringResource(R.string.song_matching_melody)
                                RecognitionStage.LYRICS -> stringResource(R.string.song_matching_lyrics)
                                RecognitionStage.FINGERPRINT -> stringResource(R.string.song_matching)
                            }
                            tab == SongSearchTab.VOICE -> stringResource(R.string.voice_listening)
                            else -> stringResource(R.string.song_listening)
                        }
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp),
                            color = if (problem != null) Color(0xFFD89A9A) else Color.White.copy(alpha = 0.90f),
                            textAlign = TextAlign.Center,
                        )

                        if (problem == null && !matching && tab == SongSearchTab.SONG && listening) {
                            val sec = (elapsedMs / 1000).coerceAtLeast(1)
                            val totalSec = CAPTURE_MS / 1000
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.song_listening_timer, sec, totalSec),
                                style = MaterialTheme.typography.labelMedium,
                                color = MutedText,
                                textAlign = TextAlign.Center,
                            )
                        }

                        if (problem == null && heard.isNotBlank() && tab == SongSearchTab.VOICE) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "\u201C$heard\u201D",
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )
                        }

                        if (problem != null && tab == SongSearchTab.SONG && !acrCloudReady) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.acrcloud_not_configured),
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                color = MutedText,
                                textAlign = TextAlign.Center,
                            )
                        }

                        if (problem != null) {
                            Spacer(Modifier.height(12.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                ActionPill(
                                    label = stringResource(R.string.try_again),
                                    emphasised = true,
                                    onClick = { attempt++ },
                                )
                                if (tab == SongSearchTab.SONG && speech.isAvailable) {
                                    ActionPill(
                                        label = stringResource(R.string.song_try_singing_lyrics),
                                        emphasised = false,
                                        onClick = {
                                            tab = SongSearchTab.VOICE
                                            attempt++
                                        },
                                    )
                                }
                                if (tab == SongSearchTab.SONG && googleHumIntent != null) {
                                    ActionPill(
                                        label = stringResource(R.string.song_open_google_hum),
                                        emphasised = false,
                                        onClick = {
                                            runCatching { context.startActivity(googleHumIntent) }
                                            onDismiss()
                                        },
                                    )
                                }
                                TextButton(onClick = onDismiss) {
                                    Text(
                                        text = stringResource(R.string.close),
                                        color = Color.White.copy(alpha = 0.68f),
                                        fontSize = 13.sp,
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp),
                                horizontalArrangement = if (
                                    tab == SongSearchTab.SONG && !matching && listening && elapsedMs >= MIN_EARLY_MATCH_MS
                                ) {
                                    Arrangement.SpaceBetween
                                } else {
                                    Arrangement.End
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (tab == SongSearchTab.SONG && !matching && listening && elapsedMs >= MIN_EARLY_MATCH_MS) {
                                    ActionPill(
                                        label = stringResource(R.string.song_match_now),
                                        emphasised = true,
                                        onClick = {
                                            matching = true
                                            recognition.finishCaptureNow()
                                        },
                                    )
                                }
                                ActionPill(
                                    label = stringResource(R.string.close),
                                    emphasised = tab != SongSearchTab.SONG || matching || elapsedMs < MIN_EARLY_MATCH_MS,
                                    onClick = onDismiss,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MatchedSongCard(
    match: RecognitionResult.Match,
    onViewResults: () -> Unit,
    onTryAnother: () -> Unit,
) {
    val stageLabel = when (match.stage) {
        RecognitionStage.FINGERPRINT -> stringResource(R.string.song_stage_shazam)
        RecognitionStage.ACRCLOUD -> stringResource(R.string.song_stage_acrcloud)
        RecognitionStage.MELODY -> stringResource(R.string.song_stage_melody)
        RecognitionStage.LYRICS -> stringResource(R.string.song_stage_lyrics)
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.song_found_label, stageLabel),
            style = MaterialTheme.typography.labelMedium,
            color = AccentCoral,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.07f))
                .clickable(onClick = onViewResults)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!match.song.artworkUrl.isNullOrBlank()) {
                AsyncImage(
                    model = match.song.artworkUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SelectedPill),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SelectedPill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = match.song.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (match.song.artist.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = match.song.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onTryAnother) {
                Text(
                    text = stringResource(R.string.try_again),
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 13.sp,
                )
            }
            ActionPill(
                label = stringResource(R.string.song_open_results),
                emphasised = true,
                onClick = onViewResults,
            )
        }
    }
}

@Composable
private fun TabSwitcher(tab: SongSearchTab, onTab: (SongSearchTab) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SwitcherWell)
            .padding(3.dp),
    ) {
        TabButton(
            label = stringResource(R.string.song_tab),
            selected = tab == SongSearchTab.SONG,
            onClick = { onTab(SongSearchTab.SONG) },
            modifier = Modifier.weight(1f),
        )
        TabButton(
            label = stringResource(R.string.voice_tab),
            selected = tab == SongSearchTab.VOICE,
            onClick = { onTab(SongSearchTab.VOICE) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) SelectedPill else Color.Transparent)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onClick,
            )
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.W600 else FontWeight.W400,
            ),
            color = if (selected) Color.White else MutedText,
        )
    }
}

private data class WaveLayer(
    val alpha: Float,
    val scale: Float,
    val speed: Float,
    val shift: Float,
    val strokeDp: Float,
)

@Composable
private fun FlowingWaveform(
    level: Float,
    listening: Boolean,
    progress: Float,
    isSongMode: Boolean,
) {
    val eased by animateFloatAsState(
        targetValue = if (listening) level else 0f,
        animationSpec = tween(110),
        label = "waveLevel",
    )
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(250),
        label = "captureProgress",
    )
    val pulse = rememberInfiniteTransition(label = "wavePulse")
    val phase by pulse.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(2_400, easing = LinearEasing),
        ),
        label = "wavePhase",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(124.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val drive = 0.12f + 0.88f * eased
            val amplitude = size.height * 0.21f * drive
            val layers = listOf(
                WaveLayer(alpha = 0.92f, scale = 1f, speed = 1f, shift = 0f, strokeDp = 2.2f),
                WaveLayer(alpha = 0.36f, scale = 0.74f, speed = 1.23f, shift = 1.6f, strokeDp = 1.4f),
                WaveLayer(alpha = 0.18f, scale = 1.16f, speed = 0.86f, shift = 3.2f, strokeDp = 1.1f),
            )
            layers.forEach { layer ->
                val path = Path()
                val steps = 120
                for (step in 0..steps) {
                    val t = step / steps.toFloat()
                    val taper = sin(PI.toFloat() * t)
                    val wave = sin(t * 2f * PI.toFloat() * 1.35f * layer.speed + phase + layer.shift)
                    val x = size.width * t
                    val y = size.height / 2f + wave * amplitude * layer.scale * taper
                    if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = (if (isSongMode && layer.alpha > 0.5f) AccentCoral else Color.White).copy(alpha = layer.alpha),
                    style = Stroke(width = layer.strokeDp.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        Box(
            modifier = Modifier.size(62.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (isSongMode && animatedProgress > 0f) {
                Canvas(Modifier.fillMaxSize()) {
                    drawArc(
                        color = AccentCoral.copy(alpha = 0.9f),
                        startAngle = -90f,
                        sweepAngle = 360f * animatedProgress,
                        useCenter = false,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .background(SheetBackground, CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isSongMode) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.94f),
                    modifier = Modifier.size(23.dp),
                )
            }
        }
    }
}

@Composable
private fun ActionPill(
    label: String,
    emphasised: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (emphasised) SelectedPill else Color.White.copy(alpha = 0.07f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.sp,
                fontWeight = if (emphasised) FontWeight.W600 else FontWeight.W400,
            ),
            color = if (emphasised) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.70f),
        )
    }
}
