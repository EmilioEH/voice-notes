"""How much near silence each made sentence starts and ends with. usage: quiet.py files..."""
import sys, numpy as np
for f in sys.argv[1:]:
    a = np.fromfile(f, np.float32); n = len(a) // 240
    r = np.sqrt((a[:n * 240].reshape(n, 240) ** 2).mean(1)); loud = np.flatnonzero(r > 0.004)
    print(f"QUIET {f}: {len(a) / 24000:.2f} s, {loud[0] / 100:.2f} s before the first sound, {(n - 1 - loud[-1]) / 100:.2f} s after the last")
