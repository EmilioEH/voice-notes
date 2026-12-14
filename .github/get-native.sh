#!/usr/bin/env bash
# Puts the prebuilt Android libraries the app links in app/libs:
#  - sherpa-onnx (Parakeet speech to text, CAM++ voice model), which brings ONNX Runtime's libonnxruntime.so
#  - ONNX Runtime's Java API (runs the Nemotron speaker model). Only its classes and small JNI bridge are
#    packed: the libonnxruntime.so inside sherpa-onnx is the same 1.28.2 build, byte for byte.
set -euo pipefail
SHERPA_VERSION="${SHERPA_VERSION:-2.0.4}"
ORT_VERSION="1.28.2"
mkdir -p app/libs
curl -fsSL --retry 4 -o app/libs/sherpa-onnx.aar \
  "https://huggingface.co/csukuangfj2/sherpa-onnx-libs/resolve/main/android/aar/sherpa-onnx-${SHERPA_VERSION}.aar"
work=$(mktemp -d)
curl -fsSL --retry 4 -o "$work/ort.zip" \
  "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v${ORT_VERSION}/onnxruntime-android-${ORT_VERSION}.zip"
mkdir "$work/ort" "$work/aar"
unzip -q "$work/ort.zip" -d "$work/ort"
cp "$work/ort/classes.jar" "$work/ort/AndroidManifest.xml" "$work/aar/"
for abi in arm64-v8a x86_64; do
  mkdir -p "$work/aar/jni/$abi"
  cp "$work/ort/jni/$abi/libonnxruntime4j_jni.so" "$work/aar/jni/$abi/"
done
touch "$work/aar/R.txt"
rm -f app/libs/onnxruntime-java.aar
(cd "$work/aar" && zip -q -r "$OLDPWD/app/libs/onnxruntime-java.aar" .)
ls -l app/libs
unzip -l app/libs/sherpa-onnx.aar | grep -oE "jni/[^/]+/" | sort -u
