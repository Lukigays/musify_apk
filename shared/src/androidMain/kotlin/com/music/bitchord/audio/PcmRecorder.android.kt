package com.music.bitchord.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

actual class PcmRecorder actual constructor() {

    actual val isAvailable: Boolean
        get() = true

    @Volatile
    private var active: AudioRecord? = null

    @Volatile
    private var cancelled: Boolean = false

    @Volatile
    private var finishEarly: Boolean = false

    actual fun finishCapture() {
        finishEarly = true
        val record = active ?: return
        runCatching { record.stop() }
    }

    actual fun stop() {
        cancelled = true
        val record = active ?: return
        runCatching { record.stop() }
    }

    @SuppressLint("MissingPermission")
    actual suspend fun record(
        durationMs: Int,
        onAmplitude: (Float) -> Unit,
        onElapsedMs: (Int) -> Unit,
        checkpointMs: Int,
        onCheckpoint: ((PcmRecording) -> Unit)?,
    ): PcmRecording? =
        withContext(Dispatchers.IO) {
            if (durationMs <= 0) return@withContext null
            cancelled = false
            finishEarly = false
            for (source in SOURCES) {
                if (cancelled) return@withContext null
                for (rate in RATES) {
                    if (cancelled) return@withContext null
                    val capture = open(source, rate) ?: continue
                    val recording = readCapture(
                        capture = capture,
                        durationMs = durationMs,
                        onAmplitude = onAmplitude,
                        onElapsedMs = onElapsedMs,
                        checkpointMs = checkpointMs,
                        onCheckpoint = onCheckpoint,
                    )
                    if (cancelled) return@withContext null
                    if (recording != null) return@withContext recording
                }
            }
            null
        }

    @SuppressLint("MissingPermission")
    private fun readCapture(
        capture: Capture,
        durationMs: Int,
        onAmplitude: (Float) -> Unit,
        onElapsedMs: (Int) -> Unit,
        checkpointMs: Int,
        onCheckpoint: ((PcmRecording) -> Unit)?,
    ): PcmRecording? {
        val record = capture.record
        active = record
        val framesWanted = (capture.sampleRate.toLong() * durationMs / 1_000L).toInt()
        if (framesWanted <= 0) {
            active = null
            release(record)
            return null
        }
        val mono = ShortArray(framesWanted)
        val leadFrames = (capture.sampleRate.toLong() * LEAD_IN_TRIM_MS / 1_000L).toInt()
        var leadRemaining = leadFrames
        val checkpointFrames = if (onCheckpoint != null && checkpointMs > 0) {
            (capture.sampleRate.toLong() * checkpointMs / 1_000L).toInt()
        } else {
            0
        }
        var checkpointFired = false
        val readBuffer = ShortArray(maxOf(1, capture.bufferSize / 2))
        var written = 0
        var lastElapsedReportMs = -1
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) return null
            while (written < framesWanted && !cancelled && !finishEarly) {
                val maxShorts = minOf(readBuffer.size, (framesWanted - written) * capture.channels)
                if (maxShorts <= 0) break
                val read = record.read(readBuffer, 0, maxShorts)
                if (read <= 0) break
                val frames = read / capture.channels
                if (frames <= 0) break
                val chunkStart = written
                for (frame in 0 until frames) {
                    var sum = 0
                    val at = frame * capture.channels
                    for (channel in 0 until capture.channels) sum += readBuffer[at + channel]
                    if (leadRemaining > 0) {
                        leadRemaining--
                        continue
                    }
                    mono[written++] = (sum / capture.channels).toShort()
                    if (written >= framesWanted) break
                }
                if (written > chunkStart) {
                    onAmplitude(amplitudeOf(mono, chunkStart, written))
                    val elapsedMs = (written * 1_000L / capture.sampleRate).toInt()
                    if (elapsedMs - lastElapsedReportMs >= 200) {
                        lastElapsedReportMs = elapsedMs
                        onElapsedMs(elapsedMs)
                    }
                }
                if (!checkpointFired && onCheckpoint != null && checkpointFrames > 0 && written >= checkpointFrames) {
                    checkpointFired = true
                    onCheckpoint(PcmRecording(mono.copyOf(written), capture.sampleRate))
                }
            }
        } catch (_: SecurityException) {
            return null
        } catch (_: IllegalStateException) {
            return null
        } finally {
            active = null
            release(record)
        }
        if (cancelled) return null
        return if (written <= 0) null else PcmRecording(mono.copyOf(written), capture.sampleRate)
    }

    @SuppressLint("MissingPermission")
    private fun open(source: Int, requestedRate: Int): Capture? {
        val minBuffer = AudioRecord.getMinBufferSize(
            requestedRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return null
        val bufferSize = maxOf(minBuffer * 2, requestedRate * 2)
        val record = try {
            AudioRecord(
                source,
                requestedRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        } catch (_: SecurityException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }

        val initialized = record.state == AudioRecord.STATE_INITIALIZED
        val encoding = record.format.encoding
        val actualRate = record.sampleRate
        val channels = record.channelCount
        if (!initialized || encoding != AudioFormat.ENCODING_PCM_16BIT ||
            actualRate <= 0 || channels <= 0
        ) {
            release(record)
            return null
        }
        return Capture(record, actualRate, channels, bufferSize)
    }

    private fun release(record: AudioRecord) {
        runCatching { record.stop() }
        runCatching { record.release() }
    }

    private data class Capture(
        val record: AudioRecord,
        val sampleRate: Int,
        val channels: Int,
        val bufferSize: Int,
    )

    private companion object {
        val SOURCES = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        val RATES = intArrayOf(SAMPLE_RATE, 48_000, 44_100, 32_000, 8_000)
    }
}
