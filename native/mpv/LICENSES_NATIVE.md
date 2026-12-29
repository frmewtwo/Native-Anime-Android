# Native Media Engine Licenses (`Spyou-MPV` / `mpv-android-lib` & Dependencies)

STILL (`Native-Anime-Android`) integrates a native Kotlin adaptation of [Spyou-MPV](https://github.com/Spyou/Spyou-MPV) backed by [`io.github.abdallahmehiz:mpv-android-lib:0.2.2`](https://repo.maven.apache.org/maven2/io/github/abdallahmehiz/mpv-android-lib-android/0.2.2/mpv-android-lib-android-0.2.2.aar) (verified SHA-256 `4436e94ed57bf67406c5442569ac513a0e3efc1bb99b71260d7b33d780be8044`).

The legacy custom JNI bridge (`still_mpv_jni.cpp`, `libmpv_still.so`, and `CMakeLists.txt`) has been **removed**.

## Components & Licenses

| Component | Version | License | Notes |
| --- | --- | --- | --- |
| `Spyou-MPV` adapter (`MpvFallback.kt`) | Commit `bf508c8d1408026993dcf06d2e5cf67441e419ba` | GPL-3.0 | Native Kotlin adaptation without Flutter plugin dependencies |
| `mpv-android-lib` (`libplayer.so`, `libmpv.so`, `classes.jar`) | `0.2.2` | GPL-3.0 | Upstream JNI wrapper (`is.xyz.mpv.MPV`) and mpv native runtime |
| `FFmpeg` (`libavcodec`, `libavdevice`, `libavfilter`, `libavformat`, `libavutil`, `libswresample`, `libswscale`) | Bundled in `0.2.2` | GPL-3.0 | Dynamically linked shared libraries packaged for the target ABI |
| `libc++_shared.so` | Bundled in `0.2.2` | Apache-2.0 with LLVM Exception | C++ standard library runtime |
| `subfont.ttf` / `cacert.pem` | Bundled in `0.2.2` | Upstream asset licenses | Extracted into `assets/mpv/` by `scripts/build-mpv.sh` |

## Compliance Notes

- Because `Spyou-MPV` and the bundled `mpv-android-lib:0.2.2` binaries are licensed under **GPL-3.0**, distribution of the APK must comply with GPL-3.0 copyright notice, license text, and corresponding source availability requirements.
- All packaged shared libraries under `lib/<abi>/` are verified for 16 KiB ELF `LOAD` alignment and resolved `NEEDED` dependencies by `scripts/verify-apk.sh`.
- No Flutter runtime libraries or duplicate MPV JNI bridges are packaged.

