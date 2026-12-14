# Speaker label benchmark (3 ami recordings from file 1; DER with 0.25 s collar)

| Model | Threshold | DER | Speakers found | True | Time |
|---|---|---|---|---|---|
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto | 20.3% | [4, 4, 6] | [4, 4, 4] | 1028s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.85:1.1:4 | 20.3% | [4, 4, 6] | [4, 4, 4] | 641s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.9:1.05:4 | 22.5% | [5, 4, 6] | [4, 4, 4] | 1193s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.9:1.1:3 | 20.3% | [4, 4, 6] | [4, 4, 4] | 1455s |
