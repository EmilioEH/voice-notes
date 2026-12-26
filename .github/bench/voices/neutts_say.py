"""Speaks each line of passage.txt with NeuTTS Mini 1 through its maker's own public demo."""
import base64, sys, time
import numpy as np
from gradio_client import Client

lines = [l.strip() for l in open(sys.argv[1]) if l.strip()]
c = Client("neuphonic/neutts-mini-1", verbose=False)
info = c.view_api(return_format="dict")
print({k: [p["parameter_name"] for p in v["parameters"]] for k, v in info["named_endpoints"].items()})
voice = None
for p in info["named_endpoints"]["/generate"]["parameters"]:
    print(p["parameter_name"], p.get("parameter_default"), str(p.get("type"))[:300])
    if p["label"] == "Voice":
        voice = p["parameter_default"]
print("voice:", voice)
for i, l in enumerate(lines):
    t0 = time.perf_counter()
    job = c.submit(l, "English", "Built-in voice", voice, None, "", "1234", api_name="/generate")
    job.result(timeout=120)
    feed = max((o[0] for o in job.outputs() if isinstance(o[0], list)), key=len)
    parts = [x for x in feed if "a" in x]
    pcm = np.frombuffer(b"".join(base64.b64decode(x["a"]) for x in parts), dtype="<i2").astype(np.float32) / 32767
    first = next(x["t"] for x in parts if x["a"])
    print(f"LINE {i} make {parts[-1]['t']:.3f} speech {len(pcm)/feed[0]['sr']:.3f} first {first:.3f} rate {feed[0]['sr']} (server's own clock; round trip {time.perf_counter()-t0:.1f})", flush=True)
    assert feed[0]["sr"] == 24000
    pcm.tofile(f"{sys.argv[2]}{i}.f32")
