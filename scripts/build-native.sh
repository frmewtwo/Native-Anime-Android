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
CARGO_NDK_PLATFORM=28 cargo ndk -t "$abi" -o "$generated/jniLibs" build --locked --release --lib
