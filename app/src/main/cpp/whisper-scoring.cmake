# The public decoder only writes logits for the last token. For a line we already
# know, return every position in a chunk while keeping the earlier tokens in the cache.
function(crosstune_whisper_scoring source copy)
    crosstune_patch("${source}" "${copy}"
        "int whisper_decode(struct whisper_context * ctx,"
        [=[extern "C" int crosstune_whisper_decode_line(
        struct whisper_context * ctx, const whisper_token * tokens, int n_tokens, int n_past, int n_threads) {
    auto * state = ctx->state;
    whisper_batch_prep_legacy(state->batch, tokens, n_tokens, n_past, 0);
    std::fill_n(state->batch.logits, n_tokens, 1);
    if (n_past == 0) whisper_kv_cache_clear(state->kv_self);
    return whisper_decode_internal(*ctx, *state, state->batch, n_threads, false, nullptr, nullptr) ? 0 : 1;
}

extern "C" size_t crosstune_whisper_cross_cache(whisper_context * ctx, void * buffer, bool restore) {
    const auto & cache = ctx->state->kv_cross;
    auto * bytes = static_cast<char *>(buffer);
    const size_t k = ggml_nbytes(cache.k);
    const size_t v = ggml_nbytes(cache.v);
    if (restore) {
        ggml_backend_tensor_set(cache.k, bytes, 0, k);
        ggml_backend_tensor_set(cache.v, bytes + k, 0, v);
    } else if (bytes) {
        ggml_backend_tensor_get(cache.k, bytes, 0, k);
        ggml_backend_tensor_get(cache.v, bytes + k, 0, v);
    }
    return k + v;
}

int whisper_decode(struct whisper_context * ctx,]=]
        "2026-12-05: expose decoder logits and keep the window's first encoding when scoring a known line.")
endfunction()
