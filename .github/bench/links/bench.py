"""Connections bench: runs the phone's key points, tags and matching steps on made-up items with the same
models (Gemma 4 E2B for points and tags, EmbeddingGemma 2 for tag vectors) through llama-server, then
shows the scores of the pairs we expect to link and of the look-alike pairs that should not.

The prompts and the scoring copy app/src/main/java/com/emilioeh/voicenotes/data/Links.kt; keep them in step.

Since the checker was added it runs the whole pipeline the app runs: the recording point check, key points
from readings, tags (vague ones dropped), centred tag vectors, matching, then the checker (Qwen3 4B
Instruct) on the best pairs, and reports what would be shown.

With the writer (part 2), Gemma 4 E4B explains each link the checker passed and each close call. (Writing first
and letting the checker read the writing was tried: the writer finds a link in anything and the checker believes
it, so noise got through.)

Usage: python -I bench.py items.json llm_url embed_url judge_url writer_url out.md
"""
import json, math, re, sys, urllib.request

ITEMS, LLM, EMB, JUDGE, WRITER, OUT = sys.argv[1:7]

POINTS_SYSTEM = "You pull the main ideas out of a passage of writing. You only use what the passage says."
TAGS_SYSTEM = "You label ideas from two angles: what each is concretely about, and the general pattern underneath it."
CONCRETE_WEIGHT = 0.5
DIMS = 256


def post(url, body):
    req = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as r:
        return json.loads(r.read())


def ask(system, user, max_tokens, temperature, url=None):
    r = post((url or LLM) + "/v1/chat/completions", {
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
            "An idea is a claim, a lesson, a finding, or a way of doing something that someone could use elsewhere. "
            "Not an idea: what happens next in a story, who says what to whom, a description of a place or a scene, "
            "or a passing remark. For a story, only write an idea if the story itself makes a point; otherwise write NONE. "
            "The idea is one plain sentence of 25 words or fewer that makes sense on its own. "
            "The quote is a short phrase of 5 to 20 words copied word for word from the passage that backs the idea. "
            "If the passage has no real idea (story events, a list of links, thanks, a table of contents, references), write NONE.")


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
         "Abstract tags name the specific mechanism underneath: how one thing causes or changes another, in plain "
         "words that could just as well describe something in a completely different field, 3 to 6 words each "
         "(like \"small habits add up\", \"feedback comes too late\", \"trust is built slowly\", "
         "\"rules work when they are visible\"). "
         "Never use vague tags that would fit almost anything, like \"context shapes meaning\", \"shared experience\", "
         "\"emotional resonance\", \"relationships matter\" or \"perspective changes things\". "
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
        out[n - 1] = (c[:4], [x for x in a if x not in c and not is_vague(x)][:5])
    return out


def dot(a, b):
    return sum(x * y for x, y in zip(a, b))


def soft(a, b):
    if not a or not b:
        return 0.0
    return sum(max(dot(x, y) for y in b) for x in a) / len(a)



VAGUE = set(['affect', 'affects', 'are', 'balance', 'be', 'can', 'change', 'changes', 'changing', 'complex', 'complexity', 'connect', 'connected', 'connection', 'connections', 'consequence', 'consequences', 'context', 'contexts', 'create', 'creates', 'danger', 'define', 'defined', 'defines', 'dictate', 'dictates', 'drive', 'drives', 'dynamic', 'dynamics', 'emotion', 'emotional', 'emotions', 'everything', 'exist', 'existence', 'exists', 'experience', 'experiences', 'feeling', 'feelings', 'grow', 'growth', 'has', 'have', 'human', 'identity', 'impact', 'impacts', 'importance', 'important', 'influence', 'influences', 'interaction', 'interactions', 'is', 'journey', 'key', 'life', 'matter', 'matters', 'meaning', 'meaningful', 'meanings', 'nature', 'obligation', 'obligations', 'others', 'people', 'personal', 'perspective', 'perspectives', 'potential', 'power', 'reality', 'relation', 'relationship', 'relationships', 'resonance', 'resonates', 'role', 'roles', 'scale', 'self', 'shape', 'shaped', 'shapes', 'shaping', 'share', 'shared', 'sharing', 'something', 'stories', 'story', 'thing', 'things', 'truth', 'understand', 'understanding', 'value', 'values', 'world'])
SMALL = set(['a', 'an', 'and', 'by', 'for', 'from', 'how', 'in', 'its', 'of', 'on', 'or', 'our', 'the', 'their', 'to', 'what', 'with'])


def is_vague(tag):
    ws = [w for w in re.split(r"[^\w']+", tag.lower()) if w and w not in SMALL and not w.isdigit()]
    return not ws or all(w in VAGUE for w in ws)


CHECK_SYSTEM = "You sort notes from a recording into real ideas worth keeping and everything else. You are strict."


def check_prompt(points):
    s = "Each numbered note below is a key point from a recording, followed by what was said that backs it.\n\n"
    for i, (p, said) in enumerate(points):
        s += f"{i + 1}. {p.strip()}\n   Said: \"{said.strip()[:300]}\"\n"
    s += ("\nKeep a note only if both are true:\n"
          "- It is a real idea: a claim, a lesson, a decision with its reason, a finding, or a way of doing something.\n"
          "- What was said backs it up (a question alone, or words about something else, do not).\n"
          "Drop notes that describe the setting or who is talking, small talk, play, jokes, a story's events, "
          "likes and dislikes, or plain facts with no lesson.\n\n"
          "Judge every note on its own. Answer with one line per note, in order, in this exact form:\n"
          "1 | keep\n2 | drop\n")
    return s


def parse_keep(reply, count):
    out = set()
    for line in reply.splitlines():
        m = re.match(r"^\s*\**\s*(\d+)\s*\**\s*[.):|-]*\s*\**\s*(keep|drop)\b", line, re.I)
        if m and 1 <= int(m.group(1)) <= count and m.group(2).lower() == "keep":
            out.add(int(m.group(1)) - 1)
    return out


JUDGE_SYSTEM = ("You decide whether two ideas from different subjects share a real, specific idea underneath that would help "
                "someone think about one by way of the other. You are strict: most pairs you see should fail.")
JUDGE_PASS = 4


def judge_prompt(a, aq, b, bq):
    return ("Idea A: " + a.strip() + "\n" + "Backed by: \"" + aq.strip()[:300] + "\"\n\n"
            "Idea B: " + b.strip() + "\n" + "Backed by: \"" + bq.strip()[:300] + "\"\n\n"
            "Score the pair from 1 to 5:\n"
            "5: both are real ideas, each is backed by its words, and they share a specific, surprising mechanism.\n"
            "4: both are real ideas, each is backed, and they share a clear, specific mechanism.\n"
            "3: a loose or obvious overlap.\n"
            "2: they only share a vague theme (like \"context matters\", \"people have feelings\", \"things change\").\n"
            "1: no real link, or either side is not a real idea: a description of a scene, small talk, play, "
            "a story's events, a passing like, a question, or words that don't back the idea. "
            "Also 1 when they only share a word that means different things.\n\n"
            "Answer in one line: the score, a bar, then the shared idea in plain words, 3 to 12 words, "
            "that would fit both. For example:\n4 | small steady inputs beat rare big ones")


def parse_judge(reply):
    for raw in reply.splitlines():
        m = re.match(r"^\s*\**\s*(?:score\s*[:=]?\s*)?([1-5])\s*(?:/\s*5)?\s*\**\s*[|:\-]\s*(.*)$", raw, re.I)
        if m:
            return int(m.group(1)), m.group(2).strip().strip('"*\u201c\u201d.').strip()
    for raw in reply.splitlines():
        m = re.match(r"^\s*\**\s*([1-5])\s*\**\s*$", raw)
        if m:
            return int(m.group(1)), ""
    return None


WRITER_SYSTEM = ("You find the idea two passages from different subjects have in common, and explain it in plain words "
                 "to someone who knows neither. You only use what the two passages say. You don't force a link that isn't there.")


def writer_prompt(a, aq, b, bq):
    return ("Idea A: " + a.strip() + "\n" + "Their words: \"" + aq.strip()[:300] + "\"\n\n"
            "Idea B: " + b.strip() + "\n" + "Their words: \"" + bq.strip()[:300] + "\"\n\n"
            "If A and B share a specific idea underneath, answer in exactly two lines:\n"
            "Shared: the shared idea in 3 to 12 plain words\n"
            "Why: two or three short sentences on how A shows it and how B shows it, using their words.\n\n"
            "If they only share a vague theme, a word, or nothing, answer only: NONE")


def parse_writer(reply):
    if re.match(r"^\s*\**\s*NONE\b", reply.strip(), re.I):
        return None
    shared, why = "", ""
    for raw in reply.splitlines():
        line = raw.strip().strip("*").strip()
        m = re.match(r"^shared\s*\**\s*[:\-]\s*\**\s*(.*)$", line, re.I)
        if m:
            shared = m.group(1).strip().strip('"*\u201c\u201d.').strip()
            continue
        m = re.match(r"^why\s*\**\s*[:\-]\s*\**\s*(.*)$", line, re.I)
        if m:
            why = m.group(1).strip()
            continue
        if why and line:
            why += " " + line
    if not shared or not why:
        return None
    return shared, why


MARK_SYSTEM = "You say in plain words what idea is in a line someone highlighted while reading. You only use what the text says."


def mark_prompt(lines):
    """Copies data/Highlighted.kt."""
    s = "Someone highlighted each numbered line below while reading. The text before and after it is only there to help you understand it.\n\n"
    for i, l in enumerate(lines):
        s += f"{i + 1}. Highlighted: \"{l['text']}\"\n"
        if l.get("before"):
            s += f"   Before it: \"{l['before']}\"\n"
        if l.get("after"):
            s += f"   After it: \"{l['after']}\"\n"
        if l.get("note"):
            s += f"   The reader's own note: \"{l['note']}\"\n"
    return s + ("\nFor each, write the idea in the highlighted words as one plain sentence of 25 words or fewer that makes sense on its own: "
                "say who or what is meant instead of \"he\", \"she\", \"it\" or \"this\". If there is a note, let it guide which idea you write. "
                "If the highlighted words hold no idea at all (only a name, a date, a description of a scene, or something that happens in a story), write NONE.\n\n"
                "Answer with one line per number, in order, in this exact form:\n"
                "1 | the idea\n2 | NONE\n")


def parse_marks(reply, lines):
    out = {}
    for raw in reply.splitlines():
        m = re.match(r"^\s*\**\s*(\d+)\s*\**\s*[|.):-]+\s*(.*)$", raw)
        if not m or not 1 <= int(m.group(1)) <= len(lines) or int(m.group(1)) - 1 in out:
            continue
        idea = m.group(2).strip().strip('"*|\u201c\u201d').strip()
        if re.match(r"(?i)none\b", idea):
            out[int(m.group(1)) - 1] = None
        elif len(idea) >= 12:
            out[int(m.group(1)) - 1] = idea.rstrip(".") + "."
    return [out[i] if i in out else l["text"][:200] for i, l in enumerate(lines)]


MIN_BEST, MIN_SCORE = 0.28, 0.20
MINE, JUDGE_MINE_PER_PAIR = 0.1, 3
TO_JUDGE, JUDGE_PER_POINT, JUDGE_PER_ITEM = 40, 3, 8
MAX_LINKS, PER_POINT, PER_ITEM = 60, 2, 3


def limit(links, most, per_point, per_item, mine_per_pair=1):
    uses, items, pairs, out = {}, {}, {}, []
    for l in sorted(links, key=lambda l: -l["score"]):
        if len(out) >= most:
            break
        ip = tuple(sorted((l["a"], l["b"])))
        if pairs.get(ip, 0) >= (mine_per_pair if l.get("mine") else 1):
            continue
        ka, kb = (l["a"], l["ta"]), (l["b"], l["tb"])
        if uses.get(ka, 0) >= per_point or uses.get(kb, 0) >= per_point:
            continue
        if items.get(l["a"], 0) >= per_item or items.get(l["b"], 0) >= per_item:
            continue
        pairs[ip] = pairs.get(ip, 0) + 1
        for k in (ka, kb):
            uses[k] = uses.get(k, 0) + 1
        for k in (l["a"], l["b"]):
            items[k] = items.get(k, 0) + 1
        out.append(l)
    return out


def centred(vec):
    keys = list(vec)
    if len(keys) < 8:
        return vec
    m = [sum(vec[k][d] for k in keys) / len(keys) for d in range(len(vec[keys[0]]))]
    out = {}
    for k in keys:
        v = [x - y for x, y in zip(vec[k], m)]
        n = math.sqrt(sum(x * x for x in v)) or 1.0
        out[k] = [x / n for x in v]
    return out


def main():
    data = json.load(open(ITEMS))
    md = ["# Connections bench (made-up items)\n"]
    pts = []  # dict(item, folder, text, quote, noise)
    noisy_items = {it["id"] for it in data["items"] if it.get("noise") or it.get("casual")}
    md.append("## Recording key points: the check\n")
    for it in data["items"]:
        if it["kind"] != "recording":
            continue
        if it.get("casual"):
            md.append(f"**{it['title']}**: casual, left out\n")
            continue
        cand = [p for p in it["points"] if p.get("said")]
        reply = ask(CHECK_SYSTEM, check_prompt([(p["t"], p["said"]) for p in cand]), 12 * len(cand) + 8, 0.1)
        keep = parse_keep(reply, len(cand))
        md.append(f"**{it['title']}** (reply `{' / '.join(reply.split())[:80]}`)\n")
        for n, p in enumerate(cand):
            ok = n in keep
            verdict = ("kept" if ok else "dropped") + (" (noise)" if p.get("noise") else "")
            right = ok != bool(p.get("noise"))
            md.append(f"- {'✅' if right else '❌'} {verdict}: {p['t']}")
            if ok:
                pts.append(dict(item=it["id"], folder=it["folder"], text=p["t"], quote=p["said"], noise=bool(p.get("noise"))))
        md.append("")

    md.append("## Highlighted lines, put into words\n")
    for it in data["items"]:
        lines = it.get("highlights") or []
        for k in range(0, len(lines), 6):
            batch = lines[k:k + 6]
            for l, idea in zip(batch, parse_marks(ask(MARK_SYSTEM, mark_prompt(batch), 60 * len(batch) + 8, 0.2), batch)):
                md.append(f"- {'✅' if (idea is None) == bool(l.get('noise')) else '❌'} {idea or 'NONE'}  \n  _{l['text']}_")
                if idea:
                    pts.append(dict(item=it["id"], folder=it["folder"], text=idea, quote=l["text"], noise=bool(l.get("noise")), mine=True))
    md.append("")

    md.append("## Key points from readings\n")
    for it in data["items"]:
        if it["kind"] != "reading" or "blocks" not in it:
            continue
        secs = sections([tuple(b) for b in it["blocks"]])
        most = 2 if len(secs) > 4 else 3
        for text, _ in secs:
            reply = ask(POINTS_SYSTEM, points_prompt(text, most), 320, 0.2)
            got, dropped = parse_points(reply, text, most)
            md.append(f"**{it['title']}**{' (a story with no point: should give none)' if it.get('noise') else ''}: "
                      f"{len(got)} kept, {len(dropped)} dropped for a quote not in the text\n")
            for idea, q in got:
                md.append(f"- {idea}  \n  _\"{q}\"_")
                pts.append(dict(item=it["id"], folder=it["folder"], text=idea, quote=q, noise=bool(it.get("noise"))))
            md.append("")

    md.append("## Tags\n")
    tags = []
    raw_vague = 0
    for k in range(0, len(pts), 8):
        batch = pts[k:k + 8]
        reply = ask(TAGS_SYSTEM, tags_prompt([p["text"] for p in batch]), 90 * len(batch), 0.3)
        raw_vague += sum(1 for l in reply.splitlines() for t in field(l, "abstract") if is_vague(t))
        tags += parse_tags(reply, len(batch))
        md.append("<details><summary>raw reply</summary>\n\n```\n" + reply + "\n```\n</details>\n")
    md.append(f"Vague abstract tags dropped: {raw_vague}\n")
    for p, (c, a) in zip(pts, tags):
        md.append(f"- **{p['item']}**: {p['text']}  \n  concrete: {', '.join(c) or '(none)'} · abstract: {', '.join(a) or '(none)'}")

    allt = sorted({t for c, a in tags for t in c + a})
    vec = centred(dict(zip(allt, embed(allt, PREFIXES["similarity"])))) if allt else {}

    rows = []
    for i in range(len(pts)):
        for j in range(i + 1, len(pts)):
            pi, pj = pts[i], pts[j]
            if pi["item"] == pj["item"] or pi["folder"] == pj["folder"]:
                continue
            ai = [(t, vec[t]) for t in tags[i][1]]
            aj = [(t, vec[t]) for t in tags[j][1]]
            if not ai or not aj:
                continue
            best, ba, bb = max((dot(va, vb), ta, tb) for ta, va in ai for tb, vb in aj)
            if best < MIN_BEST:
                continue
            A = (soft([v for _, v in ai], [v for _, v in aj]) + soft([v for _, v in aj], [v for _, v in ai])) / 2
            ci, cj = [vec[t] for t in tags[i][0]], [vec[t] for t in tags[j][0]]
            C = 0.0 if not ci or not cj else (soft(ci, cj) + soft(cj, ci)) / 2
            score = (A + best) / 2 - CONCRETE_WEIGHT * C
            if score < MIN_SCORE:
                continue
            mine = sum(1 for p in (pi, pj) if p.get("mine"))
            rows.append(dict(mine=mine, a=pi["item"], b=pj["item"], ta=pi["text"], tb=pj["text"], qa=pi["quote"], qb=pj["quote"],
                             noise=pi["noise"] or pj["noise"], score=score + MINE * mine, tag=ba + " ~ " + bb))
    exp = {tuple(sorted(p)) for p in data["expect"]}
    dec = {tuple(sorted(p)) for p in data["decoys"]}

    def kind(r):
        k = tuple(sorted((r["a"], r["b"])))
        if r["noise"] or r["a"] in noisy_items or r["b"] in noisy_items:
            return "noise"
        return "expected" if k in exp else "decoy" if k in dec else "other"

    sent = limit(rows, TO_JUDGE, JUDGE_PER_POINT, JUDGE_PER_ITEM, JUDGE_MINE_PER_PAIR)
    md.append(f"\n## The checker (Qwen3 4B Instruct) on {len(sent)} pairs, from {len(rows)} that passed matching\n")
    md.append("| verdict | score | kind | items | shared idea | match score |")
    md.append("|---|---|---|---|---|---|")
    passed, close = [], []
    for r in sent:
        reply = ask(JUDGE_SYSTEM, judge_prompt(r["ta"], r["qa"], r["tb"], r["qb"]), 40, 0.2, JUDGE)
        got = parse_judge(reply) or (0, "(unreadable: " + reply.strip()[:40] + ")")
        r["judge"], r["idea"] = got
        if got[0] >= JUDGE_PASS:
            passed.append(dict(r, score=got[0] + r["score"]))
        elif got[0] == JUDGE_PASS - 1:
            close.append(dict(r, score=got[0] + r["score"]))
        md.append(f"| {'pass' if got[0] >= JUDGE_PASS else 'close' if got[0] == JUDGE_PASS - 1 else 'fail'} | {got[0]} | {kind(r)} | {r['a']} ~ {r['b']} | {got[1]} | {r['score']:.3f} |")
    shown = limit(passed, MAX_LINKS, PER_POINT, PER_ITEM)
    maybe = limit(close, 10, PER_POINT, PER_ITEM)

    md.append("\n## The writer (Gemma 4 E4B) on what's shown and the close calls\n")
    import time
    t0 = time.time()
    for r in shown + maybe:
        wreply = ask(WRITER_SYSTEM, writer_prompt(r["ta"], r["qa"], r["tb"], r["qb"]), 160, 0.7, WRITER)
        w = parse_writer(wreply)
        r["why"] = w[1] if w else ""
        r["wshared"] = w[0] if w else ""
    md.append(f"Writing took {time.time() - t0:.0f} s for {len(shown) + len(maybe)} links.\n")

    md.append("\n## What the Links tab would show\n")
    counts = {}
    for r in shown:
        counts[kind(r)] = counts.get(kind(r), 0) + 1
        md.append(f"- **{kind(r)}** · Both about: {r['idea']}  \n  A ({r['a']}): {r['ta']}  \n  B ({r['b']}): {r['tb']}  \n  _{r['why'] or '(writer gave nothing readable)'}_")
    md.append("\n**Maybe:**\n")
    for r in maybe:
        md.append(f"- **{kind(r)}** · Maybe both about: {r['idea']}  \n  A ({r['a']}): {r['ta']}  \n  B ({r['b']}): {r['tb']}  \n  _{r['why'] or '(writer gave nothing readable)'}_")
    found = {tuple(sorted((r["a"], r["b"]))) for r in shown} & exp
    md.append(f"\n**Summary:** {len(shown)} shown; expected {len(found)}/{len(exp)}; "
              f"noise {counts.get('noise', 0)}; decoys {counts.get('decoy', 0)}; other {counts.get('other', 0)}; "
              f"close calls {len(maybe)} (noise among them {sum(1 for r in maybe if kind(r) == 'noise')}). "
              f"Sent to checker: {len(sent)} (noise among them {sum(1 for r in sent if kind(r) == 'noise')}).")
    open(OUT, "w").write("\n".join(md) + "\n")
    print("\n".join(md))


main()
