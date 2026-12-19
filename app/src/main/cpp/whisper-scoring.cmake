# The public decoder only writes logits for the last token. For a line we already
# know, return every position in a chunk while keeping the earlier tokens in the cache,
# and run cross-attention DTW on known lines against the same encoded window.
function(crosstune_whisper_scoring source copy)
    set(stage "${copy}.scoring.cpp")
    crosstune_patch("${source}" "${stage}"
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
    crosstune_patch("${stage}" "${copy}"
        "void whisper_log_set(ggml_log_callback log_callback, void * user_data) {"
        [=[extern "C" int crosstune_whisper_align_dtw(
        struct whisper_context * ctx, const char * language, const whisper_token * text_tokens,
        int n_text_tokens, int n_frames, int n_threads, int64_t * out_t_dtw) {
    if (!ctx || !ctx->state || !text_tokens || n_text_tokens <= 0 || !out_t_dtw) return -1;
    auto * state = ctx->state;
    const int n_audio_ctx = state->exp_n_audio_ctx > 0 ? state->exp_n_audio_ctx : ctx->model.hparams.n_audio_ctx;
    if (n_frames > n_audio_ctx * 2) n_frames = n_audio_ctx * 2;
    if (n_frames < 4) return -2;

    std::vector<whisper_token> tokens = { whisper_token_sot(ctx) };
    if (whisper_is_multilingual(ctx)) {
        int lang_id = (language && language[0]) ? whisper_lang_id(language) : -1;
        if (lang_id < 0) lang_id = state->lang_id >= 0 ? state->lang_id : whisper_lang_id("en");
        if (lang_id >= 0) {
            state->lang_id = lang_id;
            tokens.push_back(whisper_token_lang(ctx, lang_id));
        }
    }
    const size_t sot_sequence_length = tokens.size();
    tokens.push_back(whisper_token_not(ctx));
    const int max_text = whisper_n_text_ctx(ctx) - static_cast<int>(tokens.size()) - 1;
    if (n_text_tokens > max_text) return -3;
    for (int i = 0; i < n_text_tokens; ++i) tokens.push_back(text_tokens[i]);
    tokens.push_back(whisper_token_eot(ctx));

    whisper_kv_cache_clear(state->kv_self);
    whisper_batch_prep_legacy(state->batch, tokens.data(), static_cast<int>(tokens.size()), 0, 0);
    whisper_kv_cache_seq_rm(state->kv_self, 0, 0, -1);
    state->aheads_cross_QKs = nullptr;
    if (!whisper_decode_internal(*ctx, *state, state->batch, n_threads, true, nullptr, nullptr)) return -4;
    if (!state->aheads_cross_QKs) return -5;

    const int n_audio_tokens = n_frames / 2;
    const int64_t n_tokens = state->aheads_cross_QKs->ne[0];
    const int64_t n_heads = state->aheads_cross_QKs->ne[2];
    if (n_tokens != static_cast<int64_t>(tokens.size()) || state->aheads_cross_QKs->ne[1] != n_audio_ctx || n_audio_tokens > n_audio_ctx) {
        return -5;
    }

    struct ggml_init_params gparams = { ctx->params.dtw_mem_size, nullptr, false };
    std::unique_ptr<ggml_context, decltype(&ggml_free)> gctx_guard(ggml_init(gparams), ggml_free);
    struct ggml_context * gctx = gctx_guard.get();
    if (!gctx) return -6;

    ggml_tensor * w = ggml_new_tensor_3d(gctx, GGML_TYPE_F32, n_tokens, n_audio_tokens, n_heads);
    auto & data = state->aheads_cross_QKs_data;
    data.resize(static_cast<size_t>(n_tokens * n_audio_ctx * n_heads));
    ggml_backend_tensor_get(state->aheads_cross_QKs, data.data(), 0, sizeof(float) * data.size());
    for (int64_t k = 0; k < n_heads; ++k) {
        for (int j = 0; j < n_audio_tokens; ++j) {
            memcpy(
                static_cast<char *>(w->data) + j * w->nb[1] + k * w->nb[2],
                data.data() + j * n_tokens + k * n_tokens * n_audio_ctx,
                static_cast<size_t>(n_tokens) * sizeof(float));
        }
    }

    w = ggml_norm(gctx, w, 1e-9f);
    w = ggml_permute(gctx, ggml_permute(gctx, w, 2, 1, 0, 3), 0, 2, 1, 3);
    median_filter_user_data mf_user_data = { 7 };
    w = ggml_map_custom1(gctx, w, median_filter, 1, &mf_user_data);
    w = ggml_mean(gctx, w);
    w = ggml_scale(gctx, w, -1.0f);
    w = ggml_reshape_2d(gctx, w, w->ne[1], w->ne[2]);
    w = ggml_view_2d(gctx, w, w->ne[0] - static_cast<int64_t>(sot_sequence_length) - 1, w->ne[1],
        w->nb[1], sot_sequence_length * w->nb[0]);

    struct ggml_cgraph * gf = ggml_new_graph(gctx);
    ggml_build_forward_expand(gf, w);
    ggml_backend_ptr backend { ggml_backend_init_by_type(GGML_BACKEND_DEVICE_TYPE_CPU, nullptr) };
    if (!backend) return -7;
    if (ggml_backend_graph_compute(backend.get(), gf) != GGML_STATUS_SUCCESS) return -8;

    ggml_tensor * alignment = dtw_and_backtrace(gctx, w);
    for (int i = 0; i < n_text_tokens; ++i) out_t_dtw[i] = -1;
    int32_t last_v = 0;
    int tok_idx = 0;
    for (int64_t i = 0; i < alignment->ne[1]; ++i) {
        const int32_t v = whisper_get_i32_nd(alignment, 0, static_cast<int>(i), 0, 0);
        if (v != last_v) {
            const int32_t time_index = whisper_get_i32_nd(alignment, 1, static_cast<int>(i), 0, 0);
            last_v = v;
            if (tok_idx < n_text_tokens) out_t_dtw[tok_idx++] = static_cast<int64_t>(time_index) * 2;
        }
    }
    return tok_idx;
}

void whisper_log_set(ggml_log_callback log_callback, void * user_data) {]=]
        "2026-12-19: expose cross-attention DTW forced alignment for known lyric lines on an encoded window.")
endfunction()
