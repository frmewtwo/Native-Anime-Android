# Preserve reflection metadata required by UniFFI/JNA/MPV bridges under full R8 optimization.
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations

# Preserve the classes accessed by JNA and the generated native dispatch.
-keep class com.sun.jna.** { *; }
-keep class uniffi.native_anime_core.** { *; }

# Preserve upstream mpv-android-lib JNI bridge classes accessed by libplayer.so.
-keep class is.xyz.mpv.** { *; }
-keep class dev.nativeanime.alpha.MpvEngineBridge { *; }

# Preserve Discord Android IPC AIDL Binder stubs/proxies under R8 optimization.
-keep class com.discord.socialsdk.rpc.** { *; }

# Strip debug/verbose log calls from optimized release builds while keeping info/warn/error diagnostics.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# JNA also ships optional desktop window helpers. The Android bridge never calls them.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
