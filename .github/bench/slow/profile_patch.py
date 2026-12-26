"""Bench only: adds up where the time of each ggml operation goes, printed by vox_profile()."""
import sys
p = sys.argv[1] + "/ggml/src/ggml-cpu/ggml-cpu.c"
s = open(p).read()
a = "static thread_ret_t ggml_graph_compute_thread(void * data) {\n"
assert s.count(a) == 1
s = s.replace(a, '''double vox_op_us[GGML_OP_COUNT + 1];
void vox_profile(const char * what) {
    double all = 0; for (int i = 0; i < GGML_OP_COUNT; i++) all += vox_op_us[i];
    printf("PROFILE %s: %.2f s:", what, all / 1e6);
    for (int k = 0; k < 9; k++) { int b = 0; for (int i = 1; i < GGML_OP_COUNT; i++) if (vox_op_us[i] > vox_op_us[b]) b = i; printf(" %s %.0f%%", ggml_op_name(b), 100 * vox_op_us[b] / all); vox_op_us[b] = 0; }
    printf("\\n"); memset(vox_op_us, 0, sizeof(vox_op_us));
}
''' + a)
b = '''        struct ggml_tensor * node = cgraph->nodes[node_n];

        if (ggml_op_is_empty(node->op)) {
            // skip NOPs
            continue;
        }

        if ((node->flags'''
assert s.count(b) == 1
s = s.replace(b, b.replace("        if ((node->flags", "        const int64_t vox_t0 = state->ith == 0 ? ggml_time_us() : 0;\n        if ((node->flags"))
c = '''        if (node_n + 1 < cgraph->n_nodes) {
            ggml_barrier(state->threadpool);
        }
'''
assert s.count(c) == 1
s = s.replace(c, c + "        if (state->ith == 0) vox_op_us[node->op] += ggml_time_us() - vox_t0;\n")
open(p, "w").write(s)
