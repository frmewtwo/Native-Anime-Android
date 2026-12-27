#!/usr/bin/env bash
set -euo pipefail

project=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
abi=${1:-arm64-v8a}
case "$abi" in
    arm64-v8a|x86_64) ;;
    *) printf 'Unsupported Android ABI: %s\n' "$abi" >&2; exit 2 ;;
esac

ndk=${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-${ANDROID_HOME:?Set ANDROID_HOME}/ndk/28.2.13676358}}
work="$project/native/mpv/build/spyou-0.2.2/$abi"
output="$project/app/build/generated/native/jniLibs/$abi"
asset_dir="$project/app/build/generated/native/assets/mpv"
mkdir -p "$work/lib" "$work/include/mpv" "$work/include/libavcodec" "$output" "$asset_dir"

download() {
    local url=$1 checksum=$2 file=$3
    if ! printf '%s  %s\n' "$checksum" "$file" | sha256sum -c --status; then
        curl -fsSL --retry 3 -o "$file.tmp" "$url"
        printf '%s  %s\n' "$checksum" "$file.tmp" | sha256sum -c
        mv "$file.tmp" "$file"
    fi
}

# Spyou-MPV uses this Android variant of mpv-android-lib from Maven Central.
artifact=mpv-android-lib-android-0.2.2.aar
download "https://repo.maven.apache.org/maven2/io/github/abdallahmehiz/mpv-android-lib-android/0.2.2/$artifact" \
    4436e94ed57bf67406c5442569ac513a0e3efc1bb99b71260d7b33d780be8044 "$work/$artifact"
download https://raw.githubusercontent.com/mpv-player/mpv/v0.42.0/include/mpv/client.h \
    3da9b8c61c3fb4e2d76bd248cebf72f3ee830331411b71a76adbd5e05660cc50 "$work/include/mpv/client.h"
download https://raw.githubusercontent.com/FFmpeg/FFmpeg/n9.0.2/libavcodec/jni.h \
    f98405ffb7ba26665cde92daef33bc4371c91aa6c85b522b36864ed289600ebc "$work/include/libavcodec/jni.h"

unzip -jo "$work/$artifact" "jni/$abi/*.so" -d "$work/lib"
unzip -jo "$work/$artifact" assets/subfont.ttf -d "$asset_dir"
cmake -S "$project/native/mpv" -B "$work/bridge" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_shared \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DMPV_ARTIFACT_DIR="$work" \
    -DCMAKE_BUILD_TYPE=Release
cmake --build "$work/bridge"

# STILL owns the JNI client and the app's SurfaceView. libplayer.so is the
# unused upstream Kotlin wrapper, so ship only the media stack it uses.
for library in mpv c++_shared avcodec avdevice avfilter avformat avutil swresample swscale; do
    install -m 644 "$work/lib/lib$library.so" "$output/"
done
install -m 644 "$work/bridge/libmpv_still.so" "$output/"
