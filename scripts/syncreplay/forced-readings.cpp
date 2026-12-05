#include "whisper-scoring.h"
#include <chrono>
#include <cstdint>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <string>

namespace {
void quiet(ggml_log_level, const char*, void*) {}
constexpr int window = 20 * sung::sample_rate;
using Clock = std::chrono::steady_clock;

// Each input row gives a window's start in samples, or -1 for silence, then
// candidate lines separated by tabs. The first output column is decoder ms.
bool replay(whisper_context* ctx, std::istream& audio, int threads) {
    std::vector<float> samples(window);
    std::string row;
    while (std::getline(std::cin, row)) {
        const auto tab = row.find('\t');
        if (tab == std::string::npos) return false;
        const auto start = std::stoll(row.substr(0, tab));
        if (start < 0) {
            if (!sung::encode_silence(ctx, threads)) return false;
        } else {
            audio.clear();
            audio.seekg(start * static_cast<std::int64_t>(sizeof(float)));
            audio.read(reinterpret_cast<char*>(samples.data()), samples.size() * sizeof(float));
            const auto count = static_cast<int>(audio.gcount() / sizeof(float));
            if (count == 0 || !sung::encode(ctx, samples.data(), count, threads)) return false;
        }
        const auto before = Clock::now();
        std::vector<float> scores;
        auto from = tab + 1;
        do {
            const auto end = row.find('\t', from);
            scores.push_back(sung::score(ctx, row.substr(from, end - from).c_str(), threads));
            if (end == std::string::npos) break;
            from = end + 1;
        } while (true);
        std::cout << std::chrono::duration<double, std::milli>(Clock::now() - before).count();
        for (float score : scores) std::cout << '\t' << score;
        std::cout << '\n' << std::flush;
    }
    return true;
}
}

int main(int argc, char** argv) {
    if (argc < 4 || argc > 5) return 2;
    whisper_log_set(quiet, nullptr);
    auto params = whisper_context_default_params();
    params.use_gpu = argc == 5 && std::string(argv[4]) == "gpu";
    params.flash_attn = false;
    auto* ctx = whisper_init_from_file_with_params(argv[1], params);
    if (ctx == nullptr) return 1;
    std::ifstream audio(argv[2], std::ios::binary);
    std::cout << std::setprecision(9);
    const bool ok = audio && replay(ctx, audio, std::stoi(argv[3]));
    whisper_free(ctx);
    return ok ? 0 : 1;
}
