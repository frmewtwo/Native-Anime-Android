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

# Retain separate debug symbols before stripping the packaged Rust library.
symbols_dir="$project/app/build/outputs/native-debug-symbols/$abi"
mkdir -p "$symbols_dir"
rust_so="$generated/jniLibs/$abi/libnative_anime_core.so"
if [ -f "$rust_so" ]; then
    cp -f "$rust_so" "$symbols_dir/libnative_anime_core.so"
    strip_bin=""
    if [ -n "${ANDROID_NDK_HOME:-}" ] && [ -x "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" ]; then
        strip_bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
    elif command -v llvm-strip >/dev/null 2>&1; then
        strip_bin=$(command -v llvm-strip)
    fi
    if [ -n "$strip_bin" ]; then
        "$strip_bin" --strip-all "$rust_so"
        echo "Retained debug symbols at $symbols_dir/libnative_anime_core.so and stripped packaged binary."
    fi
fi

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
