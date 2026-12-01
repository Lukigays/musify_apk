package com.music.bitchord.audio

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ShazamClientTest {

    private lateinit var server: MockWebServer
    private lateinit var http: HttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        http = HttpClient(OkHttp)
    }

    @After
    fun tearDown() {
        http.close()
        server.shutdown()
    }

    @Test
    fun `identify posts signature and parses matched track`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "matches": [{"id": "123"}],
                      "track": {
                        "key": "55928400",
                        "title": "Blinding Lights",
                        "subtitle": "The Weeknd",
                        "images": {"coverart": "https://example.com/cover.jpg"}
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val uri = ShazamFingerprint.signature(onsetRichMixture()).toUri()
        val result = ShazamClient.identify(
            uri = uri,
            sampleRateHz = SAMPLE_RATE,
            sampleCount = SAMPLE_RATE * 5,
            endpoint = server.url("/discovery/v5/en-US/GB/iphone/-/tag").toString(),
            http = http,
        )

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertTrue(request.getHeader("X-Shazam-Platform") == "IPHONE")
        assertEquals(
            RecognizedSong(
                title = "Blinding Lights",
                artist = "The Weeknd",
                artworkUrl = "https://example.com/cover.jpg",
                shazamId = "55928400",
            ),
            result,
        )
    }

    @Test
    fun `empty matches body yields null`() {
        assertNull(ShazamClient.parse("""{"matches":[]}"""))
    }
}
