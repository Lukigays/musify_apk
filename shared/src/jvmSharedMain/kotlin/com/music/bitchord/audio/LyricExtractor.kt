package com.music.bitchord.audio

interface LyricExtractor {
    val isAvailable: Boolean
    val unavailableReason: String?

    suspend fun listen(
        recording: PcmRecording?,
        timeoutMs: Int = LYRIC_TIMEOUT_MS,
        onPartial: (String) -> Unit = {},
    ): String?
}

const val LYRIC_TIMEOUT_MS: Int = 15_000

expect fun lyricExtractor(): LyricExtractor
