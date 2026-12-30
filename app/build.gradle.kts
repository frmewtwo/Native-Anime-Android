plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val nativeAbi = providers.gradleProperty("nativeAbi").orElse("arm64-v8a").get()
require(nativeAbi in setOf("arm64-v8a", "x86_64")) { "Unsupported Android ABI: $nativeAbi" }

val releaseSigning = listOf(
    "STILL_KEYSTORE",
    "STILL_KEYSTORE_PASSWORD",
    "STILL_KEY_ALIAS",
    "STILL_KEY_PASSWORD",
).associateWith { providers.environmentVariable(it).orNull }
val signRelease = releaseSigning.values.any { it != null }
require(!signRelease || releaseSigning.values.all { !it.isNullOrEmpty() }) {
    "Provide all four Still release signing environment variables together."
}

android {
    namespace = "dev.nativeanime.alpha"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.nativeanime.alpha"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk.abiFilters += nativeAbi
    }
    androidResources {
        localeFilters += "en"
    }
    packaging {
        jniLibs.useLegacyPackaging = false
        resources.excludes += setOf(
            "DebugProbesKt.bin",
            "META-INF/*.kotlin_module",
        )
    }
    buildFeatures.compose = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    if (signRelease) {
        signingConfigs.create("privateRelease") {
            storeFile = file(releaseSigning.getValue("STILL_KEYSTORE")!!)
            storePassword = releaseSigning.getValue("STILL_KEYSTORE_PASSWORD")
            keyAlias = releaseSigning.getValue("STILL_KEY_ALIAS")
            keyPassword = releaseSigning.getValue("STILL_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            if (signRelease) signingConfig = signingConfigs.getByName("privateRelease")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("smoke") {
            initWith(getByName("release"))
            applicationIdSuffix = ".smoke"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    sourceSets.maybeCreate("smoke").assets.directories +=
        layout.buildDirectory.dir("generated/playbackAssets").get().asFile.path
    sourceSets.named("main") {
        assets.directories += layout.buildDirectory.dir("generated/native/assets").get().asFile.path
        jniLibs.directories += layout.buildDirectory.dir("generated/native/jniLibs").get().asFile.path
        kotlin.directories += layout.buildDirectory.dir("generated/native/kotlin").get().asFile.path
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material)
    implementation(libs.compose.animation)
    implementation(libs.core.splashscreen)
    implementation(libs.media3.player)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation(libs.media3.http)
    implementation(libs.media3.ui)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel.savedstate)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.coil.svg)
    implementation(libs.haze)
    implementation(libs.haze.blur)
    implementation(files(layout.buildDirectory.file("generated/native/libs/mpv-android-lib.jar")))
    implementation(libs.jna) {
        artifact {
            type = "aar"
        }
    }
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("net.java.dev.jna:jna:${libs.versions.jna.get()}@jar")
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
}


tasks.withType<Test>().configureEach {
    val hostNativeLibrary = rootProject.layout.projectDirectory.file("native/target/debug/libnative_anime_core.so")
    systemProperty("uniffi.component.native_anime_core.libraryOverride", hostNativeLibrary.asFile.absolutePath)
}
