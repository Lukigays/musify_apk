package com.music.bitchord.audio

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * ACRCloud's `/v1/identify` endpoint supporting BOTH recorded audio
 * (`metadata.music`) and hummed/whistled/sung melodies (`metadata.humming`).
 */
object AcrCloudClient {

    private const val PATH = "/v1/identify"
    private const val DATA_TYPE = "audio"
    private const val SIGNATURE_VERSION = "1"
    private const val USER_AGENT = "Musify/1.0"
    private const val MIN_HUMMING_SCORE = 0.45

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client = HttpClient(OkHttp) {
        install(HttpTimeout) {
            requestTimeoutMillis = 25_000
            connectTimeoutMillis = 10_000
        }
    }

    suspend fun identify(
        recording: PcmRecording,
        host: String,
        accessKey: String,
        accessSecret: String,
    ): Result<RecognizedSong?> = runCatching {
        val endpoint = endpointFor(host) ?: return@runCatching null
        if (accessKey.isBlank() || accessSecret.isBlank()) return@runCatching null
        val pcm = withContext(Dispatchers.Default) {
            val normalized = recording.resampledTo(SAMPLE_RATE)
            if (normalized.samples.isEmpty()) null else pcmBytes(normalized.samples)
        } ?: return@runCatching null
        val timestamp = System.currentTimeMillis() / 1_000
        val signature = signature(accessSecret, accessKey, timestamp)
        val response = client.submitFormWithBinaryData(
            url = "$endpoint$PATH",
            formData = formData {
                append("access_key", accessKey)
                append("data_type", DATA_TYPE)
                append("signature_version", SIGNATURE_VERSION)
                append("timestamp", timestamp.toString())
                append("signature", signature)
                append("sample_bytes", pcm.size.toString())
                append("sample", pcm, Headers.build {
                    append(HttpHeaders.ContentType, "application/octet-stream")
                    append(HttpHeaders.ContentDisposition, "filename=\"sample.raw\"")
                })
            },
        ) {
            headers.append(HttpHeaders.UserAgent, USER_AGENT)
        }
        parse(response.bodyAsText())
    }

    internal fun endpointFor(host: String): String? {
        var value = host.trim()
        if (value.isEmpty()) return null
        value = value.removePrefix("https://").removePrefix("http://").trimEnd('/')
        value = value.removeSuffix(PATH)
        value = value.trimEnd('/')
        if (value.isEmpty() || value.contains(' ') || !value.contains('.')) return null
        return "https://$value"
    }

    internal fun signature(
        accessSecret: String,
        accessKey: String,
        timestamp: Long,
        method: String = "POST",
        path: String = PATH,
        dataType: String = DATA_TYPE,
        signatureVersion: String = SIGNATURE_VERSION,
    ): String {
        val toSign = buildString {
            append(method).append('\n')
            append(path).append('\n')
            append(accessKey).append('\n')
            append(dataType).append('\n')
            append(signatureVersion).append('\n')
            append(timestamp)
        }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(accessSecret.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        return java.util.Base64.getEncoder()
            .encodeToString(mac.doFinal(toSign.toByteArray(Charsets.UTF_8)))
    }

    internal fun pcmBytes(samples: ShortArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        for (index in samples.indices) {
            val value = samples[index].toInt()
            bytes[index * 2] = (value and 0xFF).toByte()
            bytes[index * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    /**
     * Parses ACRCloud responses from `metadata.music` (exact recording match)
     * or `metadata.humming` (hum/whistle/sing match, sorted by confidence score).
     */
    internal fun parse(text: String): RecognizedSong? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val metadata = runCatching { root["metadata"]?.jsonObject }.getOrNull() ?: return null

        parseTrackList(metadata["music"] as? JsonArray, minScore = null)?.let { return it }
        return parseTrackList(metadata["humming"] as? JsonArray, minScore = MIN_HUMMING_SCORE)
    }

    private fun parseTrackList(array: JsonArray?, minScore: Double?): RecognizedSong? {
        if (array == null || array.isEmpty()) return null
        val candidates = array.mapNotNull { el ->
            val track = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            val title = track.text("title").orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            val score = track.text("score")?.toDoubleOrNull()
            if (minScore != null && score != null && score < minScore) return@mapNotNull null
            val artist = runCatching {
                (track["artists"] as? JsonArray)
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.text("name")
                    .orEmpty()
            }.getOrDefault("")
            (score ?: 1.0) to RecognizedSong(title = title, artist = artist)
        }
        return candidates.maxByOrNull { it.first }?.second
    }

    private fun JsonObject.text(key: String): String? =
        runCatching { get(key)?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim()
}
