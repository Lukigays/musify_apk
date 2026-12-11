package com.music.bitchord.download

/**
 * JNI wrapper over `libbitchord_audioenc.so` (LAME 3.100 for MP3, libFLAC 1.4.3
 * for FLAC). Loaded lazily on first native encode so cold startup stays untouched.
 */
object NativeAudioEncoder {

    val available: Boolean by lazy {
        runCatching { System.loadLibrary("bitchord_audioenc") }.isSuccess
    }

    fun mp3Open(path: String, sampleRate: Int, channels: Int, kbps: Int = 320): Long {
        if (!available) return 0L
        return nativeMp3Open(path, sampleRate, channels, kbps)
    }

    fun mp3EncodeFloat(handle: Long, interleavedPcm: FloatArray, frameCount: Int): Boolean {
        if (handle == 0L || frameCount <= 0) return false
        return nativeMp3EncodeFloat(handle, interleavedPcm, frameCount)
    }

    fun mp3Close(handle: Long, cancel: Boolean = false): Boolean {
        if (handle == 0L) return false
        return nativeMp3Close(handle, cancel)
    }

    fun flacOpen(
        path: String,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int = 16,
        compressionLevel: Int = 5,
    ): Long {
        if (!available) return 0L
        return nativeFlacOpen(path, sampleRate, channels, bitsPerSample, compressionLevel)
    }

    fun flacEncodeFloat(handle: Long, interleavedPcm: FloatArray, frameCount: Int): Boolean {
        if (handle == 0L || frameCount <= 0) return false
        return nativeFlacEncodeFloat(handle, interleavedPcm, frameCount)
    }

    fun flacClose(handle: Long, cancel: Boolean = false): Boolean {
        if (handle == 0L) return false
        return nativeFlacClose(handle, cancel)
    }

    private external fun nativeMp3Open(path: String, sampleRate: Int, channels: Int, kbps: Int): Long
    private external fun nativeMp3EncodeFloat(handle: Long, interleavedPcm: FloatArray, frameCount: Int): Boolean
    private external fun nativeMp3Close(handle: Long, cancel: Boolean): Boolean

    private external fun nativeFlacOpen(
        path: String,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        compressionLevel: Int,
    ): Long

    private external fun nativeFlacEncodeFloat(handle: Long, interleavedPcm: FloatArray, frameCount: Int): Boolean
    private external fun nativeFlacClose(handle: Long, cancel: Boolean): Boolean
}
