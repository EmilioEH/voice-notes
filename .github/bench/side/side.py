"""Phonon's British women beside Kokoro's: the same passage, the same trimming, pauses and loudness, and each model's own defaults.
Kokoro's lines were already made on this machine, as k_<voice>_<line>.f32 and d_<voice>_<line>.f32.  usage: side.py dir"""
import base64, difflib, glob, json, re, subprocess, sys, time
import numpy as np, torch, librosa
from huggingface_hub import hf_hub_download
from safetensors.torch import load_file
from transformers import AutoModelForCTC, AutoProcessor, GradiumPhononTTSForConditionalGeneration
from faster_whisper import WhisperModel
SR = 24000; D = sys.argv[1]
read = lambda f: [l.strip() for l in open(f"{D}/{f}") if l.strip()]
lines, donut = read("passage.txt"), read("donut.txt")
torch.set_num_threads(4)
MID = "gradium/phonon-31m-en"
proc = AutoProcessor.from_pretrained(MID); model = GradiumPhononTTSForConditionalGeneration.from_pretrained(MID)
catalog = [json.loads(l) for l in open(hf_hub_download("gradium/phonon-voices", "voices.jsonl"))]
print("PLACES", sorted({v["locale"] for v in catalog if v["language"] == "en"}))
for v in catalog:
    if v["language"] == "en" and (v["locale"] not in ("en-us", "en-gb") or v["name"] in ("Bryony", "Tilly", "Lottie")): print("VOICE", json.dumps(v, ensure_ascii=False))
    elif re.search("austral", json.dumps(v), re.I): print("AUSTRALIAN?", json.dumps(v))
women = [v for v in catalog if v["locale"] == "en-gb" and v["gender"] == "female"]

def say(text, voice):
    conv = [{"role": "user", "content": [{"type": "audio"}, {"type": "text", "text": text}]}]
    inp = proc.apply_chat_template(conv, tokenize=True, return_dict=True, add_generation_prompt=True, processor_kwargs={"audio_prompt_latents": [voice]})
    with torch.inference_mode(): out = model.generate(**inp, temperature=0.3); a = proc.decode(out.audio_latents, out.audio_latents_mask)
    a = a[0] if isinstance(a, (list, tuple)) else a
    return np.asarray(a.detach().cpu(), dtype=np.float32).reshape(-1)

def edges(a):
    e = np.sqrt(np.convolve(a**2, np.ones(480) / 480, "same")); loud = np.flatnonzero(e > 0.01)
    return a[max(0, loud[0] - 1200):loud[-1] + 2880] if len(loud) else a

def pitch(a):
    f = librosa.yin(a, fmin=60, fmax=450, sr=SR, frame_length=2048, hop_length=240); r = librosa.feature.rms(y=a, frame_length=2048, hop_length=240)[0]
    n = min(len(f), len(r)); f, r = f[:n], r[:n]; s = 12 * np.log2(f / 100); ok = r > 0.15 * np.quantile(r, .95); m = np.median(s[ok]); return s[ok & (np.abs(s - m) < 11)]

def mp3(name, x):
    x.astype(np.float32).tofile("a.f32"); ff = ["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", "24000", "-ac", "1", "-i", "a.f32", "-af"]
    subprocess.check_call(ff + ["loudnorm=I=-18:TP=-1.5:LRA=11", "-ar", "24000", "-b:a", "96k", "a.mp3"])
    print("==MP3-BEGIN", name); print(base64.encodebytes(open("a.mp3", "rb").read()).decode(), end=""); print("==MP3-END", flush=True)

gap = lambda ms: np.zeros(SR * ms // 1000, np.float32)
def join(parts, ms=300): return np.concatenate([z for p in parts for z in (p, gap(ms))][:-1])
asr = WhisperModel("small.en", device="cpu", compute_type="int8")
w = lambda s: re.findall(r"[a-z']+|\d+", s.lower()); want = w(" ".join(lines))

# writes down the sounds it hears, letter by letter, so a wrong "Donut" shows
PH = "facebook/wav2vec2-lv-60-espeak-cv-ft"
ph = AutoModelForCTC.from_pretrained(PH); vocab = {i: t for t, i in json.load(open(hf_hub_download(PH, "vocab.json"))).items()}
def heard(a):
    x = librosa.resample(a, orig_sr=SR, target_sr=16000); x = (x - x.mean()) / (x.std() + 1e-6)
    with torch.inference_mode(): ids = ph(torch.tensor(x[None])).logits[0].argmax(-1).tolist()
    return " ".join(vocab[i] for k, i in enumerate(ids) if (k == 0 or ids[k - 1] != i) and not vocab[i].startswith("<"))

def report(kind, name, got, speech, made):
    x = join(got); s = np.concatenate([pitch(p) for p in got]); talk = sum(map(len, got)) / SR
    text = " ".join(t.text for t in asr.transcribe(librosa.resample(x, orig_sr=SR, target_sr=16000))[0])
    ok = sum(b.size for b in difflib.SequenceMatcher(None, want, w(text), autojunk=False).get_matching_blocks())
    print("SIDE " + json.dumps(dict(model=kind, name=name, hz=round(float(100 * 2 ** (np.median(s) / 12))), pitch_move=round(float(np.std(s)), 2), wpm=round(len(want) / talk * 60), secs=round(len(x) / SR, 1), words=f"{ok}/{len(want)}", speech=round(speech, 1), made=round(made, 1), faster=round(speech / made, 2))))
    print("HEARD", name, text); mp3(f"{kind}_{name}", x)

f32 = lambda f: np.fromfile(f, np.float32)
for l in open("kokoro.log"):
    if l.startswith("MADE k "):
        _, _, name, speech, made = l.split(); report("Kokoro", name, [edges(f32(f"k_{name}_{i}.f32")) for i in range(len(lines))], float(speech), float(made))
        d = [edges(f32(f"d_{name}_{i}.f32")) for i in range(6)]
        for i, a in enumerate(d): print("DONUT Kokoro", name, donut[i], "=", heard(a))
        mp3(f"Donut_Kokoro_{name}", join([join(d[0:2]), join(d[2:4]), join(d[4:6])], 1000))
for v in women:
    voice = load_file(hf_hub_download("gradium/phonon-voices", v["filename"]))["speaker_wavs"][0].T.float(); torch.manual_seed(7)
    say("Hello there.", voice); t = time.perf_counter(); raw = [say(l, voice) for l in lines]; made = time.perf_counter() - t
    report("Phonon", v["name"], [edges(a) for a in raw], sum(map(len, raw)) / SR, made)
    d = [edges(say(l, voice)) for l in donut[:4]]
    for i, a in enumerate(d): print("DONUT Phonon", v["name"], donut[i], "=", heard(a))
    mp3(f"Donut_Phonon_{v['name']}", join([join(d[0:2]), join(d[2:4])], 1000))
