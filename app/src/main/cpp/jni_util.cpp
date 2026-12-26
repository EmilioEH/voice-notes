#include "jni_util.h"

#include "ggml.h"
#include "llama.h"
#include "whisper.h"

#include <cstdio>
#include <cstring>
#include <ctime>
#include <mutex>
#include <string>
#include <sys/stat.h>

#if defined(__ANDROID__)
#include <android/set_abort_message.h>
#endif

namespace {
std::mutex g_log_mutex;
std::string g_log_path;

void append_log_file(const char * level, const char * text) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_path.empty() || text == nullptr) {
        return;
    }
    FILE * f = fopen(g_log_path.c_str(), "a");
    if (!f) {
        return;
    }
    char ts[32];
    time_t now = time(nullptr);
    struct tm tmv;
    localtime_r(&now, &tmv);
    // With the day: a report can be about last night (same form as Runs.stamp).
    strftime(ts, sizeof(ts), "%Y-%m-%d %H:%M:%S", &tmv);
    fprintf(f, "%s %s %s", ts, level, text);
    const size_t n = strlen(text);
    if (n == 0 || text[n - 1] != '\n') {
        fputc('\n', f);
    }
    fclose(f);
}

void on_ggml_abort(const char * message) {
    append_log_file("ABORT", message);
    LOGE("ggml abort: %s", message ? message : "");
#if defined(__ANDROID__)
    android_set_abort_message(message ? message : "ggml abort");
#endif
}
} // namespace

void set_native_log_file(const std::string & path) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    struct stat st{};
    if (stat(path.c_str(), &st) == 0 && st.st_size > 256 * 1024) {
        remove(path.c_str());
    }
    g_log_path = path;
}

void native_note(const char * text) {
    append_log_file("NOTE", text);
}

std::string jbytes_to_string(JNIEnv * env, jbyteArray bytes) {
    if (bytes == nullptr) {
        return {};
    }
    const jsize n = env->GetArrayLength(bytes);
    std::string out(static_cast<size_t>(n), '\0');
    if (n > 0) {
        env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    }
    return out;
}

jbyteArray string_to_jbytes(JNIEnv * env, const std::string & s) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(s.size()));
    if (arr != nullptr && !s.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(s.size()),
                                reinterpret_cast<const jbyte *>(s.data()));
    }
    return arr;
}

std::string jstring_to_string(JNIEnv * env, jstring s) {
    if (s == nullptr) {
        return {};
    }
    const char * chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) {
        env->ReleaseStringUTFChars(s, chars);
    }
    return out;
}

size_t utf8_complete_prefix(const std::string & s) {
    const size_t n = s.size();
    // Look back at most 3 bytes for the start of the last character.
    for (size_t back = 1; back <= 4 && back <= n; ++back) {
        const unsigned char c = static_cast<unsigned char>(s[n - back]);
        if ((c & 0xC0) == 0x80) {
            continue; // continuation byte, keep looking for the lead byte
        }
        size_t need = 1;
        if      ((c & 0x80) == 0x00) need = 1;
        else if ((c & 0xE0) == 0xC0) need = 2;
        else if ((c & 0xF0) == 0xE0) need = 3;
        else if ((c & 0xF8) == 0xF0) need = 4;
        return back >= need ? n : n - back;
    }
    return n;
}

void native_log(enum ggml_log_level level, const char * text, void * /*user_data*/) {
    // GGML_LOG_LEVEL_CONT (5) continues the previous line; it is not more severe than ERROR.
    // llama.cpp uses it for the "." loading-progress dots, which used to show up as ERROR.
    static thread_local ggml_log_level last = GGML_LOG_LEVEL_INFO;
    if (level == GGML_LOG_LEVEL_CONT) {
        bool only_dots = true;
        for (const char * c = text; *c; ++c) if (*c != '.' && *c != '\n' && *c != ' ') { only_dots = false; break; }
        if (only_dots) return;
        level = last;
    } else {
        last = level;
    }
    if (level >= GGML_LOG_LEVEL_WARN) {
        LOGE("%s", text);
        append_log_file(level >= GGML_LOG_LEVEL_ERROR ? "ERROR" : "WARN", text);
    }
}

void install_native_logging() {
    static std::once_flag once;
    std::call_once(once, [] {
        llama_log_set(native_log, nullptr);
        whisper_log_set(native_log, nullptr);
        ggml_set_abort_callback(on_ggml_abort);
        llama_backend_init();
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_emilioeh_voicenotes_ai_NativeLib_nativeSetLogFile(JNIEnv * env, jobject, jstring jpath) {
    set_native_log_file(jstring_to_string(env, jpath));
    native_note("native library loaded");
}
