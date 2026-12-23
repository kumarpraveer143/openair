#!/usr/bin/env python3
"""Gets the few parts of Google's Android SDK that tools/build.sh needs, from dl.google.com only.

By running it you accept the Android SDK licence. Each file is checked against the checksum in Google's own list.
Usage: tools/get-sdk.py <folder>
"""
import hashlib, os, shutil, sys, urllib.request, xml.etree.ElementTree as ET, zipfile

BASE = "https://dl.google.com/android/repository/"
WANT = {"platforms;android-36": "platforms/android-36", "build-tools;36.0.0": "build-tools/36.0.0", "platform-tools": "platform-tools"}

def main(root):
    os.makedirs(root, exist_ok=True)
    tree = ET.fromstring(urllib.request.urlopen(BASE + "repository2-3.xml", timeout=60).read())
    for p in tree.iter("remotePackage"):
        where = WANT.pop(p.get("path"), None)
        if where is None:
            continue
        for a in p.iter("archive"):
            if a.findtext("host-os") not in (None, "linux"):
                continue
            c = a.find("complete")
            kind = c.find("checksum").get("type") or "sha1"
            data = urllib.request.urlopen(BASE + c.findtext("url"), timeout=300).read()
            if hashlib.new(kind.replace("-", ""), data).hexdigest() != c.findtext("checksum"):
                sys.exit("The checksum of " + c.findtext("url") + " is wrong.")
            unpack(data, os.path.join(root, where))
            print(p.get("path"), "->", where)
            break
    if WANT:
        sys.exit("Not in Google's list: " + ", ".join(WANT))

def unpack(data, target):
    import io
    if os.path.exists(target):
        print("already there:", target); return
    tmp = target + ".new"
    shutil.rmtree(tmp, ignore_errors=True)
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        for i in z.infolist():
            out = z.extract(i, tmp)
            mode = i.external_attr >> 16
            if mode and not i.is_dir():
                os.chmod(out, mode & 0o777 | 0o600)
    inner = os.listdir(tmp)  # One folder inside, whose name changes between versions.
    os.makedirs(os.path.dirname(target), exist_ok=True)
    os.rename(os.path.join(tmp, inner[0]), target)
    shutil.rmtree(tmp, ignore_errors=True)

if len(sys.argv) != 2:
    sys.exit(__doc__)
main(sys.argv[1])
