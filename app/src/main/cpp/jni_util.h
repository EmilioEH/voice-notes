#pragma once

#include <jni.h>
#include "ggml.h"
#include <string>

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_TAG "VoiceNotesNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while (0)
#define LOGE(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while (0)
#endif

// Strings cross the JNI boundary as UTF-8 byte arrays, because JNI's own
// "modified UTF-8" mangles emoji and other characters outside the BMP.
std::string jbytes_to_string(JNIEnv * env, jbyteArray bytes);
jbyteArray  string_to_jbytes(JNIEnv * env, const std::string & s);
std::string jstring_to_string(JNIEnv * env, jstring s);

// Length of the longest prefix of s that does not end inside a multi-byte
// UTF-8 sequence. Used to emit streamed tokens only as whole characters.
size_t utf8_complete_prefix(const std::string & s);

// Installs a log callback for ggml/llama/whisper that forwards to logcat.
void install_native_logging();
void set_native_log_file(const std::string & path);
void native_note(const char * text);

// Forwards ggml/llama/mtmd log lines to logcat and the native log file (warnings and errors).
void native_log(enum ggml_log_level level, const char * text, void * user_data);
