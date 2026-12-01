package com.music.bitchord.audio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File

/**
 * Persistent local cache of learned melody contours so songs recognized once
 * can be matched offline when hummed or whistled again.
 */
class MelodySignatureStore(private val file: File? = melodySignatureFile()) {

    data class Memory(
        val song: RecognizedSong,
        val contour: MelodyContour,
        val learnedAt: Long,
    )

    private val lock = Any()
    private val memories = LinkedHashMap<String, Memory>()
    private var loaded = false

    val size: Int
        get() = synchronized(lock) {
            load()
            memories.size
        }

    fun remember(song: RecognizedSong, contour: MelodyContour) {
        if (contour.isEmpty || song.title.isBlank()) return
        synchronized(lock) {
            load()
            val key = keyOf(song)
            memories.remove(key)
            memories[key] = Memory(song, contour, System.currentTimeMillis())
            while (memories.size > MAX_ENTRIES) {
                val oldest = memories.keys.firstOrNull() ?: break
                memories.remove(oldest)
            }
            save()
        }
    }

    fun recall(
        contour: MelodyContour,
        threshold: Float = MelodyContours.MATCH_THRESHOLD,
        limit: Int = 3,
    ): List<RecognizedSong> {
        if (contour.isEmpty) return emptyList()
        val known = synchronized(lock) {
            load()
            memories.values.toList()
        }
        return known
            .map { memory -> memory.song to MelodyContours.similarity(contour, memory.contour) }
            .filter { (_, score) -> score >= threshold }
            .sortedByDescending { (_, score) -> score }
            .take(limit)
            .map { (song, _) -> song }
    }

    fun clear() {
        synchronized(lock) {
            memories.clear()
            loaded = true
            save()
        }
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val target = file ?: return
        val text = runCatching { target.takeIf(File::isFile)?.readText() }.getOrNull() ?: return
        val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val entries = runCatching { root["entries"]?.jsonArray }.getOrNull() ?: return
        for (element in entries) {
            val entry = runCatching { element.jsonObject }.getOrNull() ?: continue
            val title = entry.text("title") ?: continue
            val intervals = runCatching {
                entry["intervals"]?.jsonArray?.map { it.jsonPrimitive.int }
            }.getOrNull() ?: continue
            if (intervals.isEmpty()) continue
            val song = RecognizedSong(
                title = title,
                artist = entry.text("artist").orEmpty(),
                artworkUrl = entry.text("artwork"),
                shazamId = entry.text("shazamId"),
            )
            val learnedAt = runCatching { entry["learnedAt"]?.jsonPrimitive?.longOrNull }.getOrNull() ?: 0L
            memories[keyOf(song)] = Memory(song, MelodyContour(intervals), learnedAt)
        }
    }

    private fun save() {
        val target = file ?: return
        runCatching {
            target.parentFile?.mkdirs()
            val root = buildJsonObject {
                put("version", VERSION)
                putJsonArray("entries") {
                    memories.values.forEach { memory ->
                        addJsonObject {
                            put("title", memory.song.title)
                            put("artist", memory.song.artist)
                            memory.song.artworkUrl?.let { put("artwork", it) }
                            memory.song.shazamId?.let { put("shazamId", it) }
                            put("learnedAt", memory.learnedAt)
                            putJsonArray("intervals") {
                                memory.contour.intervals.forEach { add(it) }
                            }
                        }
                    }
                }
            }
            val temporary = File(target.parentFile, target.name + ".tmp")
            temporary.writeText(root.toString())
            if (!temporary.renameTo(target)) {
                target.delete()
                temporary.renameTo(target)
            }
        }
    }

    private fun keyOf(song: RecognizedSong): String =
        (song.title.trim() + "\u0000" + song.artist.trim()).lowercase()

    private fun kotlinx.serialization.json.JsonObject.text(key: String): String? =
        runCatching { get(key)?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim()?.ifBlank { null }

    private companion object {
        const val VERSION = 1
        const val MAX_ENTRIES = 64
    }
}

expect fun melodySignatureFile(): File?
