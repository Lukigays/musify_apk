package com.music.bitchord.audio

actual fun lyricExtractor(): LyricExtractor = UnavailableLyricExtractor

private object UnavailableLyricExtractor : LyricExtractor {
    override val isAvailable: Boolean = false
    override val unavailableReason: String? = null

    override suspend fun listen(
        recording: PcmRecording?,
        timeoutMs: Int,
        onPartial: (String) -> Unit,
    ): String? = null
}
