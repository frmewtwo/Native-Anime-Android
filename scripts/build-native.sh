#!/bin/sh
set -eu

project=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
abi=${1:-arm64-v8a}
case "$abi" in
    arm64-v8a) rust_target=aarch64-linux-android ;;
    x86_64) rust_target=x86_64-linux-android ;;
    *) printf 'Unsupported Android ABI: %s\n' "$abi" >&2; exit 2 ;;
esac

generated="$project/app/build/generated/native"
cd "$project/native"

rustup target add "$rust_target"
cargo build --locked --lib
cargo run --locked --features bindgen --bin generate-bindings -- \
    generate --language kotlin --no-format --out-dir "$generated/kotlin" \
    target/debug/libnative_anime_core.so
if [ -n "${ANDROID_NDK_HOME:-}" ] && [ -z "${LIBCLANG_PATH:-}" ]; then
    LIBCLANG_PATH="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/lib"
    export LIBCLANG_PATH
fi
CARGO_NDK_PLATFORM=28 cargo ndk -t "$abi" -o "$generated/jniLibs" build --locked --release --lib

if [ "${STILL_SKIP_MPV:-0}" != "1" ]; then
    "$project/scripts/build-mpv.sh" "$abi"
fi

echo "=== Native JNI libraries for $abi ==="
for so in "$generated/jniLibs/$abi"/*.so; do
    [ -f "$so" ] || continue
    readelf -lW "$so" | grep -E "LOAD|File:" || true
    python3 - "$so" <<'PYEOF'
import subprocess, sys
path = sys.argv[1]
out = subprocess.check_output(["readelf", "-lW", path], text=True)
for line in out.splitlines():
    if line.strip().startswith("LOAD"):
        align_str = line.split()[-1]
        align = int(align_str, 16) if align_str.startswith("0x") else int(align_str)
        if align < 16384:
            raise SystemExit(f"ELF LOAD alignment < 16384 ({align_str}) in {path}: {line}")
print(f"Verified 16 KiB alignment: {path}")
PYEOF
done
