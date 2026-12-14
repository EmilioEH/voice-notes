"""Turns recordings from a diarizers-community parquet file (AMI meetings, CallHome calls)
into NAME.wav + NAME.rttm pairs at 16 kHz for speakers.py.

usage: python -I ami_prep.py FILE.parquet OUT_DIR HOW_MANY [PREFIX] [MAX_SPEAKERS]
Recordings with more than MAX_SPEAKERS people are skipped. Existing PREFIXn files are kept.
"""
import io, sys
from math import gcd
import pyarrow.parquet as pq
import soundfile as sf
from scipy.signal import resample_poly

src, out, n = sys.argv[1], sys.argv[2], int(sys.argv[3])
prefix = sys.argv[4] if len(sys.argv) > 4 else "ami"
most = int(sys.argv[5]) if len(sys.argv) > 5 else 99
import os
taken = len([f for f in os.listdir(out) if f.startswith(prefix) and f.endswith(".wav")])
table = pq.read_table(src)
counts = [len(set(s)) for s in table.column("speakers").to_pylist()]
for i in range(table.num_rows):
    if taken >= n:
        break
    if counts[i] > most:
        continue
    row = {k: table.column(k)[i].as_py() for k in table.column_names}
    audio, sr = sf.read(io.BytesIO(row["audio"]["bytes"]), dtype="float32")
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    if sr != 16000:
        g = gcd(sr, 16000)
        audio = resample_poly(audio, 16000 // g, sr // g).astype("float32")
        sr = 16000
    name = f"{prefix}{taken}"
    taken += 1
    sf.write(f"{out}/{name}.wav", audio, sr)
    with open(f"{out}/{name}.rttm", "w") as f:
        for s, e, k in zip(row["timestamps_start"], row["timestamps_end"], row["speakers"]):
            f.write(f"SPEAKER {name} 1 {s:.3f} {e - s:.3f} <NA> <NA> {k} <NA> <NA>\n")
    print(name, row["audio"].get("path"), round(len(audio) / sr), "s,", len(set(row["speakers"])), "speakers")
