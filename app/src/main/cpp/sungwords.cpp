// The bridge from Kotlin to whisper.cpp: hears the words sung in a stretch of sound, and when each starts.
#include <jni.h>
#include <mutex>
#include <new>
#include <string>
#include <whisper.h>
#include "whisper-scoring.h"

extern "C" size_t crosstune_whisper_cross_cache(whisper_context*, void*, bool);
extern "C" int crosstune_whisper_align_dtw(whisper_context*, const char*, const whisper_token*, int, int, int, int64_t*);

namespace {
struct Session {
    whisper_context* context;
    bool ready_to_score = false;
};

Session* session(jlong instance) { return reinterpret_cast<Session*>(instance); }

// Nothing is printed: Android has no console for it.
void quiet(ggml_log_level, const char*, void*) {}
std::once_flag quiet_once;

// A line is scored against the whole window, not just a tail the free
// transcription may go back to after it writes a segment.
struct WindowEncoding {
    int passes = 0;
    std::vector<char> saved;
    bool failed = false;
};

bool keep_first(whisper_context* ctx, whisper_state*, void* data) noexcept {
    auto& window = *static_cast<WindowEncoding*>(data);
    if (window.passes++ == 1) {
        try {
            window.saved.resize(crosstune_whisper_cross_cache(ctx, nullptr, false));
            window.failed = window.saved.empty() || crosstune_whisper_cross_cache(ctx, window.saved.data(), false) != window.saved.size();
        } catch (...) {
            // Free transcription can still time the words. Never score against just its tail.
            window.failed = true;
        }
    }
    return true;
}
}

extern "C" {

JNIEXPORT jlong JNICALL Java_com_astrovm_crosstune_NativeWhisper_nativeOpen(JNIEnv* env, jobject, jstring model) {
    const char* path = env->GetStringUTFChars(model, nullptr);
    if (path == nullptr) return 0;
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    // When each word starts, from where the model listens as it writes it; flash attention can't say.
    params.flash_attn = false;
    params.dtw_token_timestamps = true;
    params.dtw_aheads_preset = WHISPER_AHEADS_TINY;
    whisper_context* instance = nullptr;
    try {
        std::call_once(quiet_once, [] { whisper_log_set(quiet, nullptr); });
        instance = whisper_init_from_file_with_params(path, params);
    } catch (...) {
        // The model is unavailable when its native memory cannot be allocated.
    }
    env->ReleaseStringUTFChars(model, path);
    if (instance == nullptr) return 0;
    auto* opened = new (std::nothrow) Session{instance};
    if (opened == nullptr) whisper_free(instance);
    return reinterpret_cast<jlong>(opened);
}

// The words heard in [samples], 16 kHz mono, one a line: when it starts in milliseconds, a tab, and the word.
// As bytes, since a token can end partway through a letter, which Java's strings won't take. Null when
// whisper.cpp fails on them, as out of memory, which isn't the same as music with no words in it.
JNIEXPORT jbyteArray JNICALL Java_com_astrovm_crosstune_NativeWhisper_nativeWords(JNIEnv* env, jobject, jlong instance, jfloatArray samples, jstring language, jint threads) {
    auto* opened = session(instance);
    opened->ready_to_score = false;
    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH);
    params.beam_search.beam_size = 5;
    params.n_threads = threads;
    params.no_context = true;
    params.token_timestamps = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;
    params.print_timestamps = false;
    const char* lang = language == nullptr ? nullptr : env->GetStringUTFChars(language, nullptr);
    if (language != nullptr && lang == nullptr) return nullptr;
    params.language = lang == nullptr ? "auto" : lang;
    jsize count = env->GetArrayLength(samples);
    WindowEncoding window;
    // Japanese lyrics can play in a recording whose speech language is English or auto-detected.
    if (count >= 20 * sung::sample_rate) {
        params.encoder_begin_callback = keep_first;
        params.encoder_begin_callback_user_data = &window;
    }
    jfloat* sound = env->GetFloatArrayElements(samples, nullptr);
    std::string words;
    bool heard = false;
    try {
        auto* ctx = opened->context;
        heard = sound != nullptr && whisper_full(ctx, params, sound, count) == 0;
        if (heard) {
            if (!window.failed && !window.saved.empty()) {
                window.failed = crosstune_whisper_cross_cache(ctx, window.saved.data(), true) != window.saved.size();
            }
            whisper_token last = whisper_token_eot(ctx);
            for (int segment = 0; segment < whisper_full_n_segments(ctx); segment++) {
                for (int token = 0; token < whisper_full_n_tokens(ctx, segment); token++) {
                    whisper_token_data data = whisper_full_get_token_data(ctx, segment, token);
                    // Timestamps, the start and end marks, and the like aren't words.
                    if (data.id >= last) continue;
                    const char* text = whisper_full_get_token_text(ctx, segment, token);
                    // A token starting with a space starts a word; the rest go on with the one before.
                    bool starts = text[0] == ' ' || words.empty();
                    if (starts) {
                        if (!words.empty()) words += '\n';
                        words += std::to_string(data.t_dtw < 0 ? -1 : data.t_dtw * 10);
                        words += '\t';
                    }
                    words += text;
                }
            }
            opened->ready_to_score = !window.failed;
        }
    } catch (...) {
        heard = false;
    }
    if (sound != nullptr) env->ReleaseFloatArrayElements(samples, sound, JNI_ABORT);
    if (lang != nullptr) env->ReleaseStringUTFChars(language, lang);
    if (!heard) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(words.size()));
    if (out != nullptr) env->SetByteArrayRegion(out, 0, static_cast<jsize>(words.size()), reinterpret_cast<const jbyte*>(words.data()));
    return out;
}

JNIEXPORT void JNICALL Java_com_astrovm_crosstune_NativeWhisper_nativeClose(JNIEnv*, jobject, jlong instance) {
    auto* opened = session(instance);
    whisper_free(opened->context);
    delete opened;
}

// A busy scoring job keeps only the PCM of later windows. Rebuild the same whole-window
// encoding without asking Whisper to transcribe words that were already placed.
JNIEXPORT jboolean JNICALL Java_com_astrovm_crosstune_NativeWhisper_nativeEncode(
    JNIEnv* env, jobject, jlong instance, jfloatArray samples, jint threads) {
    auto* opened = session(instance);
    opened->ready_to_score = false;
    const jsize count = env->GetArrayLength(samples);
    jfloat* sound = env->GetFloatArrayElements(samples, nullptr);
    if (sound == nullptr) return false;
    try {
        opened->ready_to_score = sung::encode(opened->context, sound, count, threads);
    } catch (...) {
        // Leave the dictionary reading when the encoder runs out of memory.
    }
    env->ReleaseFloatArrayElements(samples, sound, JNI_ABORT);
    return opened->ready_to_score;
}

// The song was already encoded on this same context. The silence
// reference is requested after the sound scores, once for the song's queries.
JNIEXPORT jfloatArray JNICALL Java_com_astrovm_crosstune_NativeWhisper_nativeScores(
    JNIEnv* env, jobject, jlong instance, jobjectArray lines, jboolean silence, jint threads) try {
    auto* opened = session(instance);
    if (!opened->ready_to_score) return nullptr;
    auto* ctx = opened->context;
    if (silence && !sung::encode_silence(ctx, threads)) return nullptr;
    const jsize count = env->GetArrayLength(lines);
    std::vector<float> scores;
    scores.reserve(count);
    for (jsize i = 0; i < count; ++i) {
        auto line = static_cast<jbyteArray>(env->GetObjectArrayElement(lines, i));
        if (line == nullptr) return nullptr;
        const auto length = env->GetArrayLength(line);
        // Java's modified UTF-8 changes supplementary characters. Whisper
        // tokenizes the same UTF-8 bytes as a line from a file on the host.
        std::vector<char> text(static_cast<size_t>(length) + 1, '\0');
        if (length > 0) env->GetByteArrayRegion(line, 0, length, reinterpret_cast<jbyte*>(text.data()));
        if (env->ExceptionCheck()) return nullptr;
        scores.push_back(sung::score(ctx, text.data(), threads));
        env->DeleteLocalRef(line);
    }
    auto result = env->NewFloatArray(count);
    if (result != nullptr && count > 0) env->SetFloatArrayRegion(result, 0, count, scores.data());
    return result;
} catch (...) {
    session(instance)->ready_to_score = false;
    return nullptr;
}

// Align known lines against the window already encoded on this context via cross-attention DTW.
// Returns [start0Ms, end0Ms, start1Ms, end1Ms, ...] relative to the window start, or null on failure.
JNIEXPORT jlongArray JNICALL Java_com_astrovm_crosstune_NativeWhisper_nativeAlign(
    JNIEnv* env, jobject, jlong instance, jstring language, jobjectArray lines, jint durationMs, jint threads) {
    auto* opened = session(instance);
    if (!opened->ready_to_score || durationMs <= 0) return nullptr;
    auto* ctx = opened->context;
    const char* lang = language == nullptr ? nullptr : env->GetStringUTFChars(language, nullptr);
    if (language != nullptr && lang == nullptr) return nullptr;
    jlongArray result = nullptr;
    try {
        const jsize count = env->GetArrayLength(lines);
        std::vector<whisper_token> tokens;
        std::vector<std::pair<int, int>> spans;
        spans.reserve(count);
        bool ok = count > 0;
        for (jsize i = 0; i < count && ok; ++i) {
            auto line = static_cast<jbyteArray>(env->GetObjectArrayElement(lines, i));
            if (line == nullptr) {
                ok = false;
                break;
            }
            const auto length = env->GetArrayLength(line);
            std::string text;
            if (length > 0) {
                if (!tokens.empty()) text.push_back(' ');
                const size_t offset = text.size();
                text.resize(offset + static_cast<size_t>(length));
                env->GetByteArrayRegion(line, 0, length, reinterpret_cast<jbyte*>(text.data() + offset));
            }
            env->DeleteLocalRef(line);
            if (env->ExceptionCheck()) {
                ok = false;
                break;
            }
            const int n = text.empty() ? 0 : whisper_token_count(ctx, text.c_str());
            const int start = static_cast<int>(tokens.size());
            if (n > 0) {
                tokens.resize(static_cast<size_t>(start + n));
                if (whisper_tokenize(ctx, text.c_str(), tokens.data() + start, n) != n) {
                    ok = false;
                    break;
                }
            }
            spans.emplace_back(start, static_cast<int>(tokens.size()));
        }
        if (ok && !tokens.empty()) {
            std::vector<int64_t> out(tokens.size(), -1);
            const int n_frames = std::min(3000, static_cast<int>(durationMs / 10));
            const int aligned = crosstune_whisper_align_dtw(
                ctx, lang == nullptr ? "" : lang, tokens.data(), static_cast<int>(tokens.size()),
                n_frames, threads, out.data());
            if (aligned >= 0) {
                std::vector<jlong> times;
                times.reserve(static_cast<size_t>(count) * 2);
                for (const auto& [a, b] : spans) {
                    if (a < b) {
                        times.push_back(out[a] < 0 ? -1 : out[a] * 10);
                        times.push_back(out[b - 1] < 0 ? -1 : out[b - 1] * 10);
                    } else {
                        times.push_back(-1);
                        times.push_back(-1);
                    }
                }
                result = env->NewLongArray(static_cast<jsize>(times.size()));
                if (result != nullptr) env->SetLongArrayRegion(result, 0, static_cast<jsize>(times.size()), times.data());
            }
        }
    } catch (...) {
        opened->ready_to_score = false;
        result = nullptr;
    }
    if (lang != nullptr) env->ReleaseStringUTFChars(language, lang);
    return result;
}

}
