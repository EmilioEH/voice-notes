import urllib.request as u, hashlib
for n in ("https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-android-1.28.2.zip",):
    b=u.urlopen(n,timeout=120).read(); print("LIB zip", len(b), hashlib.sha256(b).hexdigest())
