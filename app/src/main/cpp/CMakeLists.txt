cmake_minimum_required(VERSION 3.22.1)

project(voicenotes C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

include(FetchContent)

# Pinned upstream versions. Bump these to pick up newer model support.
set(LLAMA_CPP_REV   "a48159cd9903ccaaa585f393ec086a0a921d89b5")
set(WHISPER_CPP_REV "c331e9ca30b539cb5104150cabd654b6d6cd011c")

# Everything is linked statically into one libvoicenotes.so. llama.cpp provides
# ggml and whisper.cpp reuses that same ggml target.
set(BUILD_SHARED_LIBS     OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE           OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP           OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL       OFF CACHE BOOL "" FORCE)
set(GGML_ALL_WARNINGS     OFF CACHE BOOL "" FORCE)

if (ANDROID AND ANDROID_ABI STREQUAL "x86_64")
    # Only for the end-to-end test build on an x86_64 emulator; phones get arm64-v8a.
    # The CI emulator's CPU has AVX and F16C but not AVX2 or FMA.
    set(GGML_AVX  ON CACHE BOOL "" FORCE)
    set(GGML_AVX2 OFF CACHE BOOL "" FORCE)
    set(GGML_FMA  OFF CACHE BOOL "" FORCE)
    set(GGML_F16C ON CACHE BOOL "" FORCE)
endif()

if (ANDROID)
    # Every phone from the last several years (including the Galaxy Z Fold line)
    # supports dotprod and fp16 arithmetic.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
    # Android Studio's toolchain adds -g; drop debug info (keeps function names for crash reports).
    add_compile_options(-g0)
endif()

set(LLAMA_BUILD_COMMON    ON  CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES  OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP       OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL         OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS    OFF CACHE BOOL "" FORCE)
# libmtmd runs the read-aloud voice (Kokoro).
set(LLAMA_BUILD_MTMD      ON  CACHE BOOL "" FORCE)
set(MTMD_VIDEO            OFF CACHE BOOL "" FORCE)

set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS   OFF CACHE BOOL "" FORCE)

FetchContent_Declare(llama
    URL https://github.com/ggml-org/llama.cpp/archive/${LLAMA_CPP_REV}.tar.gz
    # Kokoro voice blends and sound in windows (see patches/kokoro-blend.cmake and kokoro-windows.cmake).
    PATCH_COMMAND ${CMAKE_COMMAND} -P ${CMAKE_CURRENT_SOURCE_DIR}/patches/kokoro-blend.cmake
    COMMAND ${CMAKE_COMMAND} -P ${CMAKE_CURRENT_SOURCE_DIR}/patches/kokoro-windows.cmake)
FetchContent_Declare(whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/${WHISPER_CPP_REV}.tar.gz)

FetchContent_MakeAvailable(llama)
FetchContent_MakeAvailable(whisper)

add_library(voicenotes SHARED
    jni_util.cpp
    whisper_jni.cpp
    llama_jni.cpp
    embed_jni.cpp
    tts_jni.cpp)

target_link_libraries(voicenotes PRIVATE whisper llama llama-common mtmd)

if (ANDROID)
    find_library(log-lib log)
    target_link_libraries(voicenotes PRIVATE ${log-lib} android)
    target_link_options(voicenotes PRIVATE
        "-Wl,--exclude-libs,ALL"
        "-Wl,-z,max-page-size=16384")
else()
    # Host build, used only to compile-check the JNI code.
    find_package(JNI REQUIRED)
    target_include_directories(voicenotes PRIVATE ${JNI_INCLUDE_DIRS})
endif()
