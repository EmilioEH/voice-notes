# Kokoro's timing and melody come from small networks that read the sentence forwards and backwards, one after
# the other. Here both run at the same time. Run by FetchContent in llama.cpp's source folder.
set(file "tools/mtmd/models/kokoro.cpp")
file(READ "${file}" text)
string(FIND "${text}" "Vox Motif patch" done)
if (NOT done EQUAL -1)
    return()
endif()
set(open_from "    std::vector<float> gi(4 * n_h), gh(4 * n_h), h(n_h), c(n_h);
    for (int dir = 0; dir < 2; dir++) {
")
set(open_to "    // Vox Motif patch: both directions at once
    auto run = [&](int dir) {
        std::vector<float> gi(4 * n_h), gh(4 * n_h), h(n_h), c(n_h);
")
set(close_from "                out[j] = h[j];
            }
        }
    }
}
")
set(close_to "                out[j] = h[j];
            }
        }
    };
    std::thread backwards(run, 1);
    run(0);
    backwards.join();
}
")
foreach (part open_from close_from)
    string(FIND "${text}" "${${part}}" first)
    string(FIND "${text}" "${${part}}" last REVERSE)
    if (first EQUAL -1 OR NOT first EQUAL last)
        message(FATAL_ERROR "kokoro-lstm: ${file} changed; update the patch")
    endif()
endforeach()
string(REPLACE "${open_from}" "${open_to}" text "${text}")
string(REPLACE "${close_from}" "${close_to}" text "${text}")
string(REPLACE "#include <stdexcept>\n" "#include <stdexcept>\n#include <thread>\n" text "${text}")
file(WRITE "${file}" "${text}")
message(STATUS "kokoro-lstm: both directions at once")
