"""Turns AMI test meetings (one distant microphone, like a phone on the table) from the
diarizers-community/ami parquet file into NAME.wav + NAME.rttm pairs for speakers.py.

usage: python -I ami_prep.py FILE.parquet OUT_DIR HOW_MANY
"""
import io, sys
import pyarrow.parquet as pq
import soundfile as sf

src, out, n = sys.argv[1], sys.argv[2], int(sys.argv[3])
table = pq.read_table(src)
for i in range(min(n, table.num_rows)):
    row = {k: table.column(k)[i].as_py() for k in table.column_names}
    audio, sr = sf.read(io.BytesIO(row["audio"]["bytes"]), dtype="float32")
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    assert sr == 16000, sr
    name = f"ami{i}"
    sf.write(f"{out}/{name}.wav", audio, sr)
    with open(f"{out}/{name}.rttm", "w") as f:
        for s, e, k in zip(row["timestamps_start"], row["timestamps_end"], row["speakers"]):
            f.write(f"SPEAKER {name} 1 {s:.3f} {e - s:.3f} <NA> <NA> {k} <NA> <NA>\n")
    print(name, row["audio"].get("path"), round(len(audio) / sr), "s,", len(set(row["speakers"])), "speakers")
