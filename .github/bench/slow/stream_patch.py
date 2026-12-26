"""Bench only: lets the pinned llama.cpp's Kokoro decode a sentence in windows, and times its steps."""
import sys
p = sys.argv[1] + "/tools/mtmd/mtmd-subcontext.cpp"
s = open(p).read()
head = "bool mtmd_subcontext::encode_kokoro(mtmd_subctx_encode_params * params) {\n"
assert s.count(head) == 1
s = s.replace(head, """#include <chrono>
int vox_first = 0, vox_next = 0, vox_ctx = 0; double vox_prep = 0, vox_firstwin = 0, vox_dec = 0;
static double vox_now() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }
""" + head + "    const double vox_t0 = vox_now();\n")
a = s.index("    std::vector<float> har, spec;\n", s.index(head)); b = s.index("    return true;\n", a)
s = s[:a] + """    std::vector<float> har;
    const int n_har_all = mtmd_graph_kokoro::har_source(model, f0, params->gen_state->rng, har);
    const double vox_t1 = vox_now(); vox_prep = vox_t1 - vox_t0; vox_firstwin = 0;
    auto & audio = *params->out_audio; audio.clear();
    const int H = 512, SPF = 600, XF = 480; (void) n_har_all;
    std::vector<float> tail;
    for (int a = 0; a < n_frames;) {
        const int w = vox_first <= 0 ? n_frames : a == 0 ? vox_first : vox_next;
        int b = std::min(n_frames, a + w); if (n_frames - b < w / 2) b = n_frames;
        const int lo = std::max(0, a - vox_ctx), hi = std::min(n_frames, b + vox_ctx);
        std::vector<float> xs(asr.begin() + (size_t) lo * H, asr.begin() + (size_t) hi * H), fs(f0.begin() + 2 * lo, f0.begin() + 2 * hi),
            es(en.begin() + 2 * lo, en.begin() + 2 * hi), hs(har.begin() + (size_t) lo * 120 * 22, har.begin() + ((size_t) hi * 120 + 1) * 22), spec, wav;
        mtmd_subctx_kokoro_io io;
        io.stage = mtmd_graph_kokoro::STAGE_DEC; io.n_frames = hi - lo; io.n_har = (hi - lo) * 120 + 1;
        io.x = &xs; io.style = &style_dec; io.f0 = &fs; io.en = &es; io.har = &hs; io.out0 = &spec;
        if (!run(io)) return false;
        mtmd_graph_kokoro::istft(spec, wav);
        size_t from = (size_t) (a - lo) * SPF, to = (size_t) (b - lo) * SPF;
        std::vector<float> piece(wav.begin() + from, wav.begin() + to);
        for (size_t i = 0; i < tail.size() && i < piece.size(); i++) { float t = (i + 0.5f) / tail.size(); piece[i] = piece[i] * t + tail[i] * (1 - t); }
        tail.assign(wav.begin() + to, wav.begin() + std::min(wav.size(), to + XF));
        audio.insert(audio.end(), piece.begin(), piece.end());
        if (a == 0) vox_firstwin = vox_now() - vox_t1;
        a = b;
    }
    vox_dec = vox_now() - vox_t1;
""" + s[b:]
open(p, "w").write(s)
