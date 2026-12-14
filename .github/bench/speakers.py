"""Speaker-label benchmark: runs sherpa-onnx diarization (the same pipeline the app uses) on real
English meetings from the AMI corpus and reports the diarization error rate (DER) and how many
speakers it found, for one speaker embedding model across clustering thresholds.

usage: python -I speakers.py EMBEDDING.onnx SEGMENTATION.onnx DATA_DIR OUT.md THRESHOLDS...
DATA_DIR holds NAME.wav (16 kHz mono) and NAME.rttm for each meeting.
"""
import sys, time, pathlib
import numpy as np
import soundfile as sf
import sherpa_onnx
from pyannote.core import Annotation, Segment
from pyannote.metrics.diarization import DiarizationErrorRate

emb, seg, data, out = sys.argv[1:5]
thresholds = [float(t) for t in sys.argv[5:]]
meetings = sorted(p.stem for p in pathlib.Path(data).glob("*.wav"))


def load_rttm(path):
    ann = Annotation()
    for line in open(path):
        f = line.split()
        if f and f[0] == "SPEAKER":
            s, d = float(f[3]), float(f[4])
            ann[Segment(s, s + d)] = f[7]
    return ann


def gain(x):
    # The same evening-out the app does before transcribing: peak to about -1 dBFS, capped at 20x.
    peak = float(np.max(np.abs(x))) or 1.0
    return (x * min(0.89 / peak, 20.0)).astype(np.float32)


rows = []
for t in thresholds:
    cfg = sherpa_onnx.OfflineSpeakerDiarizationConfig(
        segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
            pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(model=seg), num_threads=4),
        embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=emb, num_threads=4),
        clustering=sherpa_onnx.FastClusteringConfig(num_clusters=-1, threshold=t),
        min_duration_on=0.3, min_duration_off=0.5,
    )
    sd = sherpa_onnx.OfflineSpeakerDiarization(cfg)
    metric = DiarizationErrorRate(collar=0.25)
    found, truth, secs = [], [], 0.0
    for m in meetings:
        audio, sr = sf.read(f"{data}/{m}.wav", dtype="float32", always_2d=True)
        audio = gain(audio.mean(axis=1))
        assert sr == sd.sample_rate, sr
        t0 = time.time()
        res = sd.process(audio).sort_by_start_time()
        secs += time.time() - t0
        hyp = Annotation()
        for r in res:
            hyp[Segment(r.start, r.end)] = f"s{r.speaker}"
        ref = load_rttm(f"{data}/{m}.rttm")
        metric(ref, hyp)
        found.append(len(hyp.labels()))
        truth.append(len(ref.labels()))
    der = abs(metric) * 100
    rows.append((t, der, found, truth, secs))
    print(f"threshold {t}: DER {der:.1f}%  speakers found {found} (true {truth})  {secs:.0f}s", flush=True)

name = pathlib.Path(emb).name
with open(out, "w") as f:
    f.write(f"### {name}\n\n| Threshold | DER | Speakers found | True | Time |\n|---|---|---|---|---|\n")
    for t, der, found, truth, secs in rows:
        f.write(f"| {t} | {der:.1f}% | {found} | {truth} | {secs:.0f}s |\n")
    best = min(rows, key=lambda r: r[1])
    f.write(f"\nBest: threshold {best[0]}, DER {best[1]:.1f}%\n")
