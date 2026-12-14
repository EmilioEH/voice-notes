"""Speaker-label benchmark: runs sherpa-onnx diarization (the same pipeline the app uses) on real
English meetings and reports the diarization error rate (DER) and how many speakers it found,
for one speaker embedding model and one clustering threshold.

usage: python -I speakers.py EMBEDDING.onnx SEGMENTATION.onnx DATA_DIR OUT.tsv THRESHOLD
THRESHOLD is a number, or "known" to give the model the true number of speakers.
DATA_DIR holds NAME.wav (16 kHz mono) and NAME.rttm for each meeting.
"""
import sys, time, pathlib
import numpy as np
import soundfile as sf
import sherpa_onnx
from pyannote.core import Annotation, Segment
from pyannote.metrics.diarization import DiarizationErrorRate

emb, seg, data, out, th = sys.argv[1:6]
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
    # The app's AudioLevel: louder frames to about -20 dBFS, at most 10x, peak under 0.95, never down.
    n = len(x) // 1600 * 1600
    rms = np.sqrt((x[:n].reshape(-1, 1600) ** 2).mean(axis=1))
    speech, peak = float(np.percentile(rms, 90)), float(np.max(np.abs(x)))
    if speech <= 1e-5 or peak <= 0:
        return x
    return (x * max(1.0, min(0.1 / speech, 10.0, 0.95 / peak))).astype(np.float32)


metric = DiarizationErrorRate(collar=0.25)
found, truth, secs = [], [], 0.0
for m in meetings:
    ref = load_rttm(f"{data}/{m}.rttm")
    n = len(ref.labels())
    def run(clusters, threshold):
        cfg = sherpa_onnx.OfflineSpeakerDiarizationConfig(
            segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
                pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(model=seg), num_threads=4),
            embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=emb, num_threads=4),
            clustering=sherpa_onnx.FastClusteringConfig(num_clusters=clusters, threshold=threshold),
            min_duration_on=0.3, min_duration_off=0.5,
        )
        sd = sherpa_onnx.OfflineSpeakerDiarization(cfg)
        assert sr == sd.sample_rate, sr
        return sd.process(audio).sort_by_start_time()
    audio, sr = sf.read(f"{data}/{m}.wav", dtype="float32", always_2d=True)
    audio = gain(audio.mean(axis=1))
    t0 = time.time()
    if th == "known":
        res = run(n, 0.5)
    elif th.startswith("auto"):
        # The app's two passes: strict first (keeps 2 or 3 people apart), looser again when that
        # finds more than MOST people, as a far-off phone in a meeting does. auto:STRICT:LOOSE:MOST
        _, strict, loose, most = (th.split(":") + ["0.9", "1.1", "4"])[:4] if ":" in th else ("auto", "0.9", "1.1", "4")
        res = run(-1, float(strict))
        if len({r.speaker for r in res}) > int(most):
            res = run(-1, float(loose))
    else:
        res = run(-1, float(th))
    secs += time.time() - t0
    hyp = Annotation()
    for r in res:
        hyp[Segment(r.start, r.end)] = f"s{r.speaker}"
    metric(ref, hyp)
    found.append(len(hyp.labels()))
    truth.append(n)
der = abs(metric) * 100
line = f"{pathlib.Path(emb).name}\t{th}\t{der:.1f}\t{found}\t{truth}\t{secs:.0f}"
print(line)
open(out, "w").write(line + "\n")
