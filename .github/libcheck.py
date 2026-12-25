import json, urllib.request as u, hashlib, zipfile, re, io, os
H="https://huggingface.co"; P="csukuangfj2/sherpa-onnx-libs"; F="android/aar/sherpa-onnx-2.0.4.aar"
GOOD="af2f5401ab54a16d706b83d8cc10faf6c68afe33a03123b72eac4519687f0866"
def get(url, data=None):
    r=u.Request(url, data=json.dumps(data).encode() if data else None, headers={"content-type":"application/json"} if data else {})
    return u.urlopen(r, timeout=120).read()
commits=[]
for p in range(0,4):
    c=json.loads(get(f"{H}/api/models/{P}/commits/main?limit=100&p={p}"))
    commits+=c
    if len(c)<100: break
print("commits", len(commits))
last=None; good=None; new=None
for c in commits[:150]:
    try: i=json.loads(get(f"{H}/api/models/{P}/paths-info/{c['id']}", {"paths":[F]}))
    except Exception as e: print("?", c['id'][:12], e); continue
    sha=(i[0].get("lfs") or {}).get("oid") if i else None
    if sha!=last or last is None: print("LIB", c['id'], c['date'], [a.get('user') for a in c.get('authors',[])], re.sub(r"\s+"," ",c['title'])[:80], (sha or "none")[:16], i[0]['size'] if i else "")
    last=sha
    if sha==GOOD: good=c['id']
    elif sha and not new: new=c['id']
    if sha is None: break
print("LIB good revision", good)
def load(rev):
    b=get(f"{H}/{P}/resolve/{rev}/{F}"); print("LIB", rev[:12], len(b), hashlib.sha256(b).hexdigest()); return zipfile.ZipFile(io.BytesIO(b))
def ver(b): return sorted({m.decode() for m in re.findall(rb"(?<![\d.])1\.\d{2}\.\d(?![\d.])", b)})[:8], sorted({m.decode() for m in re.findall(rb"VERS_[\d.]+", b)})[:4]
if good and new:
    a,b=load(good),load(new)
    A={i.filename:i for i in a.infolist()}; B={i.filename:i for i in b.infolist()}
    for n in sorted(set(A)|set(B)):
        if n.endswith('/'): continue
        x=a.read(n) if n in A else b""; y=b.read(n) if n in B else b""
        print("LIB", "same" if x==y else "DIFF", n, len(x), len(y), hashlib.sha256(x).hexdigest()[:10], hashlib.sha256(y).hexdigest()[:10])
        if "onnxruntime" in n and "arm64" in n or "onnxruntime" in n and "x86_64" in n: print("LIB    versions", ver(x), ver(y))
    ja,jb=(zipfile.ZipFile(io.BytesIO(z.read("classes.jar"))) for z in (a,b))
    sa,sb=set(ja.namelist()),set(jb.namelist())
    print("LIB classes only in new", sorted(sb-sa)[:60]); print("LIB classes only in good", sorted(sa-sb)[:60])
    print("LIB changed classes", [n for n in sorted(sa&sb) if ja.read(n)!=jb.read(n)][:60])
    print("LIB manifest good", re.findall(rb"uses-permission[^>]*", a.read("AndroidManifest.xml")), "new", re.findall(rb"uses-permission[^>]*", b.read("AndroidManifest.xml")))
