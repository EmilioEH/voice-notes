// One answer the way the app asks for it, with what it costs in memory and time.
// mem model prompt.txt n_ctx ubatch swa_full repack threads
#include "llama.h"
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <algorithm>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>
static double now() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }
static void rss(const char * when) {
    std::ifstream f("/proc/self/status"); std::string l; long a = 0, m = 0, h = 0;
    while (std::getline(f, l)) { sscanf(l.c_str(), "RssAnon: %ld", &a); sscanf(l.c_str(), "RssFile: %ld", &m); sscanf(l.c_str(), "VmHWM: %ld", &h); }
    printf("  %-8s own %5ld MB, file %5ld MB, peak %5ld MB\n", when, a / 1024, m / 1024, h / 1024);
}
int main(int argc, char ** argv) {
    if (argc < 8) return 2;
    llama_log_set([](ggml_log_level l, const char * t, void *) { if (l >= GGML_LOG_LEVEL_ERROR || strstr(t, "buffer size")) fputs(t, stdout); }, nullptr);
    std::ifstream f(argv[2]); std::stringstream ss; ss << f.rdbuf(); const std::string text = ss.str();
    llama_model_params mp = llama_model_default_params(); mp.n_gpu_layers = 0; mp.use_extra_bufts = atoi(argv[6]) != 0;
    double t = now();
    llama_model * model = llama_model_load_from_file(argv[1], mp); if (!model) return 3;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = atoi(argv[3]); cp.n_batch = 512; cp.n_ubatch = atoi(argv[4]); cp.swa_full = atoi(argv[5]) != 0; cp.n_threads = cp.n_threads_batch = atoi(argv[7]);
    llama_context * ctx = llama_init_from_model(model, cp); if (!ctx) return 4;
    printf("  loaded in %.1f s\n", now() - t); rss("loaded");
    const llama_vocab * v = llama_model_get_vocab(model);
    std::vector<llama_token> tok(text.size() + 8);
    int n = llama_tokenize(v, text.c_str(), text.size(), tok.data(), tok.size(), true, true); tok.resize(n);
    t = now();
    for (int i = 0; i < n; i += 512) if (llama_decode(ctx, llama_batch_get_one(tok.data() + i, std::min(512, n - i)))) return 5;
    const double read = now() - t; rss("read");
    llama_sampler * s = llama_sampler_init_greedy(); std::string out; t = now(); const int most = 100;
    for (int i = 0; i < most; i++) {
        llama_token k = llama_sampler_sample(s, ctx, -1); char b[64]; int c = llama_token_to_piece(v, k, b, sizeof b, 0, true); out.append(b, c > 0 ? c : 0);
        if (llama_decode(ctx, llama_batch_get_one(&k, 1))) return 6;
    }
    const double wrote = now() - t; rss("done");
    printf("  RESULT %d tokens read in %.1f s (%.0f/s), %d written in %.1f s (%.1f/s)\n", n, read, n / read, most, wrote, most / wrote);
    for (char & c : out) if (c == '\n') c = ' ';
    printf("  %.160s\n", out.c_str());
}
