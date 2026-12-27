# Preserve the classes accessed by JNA and the generated native dispatch.
-keep class com.sun.jna.** { *; }
-keep class uniffi.native_anime_core.** { *; }

# Preserve JNI bridge classes and callback methods accessed by native libmpv_still.so.
-keep class dev.nativeanime.alpha.MpvEngineBridge { *; }
-keep class dev.nativeanime.alpha.MpvNative { *; }
-keep interface dev.nativeanime.alpha.MpvNativeCallback { *; }
-keepclassmembers class * implements dev.nativeanime.alpha.MpvNativeCallback {
    void onPropertyFlag(java.lang.String, boolean);
    void onPropertyDouble(java.lang.String, double);
    void onPropertyLong(java.lang.String, long);
    void onPropertyString(java.lang.String, java.lang.String);
    void onTrackListJson(java.lang.String);
    void onMpvEvent(int, int, java.lang.String);
}

# JNA also ships optional desktop window helpers. The Android bridge never calls them.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
