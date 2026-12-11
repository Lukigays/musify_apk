package com.music.bitchord.download

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.settings.DownloadFormat
import com.music.bitchord.playback.RoomReverbProcessor
import com.music.bitchord.playback.SoundStyleEffect
import com.music.bitchord.playback.SoundStyleProcessor
import com.music.bitchord.playback.VarispeedPreset
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.PcmBoundary
import com.music.bitchord.playback.audio.PcmEncoding
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Offline audio transcoder and Sound Style renderer for downloads.
 *
 * Pipeline when either container transcoding ([format] != [DownloadFormat.ORIGINAL])
 * or Sound Style rendering ([soundStyle] != [VarispeedPreset.OFF]) is requested:
 *
 * 1. Decode source container via [MediaExtractor] + platform [MediaCodec], falling
 *    back to the vendored [FfmpegAudioDecoder] when the device lacks a codec
 *    (e.g., ALAC, AC-3, Opus on older Android builds).
 * 2. Up-mix mono to stereo when spatial/reverb Sound Style effects are active, or
 *    down-mix multichannel (> 2ch) cleanly to stereo.
 * 3. Pass through [SonicAudioProcessor] whenever speed/pitch changes or output
 *    format sample-rate caps require resampling (e.g. > 48 kHz -> 44.1/48 kHz for MP3/M4A).
 * 4. Apply [SoundStyleProcessor] (8D, Lo-fi, Concert early reflections) +
 *    [RoomReverbProcessor] (Slowed + Reverb / Concert hall) in Float32, including a
 *    natural decay tail when reverb or concert hall is active.
 * 5. Encode directly to `MP3` (LAME 3.100 320 kbps), `M4A` (MediaCodec AAC-LC 256 kbps),
 *    `FLAC` (libFLAC 1.4.3 lossless), or `WAV` (uncompressed 16-bit PCM).
 */
@OptIn(UnstableApi::class)
object AudioDownloadConverter {

    private const val TAG = "AudioDownloadConverter"
    private const val TIMEOUT_US = 10_000L
    private const val BLOCK_FRAMES = AudioBlock.DEFAULT_CAPACITY_FRAMES
    private const val REVERB_TAIL_MAX_SECONDS = 1.5
    private const val REVERB_TAIL_MIN_SECONDS = 0.25
    private const val REVERB_TAIL_SILENCE_PEAK = 1e-4f
    private const val SQRT_HALF = 0.70710677f

    /** Cap simultaneous offline CPU/codec transcodes so multi-track queues stay smooth. */
    private val convertSemaphore = Semaphore(2)

    /**
     * Resolves the concrete output format written to disk for a requested
     * [requestedFormat] + [soundStyle] pair.
     */
    fun resolveTargetFormat(
        requestedFormat: DownloadFormat,
        soundStyle: VarispeedPreset,
    ): DownloadFormat = when {
        requestedFormat != DownloadFormat.ORIGINAL -> requestedFormat
        soundStyle != VarispeedPreset.OFF -> DownloadFormat.M4A
        else -> DownloadFormat.ORIGINAL
    }

    /**
     * Transcodes and/or renders [inputFile] to [outputFile]. Deletes any partial
     * [outputFile] on error or cancellation.
     */
    suspend fun convert(
        inputFile: File,
        outputFile: File,
        targetFormat: DownloadFormat,
        soundStyle: VarispeedPreset,
    ): Boolean = convertSemaphore.withPermit {
        withContext(Dispatchers.Default) {
            require(targetFormat != DownloadFormat.ORIGINAL) {
                "ORIGINAL does not need AudioDownloadConverter"
            }
            outputFile.parentFile?.mkdirs()
            outputFile.delete()
            try {
                val ok = runPipeline(inputFile, outputFile, targetFormat, soundStyle)
                if (!ok) outputFile.delete()
                ok
            } catch (t: Throwable) {
                outputFile.delete()
                if (t is kotlinx.coroutines.CancellationException) throw t
                Log.w(TAG, "Audio conversion failed (${targetFormat.name}/${soundStyle.name}): ${t.message}")
                false
            }
        }
    }

    private suspend fun runPipeline(
        inputFile: File,
        outputFile: File,
        targetFormat: DownloadFormat,
        soundStyle: VarispeedPreset,
    ): Boolean {
        val extractor = MediaExtractor()
        val runner = StageRunner(outputFile, targetFormat, soundStyle)
        try {
            extractor.setDataSource(inputFile.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false

            val decoded = decodeWithMediaCodec(extractor, format, mime, runner)
            if (!decoded && !runner.producedAnyAudio) {
                runner.abortAndRelease()
                // Retry from track start with vendored FFmpeg software decoder.
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val csd = extractCsd(format)
                val ffmpegOk = if (FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mime)) {
                    decodeWithFfmpeg(extractor, format, mime, csd, runner)
                } else {
                    false
                }
                if (!ffmpegOk) {
                    runner.abortAndRelease()
                    return false
                }
            } else if (!decoded) {
                runner.abortAndRelease()
                return false
            }

            return runner.finish()
        } catch (t: Throwable) {
            runner.abortAndRelease()
            throw t
        } finally {
            runCatching { extractor.release() }
        }
    }

    private suspend fun decodeWithMediaCodec(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
        runner: StageRunner,
    ): Boolean {
        var codec: MediaCodec? = null
        return try {
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                2
            }
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            } else {
                44100
            }
            var pcmEncoding = PcmEncoding.PCM_16BIT

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime.coerceAtLeast(0L)
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                when (val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        pcmEncoding = readPcmEncoding(outFmt)
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            if (!runner.pushPcm(outBuf, pcmEncoding, sampleRate, channels)) {
                                codec.releaseOutputBuffer(outIdx, false)
                                return false
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
            runner.producedAnyAudio
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.d(TAG, "MediaCodec decode fallback check ($mime): ${t.message}")
            false
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    private suspend fun decodeWithFfmpeg(
        extractor: MediaExtractor,
        mediaFormat: MediaFormat,
        mime: String,
        csd: List<ByteArray>,
        runner: StageRunner,
    ): Boolean {
        val hintRate = if (mediaFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else {
            44100
        }
        val hintCh = if (mediaFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else {
            2
        }
        val format = Format.Builder()
            .setSampleMimeType(mime)
            .setSampleRate(hintRate)
            .setChannelCount(hintCh)
            .setInitializationData(csd)
            .build()

        var decoder: FfmpegAudioDecoder? = null
        return try {
            decoder = FfmpegAudioDecoder(
                format,
                /* numInputBuffers = */ 8,
                /* numOutputBuffers = */ 8,
                /* initialInputBufferSize = */ 65536,
                /* outputFloat = */ true,
            )
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val inBuf = decoder.dequeueInputBuffer()
                    if (inBuf != null) {
                        val minCap = if (Build.VERSION.SDK_INT >= 28) {
                            max(65536, extractor.sampleSize.toInt().coerceAtLeast(0))
                        } else {
                            262144
                        }
                        inBuf.ensureSpaceForWrite(minCap)
                        val data = inBuf.data!!
                        val sampleSize = extractor.readSampleData(data, 0)
                        if (sampleSize < 0) {
                            inBuf.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
                            decoder.queueInputBuffer(inBuf)
                            inputDone = true
                        } else {
                            data.position(0)
                            data.limit(sampleSize)
                            inBuf.timeUs = extractor.sampleTime.coerceAtLeast(0L)
                            inBuf.setFlags(0)
                            decoder.queueInputBuffer(inBuf)
                            extractor.advance()
                        }
                    }
                }

                var drainedAny = false
                while (true) {
                    val outBuf = decoder.dequeueOutputBuffer() ?: break
                    drainedAny = true
                    try {
                        if (outBuf.isEndOfStream) {
                            outputDone = true
                            break
                        }
                        val outData = outBuf.data
                        if (!outBuf.shouldBeSkipped && outData != null && outData.hasRemaining()) {
                            val ch = decoder.channelCount.takeIf { it > 0 } ?: hintCh
                            val sr = decoder.sampleRate.takeIf { it > 0 } ?: hintRate
                            val enc = if (decoder.encoding == C.ENCODING_PCM_FLOAT) {
                                PcmEncoding.PCM_FLOAT
                            } else {
                                PcmEncoding.PCM_16BIT
                            }
                            if (!runner.pushPcm(outData, enc, sr, ch)) {
                                return false
                            }
                        }
                    } finally {
                        outBuf.release()
                    }
                }

                if (!drainedAny && !outputDone) {
                    Thread.sleep(1)
                }
            }
            runner.producedAnyAudio
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w(TAG, "FFmpeg decode failed ($mime): ${t.message}")
            false
        } finally {
            runCatching { decoder?.release() }
        }
    }

    private fun extractCsd(format: MediaFormat): List<ByteArray> = buildList {
        var idx = 0
        while (true) {
            val key = "csd-$idx"
            if (!format.containsKey(key)) break
            val buf = format.getByteBuffer(key) ?: break
            val bytes = ByteArray(buf.remaining())
            buf.duplicate().get(bytes)
            add(bytes)
            idx++
        }
    }

    private fun readPcmEncoding(format: MediaFormat): PcmEncoding {
        if (Build.VERSION.SDK_INT >= 24 && format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            return when (format.getInteger(MediaFormat.KEY_PCM_ENCODING)) {
                AudioFormat.ENCODING_PCM_FLOAT -> PcmEncoding.PCM_FLOAT
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> PcmEncoding.PCM_24BIT_PACKED
                AudioFormat.ENCODING_PCM_32BIT -> PcmEncoding.PCM_32BIT
                else -> PcmEncoding.PCM_16BIT
            }
        }
        return PcmEncoding.PCM_16BIT
    }

    /**
     * Stateful DSP + encoder coordinator for one conversion job.
     *
     * Initialized lazily on the first decoded PCM frame so decoder-reported
     * sample rate and channel count are always exact.
     */
    private class StageRunner(
        private val outputFile: File,
        private val targetFormat: DownloadFormat,
        private val soundStyle: VarispeedPreset,
    ) {
        var producedAnyAudio: Boolean = false
            private set

        private var initialized = false
        private var inputChannels = 2
        private var inputSampleRate = 44100
        private var outChannels = 2
        private var outSampleRate = 44100

        private var rawBlock: AudioBlock? = null
        private var outBlock: AudioBlock? = null

        private var sonic: SonicAudioProcessor? = null
        private var sonicInBuf: ByteBuffer? = null

        private val soundStyleProcessor = SoundStyleProcessor()
        private val reverbProcessor = RoomReverbProcessor()

        private var encoder: OutputEncoder? = null

        fun pushPcm(
            buffer: ByteBuffer,
            encoding: PcmEncoding,
            sampleRate: Int,
            channels: Int,
        ): Boolean {
            if (!initialized && !initialize(sampleRate, channels)) {
                return false
            }
            val inCh = inputChannels
            val raw = rawBlock ?: return false
            val out = outBlock ?: return false
            buffer.order(ByteOrder.LITTLE_ENDIAN)

            val bytesPerFrame = encoding.bytesPerFrame(inCh)
            if (bytesPerFrame <= 0) return true

            while (buffer.remaining() >= bytesPerFrame) {
                val decodedFrames = PcmBoundary.decode(buffer, encoding, raw, raw.capacityFrames)
                if (decodedFrames <= 0) break
                producedAnyAudio = true
                remapChannels(raw, decodedFrames, inCh, out, outChannels)
                if (!processAndEncodeBlock(out, decodedFrames)) {
                    return false
                }
            }
            return true
        }

        suspend fun finish(): Boolean {
            if (!initialized || !producedAnyAudio) {
                abortAndRelease()
                return false
            }

            // Flush Sonic trailing samples if active.
            sonic?.let { s ->
                s.queueEndOfStream()
                if (!drainSonicToDspAndEncoder(s)) {
                    abortAndRelease()
                    return false
                }
                while (!s.isEnded) {
                    coroutineContext.ensureActive()
                    val drained = drainSonicToDspAndEncoder(s)
                    if (!drained) {
                        abortAndRelease()
                        return false
                    }
                    if (!s.isEnded && !s.output.hasRemaining()) break
                }
            }

            // Flush reverb / concert-hall tail cleanly with zero-padded frames.
            if (reverbProcessor.isEnabled || soundStyle.effect == SoundStyleEffect.CONCERT) {
                val out = outBlock
                if (out != null) {
                    val maxTailFrames = (outSampleRate * REVERB_TAIL_MAX_SECONDS).toInt()
                    val minTailFrames = (outSampleRate * REVERB_TAIL_MIN_SECONDS).toInt()
                    var pushed = 0
                    while (pushed < maxTailFrames) {
                        coroutineContext.ensureActive()
                        val chunk = minOf(BLOCK_FRAMES, maxTailFrames - pushed)
                        out.samples.fill(0f, 0, chunk * outChannels)
                        out.reset(chunk)
                        soundStyleProcessor.process(out)
                        reverbProcessor.process(out)
                        if (!encodeBlock(out)) {
                            abortAndRelease()
                            return false
                        }
                        pushed += chunk
                        if (pushed >= minTailFrames && blockPeak(out) < REVERB_TAIL_SILENCE_PEAK) {
                            break
                        }
                    }
                }
            }

            val encOk = runCatching { encoder?.finish() ?: false }.getOrDefault(false)
            releaseProcessors()
            encoder = null
            return encOk
        }

        fun abortAndRelease() {
            runCatching { encoder?.cancel() }
            encoder = null
            releaseProcessors()
            initialized = false
        }

        private fun releaseProcessors() {
            runCatching { sonic?.reset() }
            sonic = null
            sonicInBuf = null
            soundStyleProcessor.reset()
            reverbProcessor.reset()
        }

        private fun initialize(sampleRate: Int, channels: Int): Boolean {
            inputSampleRate = sampleRate.coerceAtLeast(8000)
            inputChannels = channels.coerceAtLeast(1)
            outChannels = if (inputChannels == 1 && soundStyle == VarispeedPreset.OFF) 1 else 2

            outSampleRate = selectTargetSampleRate(inputSampleRate, targetFormat)

            rawBlock = AudioBlock(channelCount = inputChannels, capacityFrames = BLOCK_FRAMES)
            outBlock = AudioBlock(channelCount = outChannels, capacityFrames = BLOCK_FRAMES)

            val needsSpeedOrPitch = abs(soundStyle.speed - 1f) >= 0.005f || soundStyle.pitchLinked
            val needsResample = outSampleRate != inputSampleRate
            if (needsSpeedOrPitch || needsResample) {
                val s = SonicAudioProcessor().apply {
                    setSpeed(soundStyle.speed)
                    setPitch(if (soundStyle.pitchLinked) soundStyle.speed else 1f)
                    setOutputSampleRateHz(if (needsResample) outSampleRate else SonicAudioProcessor.SAMPLE_RATE_NO_CHANGE)
                }
                val configured = s.configure(
                    AudioProcessor.AudioFormat(inputSampleRate, outChannels, C.ENCODING_PCM_16BIT),
                )
                if (configured == AudioProcessor.AudioFormat.NOT_SET) {
                    return false
                }
                outSampleRate = configured.sampleRate
                s.flush()
                sonic = s
                sonicInBuf = ByteBuffer.allocateDirect(BLOCK_FRAMES * outChannels * 2)
                    .order(ByteOrder.LITTLE_ENDIAN)
            }

            soundStyleProcessor.effect = soundStyle.effect
            soundStyleProcessor.configure(outSampleRate, outChannels)

            reverbProcessor.wetMix = soundStyle.reverb
            reverbProcessor.hallMode = soundStyle.effect == SoundStyleEffect.CONCERT
            reverbProcessor.configure(outSampleRate, outChannels)

            val opened = openEncoder(outputFile, targetFormat, outSampleRate, outChannels) ?: return false
            encoder = opened
            initialized = true
            return true
        }

        private fun processAndEncodeBlock(block: AudioBlock, frameCount: Int): Boolean {
            val s = sonic
            if (s == null) {
                soundStyleProcessor.process(block)
                reverbProcessor.process(block)
                return encodeBlock(block)
            }

            val inBuf = sonicInBuf ?: return false
            inBuf.clear()
            PcmBoundary.encode(block, PcmEncoding.PCM_16BIT, inBuf, 0, frameCount)
            inBuf.flip()
            s.queueInput(inBuf)
            return drainSonicToDspAndEncoder(s)
        }

        private fun drainSonicToDspAndEncoder(s: SonicAudioProcessor): Boolean {
            val block = outBlock ?: return false
            while (true) {
                val outBuf = s.output
                if (!outBuf.hasRemaining()) break
                outBuf.order(ByteOrder.LITTLE_ENDIAN)
                val frameBytes = outChannels * 2
                while (outBuf.remaining() >= frameBytes) {
                    val frames = PcmBoundary.decode(outBuf, PcmEncoding.PCM_16BIT, block, BLOCK_FRAMES)
                    if (frames <= 0) break
                    soundStyleProcessor.process(block)
                    reverbProcessor.process(block)
                    if (!encodeBlock(block)) return false
                }
                if (outBuf.hasRemaining()) {
                    // Should never happen for whole 16-bit frames, break defensively.
                    break
                }
            }
            return true
        }

        private fun encodeBlock(block: AudioBlock): Boolean {
            if (block.frameCount <= 0) return true
            return encoder?.writeFloat(block.samples, block.frameCount) == true
        }

        private fun remapChannels(
            src: AudioBlock,
            frames: Int,
            inCh: Int,
            dst: AudioBlock,
            outCh: Int,
        ) {
            if (inCh == outCh) {
                val n = frames * inCh
                src.samples.copyInto(dst.samples, 0, 0, n)
                dst.reset(frames)
                return
            }
            val s = src.samples
            val d = dst.samples
            if (inCh == 1 && outCh == 2) {
                var di = 0
                for (f in 0 until frames) {
                    val sample = s[f]
                    d[di++] = sample
                    d[di++] = sample
                }
            } else {
                // Multi-channel (> 2ch) downmix to stereo: preserve L/R + attenuated center/surround.
                var si = 0
                var di = 0
                for (f in 0 until frames) {
                    val fl = s[si]
                    val fr = if (inCh >= 2) s[si + 1] else fl
                    val fc = if (inCh >= 3) s[si + 2] * SQRT_HALF else 0f
                    val sl = if (inCh >= 5) s[si + 4] * 0.5f else 0f
                    val sr = if (inCh >= 6) s[si + 5] * 0.5f else 0f
                    d[di++] = (fl + fc + sl).coerceIn(-1f, 1f)
                    d[di++] = (fr + fc + sr).coerceIn(-1f, 1f)
                    si += inCh
                }
            }
            dst.reset(frames)
        }

        private fun blockPeak(block: AudioBlock): Float {
            var peak = 0f
            val n = block.sampleCount
            val s = block.samples
            for (i in 0 until n) {
                val a = abs(s[i])
                if (a > peak) peak = a
            }
            return peak
        }
    }

    private fun selectTargetSampleRate(inRate: Int, format: DownloadFormat): Int = when (format) {
        DownloadFormat.MP3 -> {
            if (inRate in MP3_SUPPORTED_RATES) {
                inRate
            } else if (inRate > 0 && inRate % 44100 == 0) {
                44100
            } else {
                48000
            }
        }
        DownloadFormat.M4A -> {
            when {
                inRate in 8000..48000 -> inRate
                inRate > 48000 && inRate % 44100 == 0 -> 44100
                inRate > 48000 -> 48000
                else -> 44100
            }
        }
        DownloadFormat.FLAC, DownloadFormat.WAV, DownloadFormat.ORIGINAL -> inRate.coerceAtLeast(8000)
    }

    private val MP3_SUPPORTED_RATES = setOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000)

    private fun openEncoder(
        outputFile: File,
        format: DownloadFormat,
        sampleRate: Int,
        channels: Int,
    ): OutputEncoder? = when (format) {
        DownloadFormat.MP3 -> {
            val h = NativeAudioEncoder.mp3Open(outputFile.absolutePath, sampleRate, channels, 320)
            if (h == 0L) null else Mp3Encoder(h)
        }
        DownloadFormat.FLAC -> {
            val h = NativeAudioEncoder.flacOpen(outputFile.absolutePath, sampleRate, channels, 16, 5)
            if (h == 0L) null else FlacEncoder(h)
        }
        DownloadFormat.WAV -> runCatching { WavEncoder(outputFile, sampleRate, channels) }.getOrNull()
        DownloadFormat.M4A -> runCatching { M4aEncoder(outputFile, sampleRate, channels) }.getOrNull()
        DownloadFormat.ORIGINAL -> null
    }

    private interface OutputEncoder {
        fun writeFloat(interleaved: FloatArray, frameCount: Int): Boolean
        fun finish(): Boolean
        fun cancel()
    }

    private class Mp3Encoder(private var handle: Long) : OutputEncoder {
        override fun writeFloat(interleaved: FloatArray, frameCount: Int): Boolean =
            NativeAudioEncoder.mp3EncodeFloat(handle, interleaved, frameCount)

        override fun finish(): Boolean {
            val h = handle
            handle = 0L
            return NativeAudioEncoder.mp3Close(h, cancel = false)
        }

        override fun cancel() {
            val h = handle
            if (h != 0L) {
                handle = 0L
                NativeAudioEncoder.mp3Close(h, cancel = true)
            }
        }
    }

    private class FlacEncoder(private var handle: Long) : OutputEncoder {
        override fun writeFloat(interleaved: FloatArray, frameCount: Int): Boolean =
            NativeAudioEncoder.flacEncodeFloat(handle, interleaved, frameCount)

        override fun finish(): Boolean {
            val h = handle
            handle = 0L
            return NativeAudioEncoder.flacClose(h, cancel = false)
        }

        override fun cancel() {
            val h = handle
            if (h != 0L) {
                handle = 0L
                NativeAudioEncoder.flacClose(h, cancel = true)
            }
        }
    }

    private class WavEncoder(
        private val file: File,
        private val sampleRate: Int,
        private val channels: Int,
    ) : OutputEncoder {
        private val out = BufferedOutputStream(FileOutputStream(file), 65536)
        private var byteBuf = ByteBuffer.allocate(BLOCK_FRAMES * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        private var dataBytes = 0L

        init {
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            val byteRate = sampleRate * channels * 2
            val blockAlign = channels * 2
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(0) // patched in finish()
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1) // PCM
            header.putShort(channels.toShort())
            header.putInt(sampleRate)
            header.putInt(byteRate)
            header.putShort(blockAlign.toShort())
            header.putShort(16)
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(0) // patched in finish()
            out.write(header.array())
        }

        override fun writeFloat(interleaved: FloatArray, frameCount: Int): Boolean {
            val totalSamples = frameCount * channels
            val bytesNeeded = totalSamples * 2
            if (byteBuf.capacity() < bytesNeeded) {
                byteBuf = ByteBuffer.allocate(bytesNeeded).order(ByteOrder.LITTLE_ENDIAN)
            }
            byteBuf.clear()
            for (i in 0 until totalSamples) {
                val s = interleaved[i]
                val clamped = if (!s.isFinite()) 0f else s.coerceIn(-1f, 1f)
                val q = (clamped * 32767f).roundToInt().coerceIn(-32768, 32767)
                byteBuf.putShort(q.toShort())
            }
            out.write(byteBuf.array(), 0, bytesNeeded)
            dataBytes += bytesNeeded
            return true
        }

        override fun finish(): Boolean {
            out.flush()
            out.close()
            RandomAccessFile(file, "rw").use { raf ->
                val riffSize = (36L + dataBytes).coerceAtMost(0xFFFFFFFFL).toInt()
                val dataSize = dataBytes.coerceAtMost(0xFFFFFFFFL).toInt()
                raf.seek(4)
                raf.write(intLe(riffSize))
                raf.seek(40)
                raf.write(intLe(dataSize))
            }
            return true
        }

        override fun cancel() {
            runCatching { out.close() }
        }

        private fun intLe(v: Int): ByteArray = byteArrayOf(
            (v and 0xFF).toByte(),
            ((v ushr 8) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(),
            ((v ushr 24) and 0xFF).toByte(),
        )
    }

    private class M4aEncoder(
        file: File,
        private val sampleRate: Int,
        private val channels: Int,
    ) : OutputEncoder {
        private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        private val muxer: MediaMuxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private val info = MediaCodec.BufferInfo()
        private var trackIndex = -1
        private var muxerStarted = false
        private var framesSubmitted = 0L
        private var pcmTemp = ByteArray(BLOCK_FRAMES * channels * 2)

        init {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, if (sampleRate >= 32000) 256_000 else 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        }

        override fun writeFloat(interleaved: FloatArray, frameCount: Int): Boolean {
            val totalSamples = frameCount * channels
            val totalBytes = totalSamples * 2
            if (pcmTemp.size < totalBytes) {
                pcmTemp = ByteArray(totalBytes)
            }
            var bi = 0
            for (i in 0 until totalSamples) {
                val s = interleaved[i]
                val clamped = if (!s.isFinite()) 0f else s.coerceIn(-1f, 1f)
                val q = (clamped * 32767f).roundToInt().coerceIn(-32768, 32767)
                pcmTemp[bi++] = (q and 0xFF).toByte()
                pcmTemp[bi++] = ((q ushr 8) and 0xFF).toByte()
            }

            var byteOffset = 0
            val bytesPerFrame = channels * 2
            while (byteOffset < totalBytes) {
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx) ?: return false
                    inBuf.clear()
                    val chunkFrames = minOf(
                        (totalBytes - byteOffset) / bytesPerFrame,
                        inBuf.remaining() / bytesPerFrame,
                    )
                    if (chunkFrames <= 0) break
                    val chunkBytes = chunkFrames * bytesPerFrame
                    inBuf.put(pcmTemp, byteOffset, chunkBytes)
                    val ptsUs = (framesSubmitted * 1_000_000L) / sampleRate
                    codec.queueInputBuffer(inIdx, 0, chunkBytes, ptsUs, 0)
                    framesSubmitted += chunkFrames
                    byteOffset += chunkBytes
                }
                if (!drainOutput(endOfStream = false)) return false
            }
            return true
        }

        override fun finish(): Boolean {
            var queuedEos = false
            while (!queuedEos) {
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    val ptsUs = (framesSubmitted * 1_000_000L) / sampleRate
                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    queuedEos = true
                } else {
                    drainOutput(endOfStream = false)
                }
            }
            val ok = drainOutput(endOfStream = true)
            release()
            return ok
        }

        override fun cancel() {
            release()
        }

        private fun drainOutput(endOfStream: Boolean): Boolean {
            var eosWaitTries = 0
            while (true) {
                val outIdx = codec.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) return true
                        if (++eosWaitTries > 300) return muxerStarted
                    }
                    outIdx >= 0 -> {
                        eosWaitTries = 0
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, outBuf, info)
                        }
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outIdx, false)
                        if (eos) return muxerStarted
                    }
                }
            }
        }

        private fun release() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
        }
    }
}
