"""How well the app's notes model settles look-alike words, spells names by sound, and marks a story's tones."""
import json, re, time, urllib.request, sys
B = ".github/bench/aloud/"; model = sys.argv[1]
def ask(p, n=300, sys_="You help prepare a book to be read aloud. Answer only in the form asked."):
    t = time.time(); r = urllib.request.Request("http://localhost:8080/v1/chat/completions", json.dumps(dict(messages=[dict(role="system", content=sys_), dict(role="user", content=p)], max_tokens=n, temperature=0, chat_template_kwargs=dict(enable_thinking=False))).encode(), {"Content-Type": "application/json"})
    o = json.load(urllib.request.urlopen(r, timeout=300)); return o["choices"][0]["message"]["content"], o["usage"], time.time() - t
rows = [l.rstrip("\n").split("|") for l in open(B + "senses.txt") if l[0] != "#"]; sense = {}
for w, s, m, _ in rows: sense.setdefault(w, {}).setdefault(s, m)
# one question per sentence, and then ten at a time
def options(w): return " or ".join(f"{'AB'[i]} ({m})" for i, m in enumerate(sense[w].values()))
import random; random.Random(3).shuffle(rows); rows = [r for r in rows if len(sense[r[0]]) > 1]
def many(size):
    ok, miss, t0 = 0, [], time.time()
    for i in range(0, len(rows), size):
        part = rows[i:i+size]
        q = "Each sentence below has a word with two meanings. For each, say which meaning it has here.\nReply with one line per sentence, in this form and nothing else: number | A or B\n\n" + "\n".join(f'{k+1}. "{s}" Here, {w} means: {options(w)}?' for k, (w, _, _, s) in enumerate(part))
        a, u, _ = ask(q, 12 * size + 10); got = dict(re.findall(r"^\s*(\d+)\s*[|.:)]*\s*\(?([AB])\b", a, re.M))
        for k, (w, s, m, t) in enumerate(part):
            want = "AB"[list(sense[w]).index(s)]; g = got.get(str(k + 1))
            if g == want: ok += 1
            else: miss.append(f"{w}/{s}:{g} {t}")
    print(f"SENSES {model} {size} at a time: {ok}/{len(rows)} in {time.time()-t0:.0f} s"); [print("  MISS", m) for m in miss]
for size in (1, 8): many(size)
names = [l.rstrip("\n").split("|") for l in open(B + "names.txt") if l[0] != "#"]
q = lambda ns: "Below are names from a book. A computer voice will read them aloud and gets some wrong. For each name, write how an English narrator says it, spelled the way it sounds with simple English syllables joined by hyphens, like these:\nColonel | ker-nul\nPenelope | puh-nell-uh-pee\nSean | shawn\n\nReply with one line per name, in this form and nothing else: name | sound\n\n" + "\n".join(ns)
t = time.time(); got = {}
for i in range(0, len(names), 10):
    a, *_ = ask(q([n for n, _ in names[i:i+10]]), 260); got.update({k.strip(): v.strip() for k, v in re.findall(r"^\W*([^|\n]+)\|([^|\n]+)", a, re.M)})
print(f"NAMES {model} {time.time()-t:.0f} s"); [print("  NAME", n, "| want", r, "| said", got.get(n)) for n, r in names]
story = [l.strip() for l in open(B + "story.txt") if l.strip()]
src = open("app-code/app/src/main/java/com/emilioeh/voicenotes/ai/VoiceScript.kt").read()
body = src[src.index("private fun prompt"):src.index("Sentences:\\n")]; app = "".join(json.loads('"' + x + '"') for x in re.findall(r'append\("((?:[^"\\]|\\.)*)"\)', body) if "$" not in x)
for name, p in (("app", app),):
    t = time.time(); a, u, _ = ask(p + "Sentences:\n" + "\n".join(f"{i+1}. {s}" for i, s in enumerate(story)), 500, "You are a voice director preparing a text to be read aloud by a narrator. You never change the text; you only mark how each sentence should sound.")
    print(f"TONES {model} {name} {time.time()-t:.0f} s {u}"); m = {int(x[0]): x[1:] for x in re.findall(r"^\s*(\d+)\s*\|\s*(\w+)\s*\|\s*(\w+)\s*\|\s*(\w+)", a, re.M)}
    for i, s in enumerate(story): print("  TONE", m.get(i + 1), s[:90])
