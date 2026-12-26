# Lets Kokoro blend its voices ("af_heart*0.7+af_bella*0.3"). The pinned llama.cpp reads a voice
# by its name only, so a blend was turned down as an unknown voice and the sentence was skipped.
# Run by FetchContent in llama.cpp's source folder; stops the build if the code it changes moved.
set(file "tools/mtmd/mtmd-helper-gen.cpp")
file(READ "${file}" text)
string(FIND "${text}" "Vox Motif patch: \"a*0.7+b*0.3\"" done)
if (NOT done EQUAL -1)
    return()
endif()
file(READ "${CMAKE_CURRENT_LIST_DIR}/kokoro-blend-from.txt" from)
file(READ "${CMAKE_CURRENT_LIST_DIR}/kokoro-blend-to.txt" to)
string(FIND "${text}" "${from}" at)
if (at EQUAL -1)
    message(FATAL_ERROR "kokoro-blend: the voice lookup in ${file} changed; update the patch")
endif()
string(REPLACE "${from}" "${to}" text "${text}")
file(WRITE "${file}" "${text}")
message(STATUS "kokoro-blend: Kokoro voice blends patched in")
