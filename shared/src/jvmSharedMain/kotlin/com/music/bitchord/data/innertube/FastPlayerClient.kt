package com.music.bitchord.data.innertube

import com.music.bitchord.data.Http
import com.music.bitchord.data.MonotonicClock
import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Direct, unciphered `/player` resolver modeled on `ytm-rs`'s `visionOS` + `IOS_PRODUCER` path.
 *
 * Returns plain audio stream URLs (Opus 251/250/249 and AAC 140/139) in a single JSON POST
 * without QuickJS player-JS solving, WebView PoTokens, or watch-page HTML scraping — cutting
 * cold stream resolution from seconds to ~70-150 ms.
 *
 * When a track requires authentication (age gate, user upload, 256 kbps Premium Opus) or the
 * current network cuts off `VISIONOS` URLs at 1 MiB, this returns `null` / retires cleanly so
 * [StreamResolver] immediately falls through to [InnerTubeXResolver] and NewPipe.
 */
internal object FastPlayerClient {

    private const val TAG = "Musify"
    private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val ORIGIN = "https://www.youtube.com"
    private const val CALL_TIMEOUT_SECONDS = 6L
    private const val MAX_MINTED = 256
    private const val EXCLUDE_TTL_MS = 10 * 60 * 1000L

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }

    private data class Profile(
        val name: String,
        val id: String,
        val version: String,
        val userAgent: String,
        val deviceModel: String,
        val osName: String,
        val osVersion: String,
    ) {
        fun mediaHeaders(): Map<String, String> = mapOf("User-Agent" to userAgent)
    }

    private val VISIONOS = Profile(
        name = "VISIONOS",
        id = "101",
        version = "1.02",
        userAgent =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        deviceModel = "RealityDevice17,1",
        osName = "visionOS",
        osVersion = "26.5.23O471",
    )

    private val IOS_PRODUCER = Profile(
        name = "IOS_PRODUCER",
        id = "92",
        version = "0.147.945",
        userAgent =
            "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        deviceModel = "iPhone16,2",
        osName = "iPhone",
        osVersion = "18.3.2.22D82",
    )

    data class MintedStream(
        val videoId: String,
        val url: String,
        val kbps: Int,
        val mimeType: String,
        val loudnessDb: Double?,
        val clientName: String,
        val headers: Map<String, String>,
    )

    private val fastHttp by lazy {
        Http.client.newBuilder()
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    private val minted = ConcurrentHashMap<String, MintedStream>()
    private val excluded = ConcurrentHashMap<String, Long>()

    @Volatile
    var sessionVerifiedPastAuthBoundary: Boolean = false

    @Volatile
    var sessionCutOff: Boolean = false

    fun headersFor(url: String): Map<String, String>? = minted[url]?.headers

    fun isMintedUrl(url: String): Boolean = minted.containsKey(url)

    fun isExcluded(videoId: String): Boolean {
        val until = excluded[videoId] ?: return false
        if (MonotonicClock.nowMs() < until) return true
        excluded.remove(videoId, until)
        return false
    }

    fun exclude(videoId: String) {
        if (excluded.size >= MAX_MINTED) excluded.clear()
        excluded[videoId] = MonotonicClock.nowMs() + EXCLUDE_TTL_MS
    }

    /**
     * Records a CDN refusal on a URL minted by [FastPlayerClient]. Returns the associated
     * `videoId` if [url] came from here, or `null` otherwise.
     */
    fun onRefused(url: String, responseCode: Int): String? {
        val entry = minted.remove(url) ?: return null
        exclude(entry.videoId)
        sessionVerifiedPastAuthBoundary = false
        if (responseCode == 403 && entry.clientName == VISIONOS.name) {
            sessionCutOff = true
            TrackLog.w(TAG, "FastPlayerClient VISIONOS cut off with HTTP 403; switching session to InnerTubeX")
        }
        return entry.videoId
    }

    fun onSessionChanged() {
        sessionVerifiedPastAuthBoundary = false
        sessionCutOff = false
        excluded.clear()
    }

    suspend fun resolve(
        videoId: String,
        maxKbps: Int,
        requireM4a: Boolean = false,
    ): MintedStream? = withContext(Dispatchers.IO) {
        if (sessionCutOff || isExcluded(videoId)) return@withContext null

        val visitorData = runCatching { Innertube.ensureVisitorData() }.getOrNull()
        val first = fetchPlayer(videoId, visitorData, VISIONOS)
        if (first != null) {
            val status = first["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.contentOrNull
            if (status == "OK") {
                val parsed = parseAudioStream(first, videoId, VISIONOS, maxKbps, requireM4a)
                if (parsed != null) {
                    remember(parsed)
                    return@withContext parsed
                }
            } else if (status == "UNPLAYABLE" || status == "CONTENT_CHECK_REQUIRED") {
                // Made-for-Kids content is rejected by VISIONOS with UNPLAYABLE, whereas
                // IOS_PRODUCER serves direct unciphered AAC for it.
                val kids = fetchPlayer(videoId, visitorData, IOS_PRODUCER)
                if (kids != null) {
                    val kidsStatus =
                        kids["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.contentOrNull
                    if (kidsStatus == "OK") {
                        val parsed = parseAudioStream(kids, videoId, IOS_PRODUCER, maxKbps, requireM4a = true)
                        if (parsed != null) {
                            remember(parsed)
                            return@withContext parsed
                        }
                    }
                }
            }
        }
        null
    }

    private fun remember(stream: MintedStream) {
        if (minted.size >= MAX_MINTED) minted.clear()
        minted[stream.url] = stream
    }

    private fun fetchPlayer(
        videoId: String,
        visitorData: String?,
        profile: Profile,
    ): JsonObject? {
        val body = buildPayloadJson(videoId, visitorData, profile)
        val builder = Request.Builder()
            .url(PLAYER_URL)
            .post(body.toRequestBody(JSON_MEDIA))
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.id)
            .header("X-YouTube-Client-Version", profile.version)
            .header("Origin", ORIGIN)
        if (!visitorData.isNullOrBlank()) {
            builder.header("X-Goog-Visitor-Id", visitorData)
        }
        return try {
            fastHttp.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    TrackLog.d(TAG, "FastPlayerClient ${profile.name} HTTP ${response.code} for $videoId")
                    return null
                }
                val text = response.body?.string() ?: return null
                json.parseToJsonElement(text).jsonObject
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.d(TAG, "FastPlayerClient ${profile.name} failed for $videoId: ${e.message}")
            null
        }
    }

    private fun buildPayloadJson(videoId: String, visitorData: String?, profile: Profile): String {
        val visitorField = if (!visitorData.isNullOrBlank()) {
            ""","visitorData":"${escapeJson(visitorData)}""""
        } else {
            ""
        }
        return """{"context":{"client":{"clientName":"${profile.name}","clientVersion":"${profile.version}","deviceMake":"Apple","deviceModel":"${profile.deviceModel}","userAgent":"${escapeJson(profile.userAgent)}","osName":"${profile.osName}","osVersion":"${profile.osVersion}","hl":"en","gl":"US"$visitorField}},"videoId":"${escapeJson(videoId)}","contentCheckOk":true,"racyCheckOk":true}"""
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    internal fun parseAudioStream(
        response: JsonObject,
        videoId: String,
        clientName: String,
        headers: Map<String, String>,
        maxKbps: Int,
        requireM4a: Boolean,
    ): MintedStream? {
        val streamingData = response["streamingData"] as? JsonObject ?: return null
        val adaptive = streamingData["adaptiveFormats"] as? JsonArray ?: return null
        val formats = adaptive.mapNotNull { it as? JsonObject }
        if (formats.isEmpty()) return null

        val itags = if (requireM4a) listOf(140, 139) else listOf(251, 250, 249, 140, 139)
        data class Candidate(
            val itag: Int,
            val url: String,
            val kbps: Int,
            val mimeType: String,
            val loudnessDb: Double?,
        )

        val candidates = itags.mapNotNull { itag ->
            val fmt = pickOriginalFormat(formats, itag) ?: return@mapNotNull null
            val url = fmt["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val mimeType = fmt["mimeType"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: if (itag >= 249) "audio/webm; codecs=\"opus\"" else "audio/mp4; codecs=\"mp4a.40.2\""
            val bitrateBps = fmt["averageBitrate"]?.jsonPrimitive?.longOrNull
                ?: fmt["bitrate"]?.jsonPrimitive?.longOrNull
                ?: 0L
            val kbps = (bitrateBps / 1000L).toInt().coerceAtLeast(1)
            Candidate(
                itag = itag,
                url = url,
                kbps = kbps,
                mimeType = mimeType,
                loudnessDb = extractLoudnessDb(response, fmt),
            )
        }
        if (candidates.isEmpty()) return null

        val underCeiling = candidates.filter { it.kbps <= maxKbps }
        val chosen = if (underCeiling.isNotEmpty()) {
            // Prefer highest-ranked itag (251 Opus / 140 AAC) within the listener's ceiling.
            underCeiling.first()
        } else {
            candidates.minBy { it.kbps }
        }

        return MintedStream(
            videoId = videoId,
            url = chosen.url,
            kbps = chosen.kbps,
            mimeType = chosen.mimeType,
            loudnessDb = chosen.loudnessDb,
            clientName = clientName,
            headers = headers,
        )
    }

    private fun parseAudioStream(
        response: JsonObject,
        videoId: String,
        profile: Profile,
        maxKbps: Int,
        requireM4a: Boolean,
    ): MintedStream? = parseAudioStream(
        response = response,
        videoId = videoId,
        clientName = profile.name,
        headers = profile.mediaHeaders(),
        maxKbps = maxKbps,
        requireM4a = requireM4a,
    )

    private fun pickOriginalFormat(formats: List<JsonObject>, itag: Int): JsonObject? {
        val matching = formats.filter { it["itag"]?.jsonPrimitive?.intOrNull == itag }
        if (matching.isEmpty()) return null
        return matching.firstOrNull { isOriginalAudio(it["xtags"]?.jsonPrimitive?.contentOrNull) }
            ?: matching.firstOrNull {
                (it["audioTrack"] as? JsonObject)?.get("audioIsDefault")?.jsonPrimitive?.booleanOrNull == true
            }
            ?: matching.first()
    }

    /**
     * `xtags` encodes URL-safe base64 protobuf key/value pairs; original audio carries
     * `\x05acont\x12\x08original` while AI dubs carry `dubbed` / `dubbed-auto`.
     */
    internal fun isOriginalAudio(xtags: String?): Boolean {
        if (xtags.isNullOrBlank()) return false
        val bytes = try {
            Base64.getUrlDecoder().decode(xtags.trimEnd('='))
        } catch (_: IllegalArgumentException) {
            return false
        }
        val marker = ORIGINAL_XTAGS_PAIR
        if (bytes.size < marker.size) return false
        outer@ for (i in 0..(bytes.size - marker.size)) {
            for (j in marker.indices) {
                if (bytes[i + j] != marker[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun extractLoudnessDb(response: JsonObject, format: JsonObject): Double? {
        format["loudnessDb"]?.jsonPrimitive?.doubleOrNull?.let { return it }
        val audioConfig = (response["playerConfig"] as? JsonObject)?.get("audioConfig") as? JsonObject
            ?: return null
        val track = audioConfig["trackAbsoluteLoudnessLkfs"]?.jsonPrimitive?.doubleOrNull
            ?: audioConfig["perceptualLoudnessDb"]?.jsonPrimitive?.doubleOrNull
            ?: return null
        val target = audioConfig["loudnessTargetLkfs"]?.jsonPrimitive?.doubleOrNull ?: -14.0
        return track - target
    }

    private val ORIGINAL_XTAGS_PAIR = byteArrayOf(
        0x05,
        'a'.code.toByte(), 'c'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 't'.code.toByte(),
        0x12,
        0x08,
        'o'.code.toByte(), 'r'.code.toByte(), 'i'.code.toByte(), 'g'.code.toByte(),
        'i'.code.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'l'.code.toByte(),
    )

    private val JsonElement.contentOrNull: String?
        get() = runCatching {
            val primitive = jsonPrimitive
            if (primitive.isString) primitive.content else null
        }.getOrNull()
}
