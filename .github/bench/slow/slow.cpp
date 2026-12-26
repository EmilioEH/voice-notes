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

extern int vox_first, vox_next, vox_ctx; extern double vox_prep, vox_firstwin, vox_dec;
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

// usage: slow model mmproj lines voice threads outprefix first next ctx [first next ctx ...]  (frames of 25 ms; 0 0 0 = whole sentence)
int main(int argc, char ** argv) {
    Voice v; if (!v.load(argv[1], argv[2], atoi(argv[5]))) return 1;
    std::vector<std::string> lines; { std::ifstream in(argv[3]); std::string l; while (std::getline(in, l)) if (!l.empty()) lines.push_back(l); }
    v.say("Hello there.", argv[4], 1.0f);
    for (int k = 7; k + 2 < argc; k += 3) {
        vox_first = atoi(argv[k]); vox_next = atoi(argv[k + 1]); vox_ctx = atoi(argv[k + 2]);
        for (size_t i = 0; i < lines.size(); i++) {
            double t0 = now(); auto pcm = v.say(lines[i], argv[4], 1.0f); double dt = now() - t0;
            std::string name = std::string(argv[6]) + argv[k] + "_" + argv[k + 1] + "_" + argv[k + 2] + "_" + std::to_string(i) + ".f32";
            std::ofstream o(name, std::ios::binary); o.write((const char *) pcm.data(), pcm.size() * 4);
            printf("%2d/%2d/%2d line %zu: speech %6.2f total %6.3f | encoder %.3f prep %.3f first window %.3f decode %.3f | FIRST SOUND %.3f\n", vox_first, vox_next, vox_ctx, i,
                pcm.size() / 24000.0, dt, dt - vox_prep - vox_dec, vox_prep, vox_firstwin, vox_dec, dt - vox_dec + vox_firstwin); fflush(stdout);
        }
    }
}
