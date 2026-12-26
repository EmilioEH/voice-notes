// Vox Motif: lets Kokoro hand over a sentence's sound in windows while it makes the rest.
// Copied into llama.cpp's tools/mtmd by kokoro-windows.cmake; tts_jni.cpp sets vox_kokoro around a call.
#pragma once
#include <cstddef>

struct vox_kokoro_windows {
    static constexpr int samples_per_frame = 600; // a frame is 25 ms at 24 kHz
    static constexpr int fade = 480;              // 20 ms where two windows overlap

    int first   = 0; // frames in the first window
    int next    = 0; // frames in the ones after it
    int context = 0; // frames worked out on both sides of a window and thrown away
    // n new samples of about total for this stretch of text; false stops the sentence
    bool (*on_audio)(void * user, const float * samples, size_t n, size_t total) = nullptr;
    // asked between the steps of the work, from the thread that makes the sound; true stops it at once
    bool (*stop)(void * user) = nullptr;
    void * user = nullptr;
};

extern thread_local vox_kokoro_windows * vox_kokoro;
