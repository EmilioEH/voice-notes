"""
Folder suggestion check: given folders that already hold a few items, which folder does a new item
fit, and how sure can the app be? Uses Wikipedia articles grouped by subject as stand-ins for
recordings, pages and books, and the app's search model (Arctic Embed M, int8, CLS, unit length).

Prints score spreads for right folder / best wrong folder / items that fit no folder, so the app's
cut-offs can be set from numbers, and how often each way of scoring picks the right folder.

Usage: python -I folder_eval.py <embed dir> <cache dir>
"""
import json
import os
import re
import sys
import urllib.parse
import urllib.error
import urllib.request

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

EMB, CACHE = sys.argv[1], sys.argv[2]
os.makedirs(CACHE, exist_ok=True)

# folder name -> (articles already in it, new articles that belong there)
FOLDERS = {
    "Sleep": (["Sleep", "Circadian rhythm", "Insomnia", "Rapid eye movement sleep"], ["Melatonin", "Sleep deprivation"]),
    "Cooking": (["Sourdough", "Maillard reaction", "Braising", "Fermentation in food processing"], ["Sous vide", "Roasting"]),
    "Money": (["Index fund", "Compound interest", "Budget", "Credit score"], ["Exchange-traded fund", "Retirement planning"]),
    "Fitness": (["Strength training", "High-intensity interval training", "Aerobic exercise", "Muscle hypertrophy"], ["Deadlift", "Delayed onset muscle soreness"]),
    "Music production": (["Synthesizer", "Audio mixing (recorded music)", "Equalization (audio)", "MIDI"], ["Dynamic range compression", "Drum machine"]),
    "UX design": (["User experience design", "Usability testing", "Website wireframe", "Design thinking"], ["Persona (user experience)", "Information architecture"]),
    "Garden": (["Compost", "Raised-bed gardening", "Tomato", "Pruning"], ["Mulch", "Companion planting"]),
    # Small folders: one item, and none (name only).
    "Parenting": (["Parenting"], ["Toddler"]),
    "Travel": ([], ["Backpacking (travel)", "Jet lag"]),
}
# New items that fit none of the folders: no suggestion is the right answer.
NOWHERE = ["Roman Empire", "Volcano", "Chess", "Octopus", "Quantum computing", "Basketball", "French Revolution", "Black hole"]

QPREFIX = "Represent this sentence for searching relevant passages: "


def wiki(title):
    path = os.path.join(CACHE, re.sub(r"[^A-Za-z0-9]+", "_", title) + ".txt")
    if os.path.exists(path):
        return open(path, encoding="utf-8").read()
    q = urllib.parse.urlencode({"action": "query", "prop": "extracts", "explaintext": 1, "redirects": 1,
                                "titles": title, "format": "json", "formatversion": 2})
    req = urllib.request.Request("https://en.wikipedia.org/w/api.php?" + q, headers={"User-Agent": "folder-eval/1.0 (bench)"})
    import time
    for attempt in range(8):
        try:
            data = json.load(urllib.request.urlopen(req, timeout=60))
            break
        except urllib.error.HTTPError as e:
            if e.code != 429 or attempt == 7:
                raise
            time.sleep(5 * (attempt + 1))
    time.sleep(1.0)
    text = data["query"]["pages"][0].get("extract", "")
    if len(text) < 500:
        print(f"::warning::short article {title} ({len(text)} chars)")
    open(path, "w", encoding="utf-8").write(text)
    return text


def chunks_of(text, target=130, most=220):
    """Paragraphs packed into passages of about 130 words, like Chunker.reading."""
    out, buf, n, heading = [], [], 0, None
    for para in text.split("\n"):
        t = para.strip()
        if not t:
            continue
        m = re.match(r"^=+\s*(.*?)\s*=+$", t)
        if m:
            if buf:
                out.append(((heading + "\n") if heading else "") + "\n".join(buf)); buf, n = [], 0
            heading = m.group(1)
            if heading in ("See also", "References", "Further reading", "External links", "Notes", "Sources", "Bibliography"):
                break
            continue
        w = len(t.split())
        if n > 0 and n + w > most:
            out.append(((heading + "\n") if heading else "") + "\n".join(buf)); buf, n = [], 0
        buf.append(" ".join(t.split()[:most]))
        n += min(w, most)
        if n >= target:
            out.append(((heading + "\n") if heading else "") + "\n".join(buf)); buf, n = [], 0
    if buf:
        out.append(((heading + "\n") if heading else "") + "\n".join(buf))
    return out


tok = Tokenizer.from_file(f"{EMB}/tokenizer.json")
so = ort.SessionOptions()
so.intra_op_num_threads = 4
sess = ort.InferenceSession(f"{EMB}/model_int8.onnx", so, providers=["CPUExecutionProvider"])
names = [i.name for i in sess.get_inputs()]


def embed(texts, most=512):
    vecs = []
    for i in range(0, len(texts), 16):
        enc = [e.ids if len(e.ids) <= most else e.ids[:most - 1] + e.ids[-1:] for e in tok.encode_batch(texts[i:i + 16])]
        L = max(len(e) for e in enc)
        ids = np.zeros((len(enc), L), np.int64)
        mask = np.zeros((len(enc), L), np.int64)
        for j, e in enumerate(enc):
            ids[j, :len(e)] = e
            mask[j, :len(e)] = 1
        feed = {"input_ids": ids, "attention_mask": mask, "token_type_ids": np.zeros_like(ids)}
        out = sess.run(None, {k: v for k, v in feed.items() if k in names})[0]
        cls = out[:, 0, :] if out.ndim == 3 else out
        vecs.append(cls / np.linalg.norm(cls, axis=1, keepdims=True))
    return np.vstack(vecs)


def item(title, short=False):
    ch = chunks_of(wiki(title))
    if short:
        ch = [" ".join(" ".join(ch).split()[:90])]  # a short voice memo
    return title, ch


def sample(ch, k=8):
    """Up to k passages spread through the item (what the app reads to make a suggestion)."""
    if len(ch) <= k:
        return ch
    step = len(ch) / k
    return [ch[int(i * step)] for i in range(k)]


print("Fetching and embedding...", flush=True)
members = {}  # folder -> list of (title, full vectors)
for f, (have, _) in FOLDERS.items():
    members[f] = []
    for t in have:
        title, ch = item(t)
        members[f].append((title, embed([f"{title}\n{c}" for c in ch])))
name_vec = {f: embed([QPREFIX + f], 128)[0] for f in FOLDERS}

cases = []  # (label, true folder or None, sample vectors)
for f, (_, new) in FOLDERS.items():
    for t in new:
        title, ch = item(t)
        cases.append((t, f, embed([f"{title}\n{c}" for c in sample(ch)])))
        title, ch = item(t, short=True)
        cases.append((t + " (short)", f, embed([f"{title}\n{c}" for c in ch])))
for t in NOWHERE:
    title, ch = item(t)
    cases.append((t, None, embed([f"{title}\n{c}" for c in sample(ch)])))
    title, ch = item(t, short=True)
    cases.append((t + " (short)", None, embed([f"{title}\n{c}" for c in ch])))


def s_member(c, m):
    """How much of the new item finds a close passage in member m: mean over c of best match in m."""
    return float((c @ m.T).max(axis=1).mean())


def scores(c):
    out = {}
    for f in FOLDERS:
        per = sorted((s_member(c, m) for _, m in members[f]), reverse=True)
        allv = np.vstack([m for _, m in members[f]]) if members[f] else None
        cen = None
        if allv is not None:
            mc = allv.mean(0); mc /= np.linalg.norm(mc)
            cc = c.mean(0); cc /= np.linalg.norm(cc)
            cen = float(mc @ cc)
        nm = float(np.sort(c @ name_vec[f])[::-1][:3].mean())
        out[f] = {
            "best": per[0] if per else None,
            "top2": float(np.mean(per[:2])) if per else None,
            "centroid": cen,
            "name": nm,
        }
    return out


rows = [(lab, true, scores(c)) for lab, true, c in cases]


def pick(sc, how):
    vals = {f: how(v) for f, v in sc.items()}
    vals = {f: v for f, v in vals.items() if v is not None}
    order = sorted(vals.items(), key=lambda kv: -kv[1])
    return order[0], (order[1] if len(order) > 1 else (None, -1.0))


METHODS = {
    "best member": lambda v: v["best"],
    "top-2 members": lambda v: v["top2"],
    "centroid": lambda v: v["centroid"],
    "name only": lambda v: v["name"],
    "best member, name for empty": lambda v: v["best"] if v["best"] is not None else (v["name"] + 0.35),
    "app (best member, name + 0.20 for empty)": lambda v: v["best"] if v["best"] is not None else (v["name"] + 0.20),
    "best + 0.5*name": lambda v: (v["best"] if v["best"] is not None else v["name"] + 0.35) + 0.5 * v["name"],
}

print("\n## Per item (best member method, then name score)\n")
for lab, true, sc in rows:
    (f1, s1), (f2, s2) = pick(sc, METHODS["app (best member, name + 0.20 for empty)"])
    tn = f"{sc[true]['name']:.3f}" if true else "-"
    tb = sc[true]["best"] if true else None
    print(f"{lab:45s} true={str(true):17s} pick={f1:17s} {s1:.3f}  2nd={str(f2):17s} {s2:.3f}  true-best={tb if tb is None else round(tb,3)} true-name={tn}")

for mname, how in METHODS.items():
    right, wrong_top, nowhere_top, margins_r, margins_w = [], [], [], [], []
    for lab, true, sc in rows:
        (f1, s1), (f2, s2) = pick(sc, how)
        if true is None:
            nowhere_top.append(s1)
        elif f1 == true:
            right.append(s1); margins_r.append(s1 - s2)
        else:
            wrong_top.append(s1); margins_w.append(s1 - s2)
    n_fit = sum(1 for r in rows if r[1])
    print(f"\n## {mname}: right folder on top {len(right)}/{n_fit}")
    q = lambda a: " ".join(f"{x:.3f}" for x in np.percentile(a, [0, 10, 50, 90, 100])) if a else "-"
    print(f"  top score when right (min p10 p50 p90 max): {q(right)}")
    print(f"  top score when wrong:                        {q(wrong_top)}")
    print(f"  top score, fits nowhere:                     {q(nowhere_top)}")
    print(f"  margin over 2nd when right:                  {q(margins_r)}")
    for th in np.arange(0.50, 0.86, 0.025):
        for mg in (0.0, 0.01, 0.02, 0.03):
            shown_r = sum(1 for lab, true, sc in rows if true and (lambda p: p[0][0] == true and p[0][1] >= th and p[0][1] - p[1][1] >= mg)(pick(sc, how)))
            shown_w = sum(1 for lab, true, sc in rows if true and (lambda p: p[0][0] != true and p[0][1] >= th and p[0][1] - p[1][1] >= mg)(pick(sc, how)))
            shown_n = sum(1 for lab, true, sc in rows if not true and (lambda p: p[0][1] >= th and p[0][1] - p[1][1] >= mg)(pick(sc, how)))
            print(f"    cut {th:.3f} margin {mg:.2f}: right shown {shown_r}/{n_fit}, wrong shown {shown_w}, fits-nowhere shown {shown_n}/{len(rows) - n_fit}")


# ---------------------------------------------------------------- round 2: one folder, empty folders, new folders
q = lambda a: " ".join(f"{x:.3f}" for x in np.percentile(a, [0, 10, 50, 90, 100])) if a else "-"
print("\n\n# Round 2\n")
VAGUE = ["Test", "Misc", "Stuff", "New folder", "Notes", "Other", "Inbox", "Random", "Temp"]
REAL = ["Travel", "Family", "Health", "Work", "Science", "History"]
nv = {n: embed([QPREFIX + n], 128)[0] for n in VAGUE + REAL}


def raw_name(c, n):
    return float(np.sort(c @ nv[n])[::-1][:3].mean())


print("## Raw name score (mean of 3 best passages), every new item")
for n in VAGUE + REAL:
    vals = [raw_name(c, n) for _, _, c in cases]
    print(f"  {n:12s} {q(vals)}")
tr = [raw_name(c, "Travel") for lab, t, c in cases if t == "Travel"]
ot = [raw_name(c, "Travel") for lab, t, c in cases if t != "Travel"]
print(f"  Travel, travel items: {q(tr)}\n  Travel, other items:  {q(ot)}")
# Name relative to the vague baseline: how far a real name beats 'Test'-like names.
base = lambda c: max(raw_name(c, n) for n in VAGUE)
print("  Travel minus best vague, travel items:", q([raw_name(c, "Travel") - base(c) for lab, t, c in cases if t == "Travel"]))
print("  Travel minus best vague, other items: ", q([raw_name(c, "Travel") - base(c) for lab, t, c in cases if t != "Travel"]))

print("\n## Only one folder: score against that folder alone")
right1, wrong1 = [], []
for f in FOLDERS:
    if not members[f]:
        continue
    for lab, t, c in cases:
        s = max(s_member(c, m) for _, m in members[f])
        (right1 if t == f else wrong1).append(s)
print(f"  belongs there:      {q(right1)}")
print(f"  belongs elsewhere:  {q(wrong1)}")
for th in [0.50, 0.53, 0.55, 0.57, 0.60, 0.62, 0.65]:
    print(f"    cut {th:.2f}: right shown {sum(s >= th for s in right1)}/{len(right1)}, wrong shown {sum(s >= th for s in wrong1)}/{len(wrong1)}")

print("\n## New folders: how alike two items on Home are (both ways, 8 passages each)")
pool = []  # (label, subject or None, sample vectors)
for f, (have, _) in FOLDERS.items():
    for title, m in members[f]:
        idx = np.linspace(0, len(m) - 1, num=min(8, len(m))).astype(int)
        pool.append((title, f, m[idx]))
for lab, t, c in cases:
    pool.append((lab, t if t else "nowhere:" + lab.replace(" (short)", ""), c))


def pair(a, b):
    return (s_member(a, b) + s_member(b, a)) / 2


same, diff = [], []
for i in range(len(pool)):
    for j in range(i + 1, len(pool)):
        a, b = pool[i], pool[j]
        if a[0].replace(" (short)", "") == b[0].replace(" (short)", ""):
            continue  # the same article twice
        (same if a[1] == b[1] else diff).append(pair(a[2], b[2]))
print(f"  same subject:      {q(same)}  ({len(same)} pairs)")
print(f"  different subject: {q(diff)}  ({len(diff)} pairs)")
for th in [0.50, 0.52, 0.54, 0.56, 0.58, 0.60, 0.62]:
    print(f"    cut {th:.2f}: same-subject pairs above {sum(s >= th for s in same)}/{len(same)}, different above {sum(s >= th for s in diff)}/{len(diff)}")
