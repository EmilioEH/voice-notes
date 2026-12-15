#!/usr/bin/env bash
# Gets the search model's word list and writes the token ids Hugging Face's own tokenizer gives for a
# set of tricky texts, so WordPieceTest can check the app's tokenizer against it (app/build/search-vocab).
set -euo pipefail
out=app/build/search-vocab
mkdir -p "$out"
curl -fsSL --retry 4 -o "$out/vocab.txt" \
  "https://huggingface.co/Snowflake/snowflake-arctic-embed-m-v1.5/resolve/main/vocab.txt"
python3 -m pip install -q "tokenizers>=0.20" >/dev/null
python3 - "$out" <<'PY'
import sys
from tokenizers import BertWordPieceTokenizer
d = sys.argv[1]
tok = BertWordPieceTokenizer(f"{d}/vocab.txt", lowercase=True, strip_accents=None, clean_text=True, handle_chinese_chars=True)
texts = [
    "Represent this sentence for searching relevant passages: when did Anthony say he'd get that done?",
    "Okay, let's talk about the launch. I think we can ship the beta on Friday.",
    "Café naïve résumé — “smart quotes” and ‘single’ ones… plus 3.5% off, $1,299.00!",
    "Speaker 2: uh, yeah, um... I'll send it by 5pm tomorrow (Dec 16th) #todo @Ana",
    "Hyper-parameter tuning: e-mail co-op state-of-the-art x2 x86_64 COVID-19",
    "Emojis 😀 and symbols ★ ✓ → and tabs\tand\nnewlines and  double  spaces",
    "日本語のテキスト and Ελληνικά and Русский текст",
    "unaffable antidisestablishmentarianism pneumonoultramicroscopicsilicovolcanoconiosis",
    "a" * 120 + " end",
]
import base64
# One case a line: the text in base64, a tab, then the ids.
with open(f"{d}/golden.txt", "w") as f:
    for t in texts:
        f.write(base64.b64encode(t.encode()).decode() + "\t" + " ".join(map(str, tok.encode(t).ids)) + "\n")
print("wrote", len(texts), "golden token lists")
PY
