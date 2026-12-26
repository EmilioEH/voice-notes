"""How far each way of cutting a sentence strays from the sentence made whole."""
import glob, subprocess, base64, sys
import numpy as np
SR = 24000
def load(cfg, i): return np.fromfile(f"out_{cfg}_{i}.f32", np.float32)
def mel(x):
    n, hop = 1024, 240
    x = np.pad(x, (n // 2, n // 2)); f = np.lib.stride_tricks.sliding_window_view(x, n)[::hop] * np.hanning(n)
    P = np.abs(np.fft.rfft(f)) ** 2
    hz = np.fft.rfftfreq(n, 1 / SR); m = lambda h: 2595 * np.log10(1 + h / 700)
    e = np.linspace(m(60), m(11000), 66); M = np.stack([np.clip(np.minimum((m(hz) - e[k]) / (e[k+1] - e[k]), (e[k+2] - m(hz)) / (e[k+2] - e[k+1])), 0, None) for k in range(64)])
    return 10 * np.log10(P @ M.T + 1e-4)
whole = load("0_0_0", 0); W = mel(whole); loud = W.max(1) > W.max() - 45
print("whole sentence", len(whole) / SR, "s")
for f in sorted(glob.glob("out_*_0.f32")):
    cfg = f[4:-6]
    x = np.fromfile(f, np.float32); X = mel(x); n = min(len(X), len(W)); d = np.abs(X[:n] - W[:n]).mean(1)[loud[:n]]
    lv = 20 * np.log10((np.sqrt((x**2).mean()) + 1e-9) / (np.sqrt((whole**2).mean())))
    print(f"{cfg:>10}: mel distance mean {d.mean():.2f} dB, worst tenth {np.quantile(d, .9):.2f} dB, level {lv:+.2f} dB, biggest jump between samples {np.abs(np.diff(x)).max():.3f} (whole {np.abs(np.diff(whole)).max():.3f})")
    a, w = int(cfg.split("_")[0]), int(cfg.split("_")[1])
    if a:  # around the first joins
        js = [a * 600 + k * w * 600 for k in range(6) if (a + k * w) * 600 < len(x) - 2400]
        print("            around joins:", " ".join(f"{np.abs(mel(x[j-2400:j+2400]) - mel(whole[j-2400:j+2400])).mean():.1f}" for j in js))
from faster_whisper import WhisperModel
model = WhisperModel("small.en", device="cpu", compute_type="int8")
parts = []
for i in range(1, 6): parts += [load("0_0_0", i)]
cand = {"whole": whole, "windows": load(sys.argv[1], 0), "pieces": np.concatenate(parts)}
for k, x in cand.items():
    x.tofile("a.f32"); ff = ["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", "24000", "-ac", "1", "-i", "a.f32"]
    x16 = np.frombuffer(subprocess.check_output(ff + ["-ar", "16000", "-f", "f32le", "-"]), np.float32).copy()
    print(k, f"{len(x)/SR:.2f} s HEARD:", " ".join(s.text for s in model.transcribe(x16)[0]))
    subprocess.check_call(ff + ["-b:a", "96k", k + ".mp3"])
    print("==MP3-BEGIN", k); print(base64.encodebytes(open(k + ".mp3", "rb").read()).decode(), end=""); print("==MP3-END")
