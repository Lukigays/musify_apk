package com.music.bitchord.playback

import android.os.SystemClock
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.player.enrichLyricsWithWordTiming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Shared in-process bridge between [PlaybackService], [MainViewModel], and
 * [com.music.bitchord.ui.player.LockscreenLyricsActivity], holding the currently
 * playing song, live synced lyrics, playback position anchor, and transport actions.
 */
object LiveLyricsState {

    interface PlaybackControls {
        fun togglePlayPause()
        fun skipNext()
        fun skipPrevious()
        fun seekTo(positionMs: Long)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _song = MutableStateFlow<Song?>(null)
    val song: StateFlow<Song?> = _song.asStateFlow()

    private val _lyrics = MutableStateFlow<List<LyricLine>>(emptyList())
    val lyrics: StateFlow<List<LyricLine>> = _lyrics.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _positionAnchorMs = MutableStateFlow(0L)
    val positionAnchorMs: StateFlow<Long> = _positionAnchorMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _lyricsLoading = MutableStateFlow(false)
    val lyricsLoading: StateFlow<Boolean> = _lyricsLoading.asStateFlow()

    val playbackPosition = PlaybackPosition()

    @Volatile
    var controls: PlaybackControls? = null

    private var loadedForSongId: String? = null
    private var fetchJob: Job? = null

    fun updateLyrics(song: Song?, lines: List<LyricLine>?, durationMs: Long = 0L) {
        val id = song?.videoId
        if (song != null) {
            if (_song.value?.videoId != id) _song.value = song
            loadedForSongId = id
        }
        val clean = lines.orEmpty()
        val effectiveDur = durationMs.takeIf { it > 0L } ?: song?.durationMillis()?.takeIf { it > 0L } ?: _durationMs.value
        _lyrics.value = enrichLyricsWithWordTiming(clean, effectiveDur)
        _lyricsLoading.value = false
    }

    fun updatePlayback(
        song: Song?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
    ) {
        val prevId = _song.value?.videoId
        val nextId = song?.videoId
        val prevPos = _positionMs.value
        val clamped = positionMs.coerceAtLeast(0L)
        if (song != null) {
            _song.value = song
        }
        _isPlaying.value = isPlaying
        _positionMs.value = clamped
        _positionAnchorMs.value = SystemClock.elapsedRealtime()
        if (durationMs > 0L) _durationMs.value = durationMs

        val trackChanged = nextId != null && nextId != prevId
        val jumped = trackChanged || abs(clamped - prevPos) > 1_500L || clamped < prevPos - 400L
        if (jumped) playbackPosition.seeks++
        playbackPosition.report(clamped, System.nanoTime(), isPlaying)

        if (trackChanged && nextId != loadedForSongId) {
            _lyrics.value = emptyList()
            ensureLyricsLoaded(song)
        }
    }

    fun notifySeek(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        _positionAnchorMs.value = SystemClock.elapsedRealtime()
        playbackPosition.seeks++
        playbackPosition.report(clamped, System.nanoTime(), _isPlaying.value)
    }

    fun ensureLyricsLoaded(song: Song?) {
        val target = song ?: _song.value ?: return
        val id = target.videoId
        if (id.isBlank() || (loadedForSongId == id && _lyrics.value.isNotEmpty())) return
        if (!AppSettings.syncedLyrics.value) return
        fetchJob?.cancel()
        _lyricsLoading.value = true
        fetchJob = scope.launch {
            try {
                val dur = target.durationMillis().takeIf { it > 0L } ?: _durationMs.value
                val result = runCatching {
                    LyricsRepository.lyrics(
                        videoId = id,
                        title = target.title,
                        artist = target.artist,
                        durationMs = dur,
                        album = target.albumName,
                        sources = AppSettings.lyricsSources.value,
                        order = AppSettings.lyricsSourceOrder.value,
                        prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                    )
                }.getOrNull()
                if (_song.value?.videoId == id) {
                    loadedForSongId = id
                    val found = result?.lines.orEmpty()
                    if (found.isNotEmpty()) {
                        _lyrics.value = enrichLyricsWithWordTiming(found, dur)
                    }
                }
            } finally {
                if (_song.value?.videoId == id) _lyricsLoading.value = false
            }
        }
    }
}

/** Finds the active lyric line index for [positionMs] across synced [lines] (`-1` when before first line or unsynced). */
fun findActiveLyricIndex(lines: List<LyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    val hasSync = lines.any { it.timeMs > 0L }
    if (!hasSync) return -1
    var active = -1
    for (i in lines.indices) {
        val line = lines[i]
        if (line.timeMs <= positionMs) {
            if (!line.isGap) active = i
        } else {
            break
        }
    }
    return active
}
