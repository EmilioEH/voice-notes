"""Connections bench: runs the phone's key points, tags and matching steps on made-up items with the same
models (Gemma 4 E2B for points and tags, EmbeddingGemma 2 for tag vectors) through llama-server, then
shows the scores of the pairs we expect to link and of the look-alike pairs that should not.

The prompts and the scoring copy app/src/main/java/com/emilioeh/voicenotes/data/Links.kt; keep them in step.

Usage: python -I bench.py items.json llm_url embed_url out.md
"""
import json, math, re, sys, urllib.request

ITEMS, LLM, EMB, OUT = sys.argv[1:5]

POINTS_SYSTEM = "You pull the main ideas out of a passage of writing. You only use what the passage says."
TAGS_SYSTEM = "You label ideas from two angles: what each is concretely about, and the general pattern underneath it."
CONCRETE_WEIGHT = 0.5
DIMS = 256


def post(url, body):
    req = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as r:
        return json.loads(r.read())


def ask(system, user, max_tokens, temperature):
    r = post(LLM + "/v1/chat/completions", {
        "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
        "max_tokens": max_tokens, "temperature": temperature, "top_p": 0.95,
        # The app turns thinking off (llama_jni.cpp enable_thinking = false), so the bench does too.
        "chat_template_kwargs": {"enable_thinking": False},
    })
    m = r["choices"][0]["message"]
    if m.get("reasoning_content"):
        print("note: model also wrote", len(m["reasoning_content"]), "characters of thinking", file=sys.stderr)
    return m.get("content") or ""


PREFIXES = {
    "clustering": "task: clustering | query: ",
    "similarity": "task: sentence similarity | query: ",
    "none": "",
}


def embed(texts, prefix="task: clustering | query: "):
    r = post(EMB + "/v1/embeddings", {"input": [prefix + t for t in texts]})
    if not hasattr(embed, "said"):
        embed.said = True
        v = r["data"][0]["embedding"]
        print("embedding size", len(v), "length", math.sqrt(sum(x * x for x in v)), file=sys.stderr)
    out = []
    for d in sorted(r["data"], key=lambda d: d["index"]):
        v = d["embedding"][:DIMS]
        n = math.sqrt(sum(x * x for x in v)) or 1.0
        out.append([x / n for x in v])
    return out


def squash(t):
    t = t.lower().replace("\u2019", "'")
    return " ".join(re.sub(r"[^\w]+", " ", t).replace("_", " ").split())


def words(t):
    return len(t.split())


def sections(blocks, size=1200, most=8):
    out, buf, n, first = [], [], 0, -1
    def flush():
        nonlocal buf, n, first
        if n >= 40:
            out.append(("".join(buf).strip(), first))
        buf, n, first = [], 0, -1
    for i, (text, heading) in enumerate(blocks):
        t = text.strip()
        if not t:
            continue
        if heading and n >= size // 2:
            flush()
        if first < 0:
            first = i
        buf.append(t + ("\n" if heading else "\n\n"))
        if not heading:
            n += words(t)
        if n >= size:
            flush()
    flush()
    if len(out) <= most:
        return out
    return [out[(k * len(out)) // most] for k in range(most)]


def points_prompt(section, most):
    return ("Passage:\n<<<\n" + section.strip() + "\n>>>\n\n"
            "Write up to " + str(most) + " key ideas from this passage, the most important first. "
            "For each, one line: the idea in your own words, then a bar, then the quote. For example:\n"
            "Short daily practice does more than rare long sessions. | ten minutes every day did more than an hour on Sunday\n"
            "The idea is one plain sentence of 25 words or fewer that makes sense on its own. "
            "The quote is a short phrase of 5 to 20 words copied word for word from the passage that backs the idea. "
            "If the passage has no real idea (a list of links, thanks, a table of contents, references), write NONE.")


def parse_points(reply, section, most):
    hay = squash(section)
    out, dropped = [], []
    for raw in reply.splitlines():
        line = re.sub(r"^\d+[.)]\s*", "", raw.strip().lstrip("-").lstrip("*").strip())
        line = re.sub(r"(?i)^(key )?idea\s*\d*\s*[:.)]\s*", "", line)
        bar = line.find("|")
        if bar <= 0:
            continue
        idea = line[:bar].strip().strip('"*').strip()
        quote = line[bar + 1:].strip().strip('"\u201c\u201d*').strip()
        if len(idea) < 12 or idea.lower() == "idea" or not quote:
            continue
        q = squash(quote)
        if len(q) < 8 or q not in hay:
            dropped.append(line)
            continue
        if any(squash(o[0]) == squash(idea) for o in out):
            continue
        out.append((idea.rstrip(".") + ".", quote))
        if len(out) >= most:
            break
    return out, dropped


def tags_prompt(points):
    s = ("For each numbered idea, write one line in this exact form:\n"
         "N | concrete: tag; tag | abstract: tag; tag; tag\n\n"
         "Concrete tags name the specific subject, field, thing or people the idea is about, 1 to 3 words each "
         "(like \"toddler bedtime\", \"bridge design\", \"sales calls\").\n"
         "Abstract tags name the general pattern, principle or tension underneath, in plain words that could just as "
         "well describe something in a completely different field, 2 to 5 words each "
         "(like \"small habits add up\", \"feedback comes too late\", \"trust is built slowly\"). "
         "Never repeat a concrete word in an abstract tag.\n"
         "Give 2 concrete and 3 abstract tags per idea.\n\nIdeas:\n")
    for i, p in enumerate(points):
        s += f"{i + 1}. {p.replace(chr(10), ' ').strip()}\n"
    return s


def tidy(t):
    return " ".join(t.strip().strip("\"'*.\u201c\u201d").strip().lower().split())


def field(line, name):
    m = re.search(r"(?i)" + name + r"\s*:\s*([^|]*)", line)
    if not m:
        return []
    out = []
    for x in re.split(r"[;,]", m.group(1)):
        x = tidy(x)
        if 2 <= len(x) <= 60 and x not in out:
            out.append(x)
    return out


def parse_tags(reply, count):
    out = [([], []) for _ in range(count)]
    for raw in reply.splitlines():
        m = re.match(r"^\s*\**\s*(\d+)\s*[.):|-]?\s*(.*)$", raw)
        if not m:
            continue
        n = int(m.group(1))
        if not 1 <= n <= count:
            continue
        c, a = field(m.group(2), "concrete"), field(m.group(2), "abstract")
        if not a:
            continue
        out[n - 1] = (c[:4], [x for x in a if x not in c][:5])
    return out


def dot(a, b):
    return sum(x * y for x, y in zip(a, b))


def soft(a, b):
    if not a or not b:
        return 0.0
    return sum(max(dot(x, y) for y in b) for x in a) / len(a)


def main():
    data = json.load(open(ITEMS))
    md = ["# Connections bench (made-up items)\n"]
    pts = []  # (item, folder, text, quote)
    md.append("## Key points from readings\n")
    for it in data["items"]:
        if it["kind"] == "recording":
            for p in it["points"]:
                pts.append((it["id"], it["folder"], p, ""))
            continue
        secs = sections([tuple(b) for b in it["blocks"]])
        most = 2 if len(secs) > 4 else 3
        for text, _ in secs:
            reply = ask(POINTS_SYSTEM, points_prompt(text, most), 320, 0.2)
            got, dropped = parse_points(reply, text, most)
            md.append(f"**{it['title']}** ({len(got)} kept, {len(dropped)} dropped for a quote not in the text)\n")
            for idea, q in got:
                md.append(f"- {idea}  \n  _\"{q}\"_")
                pts.append((it["id"], it["folder"], idea, q))
            for d in dropped:
                md.append(f"- dropped: `{d}`")
            md.append("<details><summary>raw reply</summary>\n\n```\n" + reply + "\n```\n</details>\n")

    md.append("## Tags\n")
    tags = []
    for k in range(0, len(pts), 8):
        batch = pts[k:k + 8]
        reply = ask(TAGS_SYSTEM, tags_prompt([p[2] for p in batch]), 90 * len(batch), 0.3)
        tags += parse_tags(reply, len(batch))
        md.append("<details><summary>raw reply</summary>\n\n```\n" + reply + "\n```\n</details>\n")
    for p, (c, a) in zip(pts, tags):
        md.append(f"- **{p[0]}**: {p[2]}  \n  concrete: {', '.join(c) or '(none)'} · abstract: {', '.join(a) or '(none)'}")

    allt = sorted({t for c, a in tags for t in c + a})
    exp = {tuple(sorted(p)) for p in data["expect"]}
    dec = {tuple(sorted(p)) for p in data["decoys"]}

    def score_rows(vec):
        rows = []
        for i in range(len(pts)):
            for j in range(i + 1, len(pts)):
                (si, fi, ti, _), (sj, fj, tj, _) = pts[i], pts[j]
                if si == sj or fi == fj:
                    continue
                ai = [(t, vec[t]) for t in tags[i][1]]
                aj = [(t, vec[t]) for t in tags[j][1]]
                if not ai or not aj:
                    continue
                best, ba, bb = max((dot(va, vb), ta, tb) for ta, va in ai for tb, vb in aj)
                A = (soft([v for _, v in ai], [v for _, v in aj]) + soft([v for _, v in aj], [v for _, v in ai])) / 2
                ci, cj = [vec[t] for t in tags[i][0]], [vec[t] for t in tags[j][0]]
                C = 0.0 if not ci or not cj else (soft(ci, cj) + soft(cj, ci)) / 2
                score = (A + best) / 2 - CONCRETE_WEIGHT * C
                rows.append(dict(a=si, b=sj, ta=ti, tb=tj, best=best, abstract=A, concrete=C, score=score, sa=ba, sb=bb))
        rows.sort(key=lambda r: -r["score"])
        return rows

    def items_best(rows):
        best = {}
        for r in rows:
            k = tuple(sorted((r["a"], r["b"])))
            best[k] = max(best.get(k, -9), r["score"])
        return best

    def auc(best):
        pos = [v for k, v in best.items() if k in exp]
        neg = [v for k, v in best.items() if k not in exp]
        if not pos or not neg:
            return float("nan")
        return sum((p > n) + 0.5 * (p == n) for p in pos for n in neg) / (len(pos) * len(neg))

    def centred(vec):
        keys = list(vec)
        m = [sum(vec[k][d] for k in keys) / len(keys) for d in range(len(vec[keys[0]]))]
        out = {}
        for k in keys:
            v = [x - y for x, y in zip(vec[k], m)]
            n = math.sqrt(sum(x * x for x in v)) or 1.0
            out[k] = [x / n for x in v]
        return out

    md.append("\n## Embedding choices compared (item pairs)\n")
    md.append("AUC: how often an expected pair outranks any other pair (1.0 perfect, 0.5 chance). "
              "Top 10: expected pairs among the 10 best item pairs. Decoy rank: where the same-word pair lands.\n")
    md.append("| prefix | centred | AUC | top 10 | decoy rank | all-tag mean similarity |")
    md.append("|---|---|---|---|---|---|")
    results = []
    for pname, pre in PREFIXES.items():
        raw = dict(zip(allt, embed(allt, pre))) if allt else {}
        for cen in (False, True):
            vec = centred(raw) if cen else raw
            keys = list(vec)
            sims = [dot(vec[a], vec[b]) for x, a in enumerate(keys) for b in keys[x + 1:]]
            rows = score_rows(vec)
            best = items_best(rows)
            order = sorted(best, key=lambda k: -best[k])
            top = sum(1 for k in order[:10] if k in exp)
            drank = next((n + 1 for n, k in enumerate(order) if k in dec), "-")
            a = auc(best)
            results.append((a, pname, cen, rows, best))
            md.append(f"| {pname} | {'yes' if cen else 'no'} | {a:.3f} | {top}/10 | {drank} of {len(order)} | "
                      f"{sum(sims) / max(1, len(sims)):.3f} |")

    a, pname, cen, rows, best = max(results, key=lambda r: r[0])
    md.append(f"\n## Best choice: prefix {pname}, centred {'yes' if cen else 'no'}\n")
    md.append("### Item pairs, best first\n")
    md.append("| kind | best pair score | items |")
    md.append("|---|---|---|")
    for k in sorted(best, key=lambda k: -best[k]):
        kind = "expected" if k in exp else "decoy" if k in dec else "other"
        md.append(f"| {kind} | {best[k]:.3f} | {k[0]} ~ {k[1]} |")
    md.append("\n### Point pairs, top 40\n")
    md.append("| score | best tag match | abstract | concrete | items | shared |")
    md.append("|---|---|---|---|---|---|")
    for r in rows[:40]:
        md.append(f"| {r['score']:.3f} | {r['best']:.3f} | {r['abstract']:.3f} | {r['concrete']:.3f} | "
                  f"{r['a']} ~ {r['b']} | {r['sa']} ~ {r['sb']} |")
    MIN_BEST, MIN_SCORE = 0.28, 0.20  # Links.kt
    passed = {tuple(sorted((r["a"], r["b"]))) for r in rows if r["best"] >= MIN_BEST and r["score"] >= MIN_SCORE}
    md.append(f"\n### At the app's limits (best {MIN_BEST}, score {MIN_SCORE}), before picking the top 30%\n")
    md.append(f"- expected found: {len(passed & exp)}/{len(exp)}; decoys passed: {len(passed & dec)}/{len(dec)}; "
              f"other pairs passed: {len(passed - exp - dec)}")
    md.append("\n### Score spread\n")
    for name, key in (("best tag match", "best"), ("score", "score")):
        vals = sorted(r[key] for r in rows)
        if vals:
            q = lambda f: vals[min(len(vals) - 1, int(f * len(vals)))]
            md.append(f"- {name}: min {vals[0]:.3f}, 25% {q(.25):.3f}, median {q(.5):.3f}, 75% {q(.75):.3f}, 90% {q(.9):.3f}, max {vals[-1]:.3f}")
    open(OUT, "w").write("\n".join(md) + "\n")
    print("\n".join(md))

main()
