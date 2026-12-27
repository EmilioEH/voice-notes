"""How well voices from other languages read English: which words a listener model hears, whether it takes the speech for
English at all, and one sample per language. usage: world.py outdir passage voices.json"""
import base64, collections, difflib, glob, json, os, re, subprocess, sys
import numpy as np, librosa, pyloudnorm
from faster_whisper import WhisperModel
SR = 24000; D, passage, voices = sys.argv[1:4]
lines = [l.strip() for l in open(passage) if l.strip()]
words = lambda s: re.findall(r"[a-z']+", s.lower()); want = words(" ".join(lines))
asr = WhisperModel("small.en", device="cpu", compute_type="int8"); ear = WhisperModel("base", device="cpu", compute_type="int8")
def edges(a):
    e = np.sqrt(np.convolve(a**2, np.ones(480) / 480, "same")); loud = np.flatnonzero(e > 0.004); return a[loud[0]:loud[-1]]
def pitch(a):
    f = librosa.yin(a, fmin=50, fmax=450, sr=SR, frame_length=2048, hop_length=240); r = librosa.feature.rms(y=a, frame_length=2048, hop_length=240)[0]
    n = min(len(f), len(r)); f, r = f[:n], r[:n]; s = 12 * np.log2(f / 100); ok = r > 0.15 * np.quantile(r, .95); m = np.median(s[ok]); return s[ok & (np.abs(s - m) < 11)]
info = {v["voice_id"]: v for v in json.load(open(voices))}; best = collections.defaultdict(list)
for f in sorted(glob.glob(f"{D}/*_0_0.f32")):
    vid = os.path.basename(f)[:-len("_0_0.f32")]; v = info[vid]
    a = [edges(np.fromfile(f"{D}/{vid}_0_{i}.f32", np.float32)) for i in range(len(lines))]
    x = np.concatenate([np.concatenate([y, np.zeros(SR * 3 // 10, np.float32)]) for y in a]); y = librosa.resample(x, orig_sr=SR, target_sr=16000)
    text = " ".join(t.text for t in asr.transcribe(y)[0]); s = np.concatenate([pitch(q) for q in a])
    ok = sum(b.size for b in difflib.SequenceMatcher(None, want, words(text), autojunk=False).get_matching_blocks())
    en = dict(ear.detect_language(y)[2]).get("en", 0); lufs = float(pyloudnorm.Meter(SR).integrated_loudness(x))
    r = dict(id=vid, name=v["name"], language=v["language"], where=v["locale"], gender=v["gender"], age=v["age"], words=f"{ok}/{len(want)}", english=round(float(en), 2),
        hz=round(float(100 * 2 ** (np.median(s) / 12))), move=round(float(np.std(s)), 2), wpm=round(len(want) / (sum(map(len, a)) / SR) * 60), lufs=round(lufs, 1), peak=round(float(np.abs(x).max()), 2))
    print("WORLD " + json.dumps(r, ensure_ascii=False), flush=True); best[v["language"]].append((ok, en, vid, x * 10 ** ((-18 - lufs) / 20)))
for lang, got in sorted(best.items()):
    ok, en, vid, x = sorted(got, key=lambda g: (-g[0], -g[1]))[len(got) // 2] if len(got) > 2 else got[0]  # the middle one: what a listener would usually get
    np.clip(x, -1, 1).astype(np.float32).tofile("s.f32")
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-f", "f32le", "-ar", str(SR), "-ac", "1", "-i", "s.f32", "-b:a", "64k", "s.mp3"], check=True)
    print(f"SAMPLE {lang}\t{info[vid]['name']}\t{ok}/{len(want)}\t" + base64.b64encode(open("s.mp3", "rb").read()).decode(), flush=True)
