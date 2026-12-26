"""Speaks each line of passage.txt with Gradium's Phonon 31M (Apache 2.0) through Transformers."""
import sys, time
import numpy as np, torch
from huggingface_hub import hf_hub_download
from safetensors.torch import load_file
from transformers import AutoProcessor, GradiumPhononTTSForConditionalGeneration

lines = [l.strip() for l in open(sys.argv[1]) if l.strip()]
torch.set_num_threads(4)
MID = "gradium/phonon-31m-en"
t0 = time.perf_counter()
proc = AutoProcessor.from_pretrained(MID)
model = GradiumPhononTTSForConditionalGeneration.from_pretrained(MID)
# Harper, a US English catalogue voice (Apache 2.0)
voice = load_file(hf_hub_download("gradium/phonon-voices", "voices/4SZHfMpw-p46Ywgs.safetensors"))["speaker_wavs"][0].T.float()
print(f"LOAD {time.perf_counter()-t0:.3f}")

def say(text, **kw):
    conv = [{"role": "user", "content": [{"type": "audio"}, {"type": "text", "text": text}]}]
    inp = proc.apply_chat_template(conv, tokenize=True, return_dict=True, add_generation_prompt=True,
                                   processor_kwargs={"audio_prompt_latents": [voice]})
    with torch.inference_mode():
        out = model.generate(**inp, **kw)
        audio = proc.decode(out.audio_latents, out.audio_latents_mask)
    a = audio[0] if isinstance(audio, (list, tuple)) else audio
    return np.asarray(a.detach().cpu() if torch.is_tensor(a) else a, dtype=np.float32).reshape(-1)

torch.manual_seed(1234)
say("Hello there.")  # the first call also sets things up
try:
    for k in (0, 1):
        t0 = time.perf_counter(); a = say(lines[k], max_new_tokens=6); dt = time.perf_counter() - t0
        print(f"FIRST line {k}: {len(a)/24000:.2f} s of speech after {dt:.3f} s")
except Exception as e:
    print("first-sound probe failed:", repr(e))
for i, l in enumerate(lines):
    torch.manual_seed(1234)
    t0 = time.perf_counter(); a = say(l); dt = time.perf_counter() - t0
    a.tofile(f"{sys.argv[2]}{i}.f32")
    print(f"LINE {i} make {dt:.3f} speech {len(a)/24000:.3f}", flush=True)
