// JNI bridge for whisper.cpp speech-to-text.
// Kotlin side: com.emilioeh.voicenotes.ai.WhisperNative

#include "jni_util.h"
#include "whisper.h"

#include <atomic>
#include <cstdio>
#include <string>
#include <vector>

namespace {

struct WhisperHandle {
    whisper_context * ctx = nullptr;
    std::atomic<bool> abort{false};
};

struct CallbackState {
    JNIEnv *    env;
    jobject     listener;
    jmethodID   on_progress;
    jmethodID   on_segment;
    WhisperHandle * handle;
    int         last_progress = -1;
};

bool read_pcm_file(const std::string & path, std::vector<float> & out) {
    FILE * f = fopen(path.c_str(), "rb");
    if (!f) {
        LOGE("cannot open pcm file %s", path.c_str());
        return false;
    }
    fseek(f, 0, SEEK_END);
    const long bytes = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (bytes <= 0) {
        fclose(f);
        return false;
    }
    out.resize(static_cast<size_t>(bytes) / sizeof(float));
    const size_t got = fread(out.data(), sizeof(float), out.size(), f);
    fclose(f);
    out.resize(got);
    return got > 0;
}

void on_new_segment(whisper_context * ctx, whisper_state * /*state*/, int n_new, void * user_data) {
    auto * cb = static_cast<CallbackState *>(user_data);
    const int n = whisper_full_n_segments(ctx);
    for (int i = n - n_new; i < n; ++i) {
        const char * text = whisper_full_get_segment_text(ctx, i);
        // whisper timestamps are in units of 10 ms
        const jlong t0 = static_cast<jlong>(whisper_full_get_segment_t0(ctx, i)) * 10;
        const jlong t1 = static_cast<jlong>(whisper_full_get_segment_t1(ctx, i)) * 10;
        jbyteArray jtext = string_to_jbytes(cb->env, text ? text : "");
        cb->env->CallVoidMethod(cb->listener, cb->on_segment, t0, t1, jtext);
        cb->env->DeleteLocalRef(jtext);
        if (cb->env->ExceptionCheck()) {
            cb->env->ExceptionClear();
        }
    }
}

void on_progress(whisper_context * /*ctx*/, whisper_state * /*state*/, int progress, void * user_data) {
    auto * cb = static_cast<CallbackState *>(user_data);
    if (progress == cb->last_progress) {
        return;
    }
    cb->last_progress = progress;
    cb->env->CallVoidMethod(cb->listener, cb->on_progress, static_cast<jint>(progress));
    if (cb->env->ExceptionCheck()) {
        cb->env->ExceptionClear();
    }
}

bool on_abort(void * user_data) {
    auto * handle = static_cast<WhisperHandle *>(user_data);
    return handle->abort.load();
}

bool on_encoder_begin(whisper_context * /*ctx*/, whisper_state * /*state*/, void * user_data) {
    auto * handle = static_cast<WhisperHandle *>(user_data);
    return !handle->abort.load();
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_emilioeh_voicenotes_ai_WhisperNative_nativeInit(JNIEnv * env, jobject, jstring jpath, jboolean flashAttn) {
    install_native_logging();
    const std::string path = jstring_to_string(env, jpath);

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu    = false;
    cparams.flash_attn = flashAttn == JNI_TRUE;

    native_note(("whisper: loading " + path).c_str());
    whisper_context * ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
    native_note(ctx ? "whisper: model loaded" : "whisper: model load failed");
    if (!ctx) {
        LOGE("failed to load whisper model %s", path.c_str());
        return 0;
    }
    auto * handle = new WhisperHandle();
    handle->ctx = ctx;
    return reinterpret_cast<jlong>(handle);
}

// Returns 0 on success, 1 if cancelled, negative on error.
JNIEXPORT jint JNICALL
Java_com_emilioeh_voicenotes_ai_WhisperNative_nativeTranscribe(
        JNIEnv * env, jobject,
        jlong jhandle, jstring jpcmPath, jstring jlanguage, jboolean translate,
        jint threads, jint beamSize, jbyteArray jinitialPrompt, jobject listener) {
    auto * handle = reinterpret_cast<WhisperHandle *>(jhandle);
    if (!handle || !handle->ctx) {
        return -1;
    }
    handle->abort.store(false);

    std::vector<float> pcm;
    if (!read_pcm_file(jstring_to_string(env, jpcmPath), pcm)) {
        return -2;
    }

    jclass cls = env->GetObjectClass(listener);
    CallbackState cb{};
    cb.env         = env;
    cb.listener    = listener;
    cb.on_progress = env->GetMethodID(cls, "onProgress", "(I)V");
    cb.on_segment  = env->GetMethodID(cls, "onSegment", "(JJ[B)V");
    cb.handle      = handle;
    if (!cb.on_progress || !cb.on_segment) {
        return -3;
    }

    const std::string language = jstring_to_string(env, jlanguage);
    const std::string initial_prompt = jbytes_to_string(env, jinitialPrompt);

    whisper_full_params params = whisper_full_default_params(
            beamSize > 1 ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    params.n_threads        = threads > 0 ? threads : 4;
    params.translate        = translate == JNI_TRUE;
    params.language         = language.empty() ? "auto" : language.c_str();
    params.detect_language  = false;
    params.print_special    = false;
    params.print_progress   = false;
    params.print_realtime   = false;
    params.print_timestamps = false;
    params.no_timestamps    = false;
    params.suppress_blank   = true;
    params.suppress_nst     = true;
    if (beamSize > 1) {
        params.beam_search.beam_size = beamSize;
    }
    if (!initial_prompt.empty()) {
        params.initial_prompt = initial_prompt.c_str();
    }

    params.new_segment_callback           = on_new_segment;
    params.new_segment_callback_user_data = &cb;
    params.progress_callback              = on_progress;
    params.progress_callback_user_data    = &cb;
    params.abort_callback                 = on_abort;
    params.abort_callback_user_data       = handle;
    params.encoder_begin_callback           = on_encoder_begin;
    params.encoder_begin_callback_user_data = handle;

    {
        char note[160];
        snprintf(note, sizeof(note), "whisper: transcribing %zu samples, %d threads, beam %d, lang %s",
                 pcm.size(), params.n_threads, static_cast<int>(beamSize), params.language);
        native_note(note);
    }
    const int ret = whisper_full(handle->ctx, params, pcm.data(), static_cast<int>(pcm.size()));
    native_note(ret == 0 ? "whisper: done" : "whisper: failed");
    if (handle->abort.load()) {
        return 1;
    }
    if (ret != 0) {
        LOGE("whisper_full failed: %d", ret);
        return -4;
    }
    return 0;
}

JNIEXPORT jstring JNICALL
Java_com_emilioeh_voicenotes_ai_WhisperNative_nativeDetectedLanguage(JNIEnv * env, jobject, jlong jhandle) {
    auto * handle = reinterpret_cast<WhisperHandle *>(jhandle);
    if (!handle || !handle->ctx) {
        return env->NewStringUTF("");
    }
    const int id = whisper_full_lang_id(handle->ctx);
    const char * lang = id >= 0 ? whisper_lang_str(id) : "";
    return env->NewStringUTF(lang ? lang : "");
}

JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_WhisperNative_nativeAbort(JNIEnv *, jobject, jlong jhandle) {
    auto * handle = reinterpret_cast<WhisperHandle *>(jhandle);
    if (handle) {
        handle->abort.store(true);
    }
}

JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_WhisperNative_nativeFree(JNIEnv *, jobject, jlong jhandle) {
    auto * handle = reinterpret_cast<WhisperHandle *>(jhandle);
    if (handle) {
        if (handle->ctx) {
            whisper_free(handle->ctx);
        }
        delete handle;
    }
}

JNIEXPORT jstring JNICALL
Java_com_emilioeh_voicenotes_ai_WhisperNative_nativeSystemInfo(JNIEnv * env, jobject) {
    return env->NewStringUTF(whisper_print_system_info());
}

} // extern "C"
