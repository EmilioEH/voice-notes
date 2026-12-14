# Speaker label benchmark (6 voxconverse recordings from file 0 1 2; DER with 0.25 s collar)

| Model | Threshold | DER | Speakers found | True | Time |
|---|---|---|---|---|---|
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto | 2.2% | [1, 2, 2, 2, 2, 3] | [1, 2, 2, 2, 2, 3] | 74s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.85:1.1:4 | 2.8% | [1, 2, 2, 2, 2, 4] | [1, 2, 2, 2, 2, 3] | 130s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.9:1.05:4 | 2.2% | [1, 2, 2, 2, 2, 3] | [1, 2, 2, 2, 2, 3] | 126s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.9:1.1:3 | 2.2% | [1, 2, 2, 2, 2, 3] | [1, 2, 2, 2, 2, 3] | 159s |
