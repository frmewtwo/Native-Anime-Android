# Native Media Engine Licenses (`libmpv_still` & Dependencies)

This directory builds the native `libmpv` playback engine for `Native-Anime-Android` (`still.`). The bundled FFmpeg build uses LGPL-3.0-or-later.
GPL-only components (such as FFmpeg `--enable-gpl`, `x264`, `x265`, etc.) are explicitly **omitted**.

## Components & Licenses

| Component | Version | License | Notes |
| --- | --- | --- | --- |
| `still_mpv_jni.cpp` | Local | MIT / Project License | Independent JNI bridge for `Native-Anime-Android` |
| `mpv` (`libmpv.so`) | `v0.42.0` | LGPL-2.1-or-later | Built with `-Dlibmpv=true -Dcplayer=false -Dgpl=false` |
| `FFmpeg` (`libavcodec`, `libavdevice`, `libavformat`, `libavutil`, `libswresample`, `libswscale`, `libavfilter`) | `n7.1.6` | LGPL-3.0-or-later | Configured with `--enable-version3 --disable-gpl --disable-nonfree`; MediaCodec and mbedTLS enabled |
| `libplacebo` | `v7.387.0` | LGPL-2.1-or-later | GPU video output renderer used by `vo=gpu` |
| `libass` | `0.17.4` | ISC | ASS/SSA/SRT subtitle rendering |
| `harfbuzz` | `10.4.0` | Old MIT | Text shaping for `libass` |
| `fribidi` | `1.0.16` | LGPL-2.1-or-later | Bidirectional text layout for `libass` |
| `libunibreak` | `6.1` | Zlib | Unicode line breaking for `libass` |
| `freetype2` | `2.13.3` | FTL / GPL-2.0 (dual-licensed; used under FTL) | Font rasterization |
| `fontconfig` | `2.16.0` | MIT-style | Font matching for `libass` |
| `libxml2` | `2.15.4` | MIT | XML parsing for fontconfig / playlists |
| `dav1d` | `1.5.1` | BSD-2-Clause | AV1 software decoder |
| `mbedtls` | `3.6.8` (or `3.6.x` LTS) | Apache-2.0 OR GPL-2.0-or-later (used under Apache-2.0) | TLS transport for FFmpeg HTTPS streams |
| `curl` (`libcurl`) | `8.12.1` | curl (MIT-like) | HTTP client support |
| `lua` | `5.2.4` | MIT | Scripting core required by `libmpv` |
| `libc++_shared.so` | NDK r28b | Apache-2.0 with LLVM Exception | Android NDK C++ shared runtime |

## Compliance Notes

- FFmpeg is configured with `--enable-version3 --disable-gpl --disable-nonfree` and mpv with `-Dgpl=false`. [FFmpeg licensing](https://ffmpeg.org/legal.html)
- All shared libraries are dynamically linked and packaged under `jniLibs/<abi>/` with 16 KiB ELF page alignment (`-Wl,-z,max-page-size=16384`).
- Source archives are fetched reproducibly by `scripts/build-mpv.sh` from official upstream release tarballs/tags.

Before distribution, verify the final APK’s license notices, corresponding source for the exact native builds, and any relinking or replacement obligations. The dependency manifest and 16 KiB checks cover different parts of that review.
