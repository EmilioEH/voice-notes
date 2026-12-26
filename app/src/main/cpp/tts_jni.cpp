// JNI bridge for on-device text to speech with llama.cpp's libmtmd (Voice lab).
// One generic pipeline runs every voice that llama.cpp supports, here ZONOS3 Mini,
// Chatterbox Turbo, Kokoro and Qwen3-TTS (which copies the voice of a reference clip). It mirrors tools/tts/tts.cpp of the pinned llama.cpp.
// Kotlin side: com.emilioeh.voicenotes.ai.TtsNative

#include "jni_util.h"

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "sampling.h"
#include "kokoro_windows.h"

#include <algorithm>
#include <atomic>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <mutex>
#include <string>
#include <vector>

namespace {

// Frames of 25 ms worked out on both sides of a window and thrown away, so its edges sound right.
constexpr int KOKORO_CONTEXT = 20;

struct TtsHandle {
    common_params                 params;
    common_init_result_ptr        init;
    llama_model *                 model = nullptr;
    llama_context *               lctx  = nullptr;
    mtmd::context_ptr             mctx;
    common_chat_templates_ptr     tmpls;
    mtmd_helper::gen_audio        gen;
    std::atomic<bool>             abort{false};
    std::string                   last_error;
    // speaker reference for voice cloning models, as PCM at mtmd_get_audio_sample_rate()
    std::vector<float>            ref_pcm;
    std::string                   ref_text;
};

std::mutex  g_load_error_mutex;
std::string g_load_error;

void set_load_error(const std::string & e) {
    std::lock_guard<std::mutex> lock(g_load_error_mutex);
    g_load_error = e;
    LOGE("tts: %s", e.c_str());
}

// Hands a window of sound to Kotlin as it's made (see TtsListener.onAudio).
struct AudioOut {
    JNIEnv *    env;
    jobject     listener;
    jmethodID   method;
    TtsHandle * h;
    size_t      sent = 0;   // samples handed over
    size_t      before = 0; // samples of the stretches of text finished before this one
    size_t      stretch = 0;
};

bool on_window(void * user, const float * samples, size_t n, size_t total) {
    auto * o = static_cast<AudioOut *>(user);
    if (o->h->abort) {
        return false;
    }
    jfloatArray arr = o->env->NewFloatArray(static_cast<jsize>(n));
    if (!arr) {
        o->env->ExceptionClear();
        o->h->last_error = "Not enough memory for the sound.";
        return false;
    }
    o->env->SetFloatArrayRegion(arr, 0, static_cast<jsize>(n), samples);
    o->sent    += n;
    o->stretch += n;
    const jboolean go = o->env->CallBooleanMethod(o->listener, o->method, arr, static_cast<jint>(o->before + total));
    o->env->DeleteLocalRef(arr);
    if (o->env->ExceptionCheck()) {
        o->env->ExceptionClear();
        o->h->last_error = "Handing over the sound failed.";
        return false;
    }
    if (o->stretch >= total) { // a very long sentence is made in more than one stretch
        o->before += total;
        o->stretch = 0;
    }
    if (!go) {
        o->h->abort = true;
    }
    return go;
}

// Kokoro reads this on the thread that makes the sound, for as long as this lives.
struct WindowsGuard {
    explicit WindowsGuard(vox_kokoro_windows * w) { vox_kokoro = w; }
    ~WindowsGuard() { vox_kokoro = nullptr; }
};

bool on_abort(void * user_data) {
    return static_cast<TtsHandle *>(user_data)->abort.load();
}

} // namespace

extern "C" {

// Loads a TTS backbone (model) and its mmproj (codebook heads, voices, codec). Returns 0 on failure,
// see nativeLoadError().
JNIEXPORT jlong JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeLoad(JNIEnv * env, jobject, jstring jmodel, jstring jmmproj,
                                                     jint nCtx, jint threads) {
    install_native_logging();
    static std::once_flag mtmd_log_once;
    std::call_once(mtmd_log_once, [] { mtmd_helper_log_set(native_log, nullptr); });

    auto * h = new TtsHandle();
    common_params & p = h->params;
    p.model.path  = jstring_to_string(env, jmodel);
    p.mmproj.path = jstring_to_string(env, jmmproj);
    p.n_ctx       = nCtx > 0 ? nCtx : 4096;
    p.n_batch     = 512;
    p.n_ubatch    = 512;
    p.n_gpu_layers = 0;
    p.cpuparams.n_threads       = threads > 0 ? threads : 4;
    p.cpuparams_batch.n_threads = p.cpuparams.n_threads;
    // the audio pipelines read the backbone's hidden state
    p.embedding = true;

    native_note(("tts: loading " + p.model.path).c_str());
    try {
        h->init = common_init_from_params(p);
    } catch (const std::exception & e) {
        set_load_error(std::string("The voice model could not be loaded: ") + e.what());
        delete h;
        return 0;
    }
    h->model = h->init ? h->init->model() : nullptr;
    h->lctx  = h->init ? h->init->context() : nullptr;
    if (!h->model || !h->lctx) {
        set_load_error("The voice model could not be loaded. It may be damaged; try deleting and downloading it again.");
        delete h;
        return 0;
    }

    mtmd_context_params mp = mtmd_context_params_default();
    mp.use_gpu   = false;
    mp.n_threads = p.cpuparams.n_threads;
    mp.print_timings = false;
    h->mctx.reset(mtmd_init_from_file(p.mmproj.path.c_str(), h->model, mp));
    if (!h->mctx) {
        set_load_error("The voice's second file (mmproj) could not be loaded. Try deleting and downloading the voice again.");
        delete h;
        return 0;
    }
    if (mtmd_gen_audio_get_info(h->mctx.get()).type == MTMD_GEN_AUDIO_TYPE_NONE) {
        set_load_error("This model cannot make speech.");
        delete h;
        return 0;
    }
    try {
        h->tmpls = common_chat_templates_init(h->model, "");
    } catch (const std::exception & e) {
        LOGE("tts: chat template init failed: %s", e.what());
    }
    h->gen.init(h->lctx, h->mctx.get());
    if (!h->gen.valid()) {
        set_load_error("The voice could not start (not enough memory for its context?).");
        delete h;
        return 0;
    }
    llama_set_abort_callback(h->lctx, on_abort, h);
    native_note("tts: ready");
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT jstring JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeLoadError(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_load_error_mutex);
    return env->NewStringUTF(g_load_error.c_str());
}

JNIEXPORT jint JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeSampleRate(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<TtsHandle *>(jhandle);
    return h ? mtmd_gen_audio_get_info(h->mctx.get()).sample_rate : 0;
}

// Predefined voices shipped with the model; the first is the model's default.
JNIEXPORT jobjectArray JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeVoices(JNIEnv * env, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<TtsHandle *>(jhandle);
    std::vector<std::string> names;
    if (h) {
        for (int32_t i = 0;; i++) {
            const char * n = mtmd_gen_audio_voice_name(h->mctx.get(), i);
            if (!n) {
                break;
            }
            names.emplace_back(n);
        }
    }
    jclass cls = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(names.size()), cls, nullptr);
    for (size_t i = 0; i < names.size(); i++) {
        jstring s = env->NewStringUTF(names[i].c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    return arr;
}

// Speaks text. Returns mono float PCM at nativeSampleRate(), or null on error or stop
// (see nativeLastError; it's empty after a stop). listener.onFrames(int) is called as audio frames are made.
// With window > 0 (Kokoro only) the sound goes to listener.onAudio(samples, total) a window at a time
// instead, window frames of 25 ms each and firstWindow for the first, and an empty array comes back.
JNIEXPORT jfloatArray JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeGenerate(
        JNIEnv * env, jobject, jlong jhandle,
        jbyteArray jtext, jstring jvoice, jstring jlang,
        jfloat speed, jint seed, jint maxFrames, jint firstWindow, jint window, jobject listener) {
    auto * h = reinterpret_cast<TtsHandle *>(jhandle);
    if (!h) {
        return nullptr;
    }
    h->abort = false;
    h->last_error.clear();

    jclass lcls = env->GetObjectClass(listener);
    jmethodID on_frames = env->GetMethodID(lcls, "onFrames", "(I)V");

    const std::string text  = jbytes_to_string(env, jtext);
    std::string       voice = jstring_to_string(env, jvoice);
    const std::string lang  = jstring_to_string(env, jlang);
    mtmd_context *    mctx  = h->mctx.get();
    const auto        info  = mtmd_gen_audio_get_info(mctx);

    // a model with predefined voices needs one, the first by default
    mtmd::bitmap_ptr speaker;
    if (info.n_voices > 0) {
        if (voice.empty()) {
            voice = mtmd_gen_audio_voice_name(mctx, 0);
        }
        // "a*0.7+b*0.3" blends predefined voices row by row (Kokoro's styles mix well this way).
        std::vector<std::pair<std::string, float>> parts;
        {
            size_t start = 0;
            while (start <= voice.size()) {
                size_t end = voice.find('+', start);
                if (end == std::string::npos) end = voice.size();
                std::string term = voice.substr(start, end - start);
                float w = 1.0f;
                size_t star = term.find('*');
                if (star != std::string::npos) {
                    w = std::strtof(term.c_str() + star + 1, nullptr);
                    term = term.substr(0, star);
                }
                if (!term.empty() && w > 0.0f) parts.emplace_back(term, w);
                start = end + 1;
            }
        }
        if (parts.empty()) {
            h->last_error = "Unknown voice " + voice;
            return nullptr;
        }
        speaker.reset(mtmd_gen_audio_get_voice(mctx, parts[0].first.c_str()));
        if (!speaker) {
            h->last_error = "Unknown voice " + parts[0].first;
            return nullptr;
        }
        if (parts.size() > 1) {
            float total = 0.0f;
            for (const auto & p : parts) total += p.second;
            const size_t n = mtmd_bitmap_get_n_bytes(speaker.get()) / sizeof(float);
            // the bitmap from mtmd_gen_audio_get_voice() is our own copy, so it can be mixed in place
            float * dst = reinterpret_cast<float *>(const_cast<unsigned char *>(mtmd_bitmap_get_data(speaker.get())));
            for (size_t i = 0; i < n; ++i) dst[i] *= parts[0].second / total;
            for (size_t k = 1; k < parts.size(); ++k) {
                mtmd::bitmap_ptr other(mtmd_gen_audio_get_voice(mctx, parts[k].first.c_str()));
                if (!other || mtmd_bitmap_get_n_bytes(other.get()) != n * sizeof(float)) {
                    h->last_error = "Can't blend voice " + parts[k].first;
                    return nullptr;
                }
                const float * src = reinterpret_cast<const float *>(mtmd_bitmap_get_data(other.get()));
                const float   w   = parts[k].second / total;
                for (size_t i = 0; i < n; ++i) dst[i] += w * src[i];
            }
            mtmd_bitmap_set_id(speaker.get(), voice.c_str());
        }
        voice = parts[0].first; // the chat template only knows plain voice names
    }

    // a cloning model (no predefined voices) copies the reference clip, if one was set
    if (!speaker && !h->ref_pcm.empty()) {
        speaker.reset(mtmd_bitmap_init_from_audio(h->ref_pcm.size(), h->ref_pcm.data()));
        if (!speaker) {
            h->last_error = "Could not use the voice to copy.";
            return nullptr;
        }
    }
    const bool use_ref_text = speaker && info.n_voices == 0 && !h->ref_text.empty();

    std::string prompt;
    try {
        if (h->tmpls) {
            prompt = common_chat_get_tts_prompt(h->tmpls.get(), text, lang, voice, [&](const std::string & word) {
                char buf[512];
                return mtmd_gen_audio_g2p(mctx, word.c_str(), buf, sizeof(buf)) > 0 ? std::string(buf) : std::string();
            });
        }
    } catch (const std::exception & e) {
        h->last_error = std::string("Could not prepare the text: ") + e.what();
        return nullptr;
    }
    if (prompt.empty()) {
        prompt = text;
    }

    // start from an empty sequence every time
    llama_memory_seq_rm(llama_get_memory(h->lctx), 0, -1, -1);
    h->gen.reset();

    common_params_sampling sparams = h->params.sampling;
    sparams.seed = seed >= 0 ? static_cast<uint32_t>(seed) : LLAMA_DEFAULT_SEED;
    common_sampler * smpl = nullptr;
    try {
        smpl = common_sampler_init(h->model, sparams);
    } catch (const std::exception & e) {
        h->last_error = std::string("Sampler failed: ") + e.what();
        return nullptr;
    }
    if (!smpl) {
        h->last_error = "Sampler failed";
        return nullptr;
    }
    struct SamplerGuard {
        common_sampler * s;
        ~SamplerGuard() { common_sampler_free(s); }
    } guard{smpl};

    mtmd_helper_gen_audio_inp inp = mtmd_helper_gen_audio_inp_default();
    inp.seq_id      = 0;
    inp.prompt      = prompt.c_str();
    inp.prompt_len  = prompt.size();
    inp.speaker_ref = speaker.get();
    inp.speaker_ref_text = use_ref_text ? h->ref_text.c_str() : nullptr;
    inp.lang        = lang.empty() ? nullptr : lang.c_str();
    inp.top_k       = sparams.top_k;
    inp.top_p       = sparams.top_p;
    inp.seed        = sparams.seed;
    inp.out_type    = MTMD_HELPER_GEN_AUDIO_OUTTYPE_PCM;
    if (speed > 0.0f && speed != 1.0f) {
        inp.speed = speed;
    }

    const int32_t set_ret = h->gen.set_input(&inp);
    if (set_ret == 2) {
        h->last_error = "This voice does not support changing the speed.";
        return nullptr;
    }
    if (set_ret != 0) {
        h->last_error = "Could not process the text.";
        return nullptr;
    }

    for (;;) {
        const int32_t ret = h->gen.step_prompt(llama_n_batch(h->lctx));
        if (h->abort) {
            return nullptr;
        }
        if (ret < 0) {
            h->last_error = "Reading the text failed.";
            return nullptr;
        }
        if (ret == 0) {
            break;
        }
    }

    auto sample = [&]() -> llama_token {
        llama_token t = common_sampler_sample(smpl, h->lctx, -1);
        common_sampler_accept(smpl, t, true);
        return t;
    };

    const int32_t max_new = h->gen.max_frames(maxFrames > 0 ? maxFrames : 0);
    int32_t     n_frames = 0;
    llama_token sampled  = sample();
    const float * h_state = llama_get_embeddings_ith(h->lctx, -1);
    bool stop = false;
    while (!stop && n_frames < max_new) {
        if (h->abort) {
            return nullptr;
        }
        const float * h_next = nullptr;
        if (h->gen.step_gen(sampled, h_state, &h_next, &stop) != 0) {
            if (h->abort) {
                return nullptr;
            }
            h->last_error = "Making the audio failed at frame " + std::to_string(n_frames) + ".";
            return nullptr;
        }
        if (!h_next) {
            break;
        }
        n_frames++;
        h_state = h_next;
        sampled = sample();
        if (on_frames && (n_frames % 4 == 0)) {
            env->CallVoidMethod(listener, on_frames, n_frames);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            }
        }
    }

    AudioOut out_to{env, listener, env->GetMethodID(lcls, "onAudio", "([FI)Z"), h};
    vox_kokoro_windows windows;
    const bool in_windows = window > 0 && info.type == MTMD_GEN_AUDIO_TYPE_KOKORO;
    if (in_windows) {
        windows.first    = std::max(1, static_cast<int>(firstWindow));
        windows.next     = window;
        windows.context  = KOKORO_CONTEXT;
        windows.on_audio = on_window;
        windows.stop     = [](void * o) { return static_cast<AudioOut *>(o)->h->abort.load(); };
        windows.user     = &out_to;
    }
    WindowsGuard windows_guard(in_windows ? &windows : nullptr);

    int32_t      sample_rate = 0;
    const char * data        = nullptr;
    size_t       data_len    = 0;
    int64_t      n_samples   = 0;
    const bool made = h->gen.get_output(&sample_rate, &data, &data_len, &n_samples) == 0 && data;
    if (h->abort) {
        return nullptr;
    }
    if (made && in_windows) {
        return env->NewFloatArray(0);
    }
    if (!made) {
        if (!h->last_error.empty()) {
            return nullptr;
        }
        h->last_error = "The voice made no audio.";
        return nullptr;
    }
    const float * pcm = reinterpret_cast<const float *>(data);
    const int     ch  = std::max(1, info.n_channels);
    const size_t  n   = data_len / sizeof(float) / static_cast<size_t>(ch);
    std::vector<float> mono(n);
    for (size_t i = 0; i < n; i++) {
        float acc = 0.0f;
        for (int c = 0; c < ch; c++) {
            acc += pcm[i * ch + c];
        }
        mono[i] = acc / static_cast<float>(ch);
    }
    jfloatArray out = env->NewFloatArray(static_cast<jsize>(n));
    if (out && n > 0) {
        env->SetFloatArrayRegion(out, 0, static_cast<jsize>(n), mono.data());
    }
    return out;
}

// True if the model copies a voice from a reference clip (see nativeSetSpeakerRef).
JNIEXPORT jboolean JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeClonesVoice(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<TtsHandle *>(jhandle);
    if (!h) {
        return JNI_FALSE;
    }
    return mtmd_helper_get_capabilities(h->model, h->mctx.get()).audio_gen_spk_ref ? JNI_TRUE : JNI_FALSE;
}

// Sets the voice to copy: mono float PCM at `rate`, and its transcript (may be empty). An empty
// clip clears it. The clip is resampled to the rate the model's speaker encoder takes.
JNIEXPORT jboolean JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeSetSpeakerRef(JNIEnv * env, jobject, jlong jhandle,
                                                              jfloatArray jpcm, jint rate, jbyteArray jtext) {
    auto * h = reinterpret_cast<TtsHandle *>(jhandle);
    if (!h) {
        return JNI_FALSE;
    }
    h->ref_pcm.clear();
    h->ref_text = jtext ? jbytes_to_string(env, jtext) : std::string();
    const jsize n = jpcm ? env->GetArrayLength(jpcm) : 0;
    if (n <= 0) {
        h->ref_text.clear();
        return JNI_TRUE;
    }
    std::vector<float> in(static_cast<size_t>(n));
    env->GetFloatArrayRegion(jpcm, 0, n, in.data());
    const int out_rate = mtmd_get_audio_sample_rate(h->mctx.get());
    if (out_rate <= 0 || out_rate == rate) {
        h->ref_pcm = std::move(in);
        return JNI_TRUE;
    }
    mtmd_helper_resampler * rs = mtmd_helper_resampler_init(rate, out_rate);
    if (!rs) {
        return JNI_FALSE;
    }
    const float * out = nullptr;
    int64_t got = mtmd_helper_resampler_process(rs, in.data(), in.size(), &out);
    if (got > 0 && out) {
        h->ref_pcm.assign(out, out + got);
    }
    // push some silence through so the resampler's delay doesn't cut the end
    std::vector<float> tail(static_cast<size_t>(rate / 10), 0.0f);
    got = mtmd_helper_resampler_process(rs, tail.data(), tail.size(), &out);
    if (got > 0 && out) {
        h->ref_pcm.insert(h->ref_pcm.end(), out, out + got);
    }
    mtmd_helper_resampler_free(rs);
    return h->ref_pcm.empty() ? JNI_FALSE : JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeLastError(JNIEnv * env, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<TtsHandle *>(jhandle);
    return env->NewStringUTF(h ? h->last_error.c_str() : "");
}

JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeAbort(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<TtsHandle *>(jhandle);
    if (h) {
        h->abort = true;
    }
}

JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_TtsNative_nativeFree(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<TtsHandle *>(jhandle);
    if (!h) {
        return;
    }
    // order matters: the helper and mmproj hold pointers into the llama context
    h->gen.ctx.reset();
    h->mctx.reset();
    h->tmpls.reset();
    h->init.reset();
    delete h;
}

} // extern "C"
