// JNI bridge for llama.cpp text generation (summaries, to-do lists, clean-ups).
// Kotlin side: com.emilioeh.voicenotes.ai.LlamaNative

#include "jni_util.h"

#include "chat.h"
#include "llama.h"

#include <algorithm>
#include <atomic>
#include <exception>
#include <string>
#include <vector>

namespace {

struct LlamaHandle {
    llama_model *       model = nullptr;
    llama_context *     ctx   = nullptr;
    const llama_vocab * vocab = nullptr;
    llama_batch_ext *   batch = nullptr;
    common_chat_templates_ptr templates;
    std::atomic<bool>   abort{false};
    std::string         last_error;
};

bool on_abort(void * user_data) {
    return static_cast<LlamaHandle *>(user_data)->abort.load();
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text, bool add_special) {
    int n = -llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, add_special, true);
    if (n <= 0) {
        return {};
    }
    std::vector<llama_token> tokens(static_cast<size_t>(n));
    n = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), n, add_special, true);
    if (n < 0) {
        return {};
    }
    tokens.resize(static_cast<size_t>(n));
    return tokens;
}

std::string token_to_piece(const llama_vocab * vocab, llama_token token) {
    char buf[256];
    int n = llama_token_to_piece(vocab, token, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::string big(static_cast<size_t>(-n), '\0');
        n = llama_token_to_piece(vocab, token, &big[0], static_cast<int32_t>(big.size()), 0, false);
        return n > 0 ? big.substr(0, static_cast<size_t>(n)) : std::string();
    }
    return std::string(buf, static_cast<size_t>(n));
}

// Builds the prompt with the model's own chat template. Tries the full Jinja
// template first (needed by newer models such as Gemma 4 and Qwen 3.5), then the
// simpler built-in templates, then ChatML.
std::string format_prompt(LlamaHandle * h, const std::string & system, const std::string & user) {
    std::vector<common_chat_msg> msgs;
    if (!system.empty()) {
        common_chat_msg m;
        m.role = "system";
        m.content = system;
        msgs.push_back(m);
    }
    common_chat_msg u;
    u.role = "user";
    u.content = user;
    msgs.push_back(u);

    for (bool jinja : {true, false}) {
        try {
            common_chat_templates_inputs inputs;
            inputs.messages              = msgs;
            inputs.add_generation_prompt = true;
            inputs.use_jinja             = jinja;
            inputs.enable_thinking       = false;
            common_chat_params params = common_chat_templates_apply(h->templates.get(), inputs);
            std::string text = params.prompt.str();
            if (!text.empty()) {
                return text;
            }
        } catch (const std::exception & e) {
            LOGE("chat template (jinja=%d) failed: %s", jinja ? 1 : 0, e.what());
        }
    }

    std::string prompt;
    if (!system.empty()) {
        prompt += "<|im_start|>system\n" + system + "<|im_end|>\n";
    }
    prompt += "<|im_start|>user\n" + user + "<|im_end|>\n<|im_start|>assistant\n";
    return prompt;
}

llama_sampler * make_sampler(const llama_vocab * vocab, float temperature) {
    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 256, 1.08f, 0.0f, 0.0f));
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.95f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_min_p(0.05f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }
    return smpl;
}

// Fills the batch with tokens at consecutive positions; logits only for the last one if requested.
void fill_batch(llama_batch_ext * batch, const llama_token * tokens, int32_t n, llama_pos pos0, bool logits_last) {
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos pos = pos0 + i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    if (logits_last && n > 0) {
        llama_batch_ext_set_output_logits(batch, n - 1, true);
    }
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_emilioeh_voicenotes_ai_LlamaNative_nativeLoad(JNIEnv * env, jobject, jstring jpath, jint nCtx, jint threads) {
    install_native_logging();
    const std::string path = jstring_to_string(env, jpath);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;

    native_note(("llama: loading " + path).c_str());
    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    native_note(model ? "llama: model loaded" : "llama: model load failed");
    if (!model) {
        LOGE("failed to load model %s", path.c_str());
        return 0;
    }

    const int n_ctx_train = llama_model_n_ctx_train(model);
    int n_ctx = nCtx > 0 ? nCtx : 8192;
    if (n_ctx_train > 0) {
        n_ctx = std::min(n_ctx, n_ctx_train);
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx           = static_cast<uint32_t>(n_ctx);
    cparams.n_batch         = 512;
    cparams.n_ubatch        = 512;
    cparams.n_threads       = threads > 0 ? threads : 4;
    cparams.n_threads_batch = threads > 0 ? threads : 4;

    llama_context * ctx = llama_init_from_model(model, cparams);
    native_note(ctx ? "llama: context ready" : "llama: context failed");
    if (!ctx) {
        LOGE("failed to create context");
        llama_model_free(model);
        return 0;
    }

    auto * h = new LlamaHandle();
    h->model = model;
    h->ctx   = ctx;
    h->vocab = llama_model_get_vocab(model);
    h->batch = llama_batch_ext_init(ctx);
    try {
        h->templates = common_chat_templates_init(model, "");
    } catch (const std::exception & e) {
        LOGE("chat template init failed: %s", e.what());
    }
    llama_set_abort_callback(ctx, on_abort, h);
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT jint JNICALL
Java_com_emilioeh_voicenotes_ai_LlamaNative_nativeContextSize(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<LlamaHandle *>(jhandle);
    return h ? static_cast<jint>(llama_n_ctx(h->ctx)) : 0;
}

JNIEXPORT jint JNICALL
Java_com_emilioeh_voicenotes_ai_LlamaNative_nativeCountTokens(JNIEnv * env, jobject, jlong jhandle, jbyteArray jtext) {
    auto * h = reinterpret_cast<LlamaHandle *>(jhandle);
    if (!h) {
        return -1;
    }
    return static_cast<jint>(tokenize(h->vocab, jbytes_to_string(env, jtext), false).size());
}

// Generates a reply to (system, user). Streams UTF-8 text through listener.onText([B)
// and returns the full text, or null on error (see nativeLastError).
// If cancelled, returns the text generated so far.
JNIEXPORT jbyteArray JNICALL
Java_com_emilioeh_voicenotes_ai_LlamaNative_nativeGenerate(
        JNIEnv * env, jobject, jlong jhandle,
        jbyteArray jsystem, jbyteArray juser, jint maxTokens, jfloat temperature, jobject listener) {
    auto * h = reinterpret_cast<LlamaHandle *>(jhandle);
    if (!h) {
        return nullptr;
    }
    h->abort.store(false);
    h->last_error.clear();

    jclass cls = env->GetObjectClass(listener);
    jmethodID on_text = env->GetMethodID(cls, "onText", "([B)V");
    jmethodID on_prompt_progress = env->GetMethodID(cls, "onPromptProgress", "(II)V");
    if (!on_text || !on_prompt_progress) {
        h->last_error = "listener is missing methods";
        return nullptr;
    }

    const std::string prompt = format_prompt(h, jbytes_to_string(env, jsystem), jbytes_to_string(env, juser));
    std::vector<llama_token> tokens = tokenize(h->vocab, prompt, true);
    if (tokens.empty()) {
        h->last_error = "could not tokenize the prompt";
        return nullptr;
    }

    const int n_ctx   = static_cast<int>(llama_n_ctx(h->ctx));
    const int n_batch = static_cast<int>(llama_n_batch(h->ctx));
    const int max_new = maxTokens > 0 ? maxTokens : 1024;
    if (static_cast<int>(tokens.size()) + 16 > n_ctx) {
        h->last_error = "the text is too long for this model's context (" +
                        std::to_string(tokens.size()) + " of " + std::to_string(n_ctx) + " tokens)";
        return nullptr;
    }

    llama_memory_clear(llama_get_memory(h->ctx), true);

    // Prompt processing, in chunks of n_batch tokens.
    llama_pos pos = 0;
    const int n_prompt = static_cast<int>(tokens.size());
    for (int i = 0; i < n_prompt; i += n_batch) {
        const int n = std::min(n_batch, n_prompt - i);
        fill_batch(h->batch, tokens.data() + i, n, pos, i + n == n_prompt);
        const int ret = llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch);
        if (h->abort.load()) {
            return string_to_jbytes(env, "");
        }
        if (ret != 0) {
            h->last_error = "prompt processing failed (" + std::to_string(ret) + ")";
            return nullptr;
        }
        pos += n;
        env->CallVoidMethod(listener, on_prompt_progress, static_cast<jint>(i + n), static_cast<jint>(n_prompt));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }

    llama_sampler * smpl = make_sampler(h->vocab, temperature);
    std::string result;
    std::string pending; // bytes not yet sent because they end mid-character

    for (int i = 0; i < max_new && pos < n_ctx; ++i) {
        if (h->abort.load()) {
            break;
        }
        llama_token tok = llama_sampler_sample(smpl, h->ctx, -1);
        if (llama_vocab_is_eog(h->vocab, tok)) {
            break;
        }
        const std::string piece = token_to_piece(h->vocab, tok);
        result  += piece;
        pending += piece;

        const size_t ok = utf8_complete_prefix(pending);
        if (ok > 0) {
            jbyteArray chunk = string_to_jbytes(env, pending.substr(0, ok));
            env->CallVoidMethod(listener, on_text, chunk);
            env->DeleteLocalRef(chunk);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            }
            pending.erase(0, ok);
        }

        fill_batch(h->batch, &tok, 1, pos, true);
        const int ret = llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch);
        if (ret != 0) {
            if (!h->abort.load()) {
                LOGE("decode failed during generation: %d", ret);
            }
            break;
        }
        pos += 1;
    }

    llama_sampler_free(smpl);
    return string_to_jbytes(env, result);
}

JNIEXPORT jstring JNICALL
Java_com_emilioeh_voicenotes_ai_LlamaNative_nativeLastError(JNIEnv * env, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<LlamaHandle *>(jhandle);
    return env->NewStringUTF(h ? h->last_error.c_str() : "model not loaded");
}

JNIEXPORT jstring JNICALL
Java_com_emilioeh_voicenotes_ai_LlamaNative_nativeDescription(JNIEnv * env, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<LlamaHandle *>(jhandle);
    char buf[256] = {0};
    if (h) {
        llama_model_desc(h->model, buf, sizeof(buf));
    }
    return env->NewStringUTF(buf);
}

JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_LlamaNative_nativeAbort(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<LlamaHandle *>(jhandle);
    if (h) {
        h->abort.store(true);
    }
}

JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_LlamaNative_nativeFree(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<LlamaHandle *>(jhandle);
    if (!h) {
        return;
    }
    if (h->batch) llama_batch_ext_free(h->batch);
    h->templates.reset();
    if (h->ctx)   llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

} // extern "C"
