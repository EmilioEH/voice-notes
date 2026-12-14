"""Turns recordings from a diarizers-community parquet file (AMI meetings, CallHome calls)
into NAME.wav + NAME.rttm pairs at 16 kHz for speakers.py.

usage: python -I ami_prep.py FILE.parquet OUT_DIR HOW_MANY [PREFIX]
"""
import io, sys
from math import gcd
import pyarrow.parquet as pq
import soundfile as sf
from scipy.signal import resample_poly

src, out, n = sys.argv[1], sys.argv[2], int(sys.argv[3])
prefix = sys.argv[4] if len(sys.argv) > 4 else "ami"
table = pq.read_table(src)
for i in range(min(n, table.num_rows)):
    row = {k: table.column(k)[i].as_py() for k in table.column_names}
    audio, sr = sf.read(io.BytesIO(row["audio"]["bytes"]), dtype="float32")
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    if sr != 16000:
        g = gcd(sr, 16000)
        audio = resample_poly(audio, 16000 // g, sr // g).astype("float32")
        sr = 16000
    name = f"{prefix}{i}"
    sf.write(f"{out}/{name}.wav", audio, sr)
    with open(f"{out}/{name}.rttm", "w") as f:
        for s, e, k in zip(row["timestamps_start"], row["timestamps_end"], row["speakers"]):
            f.write(f"SPEAKER {name} 1 {s:.3f} {e - s:.3f} <NA> <NA> {k} <NA> <NA>\n")
    print(name, row["audio"].get("path"), round(len(audio) / sr), "s,", len(set(row["speakers"])), "speakers")
