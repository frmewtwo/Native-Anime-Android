plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val nativeAbi = providers.gradleProperty("nativeAbi").orElse("arm64-v8a").get()
require(nativeAbi in setOf("arm64-v8a", "x86_64")) { "Unsupported Android ABI: $nativeAbi" }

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
    buildFeatures.compose = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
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
        jniLibs.directories += layout.buildDirectory.dir("generated/native/jniLibs").get().asFile.path
        kotlin.directories += layout.buildDirectory.dir("generated/native/kotlin").get().asFile.path
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material)
    implementation(libs.media3.player)
    implementation(libs.media3.hls)
    implementation(libs.media3.ui)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.jna) {
        artifact {
            type = "aar"
        }
    }
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
}
