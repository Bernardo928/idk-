// Vendored from termux/termux-app v0.118.0 (Apache License 2.0). See NOTICE.
plugins { alias(libs.plugins.android.library) }

val noNative = providers.gradleProperty("noNative").isPresent

android {
    namespace = "com.termux.terminal"
    compileSdk = 36
    ndkVersion = "29.0.13113456"
    defaultConfig {
        minSdk = 26
        ndk { abiFilters += "arm64-v8a" }
        if (!noNative) externalNativeBuild { ndkBuild { cFlags += listOf("-std=c11", "-Wall", "-Os", "-fno-stack-protector") } }
        consumerProguardFiles("proguard-rules.pro")
    }
    if (!noNative) externalNativeBuild { ndkBuild { path("src/main/jni/Android.mk") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
