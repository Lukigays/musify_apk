package com.music.bitchord.audio

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class RecognizedSong(
    val title: String,
    val artist: String,
    val artworkUrl: String? = null,
    val shazamId: String? = null,
) {
    val searchQuery: String
        get() = if (artist.isBlank() || artist.equals("Unknown", true)) title else "$title $artist"
}

sealed interface RecognitionResult {
    data class Match(
        val song: RecognizedSong,
        val stage: RecognitionStage = RecognitionStage.FINGERPRINT,
        val heardLyrics: String? = null,
    ) : RecognitionResult

    data class NoMatch(val hint: String? = null) : RecognitionResult
    data object Silent : RecognitionResult
    data object Unsupported : RecognitionResult
    data class Failed(val reason: String) : RecognitionResult
}

object ShazamClient {

    private const val LANGUAGE = "en-US"
    private const val COUNTRY = "GB"
    private const val ENDPOINT =
        "https://amp.shazam.com/discovery/v5/$LANGUAGE/$COUNTRY/iphone/-/tag"

    private const val QUERY =
        "?sync=true&webv3=true&sampling=true&connected=" +
            "&shazamapiversion=v3&sharehub=true&hubv5minorversion=v5.1&hidelb=true&video=v3"

    private const val USER_AGENT =
        "Shazam/14.1.0 (iPhone; iOS 17.4; Scale/3.00)"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client = HttpClient(OkHttp) {
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
        }
    }

    suspend fun identify(recording: PcmRecording): Result<RecognizedSong?> = runCatching {
        val (signature, normalized) = withContext(Dispatchers.Default) {
            val samples = recording.resampledTo(SAMPLE_RATE)
            ShazamFingerprint.signature(samples.samples, samples.sampleRate) to samples
        }
        if (signature.isEmpty) return@runCatching null
        identify(signature.toUri(), normalized.sampleRate, normalized.samples.size)
    }

    suspend fun identify(uri: String, sampleRateHz: Int, sampleCount: Int): RecognizedSong? =
        identify(uri, sampleRateHz, sampleCount, ENDPOINT, client)

    internal suspend fun identify(
        uri: String,
        sampleRateHz: Int,
        sampleCount: Int,
        endpoint: String,
        http: HttpClient,
    ): RecognizedSong? {
        val response = http.post(
            "$endpoint/${UUID.randomUUID().toString().uppercase()}" +
                "/${UUID.randomUUID().toString().uppercase()}$QUERY",
        ) {
            header("X-Shazam-Platform", "IPHONE")
            header("X-Shazam-AppVersion", "14.1.0")
            header("Accept", "*/*")
            header("Accept-Language", LANGUAGE)
            header("User-Agent", USER_AGENT)
            header("Content-Type", "application/json")
            setBody(requestBody(uri, sampleRateHz, sampleCount))
        }
        return parse(response.bodyAsText())
    }

    internal fun requestBody(
        uri: String,
        sampleRateHz: Int,
        sampleCount: Int,
        now: Long = System.currentTimeMillis(),
    ): String = buildString {
        append("{\"timezone\":\"").append(escape(TimeZone.getDefault().id)).append("\",")
        append("\"signature\":{\"uri\":\"").append(uri).append("\",")
        append("\"samplems\":").append(sampleCount * 1_000L / sampleRateHz).append("},")
        append("\"timestamp\":").append(now).append(',')
        append("\"context\":{},\"geolocation\":{}}")
    }

    internal fun parse(text: String): RecognizedSong? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val track = runCatching { root["track"]?.jsonObject }.getOrNull() ?: return null
        val title = track.text("title").orEmpty()
        if (title.isEmpty()) return null
        return RecognizedSong(
            title = title,
            artist = track.text("subtitle").orEmpty(),
            artworkUrl = runCatching {
                track["images"]?.jsonObject?.get("coverart")?.jsonPrimitive?.contentOrNull
            }.getOrNull(),
            shazamId = track.text("key"),
        )
    }

    private fun JsonObject.text(key: String): String? =
        runCatching { get(key)?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim()

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}

class SongRecognition(
    private val recorder: PcmRecorder = PcmRecorder(),
    private val melodyStore: MelodySignatureStore = MelodySignatureStore(),
    private val lyrics: LyricExtractor = lyricExtractor(),
    private val runLyricFallbackAfterCapture: Boolean = false,
) {

    suspend fun listen(
        durationMs: Int = CAPTURE_MS,
        acrCloud: AcrCloudConfig? = null,
        onAmplitude: (Float) -> Unit = {},
        onElapsedMs: (Int) -> Unit = {},
        onCaptureComplete: () -> Unit = {},
        onStage: (RecognitionStage) -> Unit = {},
    ): RecognitionResult {
        if (!recorder.isAvailable) return RecognitionResult.Unsupported
        val scoring = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val announced = AtomicBoolean(false)
        val announce = { if (announced.compareAndSet(false, true)) onCaptureComplete() }
        val early = CompletableDeferred<RecognizedSong?>()
        val earlyMatched = AtomicBoolean(false)
        val checkpointMs = minOf(EARLY_CHECK_MS, durationMs / 2).coerceAtLeast(1)
        try {
            val captured = recorder.record(
                durationMs = durationMs,
                onAmplitude = onAmplitude,
                onElapsedMs = onElapsedMs,
                checkpointMs = checkpointMs,
                onCheckpoint = { snapshot ->
                    scoring.launch {
                        val song = resolve(snapshot).getOrNull()
                        if (early.complete(song) && song != null) {
                            earlyMatched.set(true)
                            announce()
                            recorder.finishCapture()
                        }
                    }
                },
            ) ?: return RecognitionResult.Failed("The microphone could not be opened")

            val recording = withContext(Dispatchers.Default) {
                captured.resampledTo(SAMPLE_RATE).gainNormalized()
            }
            if (recording.samples.isEmpty()) return RecognitionResult.Failed("Nothing was recorded")
            if (!recording.hasSignal()) return RecognitionResult.Silent
            announce()

            val earlySong = if (earlyMatched.get()) {
                withTimeoutOrNull(EARLY_RESULT_WAIT_MS) { early.await() }
            } else {
                null
            }
            if (earlySong != null) {
                withContext(Dispatchers.Default) {
                    val contour = MelodyContours.extract(recording.samples, recording.sampleRate)
                    melodyStore.remember(earlySong, contour)
                }
                return RecognitionResult.Match(earlySong, RecognitionStage.FINGERPRINT)
            }

            var computed: MelodyContour? = null
            val contourOf: suspend () -> MelodyContour = {
                computed ?: withContext(Dispatchers.Default) {
                    MelodyContours.extract(recording.samples, recording.sampleRate)
                }.also { computed = it }
            }
            val cascade = IdentificationCascade(
                fingerprint = { audio -> ShazamClient.identify(audio) },
                acrCloud = if (acrCloud != null && acrCloud.isConfigured) {
                    { audio ->
                        AcrCloudClient.identify(
                            recording = audio,
                            host = acrCloud.host,
                            accessKey = acrCloud.accessKey,
                            accessSecret = acrCloud.accessSecret,
                        )
                    }
                } else {
                    null
                },
                melody = { contour -> melodyStore.recall(contour).firstOrNull() },
                lyrics = { audio ->
                    if (!runLyricFallbackAfterCapture || !lyrics.isAvailable) {
                        Result.success(null as LyricPhrase?)
                    } else {
                        recorder.stop()
                        runCatching {
                            val heard = lyrics.listen(audio)
                            val query = SungLyrics.searchPhrase(heard.orEmpty())
                            if (heard != null && !query.isNullOrBlank()) LyricPhrase(heard, query) else null
                        }
                    }
                },
                remember = melodyStore::remember,
                lyricUnavailable = { null },
                onStage = onStage,
            )
            return cascade.identify(recording) { contourOf() }
        } finally {
            scoring.cancel()
        }
    }

    private suspend fun resolve(recording: PcmRecording): Result<RecognizedSong?> = runCatching {
        val prepared = withContext(Dispatchers.Default) {
            recording.resampledTo(SAMPLE_RATE).gainNormalized()
        }
        if (prepared.samples.isEmpty()) error("Nothing was recorded")
        ShazamClient.identify(prepared).getOrThrow()
    }

    fun finishCaptureNow() {
        recorder.finishCapture()
    }

    fun stop() {
        recorder.stop()
    }

    private companion object {
        const val EARLY_RESULT_WAIT_MS = 30_000L
    }
}
