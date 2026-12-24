"""Speed check for the live text models (no phone): feeds a public sample in 100 ms pieces, as the
app does, and reports how fast each model runs against real time and how late each word shows up.
Numbers are from the build server's CPU, not the phone: compare the models with each other."""
import sys, time, wave, json
import numpy as np
import sherpa_onnx

def load(path):
    with wave.open(path) as w:
        assert w.getsampwidth() == 2
        rate = w.getframerate()
        a = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float32) / 32768
        if w.getnchannels() > 1: a = a.reshape(-1, w.getnchannels()).mean(1)
    return a, rate

def run(model_dir, wavs, threads=2, step=0.1):
    r = sherpa_onnx.OnlineRecognizer.from_transducer(
        tokens=f"{model_dir}/tokens.txt", encoder=f"{model_dir}/encoder.int8.onnx",
        decoder=f"{model_dir}/decoder.int8.onnx", joiner=f"{model_dir}/joiner.int8.onnx",
        num_threads=threads, sample_rate=16000, feature_dim=80, decoding_method="greedy_search",
    )
    out = []
    for p in wavs:
        a, rate = load(p)
        assert rate == 16000, rate
        s = r.create_stream()
        n = int(16000 * step)
        busy = 0.0
        clock = 0.0          # when the screen could show it: audio time, plus any time spent catching up
        seen = 0
        lags = []
        text = ""
        for i in range(0, len(a), n):
            chunk = a[i:i + n]
            t0 = time.perf_counter()
            s.accept_waveform(16000, chunk)
            while r.is_ready(s): r.decode_stream(s)
            res = r.get_result_all(s) if hasattr(r, "get_result_all") else None
            dt = time.perf_counter() - t0
            busy += dt
            audio_end = (i + len(chunk)) / 16000
            clock = max(clock, audio_end) + dt
            text = r.get_result(s)
            words = text.split()
            ts = list(getattr(res, "timestamps", []) or []) if res is not None else []
            # A word counts as shown once a later word has started (it's whole). Its lag is from the
            # moment it was said (its start time, from the model) to when it shows.
            toks = list(getattr(res, "tokens", []) or []) if res is not None else []
            starts = [ts[k] for k, t in enumerate(toks) if t.startswith("▁") or t.startswith(" ")] if ts and toks else []
            while seen < len(words) - 1:
                said = starts[seen] if seen < len(starts) else None
                if said is not None: lags.append(clock - said)
                seen += 1
        s.input_finished()
        while r.is_ready(s): r.decode_stream(s)
        dur = len(a) / 16000
        out.append(dict(file=p.split("/")[-1], seconds=round(dur, 2), rtf=round(busy / dur, 3),
                        lag_median=round(float(np.median(lags)), 2) if lags else None,
                        lag_p90=round(float(np.percentile(lags, 90)), 2) if lags else None,
                        text=r.get_result(s)))
    return out

if __name__ == "__main__":
    wavs = sys.argv[2:]
    for th in (1, 2):
        res = run(sys.argv[1], wavs, threads=th)
        print(json.dumps(dict(model=sys.argv[1], threads=th, results=res)))
