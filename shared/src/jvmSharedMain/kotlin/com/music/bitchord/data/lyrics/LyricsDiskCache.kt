package com.music.bitchord.data.lyrics

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Persistent GZIP-compressed disk cache for lyrics, modeled after `ytm-rs/src/lyrics_cache.rs`.
 *
 * Replaying previously played tracks (and offline playback) loads word-synced karaoke lyrics
 * in a few milliseconds without touching the network.
 */
internal object LyricsDiskCache {

    @Volatile
    var cacheDir: File? = null

    private const val DIR_NAME = "lyrics_cache"
    private const val TTL_MS = 14L * 24 * 60 * 60 * 1000
    private const val MAX_ENTRIES = 500
    private const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class StoredSyllable(
        val startMs: Long,
        val endMs: Long,
        val startChar: Int,
        val endChar: Int,
    )

    @Serializable
    private data class StoredWord(
        val startMs: Long,
        val endMs: Long,
        val text: String,
        val syllables: List<StoredSyllable> = emptyList(),
    )

    @Serializable
    private data class StoredLine(
        val timeMs: Long,
        val text: String,
        val words: List<StoredWord> = emptyList(),
        val sungUntilMs: Long? = null,
        val background: StoredLine? = null,
        val alignment: String = LyricAlignment.Start.name,
    )

    @Serializable
    private data class StoredLyrics(
        val version: Int = VERSION,
        val savedAtMs: Long,
        val source: String,
        val sequenceKey: String,
        val prioritizeSyllableSync: Boolean,
        val lines: List<StoredLine>,
    )

    fun get(
        videoId: String,
        title: String,
        artist: String,
        durationSeconds: Long,
        sequence: List<LyricsSource>,
        prioritizeSyllableSync: Boolean,
    ): LyricsRepository.Result? {
        val dir = cacheDir?.let { File(it, DIR_NAME) } ?: return null
        val file = File(dir, fileName(videoId, title, artist, durationSeconds))
        if (!file.isFile) return null
        return runCatching {
            val payload = GZIPInputStream(file.inputStream().buffered()).use { stream ->
                stream.readBytes().toString(Charsets.UTF_8)
            }
            val stored = json.decodeFromString<StoredLyrics>(payload)
            if (stored.version != VERSION) {
                file.delete()
                return@runCatching null
            }
            val now = System.currentTimeMillis()
            if (now - stored.savedAtMs > TTL_MS) {
                file.delete()
                return@runCatching null
            }
            val source = LyricsSource.entries.firstOrNull { it.name == stored.source } ?: return@runCatching null
            if (source !in sequence) return@runCatching null
            val sameSettings = stored.sequenceKey == sequenceKey(sequence) &&
                stored.prioritizeSyllableSync == prioritizeSyllableSync
            val lines = stored.lines.map { it.toDomain() }
            if (lines.isEmpty()) return@runCatching null
            val hasWordSync = lines.any { it.isWordSynced }
            // Accept entries created under matching settings, OR any word-synced hit from an enabled source.
            if (!sameSettings && (!hasWordSync || !prioritizeSyllableSync)) return@runCatching null
            LyricsRepository.Result(source, lines)
        }.getOrNull()
    }

    fun put(
        videoId: String,
        title: String,
        artist: String,
        durationSeconds: Long,
        sequence: List<LyricsSource>,
        prioritizeSyllableSync: Boolean,
        result: LyricsRepository.Result,
    ) {
        if (result.lines.isEmpty()) return
        val base = cacheDir ?: return
        val dir = File(base, DIR_NAME)
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val stored = StoredLyrics(
                savedAtMs = System.currentTimeMillis(),
                source = result.source.name,
                sequenceKey = sequenceKey(sequence),
                prioritizeSyllableSync = prioritizeSyllableSync,
                lines = result.lines.map { it.toStored() },
            )
            val encoded = json.encodeToString(stored).toByteArray(Charsets.UTF_8)
            val target = File(dir, fileName(videoId, title, artist, durationSeconds))
            val tmp = File(dir, "${target.name}.tmp")
            GZIPOutputStream(tmp.outputStream().buffered()).use { it.write(encoded) }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            trimIfNeeded(dir)
        }
    }

    private fun trimIfNeeded(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json.gz") } ?: return
        if (files.size <= MAX_ENTRIES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_ENTRIES)
            .forEach { it.delete() }
    }

    private fun sequenceKey(sequence: List<LyricsSource>): String =
        sequence.joinToString(",") { it.name }

    private fun fileName(
        videoId: String,
        title: String,
        artist: String,
        durationSeconds: Long,
    ): String {
        val raw = "${videoId.trim()}|${title.lowercase()}|${artist.lowercase()}|${durationSeconds / 2L}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32) + ".json.gz"
    }

    private fun LyricLine.toStored(): StoredLine = StoredLine(
        timeMs = timeMs,
        text = text,
        words = words.map { w ->
            StoredWord(
                startMs = w.startMs,
                endMs = w.endMs,
                text = w.text,
                syllables = w.syllables.map { s ->
                    StoredSyllable(s.startMs, s.endMs, s.startChar, s.endChar)
                },
            )
        },
        sungUntilMs = sungUntilMs,
        background = background?.toStored(),
        alignment = alignment.name,
    )

    private fun StoredLine.toDomain(): LyricLine = LyricLine(
        timeMs = timeMs,
        text = text,
        words = words.map { w ->
            LyricWord(
                startMs = w.startMs,
                endMs = w.endMs,
                text = w.text,
                syllables = w.syllables.map { s ->
                    LyricSyllable(s.startMs, s.endMs, s.startChar, s.endChar)
                },
            )
        },
        sungUntilMs = sungUntilMs,
        background = background?.toDomain(),
        alignment = LyricAlignment.entries.firstOrNull { it.name == alignment } ?: LyricAlignment.Start,
    )
}
