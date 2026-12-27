"""The same story read plainly and with the notes model's marks, put together the way the app does. usage: feel.py outdir"""
import ast, base64, re, subprocess, sys
import numpy as np
D = sys.argv[1]; B = ".github/bench/aloud/"; SR = 24000
lines = [l.strip() for l in open(B + "story.txt") if l.strip()]; marks = [ast.literal_eval(re.search(r"\(.*?\)", l).group(0)) for l in open(B + "marks.txt")]
assert len(lines) == len(marks)
name = open("maeve.txt").read().split("\t")[0]; GAIN = 1.36
LOUD = dict(soft=.7, warm=.93, bright=1.15, tense=1.22); PACE = dict(slow="0.2", fast="-0.15")
def edges(a):
    e = np.sqrt(np.convolve(a**2, np.ones(480) / 480, "same")); k = np.flatnonzero(e > .004); return a[max(0, k[0] - 960):k[-1] + 960]
for title, feel in (("plain", False), ("feeling", True)):
    out = []
    for i, (tone, pace, pause) in enumerate(marks):
        p, g = (PACE.get(pace, "0"), LOUD.get(tone, 1)) if feel else ("0", 1)
        out += [np.clip(edges(np.fromfile(f"{D}/{name}_{p}_{i}.f32", np.float32)) * GAIN * g, -1, 1), np.zeros(int(SR * .75), np.float32)]
    np.concatenate(out).astype(np.float32).tofile("s.f32")
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-f", "f32le", "-ar", str(SR), "-ac", "1", "-i", "s.f32", "-b:a", "80k", "s.mp3"], check=True)
    print(f"FEEL {title} " + base64.b64encode(open("s.mp3", "rb").read()).decode(), flush=True)
