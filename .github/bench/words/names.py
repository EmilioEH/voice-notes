"""Finds the common English words Phonon says wrong, and a spelling by sound that it says right, by having it say each of
the most used words in a sentence and comparing the sounds heard with the CMU pronouncing dictionary.
usage: lexicon.py part parts count"""
import sys, re, json, os, subprocess, shutil, collections, numpy as np, torch, librosa, cmudict, wordfreq
from transformers import Wav2Vec2Processor, Wav2Vec2ForCTC
part, parts, count = map(int, sys.argv[1:4])
TEDDY, MAEVE = [l.split("\t")[0] for l in open("voices.txt")]  # an American voice first: the dictionary is American
rows = {l.split("\t")[0]: l for l in open("voices.txt")}
CMU = cmudict.dict()
IPA = dict(AA="ɑː", AE="æ", AH="ə", AO="ɑː", AW="aʊ", AY="aɪ", B="b", CH="tʃ", D="d", DH="ð", EH="ɛ", ER="ɜː", EY="eɪ", F="f", G="ɡ", HH="h", IH="ɪ", IY="iː", JH="dʒ", K="k", L="l", M="m", N="n", NG="ŋ", OW="oʊ", OY="ɔɪ", P="p", R="ɹ", S="s", SH="ʃ", T="t", TH="θ", UH="ʊ", UW="uː", V="v", W="w", Y="j", Z="z", ZH="ʒ")
SPLIT = {"ɑːɹ": ["ɑː", "ɹ"], "ɔːɹ": ["ɑː", "ɹ"], "oːɹ": ["ɑː", "ɹ"], "ɛɹ": ["ɛ", "ɹ"], "ɪɹ": ["ɪ", "ɹ"], "ʊɹ": ["ʊ", "ɹ"], "əl": ["ə", "l"], "n̩": ["ə", "n"], "aɪɚ": ["aɪ", "ɜː"], "aɪə": ["aɪ", "ə"], "iə": ["iː", "ə"], "ɾ": ["t"], "ᵻ": ["ɪ"], "ɐ": ["ə"], "ʌ": ["ə"], "ɚ": ["ɜː"], "ɔː": ["ɑː"], "ɔ": ["ɑː"], "ɑ": ["ɑː"], "i": ["iː"], "u": ["uː"], "r": ["ɹ"], "o": ["oʊ"], "e": ["eɪ"], "ʔ": ["t"], "dʒ": ["dʒ"], "x": ["k"], "yː": ["uː"]}
def flat(ps): return [q for p in ps for q in SPLIT.get(p, [p])]
name = "facebook/wav2vec2-lv-60-espeak-cv-ft"; P = Wav2Vec2Processor.from_pretrained(name); M = Wav2Vec2ForCTC.from_pretrained(name).eval()
def hear(files, B=24):
    out = []
    for i in range(0, len(files), B):
        ys = [librosa.resample(np.fromfile(f, np.float32), orig_sr=24000, target_sr=16000) for f in files[i:i+B]]
        x = P(ys, sampling_rate=16000, return_tensors="pt", padding=True)
        with torch.no_grad(): ids = M(x.input_values, attention_mask=x.get("attention_mask")).logits.argmax(-1)
        out += [flat(t.split()) for t in P.batch_decode(ids)]
    return out
SOFT = [{"ə", "ɪ", "ɛ"}, {"ə", "ɜː"}, {"ə", "ʊ"}, {"ɪ", "iː"}, {"ʊ", "uː"}, {"ɑː", "ə"}, {"ɑː", "oʊ"}, {"æ", "ɛ"}, {"s", "z"}, {"t", "d"}, {"ɹ", "ɜː"}, {"æ", "ɑː"}, {"ʊ", "ə"}]
def near(a, b): return 0 if a == b else .4 if any(a in s and b in s for s in SOFT) else 1
def score(pre, w, post, H):
    R = pre + w + post; n, m = len(R), len(H); d = np.zeros((n + 1, m + 1)); d[:, 0] = range(n + 1); d[0] = range(m + 1)
    for i in range(1, n + 1):
        for j in range(1, m + 1): d[i, j] = min(d[i-1, j-1] + near(R[i-1], H[j-1]), d[i-1, j] + 1, d[i, j-1] + 1)
    i, j, c, got = n, m, 0, []
    while i or j:
        inside = len(pre) < i <= len(pre) + len(w)
        if i and j and abs(d[i, j] - d[i-1, j-1] - near(R[i-1], H[j-1])) < 1e-9:
            if inside: c += near(R[i-1], H[j-1]); got.append(H[j-1])
            i, j = i - 1, j - 1
        elif i and abs(d[i, j] - d[i-1, j] - 1) < 1e-9: c += .5 if inside and R[i-1] == "ɹ" else inside; i -= 1  # a British voice drops its r
        else:
            if len(pre) < i < len(pre) + len(w): c += 1; got.append(H[j-1])
            j -= 1
    return c / max(1, len(w)), " ".join(got[::-1])
FRAMES = [("They wrote {} on the wall.", "ð eɪ ɹ oʊ t".split(), "ɑː n ð ə w ɑː l".split()), ("We heard about {} last week.", "w iː h ɜː d ə b aʊ t".split(), "l æ s t w iː k".split())]
def test(texts, wants, voice, frame):
    """How wrong each text comes out against its wanted pronunciations (0 is right), and what was heard."""
    if not texts: return []
    s, pre, post = FRAMES[frame]; shutil.rmtree("tmp", ignore_errors=True); os.mkdir("tmp"); open("one.txt", "w").write(rows[voice]); open("l.txt", "w").write("".join(s.format(t) + "\n" for t in texts))
    subprocess.run(["./say", "model", "one.txt", "l.txt", "tmp", "0"], check=True, stdout=subprocess.DEVNULL, env={**os.environ, "RAYON_NUM_THREADS": "4"})
    H = hear([f"tmp/{voice}_0_{i}.f32" for i in range(len(texts))])
    return [min((score(pre, w, post, h) for w in ws), key=lambda x: x[0]) for ws, h in zip(wants, H)]
ipa = lambda p: [IPA[re.sub(r"\d", "", x)] for x in p]
LIST = sys.argv[4] if len(sys.argv) > 4 else None  # names and second sounds, with their own sounds, in place of the common words
if LIST:
    for l in open(LIST):
        if l[0] != "#" and l.strip(): w, *p = l.split(); CMU[w.replace("_", " ")] = [p]
top = [w for w in wordfreq.top_n_list("en", 60000) if re.fullmatch(r"[a-z]{3,}", w) and w in CMU][:count]
words = [l.split()[0].replace("_", " ") for l in open(LIST) if l[0] != "#" and l.strip()][part::parts] if LIST else top[part::parts]; W = {w: [ipa(p) for p in CMU[w]] for w in words}
say_ = lambda w: w.lstrip("=")
r1 = test([say_(w) for w in words], [W[w] for w in words], TEDDY, 0); bad = [w for w, r in zip(words, r1) if r[0] >= (.2 if LIST else .3) or w[0] == "="]
print("STAGE1", len(words), "said;", len(bad), "doubtful", flush=True)
heard = {w: r[1] for w, r in zip(words, r1)}
for v, f in ((TEDDY, 1), (MAEVE, 0)):
    if LIST: break
    r = test(bad, [W[w] for w in bad], v, f); bad = [w for w, x in zip(bad, r) if x[0] >= .3]; print("STAGE", v, f, len(bad), flush=True)
# spellings to try: a commoner word that sounds the same, then letters for each sound
homs = collections.defaultdict(list)
for w in top:
    for p in CMU[w]: homs[tuple(re.sub(r"\d", "", x) for x in p)].append(w)
V1 = dict(AA="ah", AE="a", AH="uh", AO="aw", AW="ow", AY="y", B="b", CH="ch", D="d", DH="th", EH="e", ER="er", EY="ay", F="f", G="g", HH="h", IH="i", IY="ee", JH="j", K="k", L="l", M="m", N="n", NG="ng", OW="oh", OY="oy", P="p", R="r", S="s", SH="sh", T="t", TH="th", UH="oo", UW="oo", V="v", W="w", Y="y", Z="z", ZH="zh")
V2 = {**V1, "AY": "igh", "OW": "oa", "AH": "a", "IH": "ih", "EH": "eh", "AA": "o", "K": "k", "S": "ss", "AO": "or", "IY": "ea"}
V3 = {**V1, "AY": "eye", "AH": "u", "OW": "o", "UW": "ew", "EY": "ai", "AA": "a", "IY": "y"}
def syl(p):
    v = [i for i, x in enumerate(p) if x[-1].isdigit()]; cuts = [0]
    for a, b in zip(v, v[1:]): cuts.append(b if b - a == 1 else b - 1)
    return [p[i:j] for i, j in zip(cuts, cuts[1:] + [len(p)])]
def spell(p):
    out = [h for h in homs[tuple(re.sub(r"\d", "", x) for x in p)]][:3]; s = syl(p)
    for T in (V1, V2, V3):
        t = ["".join(T[re.sub(r"\d", "", x)] for x in q) for q in s]; out += ["".join(t), "-".join(t)]
    if LIST:
        V4 = {**V1, "AW": "au", "AY": "ie", "IH": "i", "AH": "uh", "AO": "o", "UH": "u", "ER": "ur", "AE": "aa", "AA": "aa"}; V5 = {**V1, "AW": "ao", "AY": "ye", "IH": "ih", "AH": "eh", "ER": "ir", "AE": "ah", "UW": "u", "S": "ss", "F": "ff"}; V6 = {**V1, "AW": "owh", "AY": "aigh", "IH": "e", "AH": "o", "AO": "augh", "IY": "ie", "EY": "ei", "OW": "oe"}
        for T in (V4, V5, V6):
            t = ["".join(T[re.sub(r"\d", "", x)] for x in q) for q in s]; out += ["".join(t), "-".join(t)]
        t = ["".join(V1[re.sub(r"\d", "", x)] for x in q) for q in s]; out += ["-".join(x.upper() if any(y[-1] == "1" for y in q) else x for x, q in zip(t, s)), "".join(t) + "e"]
    return list(dict.fromkeys(out))
todo = [(w, c, [ipa(p)]) for w in bad for p in CMU[w][:1] for c in spell(p) if c != w]
a = test([c for _, c, _ in todo], [w for *_, w in todo], TEDDY, 0); keep = [(w, c, x, r[0]) for (w, c, x), r in zip(todo, a) if r[0] <= (.25 if LIST else .15)]
b = test([c for _, c, *_ in keep], [x for _, _, x, _ in keep], MAEVE, 0); best = {}
for (w, c, x, s), r in zip(keep, b):
    if r[0] <= (.35 if LIST else .25) and s + r[0] < best.get(w, (9,))[0]: best[w] = (s + r[0], c, r[1])
for w in bad: print("LEX " + json.dumps(dict(word=w, want=" ".join(W[w][0]), heard=heard[w], wrong=round(dict(zip(words, (x[0] for x in r1)))[w], 2), left=round(best[w][0], 2) if w in best else None, fix=best[w][1] if w in best else None, now=best[w][2] if w in best else None), ensure_ascii=False), flush=True)
if LIST: print("RIGHT", " ".join(w for w in words if w not in bad))
