package com.music.bitchord.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AcrCloudClientTest {

    @Test
    fun `endpoint normalizes scheme trailing slash and identify suffix`() {
        assertEquals(
            "https://identify-ap-southeast-1.acrcloud.com",
            AcrCloudClient.endpointFor("https://identify-ap-southeast-1.acrcloud.com/v1/identify/"),
        )
        assertEquals(
            "https://identify-eu-west-1.acrcloud.com",
            AcrCloudClient.endpointFor("identify-eu-west-1.acrcloud.com"),
        )
        assertNull(AcrCloudClient.endpointFor("not a host"))
    }

    @Test
    fun `parses recorded music response`() {
        val payload = """
            {
              "status": {"code": 0, "msg": "Success"},
              "metadata": {
                "music": [
                  {"title": "Komang", "artists": [{"name": "Raim Laode"}]}
                ]
              }
            }
        """.trimIndent()
        assertEquals(
            RecognizedSong(title = "Komang", artist = "Raim Laode"),
            AcrCloudClient.parse(payload),
        )
    }

    @Test
    fun `parses humming response and selects highest valid score`() {
        val payload = """
            {
              "status": {"code": 0, "msg": "Success"},
              "metadata": {
                "humming": [
                  {"title": "Low Match", "artists": [{"name": "A"}], "score": "0.61"},
                  {"title": "As Long As You Love Me", "artists": [{"name": "Backstreet Boys"}], "score": "0.88"}
                ]
              }
            }
        """.trimIndent()
        assertEquals(
            RecognizedSong(title = "As Long As You Love Me", artist = "Backstreet Boys"),
            AcrCloudClient.parse(payload),
        )
    }

    @Test
    fun `rejects weak humming matches below threshold`() {
        val payload = """
            {
              "status": {"code": 0, "msg": "Success"},
              "metadata": {
                "humming": [
                  {"title": "Noise", "artists": [{"name": "Unknown"}], "score": "0.22"}
                ]
              }
            }
        """.trimIndent()
        assertNull(AcrCloudClient.parse(payload))
    }

    @Test
    fun `hmac signature is non empty base64`() {
        val sig = AcrCloudClient.signature("secret", "key", 1_700_000_000L)
        assertNotNull(sig)
        assertEquals(28, sig.length)
    }
}
