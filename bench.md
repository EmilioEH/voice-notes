# Speaker label benchmark (3 ami recordings from file 0; DER with 0.25 s collar)

| Model | Threshold | DER | Speakers found | True | Time |
|---|---|---|---|---|---|
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto | 16.9% | [5, 4, 5] | [4, 4, 4] | 838s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.85:1.1:4 | 16.9% | [5, 4, 5] | [4, 4, 4] | 1351s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.9:1.05:4 | 18.3% | [7, 5, 5] | [4, 4, 4] | 1050s |
| 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx | auto:0.9:1.1:3 | 16.9% | [5, 4, 5] | [4, 4, 4] | 830s |
