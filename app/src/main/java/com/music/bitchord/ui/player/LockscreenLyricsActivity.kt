package com.music.bitchord.ui.player

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.LiveLyricsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

private const val LOCKSCREEN_LYRIC_FONT_SCALE = 0.78f

/**
 * Full-screen Lockscreen Synced Lyrics overlay matching the blurred-artwork + iOS-scale clock +
 * Apple-Music-style word-synced lyrics + frosted-glass bottom media capsule layout.
 *
 * Displayed cleanly over the lock screen while music plays, and dismissed automatically
 * when the user unlocks the device or swipes up.
 */
class LockscreenLyricsActivity : ComponentActivity() {

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) {
                finishSilently()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(false)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }

        ContextCompat.registerReceiver(
            this,
            unlockReceiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        LiveLyricsState.song.value?.let { LiveLyricsState.ensureLyricsLoaded(it) }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                LockscreenLyricsScreen(
                    onRequestUnlock = ::unlockAndClose,
                )
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(unlockReceiver) }
        super.onDestroy()
    }

    private fun unlockAndClose() {
        val km = getSystemService(KeyguardManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && km != null && km.isKeyguardLocked) {
            km.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = finishSilently()
                    override fun onDismissCancelled() {}
                },
            )
        } else {
            finishSilently()
        }
    }

    private fun finishSilently() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        fun launch(context: Context) {
            val intent = Intent(context, LockscreenLyricsActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION,
                )
            }
            context.startActivity(intent)
        }
    }
}

@Composable
private fun LockscreenLyricsScreen(
    onRequestUnlock: () -> Unit,
) {
    val song by LiveLyricsState.song.collectAsStateWithLifecycle()
    val lyrics by LiveLyricsState.lyrics.collectAsStateWithLifecycle()
    val lyricsLoading by LiveLyricsState.lyricsLoading.collectAsStateWithLifecycle()
    val isPlaying by LiveLyricsState.isPlaying.collectAsStateWithLifecycle()
    val basePosMs by LiveLyricsState.positionMs.collectAsStateWithLifecycle()
    val anchorMs by LiveLyricsState.positionAnchorMs.collectAsStateWithLifecycle()
    val durationMs by LiveLyricsState.durationMs.collectAsStateWithLifecycle()
    val lyricsOffsetMs by AppSettings.lyricsOffsetMs.collectAsStateWithLifecycle()
    val effectiveDurationMs = durationMs.takeIf { it > 0L } ?: (song?.durationMillis() ?: 0L)

    // Smooth 60fps position clock for the bottom media card scrubber
    var livePosMs by remember(basePosMs, anchorMs, isPlaying) {
        mutableLongStateOf(
            if (isPlaying && anchorMs > 0L) {
                (basePosMs + (SystemClock.elapsedRealtime() - anchorMs)).coerceAtLeast(0L)
            } else {
                basePosMs
            },
        )
    }
    LaunchedEffect(basePosMs, anchorMs, isPlaying) {
        if (!isPlaying || anchorMs <= 0L) {
            livePosMs = basePosMs
            return@LaunchedEffect
        }
        while (isActive) {
            val elapsed = SystemClock.elapsedRealtime() - anchorMs
            val dur = durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
            livePosMs = (basePosMs + elapsed).coerceIn(0L, dur)
            delay(16L)
        }
    }

    // Live system clock & date ticker (iOS Lock Screen formatting without AM/PM suffix)
    val context = LocalContext.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            nowMs = System.currentTimeMillis()
            delay(10_000L)
        }
    }
    val locale = Locale.getDefault()
    val is24Hour = DateFormat.is24HourFormat(context)
    val dateFormatter = remember(locale) { SimpleDateFormat("EEEE d MMMM", locale) }
    val timeFormatter = remember(locale, is24Hour) {
        val pattern = DateFormat.getBestDateTimePattern(locale, if (is24Hour) "Hm" else "hm")
            .replace("a", "")
            .trim()
        SimpleDateFormat(pattern, locale)
    }
    val timeText = remember(nowMs, timeFormatter) { timeFormatter.format(Date(nowMs)) }
    val dateText = remember(nowMs, dateFormatter) { dateFormatter.format(Date(nowMs)) }

    val density = LocalDensity.current
    val unlockThresholdPx = with(density) { 64.dp.toPx() }
    var dragAccumulated by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E1015))
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dragAccumulated = 0f },
                    onDragEnd = {
                        if (dragAccumulated < -unlockThresholdPx) onRequestUnlock()
                        dragAccumulated = 0f
                    },
                    onDragCancel = { dragAccumulated = 0f },
                ) { _, dragAmount ->
                    dragAccumulated += dragAmount
                }
            },
    ) {
        // 1. Blurred full-bleed artwork backdrop
        val artworkUrl = song?.thumbnailUrl?.artworkAt(800)
        if (artworkUrl != null) {
            AsyncImage(
                model = artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(56.dp, BlurredEdgeTreatment.Rectangle),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.42f),
                        0.38f to Color.Black.copy(alpha = 0.34f),
                        0.72f to Color.Black.copy(alpha = 0.56f),
                        1.0f to Color.Black.copy(alpha = 0.78f),
                    ),
                ),
        )

        // 2. Main vertical lockscreen stack
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(6.dp))

            // Lock icon + Date + iOS-scale bold clock
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.88f),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = dateText,
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = timeText,
                color = Color.White,
                maxLines = 1,
                style = TextStyle(
                    fontSize = 94.sp,
                    lineHeight = 92.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-3).sp,
                    fontFeatureSettings = "tnum",
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                    shadow = Shadow(
                        color = Color.Black.copy(alpha = 0.25f),
                        offset = Offset(0f, 4f),
                        blurRadius = 16f,
                    ),
                ),
            )

            Spacer(Modifier.height(6.dp))

            // 3. Apple-Music-style word-synced lyrics viewport (bloom, feathered sweep, cascade blur)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                LockscreenLyricsBody(
                    song = song,
                    lyrics = lyrics,
                    lyricsLoading = lyricsLoading,
                    isPlaying = isPlaying,
                    durationMs = effectiveDurationMs,
                    lyricsOffsetMs = lyricsOffsetMs,
                    onSeekTo = { targetMs ->
                        LiveLyricsState.notifySeek(targetMs)
                        LiveLyricsState.controls?.seekTo(targetMs)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Spacer(Modifier.height(10.dp))

            // 4. Frosted glass bottom player capsule
            LockscreenMediaCard(
                song = song,
                isPlaying = isPlaying,
                positionMs = livePosMs,
                durationMs = effectiveDurationMs,
                onTogglePlayPause = { LiveLyricsState.controls?.togglePlayPause() },
                onSkipPrevious = { LiveLyricsState.controls?.skipPrevious() },
                onSkipNext = { LiveLyricsState.controls?.skipNext() },
                onSeekTo = { targetMs ->
                    LiveLyricsState.notifySeek(targetMs)
                    LiveLyricsState.controls?.seekTo(targetMs)
                },
            )

            Spacer(Modifier.height(10.dp))

            // Swipe-up hint label (system navigation bar handles the bottom indicator pill)
            Text(
                text = stringResource(R.string.lockscreen_swipe_to_unlock),
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onRequestUnlock)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )

            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun LockscreenLyricsBody(
    song: Song?,
    lyrics: List<LyricLine>,
    lyricsLoading: Boolean,
    isPlaying: Boolean,
    durationMs: Long,
    lyricsOffsetMs: Int,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasVisibleLyrics = remember(lyrics) { lyrics.any { !it.isGap && it.text.isNotBlank() } }
    if (!hasVisibleLyrics && !lyricsLoading) {
        Column(
            modifier = modifier.padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val cover = song?.thumbnailUrl?.artworkAt(600)
            if (cover != null) {
                AsyncImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(172.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(22.dp)),
                )
                Spacer(Modifier.height(16.dp))
            }
            Text(
                text = song?.title.orEmpty(),
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.lockscreen_no_lyrics),
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 13.5.sp,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    val density = LocalDensity.current
    val lyricDensity = remember(density) {
        Density(density = density.density, fontScale = density.fontScale * LOCKSCREEN_LYRIC_FONT_SCALE)
    }
    CompositionLocalProvider(LocalDensity provides lyricDensity) {
        SyncedLyricsPanel(
            lines = lyrics,
            trackKey = song?.videoId.orEmpty(),
            position = LiveLyricsState.playbackPosition,
            looking = lyricsLoading,
            isPlaying = isPlaying,
            onSeekToLine = { lineTimeMs ->
                onSeekTo((lineTimeMs + lyricsOffsetMs).coerceAtLeast(0L))
            },
            centerFocus = true,
            durationMs = durationMs,
            modifier = modifier,
        )
    }
}

@Composable
private fun LockscreenMediaCard(
    song: Song?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
) {
    val cardShape = RoundedCornerShape(26.dp)
    val safeDuration = durationMs.coerceAtLeast(1L)
    val progress = (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    var scrubbingFrac by remember { mutableStateOf<Float?>(null) }
    val displayFrac = scrubbingFrac ?: progress
    val shownPosMs = (displayFrac * safeDuration).roundToLong().coerceIn(0L, safeDuration)
    val remainingMs = (safeDuration - shownPosMs).coerceAtLeast(0L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(Color.White.copy(alpha = 0.14f))
            .border(1.dp, Color.White.copy(alpha = 0.26f), cardShape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                val thumb = song?.thumbnailUrl?.artworkAt(240)
                if (thumb != null) {
                    AsyncImage(
                        model = thumb,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = song?.title.orEmpty(),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = song?.artist.orEmpty(),
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Interactive scrubber bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp)
                .pointerInput(safeDuration) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        onSeekTo((frac * safeDuration).roundToLong())
                    }
                }
                .pointerInput(safeDuration) {
                    detectHorizontalDragGestures(
                        onDragStart = { start ->
                            scrubbingFrac = (start.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            scrubbingFrac?.let { f -> onSeekTo((f * safeDuration).roundToLong()) }
                            scrubbingFrac = null
                        },
                        onDragCancel = { scrubbingFrac = null },
                    ) { change, _ ->
                        change.consume()
                        scrubbingFrac = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp),
            ) {
                val r = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.25f),
                    topLeft = Offset.Zero,
                    size = size,
                    cornerRadius = r,
                )
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.92f),
                    topLeft = Offset.Zero,
                    size = Size(size.width * displayFrac, size.height),
                    cornerRadius = r,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatLockTime(shownPosMs),
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = if (durationMs > 0L) "-${formatLockTime(remainingMs)}" else "0:00",
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onSkipPrevious)
                    .padding(6.dp),
            )
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onTogglePlayPause)
                    .padding(5.dp),
            )
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onSkipNext)
                    .padding(6.dp),
            )
        }
    }
}

private fun formatLockTime(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.ROOT, "%d:%02d", min, sec)
}
