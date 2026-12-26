# Lets Kokoro hand over a sentence's sound in windows, so the first words play while the rest is made.
# Run by FetchContent in llama.cpp's source folder; stops the build if the code it changes moved.
file(COPY "${CMAKE_CURRENT_LIST_DIR}/kokoro_windows.h" DESTINATION "tools/mtmd")
set(file "tools/mtmd/mtmd-subcontext.cpp")
file(READ "${file}" text)
string(FIND "${text}" "kokoro_windows.h" done)
if (NOT done EQUAL -1)
    return()
endif()
file(READ "${CMAKE_CURRENT_LIST_DIR}/kokoro-windows-from.txt" from)
file(READ "${CMAKE_CURRENT_LIST_DIR}/kokoro-windows-to.txt" to)
set(head "bool mtmd_subcontext::encode_kokoro(")
string(FIND "${text}" "${from}" at)
string(FIND "${text}" "${head}" at_head)
if (at EQUAL -1 OR at_head EQUAL -1)
    message(FATAL_ERROR "kokoro-windows: the decoder step in ${file} changed; update the patch")
endif()
string(REPLACE "${from}" "${to}" text "${text}")
string(REPLACE "${head}" "#include \"kokoro_windows.h\"
thread_local vox_kokoro_windows * vox_kokoro = nullptr;

// Vox Motif patch: lets a sentence stop halfway through a step, when the listener has skipped away from it.
static void vox_set_stop(ggml_backend_t backend_cpu, bool (*stop)(void *), void * user) {
    ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(ggml_backend_get_device(backend_cpu));
    auto fn = (ggml_backend_set_abort_callback_t) ggml_backend_reg_get_proc_address(reg, \"ggml_backend_set_abort_callback\");
    if (fn) {
        fn(backend_cpu, stop, user);
    }
}

${head}" text "${text}")
set(start "    const float * bert = feats.data() + 2 * n_style;
")
string(FIND "${text}" "${start}" at)
if (at EQUAL -1)
    message(FATAL_ERROR "kokoro-windows: the start of the decoder in ${file} changed; update the patch")
endif()
string(REPLACE "${start}" "${start}
    vox_kokoro_windows * win = vox_kokoro;
    struct vox_stop_guard {
        ggml_backend_t cpu;
        ~vox_stop_guard() { vox_set_stop(cpu, nullptr, nullptr); }
    } stop_guard{backends.backend_cpu};
    if (win && win->stop) {
        vox_set_stop(backends.backend_cpu, win->stop, win->user);
    }
" text "${text}")
file(WRITE "${file}" "${text}")
message(STATUS "kokoro-windows: Kokoro makes its sound in windows")
