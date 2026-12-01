package com.music.bitchord.audio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.roundToInt

actual class PcmRecorder actual constructor() {

    actual val isAvailable: Boolean
        get() = CANDIDATES.any { (rate, channels) ->
            runCatching { AudioSystem.isLineSupported(lineInfo(rate, channels)) }
                .getOrDefault(false)
        }

    @Volatile
    private var active: TargetDataLine? = null

    @Volatile
    private var cancelled: Boolean = false

    @Volatile
    private var finishEarly: Boolean = false

    actual fun finishCapture() {
        finishEarly = true
        val line = active ?: return
        runCatching { line.stop() }
        runCatching { line.flush() }
    }

    actual fun stop() {
        cancelled = true
        val line = active ?: return
        active = null
        runCatching { line.stop() }
        runCatching { line.flush() }
        runCatching { line.close() }
    }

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
            for ((rate, channels) in CANDIDATES) {
                if (cancelled) return@withContext null
                val line = openLine(rate, channels) ?: continue
                val recording = readLine(
                    line = line,
                    durationMs = durationMs,
                    onAmplitude = onAmplitude,
                    onElapsedMs = onElapsedMs,
                    checkpointMs = checkpointMs,
                    onCheckpoint = onCheckpoint,
                )
                if (cancelled) return@withContext null
                if (recording != null) return@withContext recording
            }
            null
        }

    private fun readLine(
        line: TargetDataLine,
        durationMs: Int,
        onAmplitude: (Float) -> Unit,
        onElapsedMs: (Int) -> Unit,
        checkpointMs: Int,
        onCheckpoint: ((PcmRecording) -> Unit)?,
    ): PcmRecording? {
        active = line
        val format = line.format
        val rate = format.sampleRate.roundToInt()
        val channels = format.channels
        val bytesPerSample = format.sampleSizeInBits / 8
        val frameSize = format.frameSize
        if (rate <= 0 || channels <= 0 || bytesPerSample != 2 || frameSize <= 0) {
            active = null
            release(line)
            return null
        }

        val framesWanted = (rate.toLong() * durationMs / 1_000L).toInt()
        if (framesWanted <= 0) {
            active = null
            release(line)
            return null
        }
        val samples = ShortArray(framesWanted)
        var leadRemaining = (rate.toLong() * LEAD_IN_TRIM_MS / 1_000L).toInt()
        val checkpointFrames = if (onCheckpoint != null && checkpointMs > 0) {
            (rate.toLong() * checkpointMs / 1_000L).toInt()
        } else {
            0
        }
        var checkpointFired = false
        val bytes = ByteArray(maxOf(4_096, frameSize * 512).let { it - it % frameSize })
        var written = 0
        var lastElapsedReportMs = -1
        try {
            line.start()
            if (!line.isRunning) return null
            while (written < framesWanted && !cancelled && !finishEarly) {
                val maxBytes = minOf(bytes.size, (framesWanted - written) * frameSize)
                if (maxBytes <= 0) break
                val read = line.read(bytes, 0, maxBytes)
                if (read <= 0) break
                val frames = read / frameSize
                if (frames <= 0) break
                val chunkStart = written
                for (frame in 0 until frames) {
                    var sum = 0
                    for (channel in 0 until channels) {
                        val at = frame * frameSize + channel * bytesPerSample
                        val first = bytes[at].toInt() and 0xFF
                        val second = bytes[at + 1].toInt() and 0xFF
                        val value = if (format.isBigEndian) {
                            ((first shl 8) or second).toShort()
                        } else {
                            ((second shl 8) or first).toShort()
                        }
                        sum += value.toInt()
                    }
                    if (leadRemaining > 0) {
                        leadRemaining--
                        continue
                    }
                    samples[written++] = (sum / channels).toShort()
                    if (written >= framesWanted) break
                }
                if (written > chunkStart) {
                    onAmplitude(amplitudeOf(samples, chunkStart, written))
                    val elapsedMs = (written * 1_000L / rate).toInt()
                    if (elapsedMs - lastElapsedReportMs >= 200) {
                        lastElapsedReportMs = elapsedMs
                        onElapsedMs(elapsedMs)
                    }
                }
                if (!checkpointFired && onCheckpoint != null && checkpointFrames > 0 && written >= checkpointFrames) {
                    checkpointFired = true
                    onCheckpoint(PcmRecording(samples.copyOf(written), rate))
                }
            }
        } catch (_: Exception) {
            return null
        } finally {
            active = null
            release(line)
        }
        if (cancelled) return null
        return if (written <= 0) null else PcmRecording(samples.copyOf(written), rate)
    }

    private fun openLine(rate: Int, channels: Int): TargetDataLine? {
        val format = formatAt(rate, channels)
        val info = DataLine.Info(TargetDataLine::class.java, format)
        if (!runCatching { AudioSystem.isLineSupported(info) }.getOrDefault(false)) return null
        val line = try {
            AudioSystem.getLine(info) as? TargetDataLine
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            line.open(format)
            line
        } catch (_: Exception) {
            runCatching { line.close() }
            null
        }
    }

    private fun release(line: TargetDataLine) {
        runCatching { line.stop() }
        runCatching { line.flush() }
        runCatching { line.close() }
    }

    private fun lineInfo(rate: Int, channels: Int): DataLine.Info =
        DataLine.Info(TargetDataLine::class.java, formatAt(rate, channels))

    private fun formatAt(rate: Int, channels: Int): AudioFormat =
        AudioFormat(rate.toFloat(), 16, channels, true, false)

    private companion object {
        val CANDIDATES = listOf(
            SAMPLE_RATE to 1,
            48_000 to 1,
            44_100 to 1,
            32_000 to 1,
            16_000 to 2,
            48_000 to 2,
            44_100 to 2,
        )
    }
}
