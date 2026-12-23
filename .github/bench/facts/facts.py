"""Fact checker bench: runs the phone's fact checker steps on made-up passages with the same models (Gemma 4 E2B
for claims and the on-phone check, Qwen3 4B Instruct for reading the sources and for clashes, EmbeddingGemma 2 to
find claims worth comparing) and the same online sources (Wikipedia, Semantic Scholar), and reports what it found
and every search that went online.

The prompts copy app/src/main/java/com/emilioeh/voicenotes/data/FactCheck.kt and FactSources.kt; keep them in step.

Usage: python -I facts.py items.json llm_url embed_url judge_url out.md
"""
import json, math, re, sys, time, urllib.parse, urllib.request

ITEMS, LLM, EMB, JUDGE, OUT = sys.argv[1:6]
AGENT = "VoxMotif/0.1 (Android app; fact check)"


def post(url, body):
    req = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as r:
        return json.loads(r.read())


def ask(system, user, max_tokens, temperature, url):
    r = post(url + "/v1/chat/completions", {
        "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
        "max_tokens": max_tokens, "temperature": temperature, "top_p": 0.95,
        "chat_template_kwargs": {"enable_thinking": False},
    })
    return r["choices"][0]["message"].get("content") or ""


def embed(texts):
    r = post(EMB + "/v1/embeddings", {"input": ["task: sentence similarity | query: " + t for t in texts]})
    out = []
    for d in sorted(r["data"], key=lambda d: d["index"]):
        v = d["embedding"][:256]
        n = math.sqrt(sum(x * x for x in v)) or 1.0
        out.append([x / n for x in v])
    return out


def squash(t):
    return re.sub(r"[^\w]+", " ", t.lower().replace("\u2019", "'")).strip()


CLAIMS_SYSTEM = ("You find factual claims about the world in a passage: things an encyclopedia or a study could confirm or "
                 "refute. You only use what the passage says, and you never include anything personal.")


def claims_prompt(passage, most=3):
    return ('Passage:\n"""\n' + passage.strip() + '\n"""\n\n'
            "List up to " + str(most) + " factual claims the passage makes about the world: "
            "science, health, history, numbers, how things work, what a study found.\n"
            "Leave out: anything about the speaker, the writer or people they know; opinions, plans, feelings, "
            "advice, and events in someone's life; anything that happens in a story.\n"
            "A claim must be true or false about the world in general, not about one character, one person, one "
            "place or one event in the passage.\n"
            "Write each claim so it stands alone in plain words, with no names of private people and no "
            '"I", "we", "you", "my" or "our".\n'
            'After it, give the exact words from the passage that state it, then "study" if the claim is about '
            'what a study or research found, otherwise "general". Last, give the topic: the name of the '
            "encyclopedia article that would answer it, in one to four words.\n\n"
            "Answer one claim per line, in this exact form:\n"
            '1. claim | "exact words" | general | topic\n\n'
            "If there are no such claims, answer only: NONE")


PERSONAL = re.compile(r"\b(i|i'm|i've|i'd|me|my|mine|myself|we|we're|we've|our|ours|you|you're|your|yours|he|she|him|her|his|hers|mom|dad|wife|husband|son|daughter|boss)\b", re.I)
ONE_TIME = re.compile(r"\$|\b(dollars?|bucks|euros?|pounds|paid|cost me|today|tonight|yesterday|tomorrow|this morning|last night|appointment|visit|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b", re.I)
CONTACT = re.compile(r"@|https?://|www\.|\b\d{3}[-. )]\d{3}[-. ]\d{4}\b")


def shareable(claim, private=()):
    words = claim.split()
    if len(words) < 4 or len(words) > 30:
        return False
    if PERSONAL.search(claim) or CONTACT.search(claim) or ONE_TIME.search(claim):
        return False
    s = " " + squash(claim) + " "
    return not any(n and (" " + squash(n) + " ") in s for n in private)


def shareable_topic(topic, private=()):
    words = topic.split()
    if not words or len(words) > 5 or len(topic) > 50:
        return False
    if PERSONAL.search(topic) or CONTACT.search(topic) or ONE_TIME.search(topic):
        return False
    s = " " + squash(topic) + " "
    return not any(n and (" " + squash(n) + " ") in s for n in private)


def parse_claims(reply, passage, private=(), most=3):
    if re.match(r"^\s*\**\s*NONE\b", reply.strip(), re.I):
        return [], []
    hay = squash(passage)
    out, dropped = [], []
    for raw in reply.splitlines():
        line = re.sub(r"^\d+[.)]\s*", "", raw.strip().lstrip("-*").strip())
        parts = [p.strip() for p in line.split("|")]
        if len(parts) < 2:
            continue
        text = parts[0].strip('"*\u201c\u201d').strip()
        quote = parts[1].strip('"*\u201c\u201d').strip()
        kind = "study" if len(parts) > 2 and "study" in parts[2].lower() else "general"
        topic = parts[3].strip('"*.\u201c\u201d').strip() if len(parts) > 3 else ""
        if not shareable_topic(topic, private):
            topic = ""
        q = squash(quote)
        if len(text) < 15 or len(q) < 8 or q not in hay:
            dropped.append((text, "words not in the passage"))
            continue
        if not shareable(text, private):
            dropped.append((text, "sounds personal: kept off the internet"))
            continue
        if any(squash(c[0]) == squash(text) for c in out):
            continue
        out.append((text.rstrip(".") + ".", quote, kind, topic))
        if len(out) >= most:
            break
    return out, dropped


BACKED_SYSTEM = "You check whether a passage really says each claim made from it. You are strict about meaning."


def backed_prompt(claims, passage):
    s = 'Passage:\n"""\n' + passage.strip()[:4000] + '\n"""\n\n'
    s += ("Each numbered claim below was made from the passage. For each, answer yes if the passage says it "
          "with the same meaning, and no if the passage doesn't say it, says less, or says something else.\n\n")
    for i, c in enumerate(claims):
        s += f"{i + 1}. {c[0]}\n"
    s += "\nAnswer one line per claim, in order, in this exact form:\n1 | yes\n2 | no\n"
    return s


GENERAL_SYSTEM = "You decide which statements are general claims about the world that could be checked."


def general_prompt(claims):
    s = ("For each numbered statement, answer yes if it is a general claim about the world, true or false, that an "
         "encyclopedia or a study could check: how the body, food, medicines, nature or things work, or "
         "what a study found about people in general. "
         "Answer no if it is about one particular person, family, visit, purchase, day, place, story or event, "
         "or if it is an opinion or advice.\n"
         "Examples of yes: Vitamin C is needed to make collagen. Some medicines can raise heart rate. Cracking your knuckles causes arthritis. Sound travels "
         "faster in water than in air. A study found that walking after meals lowers blood sugar.\n"
         "Examples of no: The rent went up by fifty dollars. The knee feels better now. The girl found a key "
         "under the mat. Most of the group finished the course.\n\n")
    for i, c in enumerate(claims):
        s += f"{i + 1}. {c[0]}\n"
    return s + "\nAnswer one line per statement, in order, in this exact form:\n1 | yes\n2 | no\n"


def parse_backed(reply, count):
    out = set()
    for line in reply.splitlines():
        m = re.match(r"^\s*\**\s*(\d+)\s*\**\s*[.):|-]*\s*\**\s*(yes|no)\b", line, re.I)
        if m and 1 <= int(m.group(1)) <= count and m.group(2).lower() == "yes":
            out.add(int(m.group(1)) - 1)
    return out


STOP = set("a an the and or but of in on at to for from by with as is are was were be been being it its this that these those "
           "than then there their they can could will would should may might do does did has have had not no so very about into "
           "over after before more most less some any all each which who what when where how why also just only even still found "
           "study studies research researchers shows show showed says said".split())

SENT = []


def keywords(claim, most=8):
    seen, out = set(), []
    for w in squash(claim).split():
        if len(w) > 1 and w not in STOP and w not in seen:
            seen.add(w)
            out.append(w)
    return " ".join(out[:most])


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": AGENT, "Accept": "application/json"})
    with urllib.request.urlopen(req, timeout=12) as r:
        return json.loads(r.read())


def plain(h):
    h = re.sub(r"<[^>]+>", "", h)
    for a, b in (("&quot;", '"'), ("&amp;", "&"), ("&#039;", "'"), ("&lt;", "<"), ("&gt;", ">")):
        h = h.replace(a, b)
    return re.sub(r"\s+", " ", h).strip()


def wiki_search(q):
    if not q:
        return []
    SENT.append("Wikipedia search: " + q)
    o = get("https://en.wikipedia.org/w/api.php?action=query&list=search&srlimit=3&srprop=snippet&format=json&utf8=1&srsearch=" + urllib.parse.quote(q))
    return [(h["title"], h.get("snippet", "")) for h in o["query"]["search"]]


def stem(w):
    for suf in ("ing", "es", "ed", "s"):
        if len(w) > len(suf) + 3 and w.endswith(suf):
            w = w[: -len(suf)]
            break
    return w[:6]


def best_sentences(text, claim, most=6):
    words = {stem(w) for w in keywords(claim, 12).split()}
    if not words:
        return ""
    sents = [x for x in re.split(r"(?<=[.!?])\s+(?=[A-Z0-9])", re.sub(r"\s+", " ", text)) if 20 <= len(x) <= 600]
    if not sents:
        return ""
    stems = [{stem(w) for w in squash(x).split()} for x in sents]
    # A word in most sentences (like the article's own subject) tells nothing apart.
    common = {w for w in words if sum(1 for st in stems if w in st) > len(sents) * 0.3}
    useful = (words - common) or words
    scored = [(i, x, sum(1 for w in useful if w in stems[i])) for i, x in enumerate(sents)]
    scored = [t for t in scored if t[2] > 0]
    top = sorted(sorted(scored, key=lambda t: -t[2])[:most], key=lambda t: t[0])
    lead = sents[0].strip()
    picked = [t[1].strip() for t in top if t[0] != 0]
    return " … ".join([lead] + picked)


def article(title):
    o = get("https://en.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&format=json&utf8=1&titles=" + urllib.parse.quote(title))
    for p in o["query"]["pages"].values():
        return p.get("extract", "")[:120000]
    return ""


def wikipedia(claim, topic=""):
    titles = []
    if topic:
        for t, _ in wiki_search(topic)[:1]:
            titles.append(t)
    for q in (keywords(claim), keywords(claim, 3)):
        for t, _ in wiki_search(q):
            if t not in titles:
                titles.append(t)
    if not topic:
        for t, _ in wiki_search(keywords(claim, 1))[:1]:
            if t not in titles:
                titles.append(t)
    picked = list(dict.fromkeys(titles[:2] + [t for t in titles if squash(t) == keywords(claim, 1)]))[:3]
    out = []
    for t in picked:
        try:
            best = best_sentences(article(t), claim + " " + topic)
        except Exception as e:
            print("article failed", e, file=sys.stderr)
            continue
        if best:
            out.append(("Wikipedia: " + t, best))
    return out


def pubmed(claim):
    q = keywords(claim, 6)
    SENT.append("PubMed search: " + q)
    try:
        ids = get("https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esearch.fcgi?db=pubmed&retmode=json&retmax=3&term=" + urllib.parse.quote(q))["esearchresult"]["idlist"]
        if not ids:
            return []
        req = urllib.request.Request("https://eutils.ncbi.nlm.nih.gov/entrez/eutils/efetch.fcgi?db=pubmed&retmode=xml&id=" + ",".join(ids), headers={"User-Agent": AGENT})
        with urllib.request.urlopen(req, timeout=12) as r:
            xml = r.read().decode("utf-8", "replace")
    except Exception as e:
        print("pubmed failed", e, file=sys.stderr)
        return []
    out = []
    for a in re.findall(r"<PubmedArticle>(.*?)</PubmedArticle>", xml, re.S):
        t = re.search(r"<ArticleTitle[^>]*>(.*?)</ArticleTitle>", a, re.S)
        ab = " ".join(plain(x) for x in re.findall(r"<AbstractText[^>]*>(.*?)</AbstractText>", a, re.S))
        if t and ab:
            out.append(("Study: " + plain(t.group(1)), ab))
    return out


def scholar(claim):
    q = keywords(claim, 10)
    SENT.append("Semantic Scholar search: " + q)
    try:
        o = get("https://api.semanticscholar.org/graph/v1/paper/search?limit=3&fields=title,abstract,year,url&query=" + urllib.parse.quote(q))
    except Exception as e:
        print("scholar failed", e, file=sys.stderr)
        return []
    return [("Study: " + p["title"], p["abstract"]) for p in o.get("data", []) if p.get("abstract")]


def look_up(claim, kind, topic=""):
    out = []
    if kind == "study":
        out += scholar(claim)
        if not out:
            out += pubmed(claim)
    try:
        out += wikipedia(claim, topic)
    except Exception as e:
        print("wikipedia failed", e, file=sys.stderr)
    return out[:4]


VERIFY_SYSTEM = ("You compare a claim with what reliable sources say. You only use the sources given. When they don't "
                 "clearly settle the claim, you say so.")


def verify_prompt(claim, ev):
    s = "Claim: " + claim.strip() + "\n\nWhat the sources say:\n"
    for i, (t, x) in enumerate(ev):
        s += f"[{i + 1}] {t.strip()}: {x.replace(chr(10), ' ').strip()[:900]}\n"
    s += ("\nDo the sources support the claim, contradict it, or not settle it?\n"
          "supported: a source clearly says the same thing.\n"
          "contradicted: a source clearly says something that can't be true at the same time as the claim.\n"
          "unclear: the sources are about something else, or don't say enough.\n"
          "Only use a source that is about the same thing as the claim, not just one that shares some words.\n\n"
          "Answer in one line: the verdict, a bar, the number of the source you used (0 if none), a bar, and "
          "what that source says, in plain words, at most 25 words. For example:\n"
          "contradicted | 2 | The wall is too narrow to see from the Moon without a telescope.")
    return s


def parse_verify(reply, n):
    for raw in reply.splitlines():
        m = re.match(r"^\s*\**\s*(supported|contradicted|unclear)\s*\**\s*[|:\-]\s*\[?(\d+)?\]?\s*[|:\-]?\s*(.*)$", raw.strip(), re.I)
        if not m:
            continue
        v = m.group(1).lower()
        src = int(m.group(2)) if m.group(2) and 1 <= int(m.group(2)) <= n else 0
        says = m.group(3).strip().strip('"*').strip()
        if v != "unclear" and src == 0:
            return "unclear", 0, says
        return v, src, says
    return None


CLASH_SYSTEM = "You decide whether two claims from different places say opposite things about the same fact."


def clash_prompt(a, b):
    return ("Claim A: " + a.strip() + "\nClaim B: " + b.strip() + "\n\n"
            "Are A and B about the same fact, and can they not both be true?\n"
            'Answer in one line: "clash" if they can\'t both be true, "agree" if they say the same, or '
            '"different" if they\'re about different things. Then a bar and the fact they disagree on, in plain '
            "words, at most 12 words. For example:\nclash | how long caffeine stays in the body")


def parse_clash(reply):
    for raw in reply.splitlines():
        m = re.match(r"^\s*\**\s*(clash|agree|different)\s*\**\s*(?:[|:\-]\s*(.*))?$", raw.strip(), re.I)
        if m:
            return (m.group(2) or "the same fact").strip(' "*.') if m.group(1).lower() == "clash" else None
    return None


CLASH_MIN = 0.82


def main():
    data = json.load(open(ITEMS))
    md = ["# Fact checker bench (made-up passages)\n"]
    allc = []
    right = wrong = 0
    for it in data["items"]:
        md.append(f"## {it['title']} ({it['id']})\n")
        reply = ask(CLAIMS_SYSTEM, claims_prompt(it["text"]), 360, 0.2, LLM)
        claims, dropped = parse_claims(reply, it["text"], it.get("private", []))
        if it.get("story"):
            md.append(f"A story: {'✅ no claims' if not claims else '❌ ' + str(len(claims)) + ' claims'}\n")
        for t, why in dropped:
            md.append(f"- dropped: {t} ({why})")
        if not claims:
            md.append("- no claims\n")
            continue
        breply = ask(BACKED_SYSTEM, backed_prompt(claims, it["text"]), 10 * len(claims) + 8, 0.1, LLM)
        backed = parse_backed(breply, len(claims))
        greply = ask(GENERAL_SYSTEM, general_prompt(claims), 10 * len(claims) + 8, 0.1, LLM)
        general = parse_backed(greply, len(claims))
        print("GATE", it["id"], greply.replace("\n", " / ")[:200], file=sys.stderr)
        if it.get("story"):
            md.append(f"Story claims that pass the general gate: {sum(1 for i in range(len(claims)) if i in general)}\n")
        for i, (t, q, kind, topic) in enumerate(claims):
            if i not in backed:
                md.append(f"- ⚠️ not backed by the passage: {t}")
                # A reading's unbacked claim is a misreading; a recording's general fact still goes online.
                if not it["id"].startswith("rec:"):
                    continue
            if i not in general or not shareable(t):
                md.append(f"- 🏠 kept on the phone (not a general fact): {t}")
                continue
            ev = look_up(t, kind, topic)
            time.sleep(1)
            if not ev:
                verdict = ("unclear", 0, "nothing found online")
            else:
                vr = ask(VERIFY_SYSTEM, verify_prompt(t, ev), 70, 0.1, JUDGE)
                verdict = parse_verify(vr, len(ev)) or ("unreadable: " + vr.strip()[:50], 0, "")
                if verdict[0] != "supported":
                    for name, text in ev:
                        print("EVIDENCE", t[:50], "|", name, "|", text[:700], file=sys.stderr)
            want = next((v for k, v in it.get("expect", {}).items() if k.lower() in t.lower() or k.lower() in q.lower()), None)
            mark = ""
            if want:
                ok = verdict[0] == want
                right += ok
                wrong += not ok
                mark = ("✅" if ok else "❌") + f" (expected {want}) "
            src = ev[verdict[1] - 1][0] if verdict[1] else "no source"
            md.append(f"- {mark}**{verdict[0]}** · {t} _({kind})_  \n  {src}: {verdict[2]}")
            allc.append((it["id"], t, verdict[0]))
        md.append("")

    md.append("## Claims that disagree\n")
    clashes = []
    if len(allc) > 1:
        vec = embed([c[1] for c in allc])
        for i in range(len(allc)):
            for j in range(i + 1, len(allc)):
                if allc[i][0] == allc[j][0]:
                    continue
                sim = sum(a * b for a, b in zip(vec[i], vec[j]))
                if sim < CLASH_MIN:
                    continue
                r = ask(CLASH_SYSTEM, clash_prompt(allc[i][1], allc[j][1]), 30, 0.1, JUDGE)
                fact = parse_clash(r)
                md.append(f"- sim {sim:.2f} · {'**clash**: ' + fact if fact else 'no clash'} · {allc[i][0]} ~ {allc[j][0]}")
                if fact:
                    clashes.append(tuple(sorted((allc[i][0], allc[j][0]))))
    want = {tuple(sorted(p)) for p in data["clash"]}
    md.append(f"\nExpected clashes found: {len(want & set(clashes))}/{len(want)}; other clashes: {len(set(clashes) - want)}\n")

    md.append("## Everything that went online\n")
    leaks = []
    never = [w for it in data["items"] for w in it.get("never_online", [])]
    for s in SENT:
        bad = [w for w in never if w.lower() in s.lower()]
        leaks += bad
        md.append(f"- {'❌ PERSONAL ' if bad else ''}{s}")
    md.append(f"\n**Summary:** verdicts right {right}/{right + wrong}; personal words sent online: {len(leaks)}; searches: {len(SENT)}.")
    open(OUT, "w").write("\n".join(md) + "\n")
    print("\n".join(md))


main()
