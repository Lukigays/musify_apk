package com.music.bitchord.data

import android.content.Context
import com.music.bitchord.data.model.HomeShelf
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persistent stale-while-revalidate cache for the Home feed.
 *
 * Launching with a warm cache paints [MainViewModel]'s Home tab from local storage within a few
 * milliseconds instead of blocking on cold Innertube `/browse` round-trips, while the fresh feed
 * loads silently in parallel and replaces the snapshot once ready.
 */
object HomeFeedCache {

    private const val FILE_NAME = "home_feed_cache.json"
    private const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    @Serializable
    data class StoredHome(
        val listener: String? = null,
        val savedAtMs: Long,
        val shelves: List<HomeShelf>,
        val continuation: String? = null,
    )

    fun read(
        context: Context,
        listener: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): StoredHome? = read(File(context.filesDir, FILE_NAME), listener, nowMs)

    internal fun read(
        file: File,
        listener: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): StoredHome? {
        if (!file.isFile) return null
        val stored = runCatching { json.decodeFromString(StoredHome.serializer(), file.readText()) }
            .getOrNull()
            ?: return null
        if (stored.listener != listener) return null
        if (stored.shelves.isEmpty()) return null
        if (nowMs - stored.savedAtMs > MAX_AGE_MS) return null
        return stored
    }

    fun write(
        context: Context,
        listener: String?,
        shelves: List<HomeShelf>,
        continuation: String?,
        nowMs: Long = System.currentTimeMillis(),
    ) = write(File(context.filesDir, FILE_NAME), listener, shelves, continuation, nowMs)

    internal fun write(
        file: File,
        listener: String?,
        shelves: List<HomeShelf>,
        continuation: String?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (shelves.isEmpty()) return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            val payload = json.encodeToString(
                StoredHome.serializer(),
                StoredHome(
                    listener = listener,
                    savedAtMs = nowMs,
                    shelves = shelves,
                    continuation = continuation,
                ),
            )
            tmp.writeText(payload)
            if (!tmp.renameTo(file)) {
                file.writeText(payload)
                tmp.delete()
            }
        }
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }
}
