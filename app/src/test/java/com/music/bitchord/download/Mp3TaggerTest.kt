package com.music.bitchord.download

import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.WORD_LYRICS_FIELD
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp3TaggerTest {

    private fun fakeMpegFrames(): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00,
        0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88.toByte(),
    )

    private fun ByteArray.indexOfBytes(needle: ByteArray): Int {
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    @Test
    fun `mp3 tagging prepends ID3v2_3 frames, preserves mpeg audio, and roundtrips lyrics`() {
        val frames = fakeMpegFrames()
        val lrc = "[00:01.00]first line\n[00:05.00]second line"
        val words = "[00:01.00]<00:01.00>first <00:01.50>line"
        val cover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

        val tagged = Mp3Tagger.tag(
            bytes = frames,
            title = "Test Track",
            artist = "Test Artist",
            album = "Test Album",
            lyrics = lrc,
            cover = cover,
            coverMime = "image/jpeg",
            wordLyrics = words,
        )

        assertEquals('I'.code.toByte(), tagged[0])
        assertEquals('D'.code.toByte(), tagged[1])
        assertEquals('3'.code.toByte(), tagged[2])
        assertEquals(3.toByte(), tagged[3]) // ID3v2.3

        val audioStart = Mp3Tagger.existingTagEnd(tagged)!!
        assertArrayEquals(frames, tagged.copyOfRange(audioStart, tagged.size))

        assertTrue(tagged.indexOfBytes("TIT2".toByteArray(Charsets.ISO_8859_1)) >= 10)
        assertTrue(tagged.indexOfBytes("TPE1".toByteArray(Charsets.ISO_8859_1)) >= 10)
        assertTrue(tagged.indexOfBytes("TALB".toByteArray(Charsets.ISO_8859_1)) >= 10)
        assertTrue(tagged.indexOfBytes("USLT".toByteArray(Charsets.ISO_8859_1)) >= 10)
        assertTrue(tagged.indexOfBytes("TXXX".toByteArray(Charsets.ISO_8859_1)) >= 10)
        assertTrue(tagged.indexOfBytes("APIC".toByteArray(Charsets.ISO_8859_1)) >= 10)
        assertTrue(tagged.indexOfBytes(WORD_LYRICS_FIELD.toByteArray(Charsets.UTF_16LE)) >= 10)
        assertTrue(tagged.indexOfBytes(cover) >= 10)

        assertEquals(lrc, EmbeddedLyrics.fromBytes(tagged))
    }

    @Test
    fun `mp3 tagging replaces existing ID3v2 header without corrupting mpeg frames`() {
        val frames = fakeMpegFrames()
        val firstPass = Mp3Tagger.tag(
            bytes = frames,
            title = "Old Title",
            artist = "Old Artist",
            album = null,
            lyrics = "[00:01.00]old",
            cover = null,
            coverMime = "image/jpeg",
        )
        val secondPass = Mp3Tagger.tag(
            bytes = firstPass,
            title = "New Title",
            artist = "New Artist",
            album = "New Album",
            lyrics = "[00:02.00]updated lyrics",
            cover = null,
            coverMime = "image/jpeg",
        )

        val audioStart = Mp3Tagger.existingTagEnd(secondPass)!!
        assertArrayEquals(frames, secondPass.copyOfRange(audioStart, secondPass.size))
        assertEquals("[00:02.00]updated lyrics", EmbeddedLyrics.fromBytes(secondPass))
        assertTrue(secondPass.indexOfBytes("Old Title".toByteArray(Charsets.UTF_16LE)) == -1)
    }

    @Test
    fun `mp3 tagging returns input unchanged when there is nothing to write`() {
        val frames = fakeMpegFrames()
        val result = Mp3Tagger.tag(frames, "  ", "", null, null, null, "image/jpeg")
        assertSame(frames, result)
    }
}
