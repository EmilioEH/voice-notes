// Speaks each line of a text file with Kokoro the way the app's tts_jni.cpp does, and prints how long each took.
// usage: kokoro_say model.gguf mmproj.gguf lines.txt voice threads outprefix
#include "chat.h"
#include "common.h"
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "sampling.h"
#include <chrono>
#include <cstdio>
#include <fstream>
#include <string>
#include <vector>

static double now() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }

struct Voice {
    common_params p; common_init_result_ptr init; mtmd::context_ptr mctx; common_chat_templates_ptr tmpls; mtmd_helper::gen_audio gen;
    bool load(const char * m, const char * mm, int threads) {
        p.model.path = m; p.mmproj.path = mm; p.n_ctx = 2048; p.n_batch = 512; p.n_ubatch = 512; p.n_gpu_layers = 0;
        p.cpuparams.n_threads = threads; p.cpuparams_batch.n_threads = threads; p.embedding = true;
        init = common_init_from_params(p);
        if (!init || !init->model() || !init->context()) return false;
        auto mp = mtmd_context_params_default(); mp.use_gpu = false; mp.n_threads = threads; mp.print_timings = false;
        mctx.reset(mtmd_init_from_file(mm, init->model(), mp));
        if (!mctx) return false;
        tmpls = common_chat_templates_init(init->model(), "");
        gen.init(init->context(), mctx.get());
        return gen.valid();
    }
    std::vector<float> say(const std::string & text, const std::string & voice, float speed) {
        mtmd::bitmap_ptr spk(mtmd_gen_audio_get_voice(mctx.get(), voice.c_str()));
        if (!spk) return {};
        std::string prompt = common_chat_get_tts_prompt(tmpls.get(), text, "", voice, [&](const std::string & w) {
            char buf[512]; return mtmd_gen_audio_g2p(mctx.get(), w.c_str(), buf, sizeof(buf)) > 0 ? std::string(buf) : std::string();
        });
        auto * lctx = init->context();
        llama_memory_seq_rm(llama_get_memory(lctx), 0, -1, -1);
        gen.reset();
        auto inp = mtmd_helper_gen_audio_inp_default();
        inp.seq_id = 0; inp.prompt = prompt.c_str(); inp.prompt_len = prompt.size(); inp.speaker_ref = spk.get(); inp.seed = 1234;
        inp.out_type = MTMD_HELPER_GEN_AUDIO_OUTTYPE_PCM; if (speed != 1.0f) inp.speed = speed;
        if (gen.set_input(&inp) != 0) return {};
        for (;;) { int r = gen.step_prompt(llama_n_batch(lctx)); if (r < 0) return {}; if (r == 0) break; }
        const float * hn = nullptr; bool stop = false;
        gen.step_gen(0, nullptr, &hn, &stop);
        int32_t sr; const char * data; size_t len; int64_t ns;
        if (gen.get_output(&sr, &data, &len, &ns) != 0) return {};
        const float * f = (const float *) data;
        return std::vector<float>(f, f + len / sizeof(float));
    }
};

int main(int argc, char ** argv) {
    if (argc < 7) return 2;
    double t0 = now(); Voice v;
    if (!v.load(argv[1], argv[2], atoi(argv[5]))) { fprintf(stderr, "load failed\n"); return 1; }
    printf("LOAD %.3f\n", now() - t0);
    std::ifstream in(argv[3]); std::string line; int i = 0;
    while (std::getline(in, line)) {
        if (line.empty()) continue;
        t0 = now(); auto pcm = v.say(line, argv[4], 1.0f); double dt = now() - t0;
        if (pcm.empty()) { fprintf(stderr, "failed on line %d\n", i); return 1; }
        std::ofstream o(std::string(argv[6]) + std::to_string(i) + ".f32", std::ios::binary);
        o.write((const char *) pcm.data(), pcm.size() * 4);
        printf("LINE %d make %.3f speech %.3f\n", i++, dt, pcm.size() / 24000.0); fflush(stdout);
    }
}
