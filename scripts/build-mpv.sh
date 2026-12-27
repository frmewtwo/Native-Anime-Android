#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
ABI=${1:-arm64-v8a}
API_LEVEL=28
CORES=$(nproc 2>/dev/null || echo 4)

case "$ABI" in
    arm64-v8a)
        NDK_TRIPLE="aarch64-linux-android"
        FF_ARCH="aarch64"
        FF_CPU="armv8-a"
        CPU_FAMILY="aarch64"
        CPU_NAME="aarch64"
        ;;
    x86_64)
        NDK_TRIPLE="x86_64-linux-android"
        FF_ARCH="x86_64"
        FF_CPU="generic"
        CPU_FAMILY="x86_64"
        CPU_NAME="x86_64"
        ;;
    *)
        echo "Unsupported Android ABI: $ABI" >&2
        exit 2
        ;;
esac

NDK_ROOT="${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-/opt/android-sdk/ndk/28.2.13676358}}"
if [ ! -d "$NDK_ROOT" ]; then
    echo "Android NDK not found at: $NDK_ROOT" >&2
    exit 1
fi

TOOLCHAIN=$(echo "$NDK_ROOT/toolchains/llvm/prebuilt/"*)
if [ ! -d "$TOOLCHAIN" ]; then
    echo "NDK LLVM toolchain not found under: $NDK_ROOT" >&2
    exit 1
fi

export PATH="$TOOLCHAIN/bin:$PATH"
CC_TRIPLE="${NDK_TRIPLE}${API_LEVEL}"
export CC="${CC_TRIPLE}-clang"
export CXX="${CC_TRIPLE}-clang++"
export AR="llvm-ar"
export NM="llvm-nm"
export RANLIB="llvm-ranlib"
export STRIP="llvm-strip"

MPV_ROOT="$PROJECT_DIR/native/mpv"
SRC_ROOT="$MPV_ROOT/sources"
BUILD_ROOT="$MPV_ROOT/build/$ABI"
PREFIX_DIR="$MPV_ROOT/prefix/$ABI"
JNI_OUT_DIR="$PROJECT_DIR/app/build/generated/native/jniLibs/$ABI"

mkdir -p "$SRC_ROOT" "$BUILD_ROOT" "$PREFIX_DIR" "$JNI_OUT_DIR"

if [ ! -e "$PREFIX_DIR/usr" ]; then
    ln -s . "$PREFIX_DIR/usr"
fi
if [ ! -e "$PREFIX_DIR/local" ]; then
    ln -s . "$PREFIX_DIR/local"
fi

mkdir -p "$PREFIX_DIR/lib/pkgconfig"
cat >"$PREFIX_DIR/lib/pkgconfig/zlib.pc" <<'ZLIBPC'
Name: zlib
Description: Android NDK sysroot zlib
Version: 1.3.0
Libs: -lz
Cflags:
ZLIBPC

export PKG_CONFIG_SYSROOT_DIR="$PREFIX_DIR"
export PKG_CONFIG_LIBDIR="$PREFIX_DIR/lib/pkgconfig:$PREFIX_DIR/share/pkgconfig"
export LDFLAGS="-Wl,-O1,--icf=safe -Wl,-z,max-page-size=16384"
export CFLAGS="-O2 -fPIC"
export CXXFLAGS="-O2 -fPIC"

cat >"$PREFIX_DIR/crossfile.txt" <<CROSSFILE
[built-in options]
buildtype = 'release'
default_library = 'static'
wrap_mode = 'nodownload'
prefix = '/usr/local'
c_args = ['-O2', '-fPIC']
cpp_args = ['-O2', '-fPIC']
c_link_args = ['-Wl,-O1,--icf=safe', '-Wl,-z,max-page-size=16384']
cpp_link_args = ['-Wl,-O1,--icf=safe', '-Wl,-z,max-page-size=16384']
[binaries]
c = '$CC'
cpp = '$CXX'
ar = 'llvm-ar'
nm = 'llvm-nm'
strip = 'llvm-strip'
pkgconfig = 'pkg-config'
pkg-config = 'pkg-config'
[host_machine]
system = 'android'
cpu_family = '$CPU_FAMILY'
cpu = '$CPU_NAME'
endian = 'little'
CROSSFILE

# Ensure required host build tools exist.
for tool in meson ninja nasm gperf autopoint libtoolize pkg-config cmake make git curl python3 readelf; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "Missing required host tool: $tool" >&2
        exit 1
    fi
done

V_MBEDTLS="v3.6.8"
V_DAV1D="1.5.1"
V_LIBXML2="v2.15.4"
V_FREETYPE="VER-2-13-3"
V_FRIBIDI="v1.0.16"
V_HARFBUZZ="10.4.0"
V_UNIBREAK="6.1"
V_FONTCONFIG="2.16.0"
V_LIBASS="0.17.4"
V_LUA="5.2.4"
V_LIBPLACEBO="v7.387.0"
V_CURL="8.12.1"
V_FFMPEG="n7.1.6"
V_MPV="v0.42.0"

clone_tag() {
    local url="$1"
    local tag="$2"
    local dest="$3"
    local extra="${4:-}"
    if [ ! -d "$dest/.git" ]; then
        rm -rf "$dest"
        git clone --depth 1 --branch "$tag" $extra "$url" "$dest"
    fi
}

fetch_tar() {
    local url="$1"
    local dest="$2"
    if [ ! -f "$dest/.extracted" ]; then
        rm -rf "$dest" "$dest.archive"
        mkdir -p "$dest"
        curl -fL --retry 3 "$url" -o "$dest.archive"
        tar -xf "$dest.archive" -C "$dest" --strip-components=1
        rm -f "$dest.archive"
        touch "$dest/.extracted"
    fi
}

is_built() {
    [ -f "$PREFIX_DIR/.built-$1" ]
}

mark_built() {
    touch "$PREFIX_DIR/.built-$1"
}

echo "=== [1/15] mbedtls ($V_MBEDTLS) ==="
if ! is_built mbedtls; then
    fetch_tar "https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.8/mbedtls-3.6.8.tar.bz2" "$SRC_ROOT/mbedtls"
    rm -rf "$BUILD_ROOT/mbedtls"
    cp -a "$SRC_ROOT/mbedtls" "$BUILD_ROOT/mbedtls"
    pushd "$BUILD_ROOT/mbedtls" >/dev/null
    if [[ "$NDK_TRIPLE" == "i686"* ]]; then
        ./scripts/config.py unset MBEDTLS_AESNI_C
    else
        ./scripts/config.py set MBEDTLS_AESNI_C
    fi
    ./scripts/config.py set MBEDTLS_PLATFORM_DEV_RANDOM '"/dev/urandom"'
    make CC="$CC" AR="$AR" RANLIB="$RANLIB" CFLAGS="-O2 -fPIC" -j"$CORES" no_test
    make DESTDIR="$PREFIX_DIR" install
    popd >/dev/null
    mark_built mbedtls
fi

echo "=== [2/15] dav1d ($V_DAV1D) ==="
if ! is_built dav1d; then
    clone_tag "https://code.videolan.org/videolan/dav1d.git" "$V_DAV1D" "$SRC_ROOT/dav1d"
    rm -rf "$BUILD_ROOT/dav1d"
    (
        unset CC CXX CFLAGS CXXFLAGS LDFLAGS
        meson setup "$BUILD_ROOT/dav1d" "$SRC_ROOT/dav1d" \
            --cross-file "$PREFIX_DIR/crossfile.txt" \
            -Denable_tests=false -Denable_tools=false -Dstack_alignment=16
        ninja -C "$BUILD_ROOT/dav1d" -j"$CORES"
        DESTDIR="$PREFIX_DIR" ninja -C "$BUILD_ROOT/dav1d" install
    )
    mark_built dav1d
fi

echo "=== [3/15] libxml2 ($V_LIBXML2) ==="
if ! is_built libxml2; then
    clone_tag "https://gitlab.gnome.org/GNOME/libxml2.git" "$V_LIBXML2" "$SRC_ROOT/libxml2"
    rm -rf "$BUILD_ROOT/libxml2"
    (
        unset CC CXX CFLAGS CXXFLAGS LDFLAGS
        meson setup "$BUILD_ROOT/libxml2" "$SRC_ROOT/libxml2" \
            --cross-file "$PREFIX_DIR/crossfile.txt" \
            -Dminimum=true -Dpush=enabled -Dreader=enabled -Dsax1=enabled -Diso8859x=enabled -Dpattern=enabled
        ninja -C "$BUILD_ROOT/libxml2" -j"$CORES"
        DESTDIR="$PREFIX_DIR" ninja -C "$BUILD_ROOT/libxml2" install
    )
    if ! grep -q "includedir}/libxml2" "$PREFIX_DIR/lib/pkgconfig/libxml-2.0.pc"; then
        sed -i 's|^Cflags:.*|Cflags: -I${includedir}/libxml2|' "$PREFIX_DIR/lib/pkgconfig/libxml-2.0.pc"
    fi
    mark_built libxml2
fi

echo "=== [4/15] freetype2 ($V_FREETYPE) ==="
if ! is_built freetype2; then
    clone_tag "https://gitlab.freedesktop.org/freetype/freetype.git" "$V_FREETYPE" "$SRC_ROOT/freetype2" "--recurse-submodules"
    rm -rf "$BUILD_ROOT/freetype2"
    (
        unset CC CXX CFLAGS CXXFLAGS LDFLAGS
        meson setup "$BUILD_ROOT/freetype2" "$SRC_ROOT/freetype2" \
            --cross-file "$PREFIX_DIR/crossfile.txt" \
            -Dharfbuzz=disabled -Dpng=disabled -Dzlib=system -Dbzip2=disabled -Dbrotli=disabled
        ninja -C "$BUILD_ROOT/freetype2" -j"$CORES"
        DESTDIR="$PREFIX_DIR" ninja -C "$BUILD_ROOT/freetype2" install
    )
    mark_built freetype2
fi

echo "=== [5/15] fribidi ($V_FRIBIDI) ==="
if ! is_built fribidi; then
    clone_tag "https://github.com/fribidi/fribidi.git" "$V_FRIBIDI" "$SRC_ROOT/fribidi"
    rm -rf "$BUILD_ROOT/fribidi"
    (
        unset CC CXX CFLAGS CXXFLAGS LDFLAGS
        meson setup "$BUILD_ROOT/fribidi" "$SRC_ROOT/fribidi" \
            --cross-file "$PREFIX_DIR/crossfile.txt" \
            -Dtests=false -Ddocs=false -Dbin=false
        ninja -C "$BUILD_ROOT/fribidi" -j"$CORES"
        DESTDIR="$PREFIX_DIR" ninja -C "$BUILD_ROOT/fribidi" install
    )
    mark_built fribidi
fi

echo "=== [6/15] harfbuzz ($V_HARFBUZZ) ==="
if ! is_built harfbuzz; then
    clone_tag "https://github.com/harfbuzz/harfbuzz.git" "$V_HARFBUZZ" "$SRC_ROOT/harfbuzz"
    rm -rf "$BUILD_ROOT/harfbuzz"
    (
        unset CC CXX CFLAGS CXXFLAGS LDFLAGS
        meson setup "$BUILD_ROOT/harfbuzz" "$SRC_ROOT/harfbuzz" \
            --cross-file "$PREFIX_DIR/crossfile.txt" \
            -Dtests=disabled -Ddocs=disabled -Dutilities=disabled \
            -Dfreetype=enabled -Dglib=disabled -Dgobject=disabled -Dicu=disabled
        ninja -C "$BUILD_ROOT/harfbuzz" -j"$CORES"
        DESTDIR="$PREFIX_DIR" ninja -C "$BUILD_ROOT/harfbuzz" install
    )
    mark_built harfbuzz
fi

echo "=== [7/15] libunibreak ($V_UNIBREAK) ==="
if ! is_built unibreak; then
    fetch_tar "https://github.com/adah1972/libunibreak/releases/download/libunibreak_${V_UNIBREAK//./_}/libunibreak-${V_UNIBREAK}.tar.gz" "$SRC_ROOT/unibreak"
    rm -rf "$BUILD_ROOT/unibreak"
    mkdir -p "$BUILD_ROOT/unibreak"
    pushd "$BUILD_ROOT/unibreak" >/dev/null
    "$SRC_ROOT/unibreak/configure" \
        --host="$NDK_TRIPLE" --prefix=/usr/local --with-pic \
        --enable-static --disable-shared
    make -j"$CORES"
    make DESTDIR="$PREFIX_DIR" install
    popd >/dev/null
    mark_built unibreak
fi

echo "=== [8/15] fontconfig ($V_FONTCONFIG) ==="
if ! is_built fontconfig; then
    clone_tag "https://gitlab.freedesktop.org/fontconfig/fontconfig.git" "$V_FONTCONFIG" "$SRC_ROOT/fontconfig"
    rm -rf "$BUILD_ROOT/fontconfig"
    (
        unset CC CXX CFLAGS CXXFLAGS LDFLAGS
        meson setup "$BUILD_ROOT/fontconfig" "$SRC_ROOT/fontconfig" \
            --cross-file "$PREFIX_DIR/crossfile.txt" \
            -Dtests=disabled -Ddoc=disabled -Dtools=disabled -Dnls=disabled \
            -Dxml-backend=libxml2
        ninja -C "$BUILD_ROOT/fontconfig" -j"$CORES"
        DESTDIR="$PREFIX_DIR" ninja -C "$BUILD_ROOT/fontconfig" install
    )
    mark_built fontconfig
fi

echo "=== [9/15] libass ($V_LIBASS) ==="
if ! is_built libass; then
    clone_tag "https://github.com/libass/libass.git" "$V_LIBASS" "$SRC_ROOT/libass"
    pushd "$SRC_ROOT/libass" >/dev/null
    [ -f configure ] || ./autogen.sh
    popd >/dev/null
    rm -rf "$BUILD_ROOT/libass"
    mkdir -p "$BUILD_ROOT/libass"
    pushd "$BUILD_ROOT/libass" >/dev/null
    asm_args="--enable-asm"
    [[ "$NDK_TRIPLE" == "arm"* ]] && asm_args=""
    "$SRC_ROOT/libass/configure" \
        --host="$NDK_TRIPLE" --prefix=/usr/local --with-pic $asm_args \
        --enable-static --disable-shared \
        --enable-libunibreak --enable-fontconfig
    make -j"$CORES"
    make DESTDIR="$PREFIX_DIR" install
    popd >/dev/null
    mark_built libass
fi

echo "=== [10/15] lua ($V_LUA) ==="
if ! is_built lua; then
    fetch_tar "https://www.lua.org/ftp/lua-${V_LUA}.tar.gz" "$SRC_ROOT/lua"
    rm -rf "$BUILD_ROOT/lua"
    cp -a "$SRC_ROOT/lua" "$BUILD_ROOT/lua"
    pushd "$BUILD_ROOT/lua" >/dev/null
    make CC="$CC" AR="$AR rc" RANLIB="$RANLIB" \
        MYCFLAGS="-O2 -fPIC -Dgetlocaledecpoint\(\)=\(46\) -Dlua_fseek" \
        PLAT=linux LUA_T= LUAC_T= -j"$CORES"
    make INSTALL=install INSTALL_TOP="$PREFIX_DIR" TO_BIN=/dev/null install
    mkdir -p "$PREFIX_DIR/lib/pkgconfig"
    make pc >"$PREFIX_DIR/lib/pkgconfig/lua.pc"
    cat >>"$PREFIX_DIR/lib/pkgconfig/lua.pc" <<'LUAPC'
Name: Lua
Description:
Version: ${version}
Libs: -L${libdir} -llua
Cflags: -I${includedir}
LUAPC
    popd >/dev/null
    mark_built lua
fi

echo "=== [11/15] libplacebo ($V_LIBPLACEBO) ==="
if ! is_built libplacebo; then
    clone_tag "https://github.com/haasn/libplacebo.git" "$V_LIBPLACEBO" "$SRC_ROOT/libplacebo" "--recursive"
    rm -rf "$BUILD_ROOT/libplacebo"
    (
        unset CC CXX CFLAGS CXXFLAGS LDFLAGS
        meson setup "$BUILD_ROOT/libplacebo" "$SRC_ROOT/libplacebo" \
            --cross-file "$PREFIX_DIR/crossfile.txt" \
            -Dvulkan=disabled -Ddemos=false -Dtests=false
        ninja -C "$BUILD_ROOT/libplacebo" -j"$CORES"
        DESTDIR="$PREFIX_DIR" ninja -C "$BUILD_ROOT/libplacebo" install
    )
    sed -i '/^Libs:/ s|$| -lc++_shared|' "$PREFIX_DIR/lib/pkgconfig/libplacebo.pc"
    mark_built libplacebo
fi

echo "=== [12/15] curl ($V_CURL) ==="
if ! is_built curl; then
    fetch_tar "https://curl.se/download/curl-${V_CURL}.tar.gz" "$SRC_ROOT/curl"
    rm -rf "$BUILD_ROOT/curl"
    mkdir -p "$BUILD_ROOT/curl"
    pushd "$BUILD_ROOT/curl" >/dev/null
    "$SRC_ROOT/curl/configure" \
        --host="$NDK_TRIPLE" --prefix=/usr/local \
        --with-mbedtls="$PREFIX_DIR" --without-libpsl \
        --disable-shared --enable-static --disable-debug \
        --disable-manual --disable-docs --disable-ares --disable-unix-sockets \
        --disable-tls-srp --disable-doh --disable-rtsp --disable-dict \
        --disable-telnet --disable-tftp --disable-pop3 --disable-imap \
        --disable-smb --disable-smtp --disable-gopher --disable-mqtt --disable-ntlm
    make -j"$CORES"
    make DESTDIR="$PREFIX_DIR" install
    popd >/dev/null
    mark_built curl
fi

echo "=== [13/15] ffmpeg ($V_FFMPEG) [LGPL mode] ==="
if ! is_built ffmpeg; then
    clone_tag "https://github.com/FFmpeg/FFmpeg.git" "$V_FFMPEG" "$SRC_ROOT/ffmpeg"
    rm -rf "$BUILD_ROOT/ffmpeg"
    mkdir -p "$BUILD_ROOT/ffmpeg"
    pushd "$BUILD_ROOT/ffmpeg" >/dev/null
    # Explicitly LGPL: NO --enable-gpl, NO --enable-nonfree.
    "$SRC_ROOT/ffmpeg/configure" \
        --target-os=android --enable-cross-compile \
        --cross-prefix="${NDK_TRIPLE}-" --cc="$CC" --cxx="$CXX" \
        --pkg-config=pkg-config --nm=llvm-nm --ar=llvm-ar --ranlib=llvm-ranlib --strip=llvm-strip \
        --arch="$FF_ARCH" --cpu="$FF_CPU" \
        --prefix=/usr/local \
        --extra-cflags="-I$PREFIX_DIR/include -O2 -fPIC" \
        --extra-ldflags="-L$PREFIX_DIR/lib $LDFLAGS" \
        --enable-jni --enable-mediacodec --enable-mbedtls --enable-libdav1d --enable-libxml2 \
        --disable-vulkan --disable-static --enable-shared \
        --enable-version3 --disable-gpl --disable-nonfree \
        --disable-stripping --disable-doc --disable-programs \
        --disable-muxers --disable-encoders --disable-devices \
        --enable-encoder=mjpeg,png \
        --enable-muxer=mov,matroska,mpegts
    make -j"$CORES"
    make DESTDIR="$PREFIX_DIR" install
    popd >/dev/null
    mark_built ffmpeg
fi

echo "=== [14/15] mpv ($V_MPV) [LGPL libmpv] ==="
if ! is_built mpv; then
    clone_tag "https://github.com/mpv-player/mpv.git" "$V_MPV" "$SRC_ROOT/mpv"
    rm -rf "$BUILD_ROOT/mpv"
    (
        unset CC CXX CFLAGS CXXFLAGS LDFLAGS
        meson setup "$BUILD_ROOT/mpv" "$SRC_ROOT/mpv" \
            --cross-file "$PREFIX_DIR/crossfile.txt" \
            --default-library shared \
            -Dgpl=false -Diconv=disabled -Dlua=enabled -Dlibcurl=enabled \
            -Dlibmpv=true -Dcplayer=false -Dmanpage-build=disabled \
            -Dandroid-media-ndk=enabled
        ninja -C "$BUILD_ROOT/mpv" -j"$CORES"
        DESTDIR="$PREFIX_DIR" ninja -C "$BUILD_ROOT/mpv" install
    )
    mark_built mpv
fi

echo "=== [15/15] libmpv_still.so JNI bridge ==="
rm -rf "$BUILD_ROOT/still_mpv_jni"
cmake -S "$MPV_ROOT" -B "$BUILD_ROOT/still_mpv_jni" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK_ROOT/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" \
    -DANDROID_PLATFORM="android-$API_LEVEL" \
    -DANDROID_STL="c++_shared" \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DMPV_PREFIX_DIR="$PREFIX_DIR" \
    -DCMAKE_BUILD_TYPE=Release
cmake --build "$BUILD_ROOT/still_mpv_jni" --parallel "$CORES"

echo "=== Packaging shared libraries into $JNI_OUT_DIR ==="
cp -L "$PREFIX_DIR/lib/libmpv.so" "$JNI_OUT_DIR/libmpv.so"
for ff in libavcodec.so libavdevice.so libavfilter.so libavformat.so libavutil.so libswresample.so libswscale.so; do
    if [ -f "$PREFIX_DIR/lib/$ff" ]; then
        cp -L "$PREFIX_DIR/lib/$ff" "$JNI_OUT_DIR/$ff"
    fi
done
cp -L "$BUILD_ROOT/still_mpv_jni/libmpv_still.so" "$JNI_OUT_DIR/libmpv_still.so"
cp -L "$TOOLCHAIN/sysroot/usr/lib/$NDK_TRIPLE/libc++_shared.so" "$JNI_OUT_DIR/libc++_shared.so"

echo "=== Verifying 16 KiB ELF page alignment (readelf -lW) ==="
for so in "$JNI_OUT_DIR"/*.so; do
    "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$so" 2>/dev/null || true
    bad=$(readelf -lW "$so" | awk '/LOAD/ { align=$NF; gsub(/^0x/, "", align); if (strtonum("0x" align) < 16384) print $0 }' || true)
    # Fallback portable hex check via python3 if awk lacks strtonum
    python3 - "$so" <<'PYEOF'
import subprocess, sys
path = sys.argv[1]
out = subprocess.check_output(["readelf", "-lW", path], text=True)
loads = [line for line in out.splitlines() if line.strip().startswith("LOAD")]
assert loads, f"No LOAD segments in {path}"
for line in loads:
    align_str = line.split()[-1]
    align = int(align_str, 16) if align_str.startswith("0x") else int(align_str)
    if align < 16384:
        raise SystemExit(f"ELF LOAD alignment < 16384 ({align_str}) in {path}: {line}")
print(f"OK 16KiB aligned: {path} (align={loads[0].split()[-1]})")
PYEOF
done
