package com.music.bitchord.playback

import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Float32 DSP stage implementing the non-speed spatial and tonal character
 * for Musify's Sound Style presets ([SoundStyleEffect.EIGHT_D],
 * [SoundStyleEffect.LO_FI], [SoundStyleEffect.CONCERT]).
 *
 * Self-bypasses before touching a single sample when [effect] is
 * [SoundStyleEffect.NONE] and the crossfade envelope has settled to zero, keeping
 * the pipeline byte-exact for normal playback. Transitions between effects glide
 * down to zero, flush filter histories, and glide back up so live preset changes
 * are completely click-free.
 */
class SoundStyleProcessor : FloatAudioProcessor {

    @Volatile
    var effect: SoundStyleEffect = SoundStyleEffect.NONE

    val isEnabled: Boolean
        get() = effect != SoundStyleEffect.NONE ||
            renderedEffect != SoundStyleEffect.NONE ||
            wetMix > BYPASS_EPSILON

    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    private var renderedEffect: SoundStyleEffect = SoundStyleEffect.NONE
    private var wetMix: Float = 0f
    private var fadeStep: Float = 0.001f

    // 8D quadrature LFO + ITD ring buffers + head-shadow filters
    private var oscCos: Double = 1.0
    private var oscSin: Double = 0.0
    private var oscCosStep: Double = 1.0
    private var oscSinStep: Double = 0.0
    private var oscNormCounter: Int = 0

    private var itdRingL = FloatArray(0)
    private var itdRingR = FloatArray(0)
    private var itdMask: Int = 0
    private var itdWriteIdx: Int = 0
    private var maxItdSamples: Float = 0f

    private var headShadowLpfL: Float = 0f
    private var headShadowLpfR: Float = 0f
    private var eightDCoeffL: Float = 0f
    private var eightDCoeffR: Float = 0f
    private var eightDGainL: Float = 1f
    private var eightDGainR: Float = 1f
    private var eightDDelayL: Float = 0f
    private var eightDDelayR: Float = 0f
    private var subBlockRemaining: Int = 0

    // Lo-fi filter states (per L/R channel)
    private var lofiHpAlpha: Float = 0.99f
    private var lofiBassAlpha: Float = 0.97f
    private var lofiLpAlpha: Float = 0.55f
    private var lofiHpPrevInL: Float = 0f
    private var lofiHpPrevOutL: Float = 0f
    private var lofiHpPrevInR: Float = 0f
    private var lofiHpPrevOutR: Float = 0f
    private var lofiBassL: Float = 0f
    private var lofiBassR: Float = 0f
    private var lofiLp1L: Float = 0f
    private var lofiLp2L: Float = 0f
    private var lofiLp1R: Float = 0f
    private var lofiLp2R: Float = 0f

    // Concert early-reflection slap buffers
    private var concertRingL = FloatArray(0)
    private var concertRingR = FloatArray(0)
    private var concertIdxL: Int = 0
    private var concertIdxR: Int = 0
    private var concertLpfL: Float = 0f
    private var concertLpfR: Float = 0f
    private var concertLpfAlpha: Float = 0.5f

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount

        if (sampleRate <= 0 || channelCount <= 0) {
            releaseBuffers()
            return
        }

        val sr = sampleRate.toDouble()
        fadeStep = (1.0 / (FADE_TIME_SEC * sr)).toFloat().coerceIn(0.0001f, 0.05f)

        val omega = 2.0 * PI * ROTATION_HZ / sr
        oscCosStep = cos(omega)
        oscSinStep = sin(omega)

        maxItdSamples = (sr * MAX_ITD_SEC).toFloat().coerceAtLeast(1f)
        val itdSize = nextPowerOfTwo(ceil(maxItdSamples.toDouble()).toInt() + 4)
        itdRingL = FloatArray(itdSize)
        itdRingR = FloatArray(itdSize)
        itdMask = itdSize - 1

        lofiHpAlpha = exp(-2.0 * PI * LOFI_HPF_HZ / sr).toFloat().coerceIn(0f, 0.9999f)
        lofiBassAlpha = exp(-2.0 * PI * LOFI_BASS_HZ / sr).toFloat().coerceIn(0f, 0.9999f)
        val lofiCutoff = min(LOFI_LPF_HZ, sr * 0.44)
        lofiLpAlpha = exp(-2.0 * PI * lofiCutoff / sr).toFloat().coerceIn(0f, 0.99f)

        val concertDelaySamplesL = (sr * CONCERT_SLAP_L_SEC).roundToInt().coerceAtLeast(1)
        val concertDelaySamplesR = (sr * CONCERT_SLAP_R_SEC).roundToInt().coerceAtLeast(1)
        concertRingL = FloatArray(concertDelaySamplesL)
        concertRingR = FloatArray(concertDelaySamplesR)
        val concertCutoff = min(CONCERT_SLAP_LPF_HZ, sr * 0.44)
        concertLpfAlpha = exp(-2.0 * PI * concertCutoff / sr).toFloat().coerceIn(0f, 0.99f)

        renderedEffect = effect
        wetMix = if (renderedEffect == SoundStyleEffect.NONE) 0f else 1f
        clearState()
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames == 0 || sampleRate <= 0 || channelCount <= 0) return

        val target = effect
        if (target == SoundStyleEffect.NONE &&
            renderedEffect == SoundStyleEffect.NONE &&
            wetMix <= BYPASS_EPSILON
        ) {
            return
        }

        val samples = block.samples
        val ch = block.channelCount
        var idx = 0

        for (f in 0 until frames) {
            // Smooth, click-free crossfade when switching presets or toggling bypass.
            if (renderedEffect != target) {
                wetMix = max(0f, wetMix - fadeStep)
                if (wetMix <= BYPASS_EPSILON) {
                    wetMix = 0f
                    clearState()
                    renderedEffect = target
                }
            } else if (renderedEffect != SoundStyleEffect.NONE && wetMix < 1f) {
                wetMix = min(1f, wetMix + fadeStep)
            }

            val active = renderedEffect
            val mix = wetMix
            if (active == SoundStyleEffect.NONE || mix <= BYPASS_EPSILON) {
                idx += ch
                continue
            }

            when (active) {
                SoundStyleEffect.EIGHT_D -> {
                    if (ch >= 2 && itdRingL.isNotEmpty()) {
                        processEightDFrame(samples, idx, mix)
                    }
                }
                SoundStyleEffect.LO_FI -> processLofiFrame(samples, idx, ch, mix)
                SoundStyleEffect.CONCERT -> {
                    if (concertRingL.isNotEmpty()) {
                        processConcertFrame(samples, idx, ch, mix)
                    }
                }
                SoundStyleEffect.NONE -> Unit
            }

            idx += ch
        }

        if (target == SoundStyleEffect.NONE && renderedEffect == SoundStyleEffect.NONE && wetMix <= BYPASS_EPSILON) {
            wetMix = 0f
            clearState()
        }
    }

    private fun processEightDFrame(samples: FloatArray, idx: Int, mix: Float) {
        // Advance quadrature azimuth oscillator.
        val nextCos = oscCos * oscCosStep - oscSin * oscSinStep
        val nextSin = oscSin * oscCosStep + oscCos * oscSinStep
        oscCos = nextCos
        oscSin = nextSin
        oscNormCounter++
        if (oscNormCounter >= 256) {
            oscNormCounter = 0
            val norm = 1.0 / sqrt(oscCos * oscCos + oscSin * oscSin)
            oscCos *= norm
            oscSin *= norm
        }

        val pan = oscSin.toFloat().coerceIn(-1f, 1f)
        val frontBack = oscCos.toFloat().coerceIn(-1f, 1f)
        val rearFactor = max(0f, -frontBack)

        if (subBlockRemaining <= 0) {
            subBlockRemaining = EIGHT_D_SUBBLOCK_FRAMES
            val sr = sampleRate.toDouble()
            val nyquistSafeMax = min(18_000.0, sr * 0.44)
            val shadowMin = min(2_800.0, nyquistSafeMax * 0.5)
            val shadowL = (max(0f, pan) * 0.85f + rearFactor * 0.35f).coerceIn(0f, 1f)
            val shadowR = (max(0f, -pan) * 0.85f + rearFactor * 0.35f).coerceIn(0f, 1f)
            val fcL = nyquistSafeMax * (shadowMin / nyquistSafeMax).pow(shadowL.toDouble())
            val fcR = nyquistSafeMax * (shadowMin / nyquistSafeMax).pow(shadowR.toDouble())
            eightDCoeffL = exp(-2.0 * PI * fcL / sr).toFloat().coerceIn(0f, 0.99f)
            eightDCoeffR = exp(-2.0 * PI * fcR / sr).toFloat().coerceIn(0f, 0.99f)
        }
        subBlockRemaining--

        // Constant-power-plus-bleed ILD with mild front-to-back presence taper.
        val cosA = sqrt(((1f - pan) * 0.5f).coerceIn(0f, 1f))
        val sinA = sqrt(((1f + pan) * 0.5f).coerceIn(0f, 1f))
        val rearAtten = 1f - 0.12f * rearFactor
        eightDGainL = (EIGHT_D_FAR_FLOOR + (1f - EIGHT_D_FAR_FLOOR) * cosA) * rearAtten
        eightDGainR = (EIGHT_D_FAR_FLOOR + (1f - EIGHT_D_FAR_FLOOR) * sinA) * rearAtten

        eightDDelayL = max(0f, pan) * maxItdSamples
        eightDDelayR = max(0f, -pan) * maxItdSamples

        val inL = samples[idx]
        val inR = samples[idx + 1]

        // Keep 18% opposite-channel anchor so hard-panned stereo stems still stay cohesive as they circle.
        val srcL = inL * 0.82f + inR * 0.18f
        val srcR = inR * 0.82f + inL * 0.18f

        val wIdx = itdWriteIdx
        itdRingL[wIdx] = srcL
        itdRingR[wIdx] = srcR

        val delL = readFractional(itdRingL, wIdx, eightDDelayL, itdMask)
        val delR = readFractional(itdRingR, wIdx, eightDDelayR, itdMask)
        itdWriteIdx = (wIdx + 1) and itdMask

        val lpL = headShadowLpfL + (1f - eightDCoeffL) * (delL - headShadowLpfL)
        val lpR = headShadowLpfR + (1f - eightDCoeffR) * (delR - headShadowLpfR)
        headShadowLpfL = if (abs(lpL) < DENORMAL_FLOOR) 0f else lpL
        headShadowLpfR = if (abs(lpR) < DENORMAL_FLOOR) 0f else lpR

        val wetL = headShadowLpfL * eightDGainL
        val wetR = headShadowLpfR * eightDGainR

        samples[idx] = inL + mix * (wetL - inL)
        samples[idx + 1] = inR + mix * (wetR - inR)
    }

    private fun processLofiFrame(samples: FloatArray, idx: Int, ch: Int, mix: Float) {
        if (ch == 1) {
            val inM = samples[idx]
            val hp = lofiHpAlpha * (lofiHpPrevOutL + inM - lofiHpPrevInL)
            lofiHpPrevInL = inM
            lofiHpPrevOutL = if (abs(hp) < DENORMAL_FLOOR) 0f else hp

            val bass = lofiBassL + (1f - lofiBassAlpha) * (lofiHpPrevOutL - lofiBassL)
            lofiBassL = if (abs(bass) < DENORMAL_FLOOR) 0f else bass
            val warmed = lofiHpPrevOutL + 0.26f * lofiBassL

            val lp1 = lofiLp1L + (1f - lofiLpAlpha) * (warmed - lofiLp1L)
            lofiLp1L = if (abs(lp1) < DENORMAL_FLOOR) 0f else lp1
            val lp2 = lofiLp2L + (1f - lofiLpAlpha) * (lofiLp1L - lofiLp2L)
            lofiLp2L = if (abs(lp2) < DENORMAL_FLOOR) 0f else lp2

            val wetM = (lofiLp2L / (1f + 0.14f * abs(lofiLp2L))) * 0.94f
            samples[idx] = inM + mix * (wetM - inM)
            return
        }

        val inL = samples[idx]
        val inR = samples[idx + 1]

        val hpL = lofiHpAlpha * (lofiHpPrevOutL + inL - lofiHpPrevInL)
        lofiHpPrevInL = inL
        lofiHpPrevOutL = if (abs(hpL) < DENORMAL_FLOOR) 0f else hpL

        val hpR = lofiHpAlpha * (lofiHpPrevOutR + inR - lofiHpPrevInR)
        lofiHpPrevInR = inR
        lofiHpPrevOutR = if (abs(hpR) < DENORMAL_FLOOR) 0f else hpR

        val bassL = lofiBassL + (1f - lofiBassAlpha) * (lofiHpPrevOutL - lofiBassL)
        lofiBassL = if (abs(bassL) < DENORMAL_FLOOR) 0f else bassL
        val bassR = lofiBassR + (1f - lofiBassAlpha) * (lofiHpPrevOutR - lofiBassR)
        lofiBassR = if (abs(bassR) < DENORMAL_FLOOR) 0f else bassR

        val warmL = lofiHpPrevOutL + 0.26f * lofiBassL
        val warmR = lofiHpPrevOutR + 0.26f * lofiBassR

        val lp1L = lofiLp1L + (1f - lofiLpAlpha) * (warmL - lofiLp1L)
        lofiLp1L = if (abs(lp1L) < DENORMAL_FLOOR) 0f else lp1L
        val lp2L = lofiLp2L + (1f - lofiLpAlpha) * (lp1L - lofiLp2L)
        lofiLp2L = if (abs(lp2L) < DENORMAL_FLOOR) 0f else lp2L

        val lp1R = lofiLp1R + (1f - lofiLpAlpha) * (warmR - lofiLp1R)
        lofiLp1R = if (abs(lp1R) < DENORMAL_FLOOR) 0f else lp1R
        val lp2R = lofiLp2R + (1f - lofiLpAlpha) * (lp1R - lofiLp2R)
        lofiLp2R = if (abs(lp2R) < DENORMAL_FLOOR) 0f else lp2R

        val satL = (lofiLp2L / (1f + 0.14f * abs(lofiLp2L))) * 0.94f
        val satR = (lofiLp2R / (1f + 0.14f * abs(lofiLp2R))) * 0.94f

        // Gentle stereo narrowing gives an intimate late-night room image.
        val mid = 0.5f * (satL + satR)
        val side = 0.5f * (satL - satR) * LOFI_STEREO_WIDTH
        val wetL = mid + side
        val wetR = mid - side

        samples[idx] = inL + mix * (wetL - inL)
        samples[idx + 1] = inR + mix * (wetR - inR)
    }

    private fun processConcertFrame(samples: FloatArray, idx: Int, ch: Int, mix: Float) {
        if (ch == 1) {
            val inM = samples[idx]
            val delayed = concertRingL[concertIdxL]
            concertRingL[concertIdxL] = inM
            concertIdxL = (concertIdxL + 1) % concertRingL.size
            val lp = concertLpfL + (1f - concertLpfAlpha) * (delayed - concertLpfL)
            concertLpfL = if (abs(lp) < DENORMAL_FLOOR) 0f else lp
            val wetM = inM * 0.92f + concertLpfL * 0.12f
            samples[idx] = inM + mix * (wetM - inM)
            return
        }

        val inL = samples[idx]
        val inR = samples[idx + 1]

        // Wide stereo auditorium soundstage + crossed damped early reflections.
        val delayedL = concertRingL[concertIdxL]
        concertRingL[concertIdxL] = inL
        concertIdxL++
        if (concertIdxL >= concertRingL.size) concertIdxL = 0

        val delayedR = concertRingR[concertIdxR]
        concertRingR[concertIdxR] = inR
        concertIdxR++
        if (concertIdxR >= concertRingR.size) concertIdxR = 0

        val lpL = concertLpfL + (1f - concertLpfAlpha) * (delayedR - concertLpfL)
        concertLpfL = if (abs(lpL) < DENORMAL_FLOOR) 0f else lpL
        val lpR = concertLpfR + (1f - concertLpfAlpha) * (delayedL - concertLpfR)
        concertLpfR = if (abs(lpR) < DENORMAL_FLOOR) 0f else lpR

        val mid = 0.5f * (inL + inR) * CONCERT_MID_TRIM
        val side = 0.5f * (inL - inR) * CONCERT_STEREO_WIDTH
        val wetL = mid + side + concertLpfL * CONCERT_EARLY_REFLECTION_GAIN
        val wetR = mid - side + concertLpfR * CONCERT_EARLY_REFLECTION_GAIN

        samples[idx] = inL + mix * (wetL - inL)
        samples[idx + 1] = inR + mix * (wetR - inR)
    }

    override fun flush() {
        clearState()
        renderedEffect = effect
        wetMix = if (renderedEffect == SoundStyleEffect.NONE) 0f else 1f
    }

    override fun reset() {
        sampleRate = 0
        channelCount = 0
        renderedEffect = SoundStyleEffect.NONE
        wetMix = 0f
        releaseBuffers()
    }

    private fun clearState() {
        oscCos = 1.0
        oscSin = 0.0
        oscNormCounter = 0
        itdRingL.fill(0f)
        itdRingR.fill(0f)
        itdWriteIdx = 0
        headShadowLpfL = 0f
        headShadowLpfR = 0f
        eightDGainL = 1f
        eightDGainR = 1f
        eightDDelayL = 0f
        eightDDelayR = 0f
        subBlockRemaining = 0

        lofiHpPrevInL = 0f
        lofiHpPrevOutL = 0f
        lofiHpPrevInR = 0f
        lofiHpPrevOutR = 0f
        lofiBassL = 0f
        lofiBassR = 0f
        lofiLp1L = 0f
        lofiLp2L = 0f
        lofiLp1R = 0f
        lofiLp2R = 0f

        concertRingL.fill(0f)
        concertRingR.fill(0f)
        concertIdxL = 0
        concertIdxR = 0
        concertLpfL = 0f
        concertLpfR = 0f
    }

    private fun releaseBuffers() {
        itdRingL = FloatArray(0)
        itdRingR = FloatArray(0)
        itdMask = 0
        concertRingL = FloatArray(0)
        concertRingR = FloatArray(0)
        clearState()
    }

    private fun readFractional(ring: FloatArray, writeIdx: Int, delaySamples: Float, mask: Int): Float {
        val intDelay = delaySamples.toInt()
        val frac = delaySamples - intDelay
        val idx0 = (writeIdx - intDelay) and mask
        val idx1 = (idx0 - 1) and mask
        val s0 = ring[idx0]
        val s1 = ring[idx1]
        return s0 + frac * (s1 - s0)
    }

    private fun nextPowerOfTwo(n: Int): Int {
        var v = n.coerceAtLeast(8) - 1
        v = v or (v shr 1)
        v = v or (v shr 2)
        v = v or (v shr 4)
        v = v or (v shr 8)
        v = v or (v shr 16)
        return v + 1
    }

    private companion object {
        const val FADE_TIME_SEC = 0.025
        const val BYPASS_EPSILON = 0.0001f
        const val DENORMAL_FLOOR = 1e-18f

        // 8D circular binaural orbit (~8.7 seconds per 360-degree revolution)
        const val ROTATION_HZ = 0.115
        const val MAX_ITD_SEC = 0.00058
        const val EIGHT_D_FAR_FLOOR = 0.16f
        const val EIGHT_D_SUBBLOCK_FRAMES = 16

        // Lo-fi warm vinyl/tape voicing
        const val LOFI_HPF_HZ = 34.0
        const val LOFI_BASS_HZ = 190.0
        const val LOFI_LPF_HZ = 4_400.0
        const val LOFI_STEREO_WIDTH = 0.86f

        // Concert hall stereo stage + early reflections
        const val CONCERT_SLAP_L_SEC = 0.011
        const val CONCERT_SLAP_R_SEC = 0.014
        const val CONCERT_SLAP_LPF_HZ = 6_200.0
        const val CONCERT_STEREO_WIDTH = 1.38f
        const val CONCERT_MID_TRIM = 0.90f
        const val CONCERT_EARLY_REFLECTION_GAIN = 0.13f
    }
}
