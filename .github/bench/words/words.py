"""Which words Phonon says wrong, and whether spelling them by sound fixes it. A model that writes down the sounds it hears
(not words, so it can't guess from the meaning) listens to each sentence. usage: words.py make|listen items.txt dir"""
import sys, re, json
mode, items, D = sys.argv[1:4]
I = []
for l in open(items):
    l = l.rstrip("\n")
    if not l or l[0] == "#": continue
    s, right, other = l.split("|"); word = re.search(r"\{(.+?)\}", s).group(1); I.append((s.replace("{" + word + "}", "{}"), word, right, other))
if mode == "make":
    for s, word, right, _ in I: print(s.format(word)); print(s.format(right))
    sys.exit()
import glob, numpy as np, librosa, torch
from transformers import Wav2Vec2Processor, Wav2Vec2ForCTC
from phonemizer.backend import EspeakBackend
from phonemizer.separator import Separator
name = "facebook/wav2vec2-lv-60-espeak-cv-ft"; P = Wav2Vec2Processor.from_pretrained(name); M = Wav2Vec2ForCTC.from_pretrained(name).eval()
E = EspeakBackend("en-us", with_stress=False, language_switch="remove-flags"); sep = Separator(phone=" ", word="", syllable="")
same = {"ɾ": "t", "ᵻ": "ɪ", "ɐ": "ə", "ʌ": "ə", "ɚ": "ɜː", "ɔː": "ɑː", "ɔ": "ɑː", "ɑ": "ɑː", "i": "iː", "u": "uː", "oːɹ": "ɔːɹ", "əl": "l", "ɹ": "ɹ", "n̩": "n"}
phones = lambda t: [same.get(p, p) for p in E.phonemize([t], separator=sep, strip=True)[0].split()] if t.strip(" .") else []
def heard(f):
    y = librosa.resample(np.fromfile(f, np.float32), orig_sr=24000, target_sr=16000)
    with torch.no_grad(): ids = M(P(y, sampling_rate=16000, return_tensors="pt").input_values).logits.argmax(-1)
    return [same.get(p, p) for p in P.batch_decode(ids)[0].split()]
def near(a, b): return 0 if a == b else .5 if a[0] == b[0] or {a, b} <= {"ə", "ɪ", "ɛ", "æ"} or {a, b} <= {"ə", "ɜː"} or {a, b} <= {"ɑː", "oʊ", "ə"} else 1
def score(pre, w, post, H):
    """How far the sounds heard at the word are from [w]: 0 is spot on, 1 is another word. Also those sounds."""
    R = pre + w + post; n, m = len(R), len(H); d = np.zeros((n + 1, m + 1)); d[:, 0] = range(n + 1); d[0] = range(m + 1)
    for i in range(1, n + 1):
        for j in range(1, m + 1): d[i, j] = min(d[i-1, j-1] + near(R[i-1], H[j-1]), d[i-1, j] + 1, d[i, j-1] + 1)
    i, j, c, got = n, m, 0, []
    while i or j:
        inside = len(pre) < i <= len(pre) + len(w)
        if i and j and d[i, j] == d[i-1, j-1] + near(R[i-1], H[j-1]):
            if inside: c += near(R[i-1], H[j-1]); got.append(H[j-1])
            i, j = i - 1, j - 1
        elif i and d[i, j] == d[i-1, j] + 1: c += inside; i -= 1
        else:
            if len(pre) < i < len(pre) + len(w): c += 1; got.append(H[j-1])
            j -= 1
    return round(c / max(1, len(w)), 2), " ".join(got[::-1])
vid = sorted({f.split("/")[-1].split("_0_")[0] for f in glob.glob(D + "/*_0_0.f32")})
for v in vid:
    for k, (s, word, right, other) in enumerate(I):
        a, b = s.split("{}"); pre, post = phones(a), phones(b); r = phones(right); o = phones(other) if other else None
        out = {}
        for n, how in enumerate(("asis", "bysound")):
            H = heard(f"{D}/{v}_0_{2 * k + n}.f32"); x, got = score(pre, r, post, H); out[how] = [x, score(pre, o, post, H)[0] if o else None, got]
        print("WORD " + json.dumps(dict(voice=v, word=word, right=right, want=" ".join(r), **out), ensure_ascii=False), flush=True)
