"""
Ask check on free books: does the passage that holds the answer reach the model, and does the model
answer from it? Mirrors the app's pieces (Chunker.reading, VectorSearch, AskPrompt.keywordBlocks,
AskPrompt.build) closely enough to compare ways of finding passages.

Usage: python -I ask_eval.py <books dir> <embed dir> [llama server url]
"""
import json
import math
import re
import sys
import time
import urllib.request

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

BOOKS, EMB = sys.argv[1], sys.argv[2]
LLM = sys.argv[3] if len(sys.argv) > 3 else None

# (book file, question, regex that the answer's passage holds)
CASES = [
    ("alice", "What made Alice shrink?", r"drink me|fan"),
    ("alice", "What caused Alice to grow so tall?", r"eat me|cake"),
    ("alice", "Why did Alice go down the rabbit hole?", r"waistcoat-pocket|watch"),
    ("alice", "How did Alice get out of the White Rabbit's house?", r"pebbles"),
    ("oz", "What caused Dorothy's house to land in Oz?", r"cyclone"),
    ("oz", "What killed the Wicked Witch of the West?", r"bucket"),
    ("oz", "What killed the Wicked Witch of the East?", r"house fell|fell on|killed the wicked witch of the east"),
    ("oz", "Why did the Tin Woodman get stuck?", r"rust"),
    ("oz", "How did Dorothy get back home?", r"heels"),
    ("peter", "What lets the children fly?", r"fairy dust|lovely wonderful thoughts"),
    ("peter", "How did Hook lose his hand?", r"crocodile"),
    ("garden", "Why was Mary sent to England?", r"cholera"),
    ("garden", "Why was the garden locked up?", r"branch"),
]

SYSTEM = (
    "You answer questions for someone who is listening to something on their phone: "
    "an article, a study, a book or a recording. Answer only from the numbered passages you are given. "
    "Reply in two to four short sentences of plain English, "
    "with the answer itself first. No lists, no headings, no Markdown. "
    "End every sentence with the number of the passage it came from in square brackets, like [2]. "
    "If the passages don't answer the question, say in one short sentence that this doesn't seem to cover it. "
    "Never make up facts, names or numbers."
)

STOP = set("""the and for with that this what when where who why how did does was were are you your his her they them
she him our about from into have has had say said says would could should will can get got there their which any all
not but out its it's i'm my me""".split())
WORD = re.compile(r"[a-z0-9']+")


def terms(q):
    out = []
    for w in WORD.findall(q.lower()):
        if len(w) >= 3 and w not in STOP and w not in out:
            out.append(w)
    return out


# ------------------------------------------------------------------ books into paragraphs

def blocks_of(path):
    raw = open(path, encoding="utf-8-sig").read()
    s = re.search(r"\*\*\* ?START OF.*?\*\*\*", raw)
    e = re.search(r"\*\*\* ?END OF", raw)
    raw = raw[s.end() if s else 0:e.start() if e else len(raw)]
    out = []  # (text, heading)
    seen_first = False
    for para in re.split(r"\n\s*\n", raw):
        t = re.sub(r"\s+", " ", para).strip()
        if not t:
            continue
        head = bool(re.match(r"^(CHAPTER|Chapter) [IVXLC0-9]+\b", t)) and len(t) < 90
        if head:
            seen_first = True
        if not seen_first:
            continue  # contents and title page
        out.append((t, head))
    return out


def chunks_of(blocks, target=130, most=220):
    out = []  # (text, first block)
    heading, buf, n, first = None, [], 0, -1

    def flush():
        nonlocal buf, n, first
        if buf:
            out.append(((heading + "\n" if heading else "") + "\n".join(buf), first))
        buf, n, first = [], 0, -1

    for i, (t, head) in enumerate(blocks):
        if head:
            flush()
            heading = t
            continue
        parts = [t]
        if len(t.split()) > most:
            parts, cur = [], []
            for s in re.split(r"(?<=[.!?])\s+", t):
                if cur and len(" ".join(cur + [s]).split()) > target:
                    parts.append(" ".join(cur)); cur = []
                cur.append(s)
            if cur:
                parts.append(" ".join(cur))
        for p in parts:
            w = len(p.split())
            if n > 0 and n + w > most:
                flush()
            if first < 0:
                first = i
            buf.append(p)
            n += w
            if n >= target:
                flush()
    flush()
    return out


# ------------------------------------------------------------------ the search model

tok = Tokenizer.from_file(f"{EMB}/tokenizer.json")
so = ort.SessionOptions()
so.intra_op_num_threads = 4
sess = ort.InferenceSession(f"{EMB}/model_int8.onnx", so, providers=["CPUExecutionProvider"])
names = [i.name for i in sess.get_inputs()]


def embed(texts, most):
    vecs = []
    for i in range(0, len(texts), 16):
        enc = [e.ids if len(e.ids) <= most else e.ids[:most - 1] + e.ids[-1:] for e in tok.encode_batch(texts[i:i + 16])]
        L = max(len(e) for e in enc)
        ids = np.zeros((len(enc), L), np.int64)
        mask = np.zeros((len(enc), L), np.int64)
        for j, e in enumerate(enc):
            ids[j, :len(e)] = e
            mask[j, :len(e)] = 1
        feed = {"input_ids": ids, "attention_mask": mask}
        if "token_type_ids" in names:
            feed["token_type_ids"] = np.zeros_like(ids)
        out = sess.run(None, {k: v for k, v in feed.items() if k in names})[0]
        cls = out[:, 0, :] if out.ndim == 3 else out
        vecs.append(cls / np.linalg.norm(cls, axis=1, keepdims=True))
    return np.vstack(vecs)


QPREFIX = "Represent this sentence for searching relevant passages: "

# ------------------------------------------------------------------ ways of finding passages


def vector_rank(chunks, vecs, q):
    qv = embed([QPREFIX + q], 128)[0]
    words = [re.compile(r"\b" + re.escape(w)) for w in terms(q)]
    scores = []
    for i, (t, _) in enumerate(chunks):
        low = t.lower()
        boost = 0.06 * sum(1 for r in words if r.search(low)) / len(words) if words else 0.0
        scores.append(float(vecs[i] @ qv) + boost)
    order = sorted(range(len(chunks)), key=lambda i: -scores[i])
    return order, scores


def keyword_rank(chunks, q):
    ts = terms(q)
    if not ts:
        return []
    low = [c[0].lower() for c in chunks]
    rx = [re.compile(r"\b" + re.escape(t)) for t in ts]
    has = [[bool(r.search(x)) for x in low] for r in rx]
    w = [math.log(1 + len(chunks) / sum(col)) if sum(col) else 0 for col in has]
    sc = [(i, sum(w[t] for t in range(len(ts)) if has[t][i])) for i in range(len(chunks))]
    sc = [x for x in sc if x[1] > 0]
    sc.sort(key=lambda x: (-x[1], x[0]))
    return [i for i, _ in sc]


def fuse(*ranks, k=60):
    s = {}
    for r in ranks:
        for pos, i in enumerate(r):
            s[i] = s.get(i, 0) + 1 / (k + pos + 1)
    return sorted(s, key=lambda i: -s[i])


def with_before(order, n_top=3, total=8):
    out = []
    for i in order[:n_top]:
        for j in (i - 1, i):
            if j >= 0 and j not in out:
                out.append(j)
    for i in order:
        if len(out) >= total:
            break
        if i not in out:
            out.append(i)
    return out


def strategies(chunks, vecs, q):
    vo, scores = vector_rank(chunks, vecs, q)
    vo = [i for i in vo if scores[i] >= 0.15]
    ko = keyword_rank(chunks, q)
    hy = fuse(vo[:30], ko[:30])
    return {
        "now (3 by meaning)": vo[:3],
        "8 by meaning": vo[:8],
        "8 by meaning + passage before top 3": with_before(vo, 3, 9),
        "meaning and words together (8)": hy[:8],
        "together + passage before top 3": with_before(hy, 3, 9),
    }


# ------------------------------------------------------------------ the model (optional)

def post(path, body):
    req = urllib.request.Request(LLM + path, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=900) as r:
        return json.loads(r.read())


def count(text):
    return len(post("/tokenize", {"content": text})["tokens"])


def build(question, title, recent, passages, budget=1500, story_order=False, recent_share=3):
    used, parts = 0, []
    if recent:
        r = recent
        while len(r) > 1 and count(" ".join(r)) > budget // recent_share:
            r = r[1:]
        txt = " ".join(r)
        parts.append(f'[1] What they just heard in "{title}":\n{txt}\n\n')
        used += count(txt)
    kept = []
    for i, t in passages:
        line = f"[{len(kept) + 2}] From this piece:\n{t.strip()}\n\n"
        c = count(line)
        if used + c > budget:
            continue
        kept.append((i, t))
        used += c
    if story_order:
        kept.sort(key=lambda x: x[0])
        parts = parts[:1] + [f"[{n + 2}] From this piece:\n{t.strip()}\n\n" for n, (_, t) in enumerate(kept)]
    else:
        parts += [f"[{n + 2}] From this piece:\n{t.strip()}\n\n" for n, (_, t) in enumerate(kept)]
    return "".join(parts) + "Question: " + question.strip(), kept, used


def ask(prompt):
    t = time.time()
    r = post("/v1/chat/completions", {
        "messages": [{"role": "system", "content": SYSTEM}, {"role": "user", "content": prompt}],
        "temperature": 0.2, "max_tokens": 220,
        "chat_template_kwargs": {"enable_thinking": False},
    })
    tm = r.get("timings", {})
    return r["choices"][0]["message"]["content"].strip(), time.time() - t, tm.get("prompt_ms", 0) / 1000


# ------------------------------------------------------------------ run

books = {}
for name in sorted({c[0] for c in CASES}):
    bl = blocks_of(f"{BOOKS}/{name}.txt")
    ch = chunks_of(bl)
    t = time.time()
    v = embed([c[0] for c in ch], 512)
    print(f"{name}: {len(bl)} paragraphs, {len(ch)} passages, indexed in {time.time() - t:.0f}s", flush=True)
    books[name] = (bl, ch, v)

print("\n## Where the passage with the answer lands (position in the list; - = not in it)\n")
table = {}
for book, q, gold in CASES:
    bl, ch, v = books[book]
    g = {i for i, (t, _) in enumerate(ch) if re.search(gold, t, re.I)}
    row = {}
    for name, order in strategies(ch, v, q).items():
        pos = next((p + 1 for p, i in enumerate(order) if i in g), None)
        row[name] = pos
    table[(book, q)] = row
    vo, sc = vector_rank(ch, v, q)
    deep = next((p + 1 for p, i in enumerate(vo) if i in g), None)
    print(f"{q:55s} " + "  ".join(f"{(str(p) if p else '-'):>2s}" for p in row.values()) + f"   (by meaning alone: {deep} of {len(ch)})", flush=True)
names_ = list(next(iter(table.values())).keys())
print("\ncolumns: " + " | ".join(names_))
for n in names_:
    hit = sum(1 for r in table.values() if r[n])
    print(f"  {n}: answer passage found for {hit} of {len(table)}")

if LLM:
    print("\n## Answers from the model (budget 1500 tokens, 8 sentences just heard from chapter 1)\n", flush=True)
    for book, q, gold in CASES:
        bl, ch, v = books[book]
        title = {"alice": "Alice's Adventures in Wonderland", "oz": "The Wonderful Wizard of Oz",
                 "peter": "Peter Pan", "garden": "The Secret Garden"}[book]
        # Listening near the start, as in the peach question.
        firsttext = [t for t, h in bl if not h][2:6]
        recent = re.split(r"(?<=[.!?])\s+", " ".join(firsttext))[:8]
        g = {i for i, (t, _) in enumerate(ch) if re.search(gold, t, re.I)}
        st = strategies(ch, v, q)
        print(f"### {q}", flush=True)
        qv = embed([QPREFIX + q], 128)[0]
        rv = embed([" ".join(recent)], 512)[0]
        recent_fits = float(rv @ qv) >= 0.3
        vo, sc = vector_rank(ch, v, q)
        vo = [i for i in vo if sc[i] >= 0.15]
        for label, order, story, budget, share in [
            ("now", st["now (3 by meaning)"], False, 1500, 3),
            ("8 by meaning, just-heard trimmed", vo[:8], False, 1500, 3 if recent_fits else 8),
            ("8 by meaning, just-heard trimmed, 1800", vo[:8], False, 1800, 3 if recent_fits else 8),
            ("same, story order", vo[:8], True, 1800, 3 if recent_fits else 8),
        ]:
            prompt, kept, used = build(q, title, recent, [(i, ch[i][0]) for i in order], budget=budget, story_order=story, recent_share=share)
            has = any(i in g for i, _ in kept)
            ans, secs, read = ask(prompt)
            print(f"- {label}: {len(kept)} passages, {used} tokens, answer passage {'IN' if has else 'missing'}, read {read:.0f}s of {secs:.0f}s\n  {ans}", flush=True)
        print(flush=True)
