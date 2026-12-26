# Makes Kokoro's sound several times cheaper. Half of its work is taking sines, and the pinned ggml does
# that on one core, one value at a time. Here every core takes a share, several values at a time.
# Run by FetchContent in llama.cpp's source folder; stops the build if the code it changes moved.
file(READ "ggml/src/ggml-cpu/ggml-cpu.c" text)
string(FIND "${text}" "Vox Motif patch: sines" done)
if (NOT done EQUAL -1)
    return()
endif()

function(swap file from to)
    file(READ "${file}" text)
    string(FIND "${text}" "${from}" first)
    string(FIND "${text}" "${from}" last REVERSE)
    if (first EQUAL -1 OR NOT first EQUAL last)
        message(FATAL_ERROR "ggml-sine: ${file} changed; update the patch")
    endif()
    string(REPLACE "${from}" "${to}" text "${text}")
    file(WRITE "${file}" "${text}")
endfunction()

swap("ggml/src/ggml-cpu/unary-ops.cpp"
"void ggml_compute_forward_sin(const ggml_compute_params * params, ggml_tensor * dst) {
"
"// Vox Motif patch: sines, written so the compiler works out several at once. x is brought to within a quarter
// turn of a multiple of pi, then a polynomial gives the sine to about 7 digits (for |x| up to some ten thousand).
static void vox_vec_sin_f32(const int64_t n, float * __restrict y, const float * __restrict x) {
    for (int64_t i = 0; i < n; i++) {
        const float   q = x[i] * 0.318309886183790671538f;
        const int32_t k = (int32_t) (q + (q >= 0.0f ? 0.5f : -0.5f));
        const float  kf = (float) k;
        const float   r = ((x[i] - kf * 3.140625f) - kf * 9.67502593994140625e-4f) - kf * 1.509957990978376432e-7f;
        const float  r2 = r * r;
        const float   s = r + r * r2 * (-0.166666597127914428710938f + r2 * (0.00833307858556509017944336f +
                          r2 * (-0.0001981069071916863322258f + r2 * 2.6083159809786593541503e-06f)));
        y[i] = (k & 1) ? -s : s;
    }
}

void ggml_compute_forward_sin(const ggml_compute_params * params, ggml_tensor * dst) {
    const ggml_tensor * src0 = dst->src[0];
    if (src0->type == GGML_TYPE_F32 && dst->type == GGML_TYPE_F32 && ggml_is_contiguous(src0) && ggml_is_contiguous(dst)) {
        const auto [ir0, ir1] = get_thread_range(params, src0);
        const int64_t nc = src0->ne[0];
        vox_vec_sin_f32((ir1 - ir0) * nc, (float *) dst->data + ir0 * nc, (const float *) src0->data + ir0 * nc);
        return;
    }
")

swap("ggml/src/ggml-cpu/ggml-cpu.c"
"        case GGML_OP_SIN:
        case GGML_OP_COS:
        case GGML_OP_SUM:
"
"        case GGML_OP_COS:
        case GGML_OP_SUM:
")
swap("ggml/src/ggml-cpu/ggml-cpu.c"
"        case GGML_OP_TRI:
        case GGML_OP_FILL:
            {
                n_tasks = n_threads"
"        case GGML_OP_TRI:
        case GGML_OP_FILL:
        case GGML_OP_SIN: // Vox Motif patch: sines on every core
            {
                n_tasks = n_threads")
message(STATUS "ggml-sine: sines on every core")
