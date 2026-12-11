package com.music.bitchord.download

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.DownloadFormat
import com.music.bitchord.playback.VarispeedPreset
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadOptionsFormatTest {

    private val song = Song(
        videoId = "id1",
        title = "Midnight City",
        artist = "M83",
        thumbnailUrl = null,
    )

    @Test
    fun `mp3 maps to audio mpeg storable`() {
        val storable = DownloadStore.storable("mp3")
        assertEquals("mp3", storable?.extension)
        assertEquals("audio/mpeg", storable?.mimeType)
    }

    @Test
    fun `fileNameFor appends sound style suffix when preset is active`() {
        assertEquals(
            "M83 - Midnight City.mp3",
            DownloadStore.fileNameFor(song, "mp3", VarispeedPreset.OFF),
        )
        assertEquals(
            "M83 - Midnight City (Slowed + reverb).mp3",
            DownloadStore.fileNameFor(song, "mp3", VarispeedPreset.SLOWED_REVERB),
        )
        assertEquals(
            "M83 - Midnight City (8D).flac",
            DownloadStore.fileNameFor(song, "flac", VarispeedPreset.EIGHT_D),
        )
        assertEquals(
            "M83 - Midnight City (Concert).wav",
            DownloadStore.fileNameFor(song, "wav", VarispeedPreset.CONCERT),
        )
    }

    @Test
    fun `resolveTargetFormat falls back from Original to M4A when sound style is active`() {
        assertEquals(
            DownloadFormat.ORIGINAL,
            AudioDownloadConverter.resolveTargetFormat(DownloadFormat.ORIGINAL, VarispeedPreset.OFF),
        )
        assertEquals(
            DownloadFormat.M4A,
            AudioDownloadConverter.resolveTargetFormat(DownloadFormat.ORIGINAL, VarispeedPreset.EIGHT_D),
        )
        assertEquals(
            DownloadFormat.MP3,
            AudioDownloadConverter.resolveTargetFormat(DownloadFormat.MP3, VarispeedPreset.CONCERT),
        )
        assertEquals(
            DownloadFormat.FLAC,
            AudioDownloadConverter.resolveTargetFormat(DownloadFormat.FLAC, VarispeedPreset.OFF),
        )
    }

    @Test
    fun `convertedDownloadBadge summarizes format and active sound style`() {
        assertEquals(
            "MP3 · 320 kbps",
            convertedDownloadBadge(DownloadFormat.MP3, VarispeedPreset.OFF),
        )
        assertEquals(
            "MP3 · 320 kbps · Slowed + reverb",
            convertedDownloadBadge(DownloadFormat.MP3, VarispeedPreset.SLOWED_REVERB),
        )
        assertEquals(
            "FLAC · 8D",
            convertedDownloadBadge(DownloadFormat.FLAC, VarispeedPreset.EIGHT_D),
        )
        assertEquals(
            "WAV · Nightcore",
            convertedDownloadBadge(DownloadFormat.WAV, VarispeedPreset.NIGHTCORE),
        )
    }

    @Test
    fun `download options preserve explicit save destination independently of format and style`() {
        val toPhone = DownloadOptions(
            format = DownloadFormat.MP3,
            soundStyle = VarispeedPreset.SLOWED_REVERB,
            saveToDevice = true,
        )
        val inAppOnly = DownloadOptions(
            format = DownloadFormat.ORIGINAL,
            soundStyle = VarispeedPreset.OFF,
            saveToDevice = false,
        )
        assertEquals(true, toPhone.saveToDevice)
        assertEquals(false, inAppOnly.saveToDevice)
    }
}
