package com.music.bitchord.audio

interface SpeechToText {
    val isAvailable: Boolean

    suspend fun listen(
        timeoutMs: Int = LISTEN_TIMEOUT_MS,
        onPartial: (String) -> Unit = {},
        onRms: (Float) -> Unit = {},
    ): String?

    fun cancel() {}
}

const val LISTEN_TIMEOUT_MS: Int = 12_000

expect fun speechToText(): SpeechToText
