#!/usr/bin/env python3
"""Makes the app's dictionary from the Open English WordNet. See README.md."""
import collections, csv, glob, os, struct, sys, zlib
import yaml

src, out = sys.argv[1] + "/src/yaml", sys.argv[2]
load = lambda p: yaml.load(open(p, encoding="utf-8"), Loader=yaml.CBaseLoader)
POS = {"n": "n", "v": "v", "a": "a", "s": "a", "r": "r", "e": "e"}
PER_POS, BLOCK = 8, 12_000

synsets = {}
for p in glob.glob(src + "/*.yaml"):
    if os.path.basename(p).startswith(("noun.", "verb.", "adj.", "adv.", "name.")):
        synsets.update(load(p))
clean = lambda s: " ".join(str(s).split()).replace("\u001e", "").replace("\u001f", "")
single = lambda w: " " not in w and any(c.isalpha() for c in w) and len(w) < 40

entries = collections.defaultdict(list)  # key: [(word, [sense])]
forms = collections.defaultdict(set)     # an irregular form: its words
for p in sorted(glob.glob(src + "/entries-*.yaml")):
    for word, kinds in load(p).items():
        word = str(word)
        if not single(word): continue
        senses = []
        for kind, e in kinds.items():
            pos = POS[kind[0]]
            for f in e.get("form", []):
                if single(f) and f.lower() != word.lower(): forms[f.lower()].add((word.lower(), pos))
            for s in e["sense"][:PER_POS]:
                y = synsets.get(s["synset"])
                if not y or not y.get("definition"): continue
                ex = [x if isinstance(x, str) else x.get("text", "") for x in y.get("example", [])]
                ex = [clean(x).strip('"“”') for x in ex]
                # An example with the word itself in it says more than one with another word for it.
                ex = next((x for x in ex if word.lower()[:max(3, len(word) - 2)] in x.lower() and len(x) < 160), "")
                like = [m for m in y.get("members", []) if m.lower().replace("our", "or") != word.lower().replace("our", "or")][:3]
                senses.append("\u001f".join([pos, clean(y["definition"][0]), ex, ", ".join(like)]))
        if senses: entries[word.lower()].append((word, senses))

for r in csv.reader(open(os.path.dirname(os.path.abspath(__file__)) + "/extra.tsv", encoding="utf-8"), delimiter="\t", quoting=csv.QUOTE_NONE):
    if not r or r[0].startswith("#"): continue
    word, pos, meaning, ex = r
    code = {"pronoun": "p", "preposition": "i", "conjunction": "c", "article": "t", "adverb": "r", "verb": "v"}[pos]
    sense = "\u001f".join([code, meaning, ex, ""])
    # These come first: "I" is a person before it's iodine, and "at" a place before it's money.
    there = entries[word.lower()]
    old = next((e for e in there if e[0] == word), None)
    if old: there.remove(old)
    there.insert(0, (word, [sense] + (old[1] if old else [])))

for f, words in forms.items():
    entries[f]  # a key even when the form has no meaning of its own
lines = []
for k in sorted(entries, key=lambda k: k.encode()):
    f = ",".join(f"{w}:{p}" for w, p in sorted(forms.get(k, [])))
    lines.append("\t".join([k, f] + ["\u001e".join([w] + senses) for w, senses in entries[k]]))

blocks, now, size = [], [], 0
for l in lines:
    now.append(l); size += len(l.encode())
    if size >= BLOCK: blocks.append(now); now, size = [], 0
if now: blocks.append(now)
# First how many blocks; for each, where it starts, how long it is packed and its first word; then the blocks.
head, body = b"", b""
for b in blocks:
    z = zlib.compressobj(9, zlib.DEFLATED, -15); d = z.compress("\n".join(b).encode()) + z.flush()
    first = b[0].split("\t")[0].encode()
    head += struct.pack(">IIH", len(body), len(d), len(first)) + first
    body += d
open(out, "wb").write(struct.pack(">II", len(blocks), len(head)) + head + body)
print(len(lines), "words,", sum(len(s) for v in entries.values() for _, s in v), "meanings,", len(blocks), "blocks,", os.path.getsize(out), "bytes; index", len(head))
