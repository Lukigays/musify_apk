package com.music.bitchord.audio

enum class RecognitionStage {
    FINGERPRINT,
    ACRCLOUD,
    MELODY,
    LYRICS,
}

data class AcrCloudConfig(
    val host: String,
    val accessKey: String,
    val accessSecret: String,
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && accessKey.isNotBlank() && accessSecret.isNotBlank()
}

data class LyricPhrase(val heard: String, val query: String)

class IdentificationCascade(
    private val fingerprint: suspend (PcmRecording) -> Result<RecognizedSong?>,
    private val acrCloud: (suspend (PcmRecording) -> Result<RecognizedSong?>)? = null,
    private val melody: suspend (MelodyContour) -> RecognizedSong? = { null },
    private val lyrics: suspend (PcmRecording) -> Result<LyricPhrase?> = { Result.success(null) },
    private val remember: (RecognizedSong, MelodyContour) -> Unit = { _, _ -> },
    private val lyricUnavailable: () -> String? = { null },
    private val onStage: (RecognitionStage) -> Unit = {},
) {
    suspend fun identify(
        recording: PcmRecording,
        contour: suspend () -> MelodyContour,
    ): RecognitionResult {
        var fingerprintFailure: String? = null

        onStage(RecognitionStage.FINGERPRINT)
        fingerprint(recording).fold(
            onSuccess = { song ->
                if (song != null) {
                    remember(song, contour())
                    return RecognitionResult.Match(song, RecognitionStage.FINGERPRINT)
                }
            },
            onFailure = { cause -> fingerprintFailure = cause.message },
        )

        val cloud = acrCloud
        if (cloud != null) {
            onStage(RecognitionStage.ACRCLOUD)
            val song = cloud(recording).getOrNull()
            if (song != null) {
                remember(song, contour())
                return RecognitionResult.Match(song, RecognitionStage.ACRCLOUD)
            }
        }

        onStage(RecognitionStage.MELODY)
        melody(contour())?.let { song ->
            return RecognitionResult.Match(song, RecognitionStage.MELODY)
        }

        onStage(RecognitionStage.LYRICS)
        return lyrics(recording).fold(
            onSuccess = { phrase ->
                if (phrase != null) {
                    RecognitionResult.Match(
                        song = RecognizedSong(title = phrase.query, artist = ""),
                        stage = RecognitionStage.LYRICS,
                        heardLyrics = phrase.heard,
                    )
                } else if (fingerprintFailure != null) {
                    RecognitionResult.Failed(fingerprintFailure)
                } else {
                    RecognitionResult.NoMatch(lyricUnavailable())
                }
            },
            onFailure = { cause ->
                RecognitionResult.Failed(cause.message ?: fingerprintFailure ?: "Could not reach the recognisers")
            },
        )
    }
}
