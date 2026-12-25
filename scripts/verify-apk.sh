#!/bin/sh
set -eu

apk=$1
abi=${2:-arm64-v8a}
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK path}
build_tools="$sdk/build-tools/36.0.0"
ndk_bin="$sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin"

"$build_tools/apksigner" verify --print-certs "$apk"
"$build_tools/zipalign" -c -P 16 -v 4 "$apk"
python3 - "$apk" "$abi" "$ndk_bin/llvm-readelf" <<'PY'
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZIP_STORED, ZipFile

apk, abi, readelf = sys.argv[1:]
with ZipFile(apk) as archive, TemporaryDirectory() as tmp:
    libraries = [entry for entry in archive.infolist()
                 if entry.filename.startswith("lib/") and entry.filename.endswith(".so")]
    names = {Path(entry.filename).name for entry in libraries}
    assert {"libnative_anime_core.so", "libjnidispatch.so"} <= names, names
    assert all(Path(entry.filename).parts[1] == abi for entry in libraries), libraries
    for entry in libraries:
        assert entry.compress_type == ZIP_STORED, entry.filename
        extracted = Path(tmp, Path(entry.filename).name)
        extracted.write_bytes(archive.read(entry))
        headers = subprocess.check_output([readelf, "-lW", extracted], text=True)
        segments = [line.split() for line in headers.splitlines()
                    if line.lstrip().startswith("LOAD ")]
        assert segments, entry.filename
        for segment in segments:
            alignment = int(segment[-1], 16)
            offset, virtual_address = (int(value, 16) for value in segment[1:3])
            assert alignment >= 16384 and (offset - virtual_address) % 16384 == 0, segment
        print(f"{entry.filename}: ELF load segments support 16 KiB pages")
PY
