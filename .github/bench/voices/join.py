"""Joins the lines with the app's normal 300 ms pause, checks the sound, writes it down with a speech model, and prints it as mp3."""
import base64, difflib, glob, re, subprocess, sys
import numpy as np
name, prefix, passage = sys.argv[1:4]
want = open(passage).read()
n = len([l for l in want.splitlines() if l.strip()])
gap = np.zeros(24000 * 300 // 1000, np.float32)
parts = []
for i in range(n):
    a = np.fromfile(f"{prefix}{i}.f32", np.float32)
    e = np.sqrt(np.convolve(a**2, np.ones(480) / 480, "same"))
    loud = np.flatnonzero(e > 0.01)
    print(f"line {i}: {len(a)/24000:.2f} s, peak {np.abs(a).max():.3f}, quiet start {loud[0]/24000:.2f} s, quiet end {(len(a)-loud[-1])/24000:.2f} s, clipped samples {(np.abs(a)>=0.999).sum()}")
    a = a[max(0, loud[0]-1200):loud[-1]+2880]  # the same short edges for every voice, so the pauses match
    parts += [a, gap]
x = np.concatenate(parts[:-1]); x.tofile("all.f32")
ff = ["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", "24000", "-ac", "1", "-i", "all.f32"]
# same loudness for every voice, so a louder one doesn't sound better
af = ["-af", "loudnorm=I=-18:TP=-1.5:LRA=11"]
subprocess.check_call(ff + af + ["-ar", "24000", "-b:a", "96k", f"{name}.mp3"])
print("==MP3-BEGIN", name)
print(base64.encodebytes(open(f"{name}.mp3", "rb").read()).decode(), end="")
print("==MP3-END")
x16 = np.frombuffer(subprocess.check_output(ff + ["-ar", "16000", "-f", "f32le", "-"]), np.float32).copy()
from faster_whisper import WhisperModel
got = " ".join(s.text for s in WhisperModel("small.en", device="cpu", compute_type="int8").transcribe(x16)[0])
w = lambda s: re.findall(r"[a-z']+|\d+", s.lower())
sm = difflib.SequenceMatcher(None, w(want), w(got), autojunk=False)
print(f"TOTAL {len(x)/24000:.2f} s; words matched {sum(b.size for b in sm.get_matching_blocks())} of {len(w(want))}")
print("HEARD:", got)
