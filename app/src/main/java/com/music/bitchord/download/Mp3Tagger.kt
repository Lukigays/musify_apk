package com.music.bitchord.download

import com.music.bitchord.data.lyrics.WORD_LYRICS_FIELD
import java.io.ByteArrayOutputStream

/**
 * Prepends / replaces an ID3v2.3 metadata tag on an MP3 file so title, artist,
 * album, synced/plain lyrics, and JPEG/PNG album artwork travel with the file
 * into MediaStore, file managers, car stereos, and third-party players.
 *
 * Uses UTF-16LE with BOM (text encoding `0x01`) for text frames (`TIT2`, `TPE1`,
 * `TALB`, `USLT`, `TXXX`), which is universally supported by Android
 * `MediaMetadataRetriever`, [com.music.bitchord.data.lyrics.EmbeddedLyrics],
 * Windows, macOS, and automotive head units.
 */
object Mp3Tagger {

    private val MAGIC = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte())

    class Rewrite(val metadata: ByteArray, val audioStart: Int)

    fun tag(
        bytes: ByteArray,
        title: String,
        artist: String,
        album: String?,
        lyrics: String?,
        cover: ByteArray?,
        coverMime: String,
        wordLyrics: String? = null,
    ): ByteArray = runCatching {
        val done = header(bytes, title, artist, album, lyrics, cover, coverMime, wordLyrics)
            ?: return@runCatching bytes
        val audioLen = (bytes.size - done.audioStart).coerceAtLeast(0)
        val out = ByteArrayOutputStream(done.metadata.size + audioLen)
        out.write(done.metadata)
        if (audioLen > 0) out.write(bytes, done.audioStart, audioLen)
        out.toByteArray()
    }.getOrDefault(bytes)

    /**
     * Builds an ID3v2.3 header block for [head] and locates where the raw MPEG
     * audio frames begin in [head] (skipping any existing ID3v2 header).
     */
    fun header(
        head: ByteArray,
        title: String,
        artist: String,
        album: String?,
        lyrics: String?,
        cover: ByteArray?,
        coverMime: String,
        wordLyrics: String? = null,
    ): Rewrite? {
        val frames = buildFrames(title, artist, album, lyrics, cover, coverMime, wordLyrics)
        if (frames.isEmpty()) return null
        val audioStart = existingTagEnd(head) ?: return null
        val tagBytes = buildId3v23(frames)
        return Rewrite(tagBytes, audioStart)
    }

    /** Returns the byte offset after an existing ID3v2 header, or 0 if none, or null if truncated. */
    internal fun existingTagEnd(head: ByteArray): Int? {
        if (head.size < 3 || head[0] != MAGIC[0] || head[1] != MAGIC[1] || head[2] != MAGIC[2]) {
            return 0
        }
        if (head.size < 10) return null
        val bodySize = syncsafeInt(head, 6)
        val hasFooter = (head[5].toInt() and 0x10) != 0
        val end = 10 + bodySize + (if (hasFooter) 10 else 0)
        return end.coerceAtLeast(10)
    }

    private fun buildFrames(
        title: String,
        artist: String,
        album: String?,
        lyrics: String?,
        cover: ByteArray?,
        coverMime: String,
        wordLyrics: String?,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (title.isNotBlank()) writeTextFrame(out, "TIT2", title)
        if (artist.isNotBlank()) writeTextFrame(out, "TPE1", artist)
        if (!album.isNullOrBlank()) writeTextFrame(out, "TALB", album)
        if (!lyrics.isNullOrBlank()) writeUsltFrame(out, lyrics)
        if (!wordLyrics.isNullOrBlank()) writeTxxxFrame(out, WORD_LYRICS_FIELD, wordLyrics)
        if (cover != null && cover.isNotEmpty()) writeApicFrame(out, cover, coverMime)
        return out.toByteArray()
    }

    private fun buildId3v23(frames: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(10 + frames.size)
        out.write(MAGIC)
        out.write(0x03) // ID3v2.3
        out.write(0x00)
        out.write(0x00) // flags
        writeSyncsafeInt(out, frames.size)
        out.write(frames)
        return out.toByteArray()
    }

    private fun writeTextFrame(out: ByteArrayOutputStream, id: String, value: String) {
        val encoded = utf16LeWithBom(value)
        writeFrameHeader(out, id, 1 + encoded.size)
        out.write(0x01) // UTF-16 with BOM
        out.write(encoded)
    }

    private fun writeUsltFrame(out: ByteArrayOutputStream, lyrics: String) {
        val encoded = utf16LeWithBom(lyrics)
        // 1 (encoding) + 3 ("eng") + 2 (empty UTF-16 null terminator) + text
        writeFrameHeader(out, "USLT", 1 + 3 + 2 + encoded.size)
        out.write(0x01)
        out.write('e'.code)
        out.write('n'.code)
        out.write('g'.code)
        out.write(0x00)
        out.write(0x00)
        out.write(encoded)
    }

    private fun writeTxxxFrame(out: ByteArrayOutputStream, description: String, value: String) {
        val descBytes = utf16LeWithBom(description)
        val valBytes = utf16LeWithBom(value)
        writeFrameHeader(out, "TXXX", 1 + descBytes.size + 2 + valBytes.size)
        out.write(0x01)
        out.write(descBytes)
        out.write(0x00)
        out.write(0x00)
        out.write(valBytes)
    }

    private fun writeApicFrame(out: ByteArrayOutputStream, cover: ByteArray, mime: String) {
        val safeMime = mime.ifBlank { "image/jpeg" }.toByteArray(Charsets.ISO_8859_1)
        // 1 (encoding=0) + mime + 1 (null) + 1 (picType=3 Front Cover) + 1 (empty desc null) + image
        writeFrameHeader(out, "APIC", 1 + safeMime.size + 1 + 1 + 1 + cover.size)
        out.write(0x00) // ISO-8859-1 MIME + description
        out.write(safeMime)
        out.write(0x00)
        out.write(0x03) // Cover (front)
        out.write(0x00)
        out.write(cover)
    }

    private fun writeFrameHeader(out: ByteArrayOutputStream, id: String, size: Int) {
        out.write(id.toByteArray(Charsets.ISO_8859_1))
        out.write((size ushr 24) and 0xFF)
        out.write((size ushr 16) and 0xFF)
        out.write((size ushr 8) and 0xFF)
        out.write(size and 0xFF)
        out.write(0x00)
        out.write(0x00)
    }

    private fun utf16LeWithBom(text: String): ByteArray {
        val raw = text.toByteArray(Charsets.UTF_16LE)
        val out = ByteArray(2 + raw.size)
        out[0] = 0xFF.toByte()
        out[1] = 0xFE.toByte()
        raw.copyInto(out, 2)
        return out
    }

    private fun writeSyncsafeInt(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 21) and 0x7F)
        out.write((value ushr 14) and 0x7F)
        out.write((value ushr 7) and 0x7F)
        out.write(value and 0x7F)
    }

    private fun syncsafeInt(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0x7F) shl 21) or
            ((b[offset + 1].toInt() and 0x7F) shl 14) or
            ((b[offset + 2].toInt() and 0x7F) shl 7) or
            (b[offset + 3].toInt() and 0x7F)
}
