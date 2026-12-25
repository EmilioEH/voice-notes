#!/usr/bin/env bash
# Puts the prebuilt Android libraries the app links in app/libs:
#  - sherpa-onnx (Parakeet speech to text, CAM++ voice model), which brings ONNX Runtime's libonnxruntime.so
#  - ONNX Runtime's Java API (runs the Nemotron speaker model). Only its classes and small JNI bridge are
#    packed: the libonnxruntime.so inside sherpa-onnx is the same 1.28.2 build, byte for byte.
# Both are fixed to one exact file. The same address can hold a different file from one day to the next: on
# Dec 25 "2.0.4" was replaced by a build with ONNX Runtime 1.32.0, which the 1.28.2 Java bridge can't load, and
# speaker labels, search, folder ideas and links stopped working. To move on: change both together, then the sums.
set -euo pipefail
SHERPA_VERSION="${SHERPA_VERSION:-2.0.4}"
SHERPA_REVISION="d00ecd1fe7e4b35852e500c24ebcabdc4f0727d9"
SHERPA_SHA="af2f5401ab54a16d706b83d8cc10faf6c68afe33a03123b72eac4519687f0866"
ORT_VERSION="1.28.2"
ORT_SHA="01518867f78241138b6aa25925802e843a4fa9085af8d303d49e35bbb52aff4d"
mkdir -p app/libs
curl -fsSL --retry 4 -o app/libs/sherpa-onnx.aar \
  "https://huggingface.co/csukuangfj2/sherpa-onnx-libs/resolve/${SHERPA_REVISION}/android/aar/sherpa-onnx-${SHERPA_VERSION}.aar"
echo "$SHERPA_SHA  app/libs/sherpa-onnx.aar" | sha256sum -c -
work=$(mktemp -d)
curl -fsSL --retry 4 -o "$work/ort.zip" \
  "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v${ORT_VERSION}/onnxruntime-android-${ORT_VERSION}.zip"
echo "$ORT_SHA  $work/ort.zip" | sha256sum -c -
mkdir "$work/ort" "$work/aar"
unzip -q "$work/ort.zip" -d "$work/ort"
cp "$work/ort/classes.jar" "$work/ort/AndroidManifest.xml" "$work/aar/"
for abi in arm64-v8a x86_64; do
  mkdir -p "$work/aar/jni/$abi"
  cp "$work/ort/jni/$abi/libonnxruntime4j_jni.so" "$work/aar/jni/$abi/"
done
touch "$work/aar/R.txt"
rm -f app/libs/onnxruntime-java.aar
# The Java bridge only loads with the ONNX Runtime it was built for.
for abi in arm64-v8a x86_64; do
  unzip -p app/libs/sherpa-onnx.aar "jni/$abi/libonnxruntime.so" > "$work/ort-$abi.so"
  grep -aq "VERS_$ORT_VERSION" "$work/ort-$abi.so" || { echo "::error::ONNX Runtime isn't $ORT_VERSION for $abi"; exit 1; }
done
(cd "$work/aar" && zip -q -r "$OLDPWD/app/libs/onnxruntime-java.aar" .)
ls -l app/libs
unzip -l app/libs/sherpa-onnx.aar | grep -oE "jni/[^/]+/" | sort -u
