package com.music.bitchord.data.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FastPlayerClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `prefers original audio over AI dub via xtags and falls back to audioIsDefault`() {
        val originalXtags = Base64.getUrlEncoder().withoutPadding().encodeToString(
            byteArrayOf(
                0x05, 'a'.code.toByte(), 'c'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 't'.code.toByte(),
                0x12, 0x08, 'o'.code.toByte(), 'r'.code.toByte(), 'i'.code.toByte(), 'g'.code.toByte(),
                'i'.code.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'l'.code.toByte(),
            ),
        )
        val dubbedXtags = Base64.getUrlEncoder().withoutPadding().encodeToString(
            byteArrayOf(
                0x05, 'a'.code.toByte(), 'c'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 't'.code.toByte(),
                0x12, 0x06, 'd'.code.toByte(), 'u'.code.toByte(), 'b'.code.toByte(), 'b'.code.toByte(),
                'e'.code.toByte(), 'd'.code.toByte(),
            ),
        )
        assertTrue(FastPlayerClient.isOriginalAudio(originalXtags))
        assertFalse(FastPlayerClient.isOriginalAudio(dubbedXtags))

        val payload = json.parseToJsonElement(
            """
            {
              "playerConfig": {
                "audioConfig": {
                  "trackAbsoluteLoudnessLkfs": -11.5,
                  "loudnessTargetLkfs": -14.0
                }
              },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 251,
                    "url": "https://rr1.googlevideo.com/videoplayback?id=dub",
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 135000,
                    "xtags": "$dubbedXtags"
                  },
                  {
                    "itag": 251,
                    "url": "https://rr1.googlevideo.com/videoplayback?id=orig",
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 136000,
                    "xtags": "$originalXtags"
                  },
                  {
                    "itag": 140,
                    "url": "https://rr1.googlevideo.com/videoplayback?id=aac",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": 129000
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val picked = FastPlayerClient.parseAudioStream(
            response = payload,
            videoId = "abc",
            clientName = "VISIONOS",
            headers = mapOf("User-Agent" to "UA"),
            maxKbps = Int.MAX_VALUE,
            requireM4a = false,
        )
        assertNotNull(picked)
        assertEquals("https://rr1.googlevideo.com/videoplayback?id=orig", picked.url)
        assertEquals(136, picked.kbps)
        assertEquals(2.5, picked.loudnessDb ?: 0.0, 0.001)

        val m4a = FastPlayerClient.parseAudioStream(
            response = payload,
            videoId = "abc",
            clientName = "VISIONOS",
            headers = mapOf("User-Agent" to "UA"),
            maxKbps = Int.MAX_VALUE,
            requireM4a = true,
        )
        assertNotNull(m4a)
        assertEquals("https://rr1.googlevideo.com/videoplayback?id=aac", m4a.url)
    }

    @Test
    fun `respects bitrate ceiling and excludes ciphered formats without url`() {
        val payload = json.parseToJsonElement(
            """
            {
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 251,
                    "url": "https://rr1.googlevideo.com/videoplayback?id=high",
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 140000
                  },
                  {
                    "itag": 250,
                    "url": "https://rr1.googlevideo.com/videoplayback?id=low",
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 60000
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val capped = FastPlayerClient.parseAudioStream(
            response = payload,
            videoId = "xyz",
            clientName = "VISIONOS",
            headers = emptyMap(),
            maxKbps = 64,
            requireM4a = false,
        )
        assertNotNull(capped)
        assertEquals("https://rr1.googlevideo.com/videoplayback?id=low", capped.url)

        val cipheredOnly = json.parseToJsonElement(
            """{"streamingData":{"adaptiveFormats":[{"itag":251,"signatureCipher":"s=abc"}]}}""",
        ).jsonObject
        assertNull(
            FastPlayerClient.parseAudioStream(
                response = cipheredOnly,
                videoId = "xyz",
                clientName = "VISIONOS",
                headers = emptyMap(),
                maxKbps = Int.MAX_VALUE,
                requireM4a = false,
            ),
        )
    }
}
