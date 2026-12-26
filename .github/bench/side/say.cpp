// Speaks each line of a text file with Kokoro the way the app's tts_jni.cpp does, and prints how long each took.
// usage: kokoro_say model.gguf mmproj.gguf lines.txt voice threads outprefix
// A line that starts with [fix] has Donut swapped, in the sounds the model is given, for the British way to say it.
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
    std::string sounds(const std::string & text, const std::string & voice) {
        return common_chat_get_tts_prompt(tmpls.get(), text, "", voice, [&](const std::string & w) {
            char buf[512]; return mtmd_gen_audio_g2p(mctx.get(), w.c_str(), buf, sizeof(buf)) > 0 ? std::string(buf) : std::string();
        });
    }
    std::vector<float> say(std::string text, const std::string & voice, float speed) {
        mtmd::bitmap_ptr spk(mtmd_gen_audio_get_voice(mctx.get(), voice.c_str()));
        if (!spk) return {};
        const bool fix = text.rfind("[fix]", 0) == 0; if (fix) text = text.substr(5);
        std::string prompt = sounds(text, voice);
        if (fix) {
            std::string bad = sounds("Donut", voice); while (!bad.empty() && (bad.back() == ' ' || bad.back() == '.')) bad.pop_back();
            size_t at = prompt.find(bad); if (bad.empty() || at == std::string::npos) { printf("FIX not placed: [%s] in [%s]\n", bad.c_str(), prompt.c_str()); return {}; }
            prompt.replace(at, bad.size(), "d\u02c8Qn\u028ct");
        }
        printf("SOUNDS %s [%s] = [%s]\n", voice.c_str(), (fix ? "fixed: " + text : text).c_str(), prompt.c_str());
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
    Voice v; if (!v.load(argv[1], argv[2], atoi(argv[5]))) return 1;
    std::vector<std::string> lines; { std::ifstream in(argv[3]); std::string l; while (std::getline(in, l)) if (!l.empty()) lines.push_back(l); }
    v.say("Hello there.", argv[4], 1.0f);  // warm up
    double speech = 0, made = 0;
    for (size_t i = 0; i < lines.size(); i++) {
        double t = now(); auto pcm = v.say(lines[i], argv[4], 1.0f); made += now() - t; speech += pcm.size() / 24000.0;
        if (pcm.empty()) return 2;
        std::ofstream f(std::string(argv[6]) + std::to_string(i) + ".f32", std::ios::binary); f.write((const char *) pcm.data(), pcm.size() * 4);
    }
    printf("MADE %s %.2f %.2f\n", argv[4], speech, made);
}
