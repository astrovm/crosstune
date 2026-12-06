#pragma once

#include <algorithm>
#include <cmath>
#include <limits>
#include <vector>
#include <whisper.h>

extern "C" int crosstune_whisper_decode_line(whisper_context*, const whisper_token*, int, int, int);

namespace sung {
constexpr int sample_rate = 16000;

// Whisper predicts each text token from the Japanese transcription prompt and the
// preceding text. Score the text and its end, but not the prompt itself.
inline float score(whisper_context* ctx, const char* text, int threads) {
    const float missing = std::numeric_limits<float>::quiet_NaN();
    std::vector<whisper_token> tokens = {
        whisper_token_sot(ctx), whisper_token_lang(ctx, whisper_lang_id("ja")),
        whisper_token_transcribe(ctx), whisper_token_not(ctx),
    };
    const int prompt = static_cast<int>(tokens.size());
    const int count = whisper_token_count(ctx, text);
    if (count < 1 || count > whisper_n_text_ctx(ctx) - prompt) return missing;
    tokens.resize(prompt + count);
    if (whisper_tokenize(ctx, text, tokens.data() + prompt, count) != count) return missing;
    tokens.push_back(whisper_token_eot(ctx));

    const int vocab = whisper_n_vocab(ctx);
    // Keep at most 32 rows of logits instead of up to 448. Earlier tokens stay in the attention cache.
    constexpr int chunk = 32;
    float total = 0;
    for (int start = 0; start < prompt + count; start += chunk) {
        const int size = std::min(chunk, prompt + count - start);
        if (crosstune_whisper_decode_line(ctx, tokens.data() + start, size, start, threads) != 0) return missing;
        const float* logits = whisper_get_logits(ctx);
        for (int i = std::max(0, prompt - 1 - start); i < size; ++i) {
            const float* row = logits + i * vocab;
            const float high = *std::max_element(row, row + vocab);
            float sum = 0;
            for (int t = 0; t < vocab; ++t) sum += std::exp(row[t] - high);
            total += row[tokens[start + i + 1]] - high - std::log(sum);
        }
    }
    return total;
}

inline bool encode(whisper_context* ctx, const float* samples, int count, int threads) {
    return whisper_pcm_to_mel(ctx, samples, count, threads) == 0 && whisper_encode(ctx, 0, threads) == 0;
}

inline bool encode_silence(whisper_context* ctx, int threads) {
    // Zero samples are also what Whisper pads with. The encoder only needs a
    // short input, as it reads the same padded silence for the rest of the window.
    const std::vector<float> silence(sample_rate, 0);
    return encode(ctx, silence.data(), static_cast<int>(silence.size()), threads);
}
}
