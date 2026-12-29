#!/bin/sh
set -eu

project=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
abi=${1:-arm64-v8a}
case "$abi" in
    arm64-v8a|x86_64) ;;
    *) printf 'Unsupported Android ABI: %s\n' "$abi" >&2; exit 2 ;;
esac

work="$project/native/mpv/build/spyou-0.2.2/$abi"
output="$project/app/build/generated/native/jniLibs/$abi"
asset_dir="$project/app/build/generated/native/assets/mpv"
libs_dir="$project/app/build/generated/native/libs"
mkdir -p "$work/lib" "$output" "$asset_dir" "$libs_dir"

download() {
    url=$1 mirror=$2 checksum=$3 file=$4
    if ! printf '%s  %s\n' "$checksum" "$file" | sha256sum -c --status 2>/dev/null; then
        if ! curl -fsSL --retry 2 -o "$file.tmp" "$url"; then
            curl -fsSL --retry 3 -o "$file.tmp" "$mirror"
        fi
        printf '%s  %s\n' "$checksum" "$file.tmp" | sha256sum -c
        mv "$file.tmp" "$file"
    fi
}

# Spyou-MPV uses io.github.abdallahmehiz:mpv-android-lib:0.2.2 (GPL-3.0).
artifact=mpv-android-lib-android-0.2.2.aar
download \
    "https://repo.maven.apache.org/maven2/io/github/abdallahmehiz/mpv-android-lib-android/0.2.2/$artifact" \
    "https://maven-central.storage-download.googleapis.com/maven2/io/github/abdallahmehiz/mpv-android-lib-android/0.2.2/$artifact" \
    4436e94ed57bf67406c5442569ac513a0e3efc1bb99b71260d7b33d780be8044 \
    "$work/$artifact"

rm -f "$output/libmpv_still.so"
unzip -jo "$work/$artifact" "jni/$abi/*.so" -d "$work/lib"
unzip -jo "$work/$artifact" assets/subfont.ttf -d "$asset_dir"
unzip -jo "$work/$artifact" assets/cacert.pem -d "$asset_dir"
unzip -p "$work/$artifact" classes.jar > "$libs_dir/mpv-android-lib.jar"

# Ship the full upstream mpv-android-lib runtime including libplayer.so (backing is.xyz.mpv.MPV).
for library in mpv player c++_shared avcodec avdevice avfilter avformat avutil swresample swscale; do
    install -m 644 "$work/lib/lib$library.so" "$output/"
done
