// JNI bridge for text embeddings through llama.cpp (EmbeddingGemma 2 for connections).
// Kotlin side: com.emilioeh.voicenotes.ai.EmbedNative

#include "jni_util.h"

#include "llama.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <string>
#include <vector>

namespace {

constexpr int EMBED_CTX     = 2048;  // tokens read in one go (all sequences together)
constexpr int EMBED_SEQS    = 16;    // texts read in one go
constexpr int EMBED_MAX_TOK = 512;   // longest single text; longer ones are cut

struct EmbedHandle {
    llama_model *       model = nullptr;
    llama_context *     ctx   = nullptr;
    const llama_vocab * vocab = nullptr;
    llama_batch_ext *   batch = nullptr;
    int                 n_embd = 0;
    std::atomic<bool>   abort{false};
    std::string         last_error;
};

bool on_abort(void * user_data) {
    return static_cast<EmbedHandle *>(user_data)->abort.load();
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text) {
    int n = -llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, true, true);
    if (n <= 0) {
        return {};
    }
    std::vector<llama_token> tokens(static_cast<size_t>(n));
    n = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), n, true, true);
    if (n < 0) {
        return {};
    }
    tokens.resize(static_cast<size_t>(n));
    return tokens;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_emilioeh_voicenotes_ai_EmbedNative_nativeEmbedLoad(JNIEnv * env, jobject, jstring jpath, jint threads) {
    install_native_logging();
    const std::string path = jstring_to_string(env, jpath);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;

    native_note(("embed: loading " + path).c_str());
    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    if (!model) {
        LOGE("failed to load embedding model %s", path.c_str());
        return 0;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx           = EMBED_CTX;
    cparams.n_batch         = EMBED_CTX;
    cparams.n_ubatch        = EMBED_CTX;   // must match n_batch for models that read both ways
    cparams.n_seq_max       = EMBED_SEQS;
    cparams.kv_unified      = true;
    cparams.embeddings      = true;
    cparams.n_threads       = threads > 0 ? threads : 4;
    cparams.n_threads_batch = threads > 0 ? threads : 4;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        LOGE("failed to create embedding context");
        llama_model_free(model);
        return 0;
    }
    if (llama_pooling_type(ctx) == LLAMA_POOLING_TYPE_NONE) {
        LOGE("embedding model has no pooling");
        llama_free(ctx);
        llama_model_free(model);
        return 0;
    }

    auto * h = new EmbedHandle();
    h->model  = model;
    h->ctx    = ctx;
    h->vocab  = llama_model_get_vocab(model);
    h->batch  = llama_batch_ext_init(ctx);
    h->n_embd = llama_model_n_embd_out(model);
    llama_set_abort_callback(ctx, on_abort, h);
    native_note("embed: ready");
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT jint JNICALL
Java_com_emilioeh_voicenotes_ai_EmbedNative_nativeEmbedSize(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<EmbedHandle *>(jhandle);
    return h ? h->n_embd : 0;
}

// Reads every text and returns one vector per text, each `dims` long (the first dims values,
// re-normalized to length 1), packed one after another. Returns null on failure.
JNIEXPORT jfloatArray JNICALL
Java_com_emilioeh_voicenotes_ai_EmbedNative_nativeEmbed(JNIEnv * env, jobject, jlong jhandle, jobjectArray jtexts, jint jdims) {
    auto * h = reinterpret_cast<EmbedHandle *>(jhandle);
    if (!h) {
        return nullptr;
    }
    h->abort.store(false);
    h->last_error.clear();

    const int n_texts = env->GetArrayLength(jtexts);
    const int dims    = (jdims > 0 && jdims <= h->n_embd) ? jdims : h->n_embd;
    std::vector<std::vector<llama_token>> inputs(static_cast<size_t>(n_texts));
    for (int i = 0; i < n_texts; ++i) {
        auto * jb = static_cast<jbyteArray>(env->GetObjectArrayElement(jtexts, i));
        auto tokens = tokenize(h->vocab, jbytes_to_string(env, jb));
        env->DeleteLocalRef(jb);
        if (tokens.size() > static_cast<size_t>(EMBED_MAX_TOK)) {
            tokens.resize(EMBED_MAX_TOK);
        }
        inputs[static_cast<size_t>(i)] = std::move(tokens);
    }

    std::vector<float> out(static_cast<size_t>(n_texts) * static_cast<size_t>(dims), 0.0f);
    llama_memory_t mem = llama_get_memory(h->ctx);

    int i = 0;
    while (i < n_texts) {
        // Packs as many texts as fit into one read.
        llama_batch_ext_clear(h->batch);
        int start = i, used = 0, seq = 0;
        while (i < n_texts && seq < EMBED_SEQS) {
            const auto & toks = inputs[static_cast<size_t>(i)];
            const int n = static_cast<int>(toks.size());
            if (seq > 0 && used + n > EMBED_CTX) {
                break;
            }
            for (int p = 0; p < n; ++p) {
                const int32_t idx = llama_batch_ext_add_token(h->batch, seq, toks[static_cast<size_t>(p)]);
                if (idx < 0) {
                    h->last_error = "could not add a token (" + std::to_string(idx) + ")";
                    return nullptr;
                }
                const llama_pos pos = p;
                llama_batch_ext_set_pos(h->batch, idx, &pos);
                llama_batch_ext_set_output_embd(h->batch, idx, true);
            }
            used += n;
            ++seq;
            ++i;
        }

        llama_memory_clear(mem, true);
        const int ret = llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch);
        if (h->abort.load()) {
            h->last_error = "cancelled";
            return nullptr;
        }
        if (ret != 0) {
            h->last_error = "embedding failed (" + std::to_string(ret) + ")";
            return nullptr;
        }

        for (int s = 0; s < seq; ++s) {
            if (inputs[static_cast<size_t>(start + s)].empty()) {
                continue;
            }
            const float * e = llama_get_embeddings_seq(h->ctx, s);
            if (!e) {
                h->last_error = "no embedding came back";
                return nullptr;
            }
            double norm = 0.0;
            for (int d = 0; d < dims; ++d) {
                norm += static_cast<double>(e[d]) * e[d];
            }
            const float inv = norm > 0.0 ? static_cast<float>(1.0 / std::sqrt(norm)) : 0.0f;
            float * dst = out.data() + static_cast<size_t>(start + s) * static_cast<size_t>(dims);
            for (int d = 0; d < dims; ++d) {
                dst[d] = e[d] * inv;
            }
        }
    }

    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    if (result) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    }
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_emilioeh_voicenotes_ai_EmbedNative_nativeEmbedLastError(JNIEnv * env, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<EmbedHandle *>(jhandle);
    return env->NewStringUTF(h ? h->last_error.c_str() : "model not loaded");
}

JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_EmbedNative_nativeEmbedAbort(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<EmbedHandle *>(jhandle);
    if (h) {
        h->abort.store(true);
    }
}

JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_EmbedNative_nativeEmbedFree(JNIEnv *, jobject, jlong jhandle) {
    auto * h = reinterpret_cast<EmbedHandle *>(jhandle);
    if (!h) {
        return;
    }
    if (h->batch) llama_batch_ext_free(h->batch);
    if (h->ctx)   llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

} // extern "C"
