#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>

#include "lame.h"
#include "FLAC/stream_encoder.h"

namespace {

int selectMp3OutputRate(int inRate) {
    switch (inRate) {
        case 8000:
        case 11025:
        case 12000:
        case 16000:
        case 22050:
        case 24000:
        case 32000:
        case 44100:
        case 48000:
            return inRate;
        default:
            return (inRate > 0 && inRate % 44100 == 0) ? 44100 : 48000;
    }
}

struct Mp3EncoderState {
    lame_global_flags* gfp = nullptr;
    FILE* fp = nullptr;
    int channels = 2;
    std::vector<float> clamped;
    std::vector<unsigned char> mp3Buf;
};

struct FlacEncoderState {
    FLAC__StreamEncoder* enc = nullptr;
    int channels = 2;
    int bitsPerSample = 16;
    std::vector<float> temp;
    std::vector<FLAC__int32> pcmInt;
};

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_music_bitchord_download_NativeAudioEncoder_nativeMp3Open(
        JNIEnv* env,
        jobject /* thiz */,
        jstring path,
        jint sampleRate,
        jint channels,
        jint kbps) {
    if (!path || sampleRate <= 0 || (channels != 1 && channels != 2) || kbps <= 0) {
        return 0;
    }
    const char* cPath = env->GetStringUTFChars(path, nullptr);
    if (!cPath) return 0;

    FILE* fp = std::fopen(cPath, "w+b");
    env->ReleaseStringUTFChars(path, cPath);
    if (!fp) return 0;

    lame_global_flags* gfp = lame_init();
    if (!gfp) {
        std::fclose(fp);
        return 0;
    }

    const int outRate = selectMp3OutputRate(sampleRate);
    lame_set_in_samplerate(gfp, sampleRate);
    lame_set_out_samplerate(gfp, outRate);
    lame_set_num_channels(gfp, channels);
    lame_set_mode(gfp, channels == 1 ? MONO : JOINT_STEREO);
    lame_set_brate(gfp, kbps);
    lame_set_quality(gfp, 2);
    lame_set_write_id3tag_automatic(gfp, 0);
    lame_set_bWriteVbrTag(gfp, 1);

    if (lame_init_params(gfp) < 0) {
        lame_close(gfp);
        std::fclose(fp);
        return 0;
    }

    auto* state = new Mp3EncoderState();
    state->gfp = gfp;
    state->fp = fp;
    state->channels = channels;
    state->mp3Buf.resize(16384);
    return reinterpret_cast<jlong>(state);
}

JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_download_NativeAudioEncoder_nativeMp3EncodeFloat(
        JNIEnv* env,
        jobject /* thiz */,
        jlong handle,
        jfloatArray interleavedPcm,
        jint frameCount) {
    auto* state = reinterpret_cast<Mp3EncoderState*>(handle);
    if (!state || !state->gfp || !state->fp || !interleavedPcm || frameCount <= 0) {
        return JNI_FALSE;
    }

    const jsize totalSamples = static_cast<jsize>(frameCount) * state->channels;
    if (env->GetArrayLength(interleavedPcm) < totalSamples) {
        return JNI_FALSE;
    }

    state->clamped.resize(static_cast<size_t>(totalSamples));
    env->GetFloatArrayRegion(interleavedPcm, 0, totalSamples, state->clamped.data());
    if (env->ExceptionCheck()) {
        return JNI_FALSE;
    }

    for (float& sample : state->clamped) {
        if (!std::isfinite(sample)) {
            sample = 0.0f;
        } else if (sample > 1.0f) {
            sample = 1.0f;
        } else if (sample < -1.0f) {
            sample = -1.0f;
        }
    }

    const size_t minMp3Buf = static_cast<size_t>(1.25 * frameCount) + 7200;
    if (state->mp3Buf.size() < minMp3Buf) {
        state->mp3Buf.resize(minMp3Buf);
    }

    int written = 0;
    if (state->channels == 1) {
        written = lame_encode_buffer_ieee_float(
                state->gfp,
                state->clamped.data(),
                nullptr,
                frameCount,
                state->mp3Buf.data(),
                static_cast<int>(state->mp3Buf.size()));
    } else {
        written = lame_encode_buffer_interleaved_ieee_float(
                state->gfp,
                state->clamped.data(),
                frameCount,
                state->mp3Buf.data(),
                static_cast<int>(state->mp3Buf.size()));
    }

    if (written < 0) {
        return JNI_FALSE;
    }
    if (written > 0) {
        const size_t count = static_cast<size_t>(written);
        if (std::fwrite(state->mp3Buf.data(), 1, count, state->fp) != count) {
            return JNI_FALSE;
        }
    }
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_download_NativeAudioEncoder_nativeMp3Close(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jlong handle,
        jboolean cancel) {
    auto* state = reinterpret_cast<Mp3EncoderState*>(handle);
    if (!state) return JNI_FALSE;

    bool ok = true;
    if (state->gfp && state->fp) {
        if (!cancel) {
            if (state->mp3Buf.size() < 8192) state->mp3Buf.resize(8192);
            const int flushed = lame_encode_flush(
                    state->gfp,
                    state->mp3Buf.data(),
                    static_cast<int>(state->mp3Buf.size()));
            if (flushed < 0) {
                ok = false;
            } else if (flushed > 0) {
                const size_t count = static_cast<size_t>(flushed);
                if (std::fwrite(state->mp3Buf.data(), 1, count, state->fp) != count) {
                    ok = false;
                }
            }
            if (ok && std::fflush(state->fp) == 0) {
                lame_mp3_tags_fid(state->gfp, state->fp);
            }
        }
    }
    if (state->fp) {
        if (std::fclose(state->fp) != 0) ok = false;
        state->fp = nullptr;
    }
    if (state->gfp) {
        lame_close(state->gfp);
        state->gfp = nullptr;
    }
    delete state;
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_music_bitchord_download_NativeAudioEncoder_nativeFlacOpen(
        JNIEnv* env,
        jobject /* thiz */,
        jstring path,
        jint sampleRate,
        jint channels,
        jint bitsPerSample,
        jint compressionLevel) {
    if (!path || sampleRate <= 0 || (channels != 1 && channels != 2) ||
        (bitsPerSample != 16 && bitsPerSample != 24)) {
        return 0;
    }
    const char* cPath = env->GetStringUTFChars(path, nullptr);
    if (!cPath) return 0;

    FLAC__StreamEncoder* enc = FLAC__stream_encoder_new();
    if (!enc) {
        env->ReleaseStringUTFChars(path, cPath);
        return 0;
    }

    FLAC__stream_encoder_set_channels(enc, static_cast<uint32_t>(channels));
    FLAC__stream_encoder_set_bits_per_sample(enc, static_cast<uint32_t>(bitsPerSample));
    FLAC__stream_encoder_set_sample_rate(enc, static_cast<uint32_t>(sampleRate));
    FLAC__stream_encoder_set_compression_level(
            enc, static_cast<uint32_t>(std::clamp(static_cast<int>(compressionLevel), 0, 8)));
    FLAC__stream_encoder_set_verify(enc, false);

    const FLAC__StreamEncoderInitStatus status =
            FLAC__stream_encoder_init_file(enc, cPath, nullptr, nullptr);
    env->ReleaseStringUTFChars(path, cPath);
    if (status != FLAC__STREAM_ENCODER_INIT_STATUS_OK) {
        FLAC__stream_encoder_delete(enc);
        return 0;
    }

    auto* state = new FlacEncoderState();
    state->enc = enc;
    state->channels = channels;
    state->bitsPerSample = bitsPerSample;
    return reinterpret_cast<jlong>(state);
}

JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_download_NativeAudioEncoder_nativeFlacEncodeFloat(
        JNIEnv* env,
        jobject /* thiz */,
        jlong handle,
        jfloatArray interleavedPcm,
        jint frameCount) {
    auto* state = reinterpret_cast<FlacEncoderState*>(handle);
    if (!state || !state->enc || !interleavedPcm || frameCount <= 0) {
        return JNI_FALSE;
    }

    const jsize totalSamples = static_cast<jsize>(frameCount) * state->channels;
    if (env->GetArrayLength(interleavedPcm) < totalSamples) {
        return JNI_FALSE;
    }

    state->temp.resize(static_cast<size_t>(totalSamples));
    env->GetFloatArrayRegion(interleavedPcm, 0, totalSamples, state->temp.data());
    if (env->ExceptionCheck()) {
        return JNI_FALSE;
    }

    const double maxPos = state->bitsPerSample == 24 ? 8388607.0 : 32767.0;
    const double minNeg = state->bitsPerSample == 24 ? -8388608.0 : -32768.0;
    const double scale = maxPos;

    state->pcmInt.resize(static_cast<size_t>(totalSamples));
    for (jsize i = 0; i < totalSamples; ++i) {
        const float s = state->temp[static_cast<size_t>(i)];
        if (!std::isfinite(s)) {
            state->pcmInt[static_cast<size_t>(i)] = 0;
        } else {
            const double clamped = std::clamp(static_cast<double>(s), -1.0, 1.0);
            const double scaled = std::clamp(std::llround(clamped * scale),
                                             static_cast<long long>(minNeg),
                                             static_cast<long long>(maxPos));
            state->pcmInt[static_cast<size_t>(i)] = static_cast<FLAC__int32>(scaled);
        }
    }

    const FLAC__bool ok = FLAC__stream_encoder_process_interleaved(
            state->enc, state->pcmInt.data(), static_cast<uint32_t>(frameCount));
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_download_NativeAudioEncoder_nativeFlacClose(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jlong handle,
        jboolean cancel) {
    auto* state = reinterpret_cast<FlacEncoderState*>(handle);
    if (!state) return JNI_FALSE;

    bool ok = true;
    if (state->enc) {
        if (!cancel) {
            ok = FLAC__stream_encoder_finish(state->enc) != 0;
        }
        FLAC__stream_encoder_delete(state->enc);
        state->enc = nullptr;
    }
    delete state;
    return ok ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
