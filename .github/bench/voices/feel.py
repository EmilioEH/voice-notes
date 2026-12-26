"""Reads passage2.txt with many Phonon 31M voices and measures how much the pitch and loudness move.
usage: feel.py passage part parts"""
import base64, difflib, json, re, subprocess, sys, time
import numpy as np, torch, librosa
from huggingface_hub import hf_hub_download
from safetensors.torch import load_file
from transformers import AutoProcessor, GradiumPhononTTSForConditionalGeneration
from faster_whisper import WhisperModel

lines = [l.strip() for l in open(sys.argv[1]) if l.strip()]
part, parts = int(sys.argv[2]), int(sys.argv[3])
torch.set_num_threads(4)
MID = "gradium/phonon-31m-en"
proc = AutoProcessor.from_pretrained(MID); model = GradiumPhononTTSForConditionalGeneration.from_pretrained(MID)
asr = WhisperModel("base.en", device="cpu", compute_type="int8")
catalog = [json.loads(l) for l in open(hf_hub_download("gradium/phonon-voices", "voices.jsonl"))]
catalog = [v for v in catalog if v["language"] == "en" and v["name"] not in ("Azgorath", "The Thing Under the Stairs", "Vyrmathrax the Ancient", "Morwenna of the Deep", "Captain Silas Blackwater", "Grub the Ogre")]
SR = 24000

def say(text, voice, temp, **kw):
    conv = [{"role": "user", "content": [{"type": "audio"}, {"type": "text", "text": text}]}]
    inp = proc.apply_chat_template(conv, tokenize=True, return_dict=True, add_generation_prompt=True, processor_kwargs={"audio_prompt_latents": [voice]})
    with torch.inference_mode():
        out = model.generate(**inp, temperature=temp, **kw); a = proc.decode(out.audio_latents, out.audio_latents_mask)
    a = a[0] if isinstance(a, (list, tuple)) else a
    return np.asarray(a.detach().cpu(), dtype=np.float32).reshape(-1)

def edges(a):
    e = np.sqrt(np.convolve(a**2, np.ones(480) / 480, "same")); loud = np.flatnonzero(e > 0.01)
    return a[max(0, loud[0] - 1200):loud[-1] + 2880] if len(loud) else a

def pitch(a):
    f = librosa.yin(a, fmin=60, fmax=450, sr=SR, frame_length=2048, hop_length=240)
    r = librosa.feature.rms(y=a, frame_length=2048, hop_length=240)[0]; n = min(len(f), len(r)); f, r = f[:n], r[:n]
    s = 12 * np.log2(f / 100); ok = r > 0.15 * np.quantile(r, .95)
    m = np.median(s[ok]); ok &= np.abs(s - m) < 11  # leave out octave slips
    return s[ok], 20 * np.log10(r[ok] + 1e-5)

def measure(parts_):
    P = [pitch(p) for p in parts_]
    s = np.concatenate([p[0] for p in P]); l = np.concatenate([p[1] for p in P])
    return dict(pitch_move=float(np.std(s)), pitch_range=float(np.quantile(s, .95) - np.quantile(s, .05)), between=float(np.std([np.median(p[0]) for p in P])),
                loud_move=float(np.std(l)), hz=float(100 * 2 ** (np.median(s) / 12)))

w = lambda s: re.findall(r"[a-z']+|\d+", s.lower())
want = w(" ".join(lines))
for v in catalog[part::parts]:
    voice = load_file(hf_hub_download("gradium/phonon-voices", v["filename"]))["speaker_wavs"][0].T.float()
    for temp in (0.3, 0.7):
        got = []; t0 = time.perf_counter(); torch.manual_seed(7)
        for l in lines: got.append(edges(say(l, voice, temp)))
        dt = time.perf_counter() - t0
        t0 = time.perf_counter(); say(lines[1], voice, temp, max_new_tokens=6); first = time.perf_counter() - t0
        m = measure(got)
        x = np.concatenate([np.concatenate([g, np.zeros(SR * 3 // 10, np.float32)]) for g in got])
        text = " ".join(s.text for s in asr.transcribe(librosa.resample(x, orig_sr=SR, target_sr=16000))[0])
        ok = sum(b.size for b in difflib.SequenceMatcher(None, want, w(text), autojunk=False).get_matching_blocks())
        name = f"{v['name'].replace(' ', '')}_{temp}"
        print("FEEL " + json.dumps(dict(name=name, gender=v["gender"], where=v["locale"], **{k: round(z, 2) for k, z in m.items()}, secs=round(len(x) / SR, 1), words=f"{ok}/{len(want)}", first=round(first, 3), made=round(dt, 1), peak=round(float(np.abs(x).max()), 2))), flush=True)
        x.tofile("a.f32")
        subprocess.check_call(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", "24000", "-ac", "1", "-i", "a.f32", "-af", "loudnorm=I=-18:TP=-1.5:LRA=11", "-ar", "24000", "-b:a", "96k", "a.mp3"])
        print("==MP3-BEGIN", name); print(base64.encodebytes(open("a.mp3", "rb").read()).decode(), end=""); print("==MP3-END", flush=True)
