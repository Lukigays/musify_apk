package com.music.bitchord.playback.smart

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Process-wide persistence for custom per-pair DJ transitions, per-playlist Mix mode,
 * and playlist DJ sorting preferences (`BPM` / `Camelot`).
 */
object CustomMixStore {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var file: File? = null
    private val lock = Any()
    private val _state = MutableStateFlow(CustomMixState())
    val state: StateFlow<CustomMixState> = _state.asStateFlow()

    /** Hook invoked when a transition override changes so live planners / previews refresh immediately. */
    @Volatile
    var onTransitionChanged: ((outId: String, inId: String) -> Unit)? = null

    fun init(context: Context) {
        synchronized(lock) {
            if (file != null) return
            val target = File(context.applicationContext.filesDir, "custom_mixes.json")
            file = target
            if (target.exists()) {
                runCatching {
                    val parsed = json.decodeFromString(CustomMixState.serializer(), target.readText())
                    _state.value = parsed
                }
            }
        }
    }

    fun getTransition(outId: String, inId: String): CustomTransitionSpec? {
        if (outId.isBlank() || inId.isBlank()) return null
        return _state.value.transitions[CustomTransitionSpec.pairKey(outId, inId)]
    }

    fun saveTransition(spec: CustomTransitionSpec) {
        if (spec.outId.isBlank() || spec.inId.isBlank()) return
        synchronized(lock) {
            val cur = _state.value
            val key = spec.pairKey()
            val updated = cur.copy(
                transitions = cur.transitions + (key to spec.copy(updatedAtMs = System.currentTimeMillis())),
            )
            _state.value = updated
            persistLocked(updated)
        }
        onTransitionChanged?.invoke(spec.outId, spec.inId)
    }

    fun resetTransition(outId: String, inId: String) {
        if (outId.isBlank() || inId.isBlank()) return
        synchronized(lock) {
            val cur = _state.value
            val key = CustomTransitionSpec.pairKey(outId, inId)
            if (key !in cur.transitions) return
            val updated = cur.copy(transitions = cur.transitions - key)
            _state.value = updated
            persistLocked(updated)
        }
        onTransitionChanged?.invoke(outId, inId)
    }

    fun isPlaylistMixEnabled(playlistId: String): Boolean {
        if (playlistId.isBlank()) return false
        return _state.value.playlistMixEnabled[playlistId] == true
    }

    fun setPlaylistMixEnabled(playlistId: String, enabled: Boolean) {
        if (playlistId.isBlank()) return
        synchronized(lock) {
            val cur = _state.value
            val updated = cur.copy(
                playlistMixEnabled = if (enabled) {
                    cur.playlistMixEnabled + (playlistId to true)
                } else {
                    cur.playlistMixEnabled - playlistId
                },
            )
            _state.value = updated
            persistLocked(updated)
        }
    }

    fun playlistSortOf(playlistId: String): PlaylistMixSort {
        if (playlistId.isBlank()) return PlaylistMixSort.DEFAULT
        return _state.value.playlistSort[playlistId] ?: PlaylistMixSort.DEFAULT
    }

    fun setPlaylistSort(playlistId: String, sort: PlaylistMixSort) {
        if (playlistId.isBlank()) return
        synchronized(lock) {
            val cur = _state.value
            val updated = cur.copy(
                playlistSort = if (sort == PlaylistMixSort.DEFAULT) {
                    cur.playlistSort - playlistId
                } else {
                    cur.playlistSort + (playlistId to sort)
                },
            )
            _state.value = updated
            persistLocked(updated)
        }
    }

    private fun persistLocked(state: CustomMixState) {
        val target = file ?: return
        runCatching {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(json.encodeToString(CustomMixState.serializer(), state))
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }
}
