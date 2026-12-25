#!/usr/bin/env python3
"""
Signs the app without its key ever being on GitHub.

  apksig.py prepare <apk> <cert.der>              prints (base64) what has to be signed
  apksig.py attach  <apk> <cert.der> <sig> <out>  puts the signature (base64) in and writes the signed app

What has to be signed is a fingerprint of the app and the public certificate, so it's safe to print.
The signing itself happens somewhere private:  openssl dgst -sha256 -sign key.pem tosign | base64

This is Android's APK Signature Scheme v2 with RSA PKCS#1 v1.5 and SHA-256 (algorithm 0x0103). The app
needs Android 10 or later, which all read v2. `apksigner verify` checks the result in the workflow.
"""
import base64, hashlib, struct, subprocess, sys

ALG = 0x0103
V2 = 0x7109871A
MAGIC = b"APK Sig Block 42"
CHUNK = 1 << 20


def lp(b): return struct.pack("<I", len(b)) + b


def parts(apk):
    """The app's three parts: files, list of files, end record. A signature already there is left out."""
    data = memoryview(open(apk, "rb").read())
    end = bytes(data[-65557:]).rfind(b"PK\x05\x06")
    if end < 0: sys.exit("not an app file")
    end += max(0, len(data) - 65557)
    size, start = struct.unpack("<II", data[end + 12:end + 20])
    if start + size != end: sys.exit("the list of files isn't where it should be")
    files = start
    if bytes(data[start - 16:start]) == MAGIC:
        files = start - struct.unpack("<Q", data[start - 24:start - 16])[0] - 8
    return data[:files], data[start:end], bytearray(data[end:])


def digest(files, listing, end):
    e = bytearray(end)
    e[16:20] = struct.pack("<I", len(files))  # as if the list of files began where the signature goes
    leaves = []
    for part in (files, listing, e):
        for i in range(0, len(part), CHUNK):
            c = part[i:i + CHUNK]
            h = hashlib.sha256(b"\xa5" + struct.pack("<I", len(c))); h.update(c)
            leaves.append(h.digest())
    return hashlib.sha256(b"\x5a" + struct.pack("<I", len(leaves)) + b"".join(leaves)).digest()


def to_sign(p, cert):
    return lp(lp(struct.pack("<I", ALG) + lp(digest(*p)))) + lp(lp(cert)) + lp(b"")


def main():
    apk, cert = sys.argv[2], open(sys.argv[3], "rb").read()
    p = parts(apk)
    data = to_sign(p, cert)
    if sys.argv[1] == "prepare":
        print(base64.b64encode(data).decode())
        return
    pem = subprocess.run(["openssl", "x509", "-inform", "DER", "-pubkey", "-noout"], input=cert, capture_output=True, check=True).stdout
    pub = base64.b64decode(b"".join(l for l in pem.splitlines() if b"-----" not in l))
    sig = base64.b64decode(sys.argv[4])
    signer = lp(data) + lp(lp(struct.pack("<I", ALG) + lp(sig))) + lp(pub)
    value = lp(lp(signer))
    pair = struct.pack("<QI", len(value) + 4, V2) + value
    size = len(pair) + 24
    block = struct.pack("<Q", size) + pair + struct.pack("<Q", size) + MAGIC
    files, listing, end = p
    end[16:20] = struct.pack("<I", len(files) + len(block))
    with open(sys.argv[5], "wb") as f:
        for b in (files, block, listing, end): f.write(b)


main()
