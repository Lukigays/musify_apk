package com.music.bitchord.audio

actual fun speechToText(): SpeechToText = UnavailableSpeechToText

private object UnavailableSpeechToText : SpeechToText {
    override val isAvailable: Boolean = false

    override suspend fun listen(
        timeoutMs: Int,
        onPartial: (String) -> Unit,
        onRms: (Float) -> Unit,
    ): String? = null
}
