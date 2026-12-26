"""Measures every voice the engine read: pitch, how much it moves, words a minute, loudness, and the words a listener model hears.
usage: measure.py outdir passage voices.json"""
import difflib, glob, json, re, sys
import numpy as np, librosa, pyloudnorm
from faster_whisper import WhisperModel
SR = 24000; D, passage, voices = sys.argv[1:4]
lines = [l.strip() for l in open(passage) if l.strip()]
asr = WhisperModel("base.en", device="cpu", compute_type="int8"); w = lambda s: re.findall(r"[a-z']+", s.lower()); want = w(" ".join(lines))
def edges(a):
    e = np.sqrt(np.convolve(a**2, np.ones(480) / 480, "same")); loud = np.flatnonzero(e > 0.004); return a[loud[0]:loud[-1]], loud[0] / SR, (len(a) - loud[-1]) / SR
def pitch(a):
    f = librosa.yin(a, fmin=50, fmax=450, sr=SR, frame_length=2048, hop_length=240); r = librosa.feature.rms(y=a, frame_length=2048, hop_length=240)[0]
    n = min(len(f), len(r)); f, r = f[:n], r[:n]; s = 12 * np.log2(f / 100); ok = r > 0.15 * np.quantile(r, .95); m = np.median(s[ok]); return s[ok & (np.abs(s - m) < 11)]
info = {v["voice_id"]: v for v in json.load(open(voices))}
for f in sorted(glob.glob(f"{D}/*_0.f32")):
    vid, pace, _ = f.split("/")[-1].rsplit("_", 2)
    got = [edges(np.fromfile(f"{D}/{vid}_{pace}_{i}.f32", np.float32)) for i in range(len(lines))]
    a = [g[0] for g in got]; s = np.concatenate([pitch(x) for x in a]); x = np.concatenate([np.concatenate([y, np.zeros(SR * 3 // 10, np.float32)]) for y in a])
    text = " ".join(t.text for t in asr.transcribe(librosa.resample(x, orig_sr=SR, target_sr=16000))[0])
    ok = sum(b.size for b in difflib.SequenceMatcher(None, want, w(text), autojunk=False).get_matching_blocks())
    v = info[vid]
    print("VOICE " + json.dumps(dict(id=vid, name=v["name"], pace=float(pace), where=v["locale"], gender=v["gender"], age=v["age"], hz=round(float(100 * 2 ** (np.median(s) / 12))), move=round(float(np.std(s)), 2),
        wpm=round(len(want) / (sum(map(len, a)) / SR) * 60), lufs=round(float(pyloudnorm.Meter(SR).integrated_loudness(x)), 1), peak=round(float(np.abs(x).max()), 2), words=f"{ok}/{len(want)}",
        before=round(float(np.mean([g[1] for g in got])), 2), after=round(float(np.mean([g[2] for g in got])), 2))), flush=True)
