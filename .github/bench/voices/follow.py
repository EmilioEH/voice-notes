"""One Phonon voice whose pace, loudness and pauses follow the mood of each line. usage: follow.py passage Voice [Voice ...]"""
import base64, difflib, json, subprocess, sys, time
sys.argv, args = [sys.argv[0], sys.argv[1], "0", "1000"], sys.argv[2:]  # feel.py's helpers, with none of its voices
src = open(__file__.replace("follow.py", "feel.py")).read().split("for v in catalog[part::parts]:")[0]
exec(src)

def pace(x):
    for m in model.modules():
        c = getattr(m, "config", None)
        if c is not None and hasattr(c, "duration_delta"): c.duration_delta = float(x)

# mood of each line of passage2.txt: length against the plain reading, loudness in dB, temperature, pause after in seconds
MOODS = [(1.10, 0, .5, .8), (1.0, 0, .5, .7), (1.05, 0, .7, .7), (1.22, -3, .3, 1.1), (.93, 1, .8, .7), (.86, 3, .9, .5), (1.12, -2, .7, 1.2), (1.28, -5, .3, .5)]
assert len(MOODS) == len(lines)
STEPS = [-.4, -.25, -.15, -.07, 0, .1, .2, .3, .5]  # past these the voice drops words or drags

def right(a, l):
    t = " ".join(s.text for s in asr.transcribe(librosa.resample(a, orig_sr=SR, target_sr=16000))[0]); a_, b_ = w(l), w(t)
    return sum(b.size for b in difflib.SequenceMatcher(None, a_, b_, autojunk=False).get_matching_blocks()) / len(a_)

for name in args:
    v = next(v for v in catalog if v["name"] == name)
    voice = load_file(hf_hub_download("gradium/phonon-voices", v["filename"]))["speaker_wavs"][0].T.float()
    out = []; plain = []; used = []
    for l, (length, db, temp, pause) in zip(lines, MOODS):
        takes = {}
        for d in STEPS:
            pace(d); torch.manual_seed(7); takes[d] = edges(say(l, voice, temp))
        base = len(takes[0]); print("PACE", name, l[:24], {d: round(len(a) / base, 2) for d, a in takes.items()}, flush=True)
        for d in sorted(takes, key=lambda d: abs(len(takes[d]) / base - length)):
            if right(takes[d], l) >= right(takes[0], l): break
        a = takes[d]; used.append((d, round(len(a) / base, 2)))
        rms = np.sqrt(np.mean(a**2)); a = a * (0.08 / rms) * 10 ** (db / 20)
        plain.append(a); out += [a, np.zeros(int(SR * pause), np.float32)]
    x = np.concatenate(out); x = x / max(1, np.abs(x).max() / .97); m = measure(plain)
    text = " ".join(s.text for s in asr.transcribe(librosa.resample(x, orig_sr=SR, target_sr=16000))[0])
    ok = sum(b.size for b in difflib.SequenceMatcher(None, want, w(text), autojunk=False).get_matching_blocks())
    print("FEEL " + json.dumps(dict(name=name + "_follow", used=used, **{k: round(z, 2) for k, z in m.items()}, secs=round(len(x) / SR, 1), words=f"{ok}/{len(want)}")), flush=True)
    x.astype(np.float32).tofile("a.f32")
    # one gain for the whole piece, so quiet lines stay quiet
    subprocess.check_call(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", "24000", "-ac", "1", "-i", "a.f32", "-af", "volume=3dB,alimiter=limit=0.85:level=false", "-ar", "24000", "-b:a", "96k", "a.mp3"])
    print("==MP3-BEGIN", name + "_follow"); print(base64.encodebytes(open("a.mp3", "rb").read()).decode(), end=""); print("==MP3-END", flush=True)
