// A decoder with deterministic outcomes, linked to the production JNI bridge on the host.
#include <whisper.h>
#include <cstring>
#include <limits>
#include <new>

struct whisper_context {
    int outcome;
    float logits[6 * 8];
};

extern "C" {
void whisper_log_set(ggml_log_callback, void*) {}
whisper_context_params whisper_context_default_params() { return {}; }
whisper_context* whisper_init_from_file_with_params(const char*, whisper_context_params) { return new whisper_context{}; }
void whisper_free(whisper_context* ctx) { delete ctx; }
whisper_full_params whisper_full_default_params(whisper_sampling_strategy) { return {}; }
int whisper_full(whisper_context* ctx, whisper_full_params params, const float* samples, int count) {
    ctx->outcome = count > 0 ? static_cast<int>(samples[0]) : 0;
    if (count >= 20 * 16000) {
        if (params.encoder_begin_callback != nullptr) {
            if (!params.encoder_begin_callback(ctx, nullptr, params.encoder_begin_callback_user_data) ||
                !params.encoder_begin_callback(ctx, nullptr, params.encoder_begin_callback_user_data)) return 2;
        }
        ctx->outcome = 0;
        return 0;
    }
    return ctx->outcome == 1 ? 0 : ctx->outcome;
}
whisper_token whisper_token_eot(whisper_context*) { return 3; }
int whisper_full_n_segments(whisper_context* ctx) { return ctx->outcome == 1 ? 1 : 0; }
int whisper_full_n_tokens(whisper_context*, int) { return 1; }
whisper_token_data whisper_full_get_token_data(whisper_context*, int, int) {
    whisper_token_data data{};
    data.id = 1;
    data.t_dtw = 12;
    return data;
}
const char* whisper_full_get_token_text(whisper_context*, int, int) { return " hello"; }

int whisper_pcm_to_mel(whisper_context* ctx, const float* samples, int count, int) {
    ctx->outcome = count > 0 ? static_cast<int>(samples[0]) : -1;
    if (ctx->outcome == 44) return -1;
    if (ctx->outcome == 45) throw std::bad_alloc();
    return 0;
}
int whisper_encode(whisper_context*, int, int) { return 0; }
int whisper_n_text_ctx(whisper_context*) { return 6; }
int whisper_n_vocab(whisper_context*) { return 8; }
int whisper_lang_id(const char*) { return 0; }
whisper_token whisper_token_sot(whisper_context*) { return 4; }
whisper_token whisper_token_lang(whisper_context*, int) { return 5; }
whisper_token whisper_token_transcribe(whisper_context*) { return 6; }
whisper_token whisper_token_not(whisper_context*) { return 7; }
int whisper_token_count(whisper_context*, const char* text) { return std::strlen(text) == 0 ? 0 : 2; }
int whisper_tokenize(whisper_context*, const char* text, whisper_token* tokens, int n) {
    if (n != 2 || std::strcmp(text, "bad-tok") == 0 || std::strcmp(text, " bad-tok") == 0) return -2;
    tokens[0] = text[0] == ' ' ? 10 : 0;
    tokens[1] = std::strcmp(text, "あす😀") == 0 ? 1 : 2;
    return n;
}
int crosstune_whisper_decode_line(whisper_context* ctx, const whisper_token* tokens, int n, int past, int) {
    if (ctx->outcome == 43) throw std::bad_alloc();
    if (past != 0 || n != 6 || tokens[0] != 4 || tokens[1] != 5 || tokens[2] != 6 || tokens[3] != 7 || tokens[4] != 0) return 1;
    ctx->logits[3 * 8] = 3;
    ctx->logits[4 * 8 + 1] = ctx->outcome == 1 ? 4 : 0;
    ctx->logits[4 * 8 + 2] = ctx->outcome == 1 ? 0 : 4;
    return 0;
}
float* whisper_get_logits(whisper_context* ctx) { return ctx->logits; }
size_t crosstune_whisper_cross_cache(whisper_context* ctx, void* bytes, bool restore) {
    if (!restore && bytes == nullptr && ctx->outcome == 42) return std::numeric_limits<size_t>::max();
    if (restore) std::memcpy(&ctx->outcome, bytes, sizeof(ctx->outcome));
    else if (bytes != nullptr) std::memcpy(bytes, &ctx->outcome, sizeof(ctx->outcome));
    return sizeof(ctx->outcome);
}
int crosstune_whisper_align_dtw(
    whisper_context* ctx, const char* language, const whisper_token* tokens, int n_text_tokens, int n_frames, int threads, int64_t* out_t_dtw) {
    if (ctx->outcome == 43) {
        ctx->outcome = 1;
        throw std::bad_alloc();
    }
    if (ctx->outcome == 46) return -4;
    if (language == nullptr || threads <= 0 || n_frames < 4 || n_text_tokens <= 0) return -2;
    if (ctx->outcome == 47) return 0; // 0 tokens aligned: out_t_dtw remains -1
    if (ctx->outcome == 48) {
        // Verify exact frame count clamping, language, threads, and leading-space tokenization.
        if (n_frames != 3000 || std::strcmp(language, "") != 0 || threads != 3) return -9;
        if (n_text_tokens >= 4 && (tokens[0] != 0 || tokens[2] != 10)) return -10;
        out_t_dtw[0] = -1;
        for (int i = 1; i < n_text_tokens; ++i) out_t_dtw[i] = 100 + i * 50;
        return n_text_tokens - 1;
    }
    if (std::strcmp(language, "ja") != 0 || n_frames != 2000 || threads != 2) return -11;
    if (n_text_tokens >= 4 && (tokens[0] != 0 || tokens[2] != 10)) return -12;
    for (int i = 0; i < n_text_tokens; ++i) out_t_dtw[i] = 100 + i * 50;
    return n_text_tokens;
}
}
