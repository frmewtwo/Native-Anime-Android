# Preserve the classes accessed by JNA and the generated native dispatch.
-keep class com.sun.jna.** { *; }
-keep class uniffi.native_anime_core.** { *; }

# Preserve upstream mpv-android-lib JNI bridge classes accessed by libplayer.so.
-keep class is.xyz.mpv.** { *; }
-keep class dev.nativeanime.alpha.MpvEngineBridge { *; }

# JNA also ships optional desktop window helpers. The Android bridge never calls them.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
