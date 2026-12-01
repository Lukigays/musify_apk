package com.music.bitchord.audio

actual fun lyricExtractor(): LyricExtractor = AndroidLyricExtractor

private object AndroidLyricExtractor : LyricExtractor {

    private val speech: SpeechToText get() = speechToText()

    override val isAvailable: Boolean
        get() = speech.isAvailable

    override val unavailableReason: String?
        get() = if (speech.isAvailable) {
            null
        } else {
            "This device has no in-app speech recogniser, so sung words cannot be transcribed."
        }

    override suspend fun listen(
        recording: PcmRecording?,
        timeoutMs: Int,
        onPartial: (String) -> Unit,
    ): String? {
        if (!speech.isAvailable) return null
        return speech.listen(timeoutMs = timeoutMs, onPartial = onPartial)
    }
}
