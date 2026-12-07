#!/usr/bin/env python3
import pathlib
import sys
import zipfile

apk = pathlib.Path(sys.argv[1])
with zipfile.ZipFile(apk) as archive:
    names = set(archive.namelist())
    assert {"lib/arm64-v8a/libvad_jni.so"} <= names, "Voice activity detector missing"
    forbidden = ("onnx", "bergamot", "mlkit", "assets/ime/")
    assert not [name for name in names if any(part in name.lower() for part in forbidden)]
assert apk.stat().st_size <= 25 * 1024 * 1024, "ARM64 release exceeds 25 MiB"
print(f"{apk.name}: {apk.stat().st_size / 1024**2:.2f} MiB")
