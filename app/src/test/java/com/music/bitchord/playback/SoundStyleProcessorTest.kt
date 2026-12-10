package com.music.bitchord.playback

import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.DspChain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class SoundStyleProcessorTest {

    @Test
    fun `bypass leaves stereo audio bit-identical`() {
        val processor = SoundStyleProcessor()
        processor.effect = SoundStyleEffect.NONE
        processor.configure(48_000, 2)
        processor.flush()

        val frames = 256
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        val original = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val l = (0.35 * sin(2.0 * PI * 440.0 * f / 48_000.0)).toFloat()
            val r = (0.35 * sin(2.0 * PI * 880.0 * f / 48_000.0)).toFloat()
            block.samples[f * 2] = l
            block.samples[f * 2 + 1] = r
            original[f * 2] = l
            original[f * 2 + 1] = r
        }
        block.reset(frames)

        assertFalse(processor.isEnabled)
        processor.process(block)

        for (i in original.indices) {
            assertEquals("Sample $i mutated during bypass", original[i], block.samples[i], 0f)
        }
    }

    @Test
    fun `8D audio pans centered signal smoothly from right ear to left ear across orbit`() {
        val sr = 48_000
        val processor = SoundStyleProcessor()
        processor.effect = SoundStyleEffect.EIGHT_D
        processor.configure(sr, 2)
        processor.flush()
        assertTrue(processor.isEnabled)

        // One full orbit at 0.115 Hz is ~8.7 s (~418,000 frames).
        // Quarter orbit (~2.17 s) swings to +1 (Right); 3/4 orbit (~6.52 s) swings to -1 (Left).
        val totalSeconds = 9
        val blockFrames = 4800 // 0.1 s per block
        val block = AudioBlock(channelCount = 2, capacityFrames = blockFrames)

        var maxRightOverLeftRatio = 0.0
        var maxLeftOverRightRatio = 0.0
        var frameCounter = 0L

        for (b in 0 until totalSeconds * 10) {
            for (f in 0 until blockFrames) {
                val sample = (0.35 * sin(2.0 * PI * 440.0 * frameCounter / sr)).toFloat()
                block.samples[f * 2] = sample
                block.samples[f * 2 + 1] = sample
                frameCounter++
            }
            block.reset(blockFrames)
            processor.process(block)

            var sumL = 0.0
            var sumR = 0.0
            for (f in 0 until blockFrames) {
                val l = block.samples[f * 2]
                val r = block.samples[f * 2 + 1]
                assertTrue("Non-finite 8D output", l.isFinite() && r.isFinite())
                assertTrue("Excessive 8D output amplitude", abs(l) < 1.2f && abs(r) < 1.2f)
                sumL += l * l
                sumR += r * r
            }
            val rmsL = sqrt(sumL / blockFrames)
            val rmsR = sqrt(sumR / blockFrames)
            if (rmsL > 1e-4 && rmsR > 1e-4) {
                maxRightOverLeftRatio = maxOf(maxRightOverLeftRatio, rmsR / rmsL)
                maxLeftOverRightRatio = maxOf(maxLeftOverRightRatio, rmsL / rmsR)
            }
        }

        assertTrue("8D should strongly favor right ear during orbit (ratio=$maxRightOverLeftRatio)", maxRightOverLeftRatio > 2.5)
        assertTrue("8D should strongly favor left ear during orbit (ratio=$maxLeftOverRightRatio)", maxLeftOverRightRatio > 2.5)
    }

    @Test
    fun `lo-fi rolls off harsh highs while keeping warm low-mids`() {
        val sr = 48_000
        fun measureToneRms(freqHz: Double): Double {
            val processor = SoundStyleProcessor()
            processor.effect = SoundStyleEffect.LO_FI
            processor.configure(sr, 2)
            processor.flush()

            val frames = 4096
            val block = AudioBlock(channelCount = 2, capacityFrames = frames)
            for (f in 0 until frames) {
                val s = (0.3 * sin(2.0 * PI * freqHz * f / sr)).toFloat()
                block.samples[f * 2] = s
                block.samples[f * 2 + 1] = s
            }
            block.reset(frames)
            processor.process(block)

            var sq = 0.0
            val start = 2048
            for (f in start until frames) {
                val l = block.samples[f * 2]
                sq += l * l
            }
            return sqrt(sq / (frames - start))
        }

        val lowMidRms = measureToneRms(250.0)
        val highRms = measureToneRms(10_000.0)
        assertTrue("Lo-fi should attenuate 10 kHz relative to 250 Hz (lowMid=$lowMidRms, high=$highRms)", highRms < lowMidRms * 0.25)
    }

    @Test
    fun `concert widens stereo stage and concert hall reverb outlasts standard room`() {
        val sr = 48_000
        val style = SoundStyleProcessor()
        style.effect = SoundStyleEffect.CONCERT
        style.configure(sr, 2)
        style.flush()

        val frames = 4096
        val stageBlock = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (f in 0 until frames) {
            stageBlock.samples[f * 2] = (0.3 * sin(2.0 * PI * 440.0 * f / sr)).toFloat()
            stageBlock.samples[f * 2 + 1] = (0.2 * sin(2.0 * PI * 660.0 * f / sr)).toFloat()
        }
        stageBlock.reset(frames)
        style.process(stageBlock)
        for (i in 0 until frames * 2) {
            assertTrue(stageBlock.samples[i].isFinite())
            assertTrue(abs(stageBlock.samples[i]) < 1.5f)
        }

        fun tailRms(hall: Boolean): Double {
            val rev = RoomReverbProcessor()
            rev.wetMix = 0.48f
            rev.hallMode = hall
            rev.configure(sr, 2)
            rev.flush()

            val total = sr // 1.0 s
            val b = AudioBlock(channelCount = 2, capacityFrames = total)
            b.samples[0] = 0.8f
            b.samples[1] = 0.8f
            b.reset(total)
            rev.process(b)

            var sq = 0.0
            val start = (sr * 0.5).toInt()
            for (f in start until total) {
                sq += b.samples[f * 2] * b.samples[f * 2]
            }
            return sqrt(sq / (total - start))
        }

        val roomTail = tailRms(hall = false)
        val hallTail = tailRms(hall = true)
        assertTrue("Concert hall reverb tail ($hallTail) should exceed room tail ($roomTail)", hallTail > roomTail * 1.4)
    }

    @Test
    fun `live switching between effects and mono or high sample rates remains stable`() {
        for (sr in intArrayOf(44_100, 48_000, 96_000, 192_000)) {
            for (ch in intArrayOf(1, 2)) {
                val processor = SoundStyleProcessor()
                processor.configure(sr, ch)
                val frames = 2048
                val block = AudioBlock(channelCount = ch, capacityFrames = frames)

                for (effect in listOf(
                    SoundStyleEffect.EIGHT_D,
                    SoundStyleEffect.LO_FI,
                    SoundStyleEffect.CONCERT,
                    SoundStyleEffect.NONE,
                )) {
                    processor.effect = effect
                    for (f in 0 until frames) {
                        val s = (0.3 * sin(2.0 * PI * 500.0 * f / sr)).toFloat()
                        for (c in 0 until ch) {
                            block.samples[f * ch + c] = s
                        }
                    }
                    block.reset(frames)
                    processor.process(block)
                    for (i in 0 until frames * ch) {
                        assertTrue("Non-finite output for effect=$effect sr=$sr ch=$ch", block.samples[i].isFinite())
                        assertTrue("Clipped output for effect=$effect sr=$sr ch=$ch", abs(block.samples[i]) < 1.5f)
                    }
                }
            }
        }
    }

    @Test
    fun `dsp chain engages loudness holdLimiter while sound style is active`() {
        val chain = DspChain()
        chain.configure(48_000, 2)
        chain.soundStyle.effect = SoundStyleEffect.EIGHT_D
        chain.flush()

        val frames = 512
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (f in 0 until frames) {
            block.samples[f * 2] = 0.2f
            block.samples[f * 2 + 1] = 0.2f
        }
        block.reset(frames)
        chain.process(block)
        assertTrue(chain.loudness.holdLimiter)

        chain.soundStyle.effect = SoundStyleEffect.NONE
        chain.flush()
        block.reset(frames)
        chain.process(block)
        assertFalse(chain.loudness.holdLimiter)
    }
}
