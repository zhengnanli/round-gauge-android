plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "dev.roundgauge.map"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "dev.roundgauge.map"
        findProperty("suffix")?.let { applicationIdSuffix = it.toString() } // -Psuffix=.test: an app beside the installed one
        minSdk = 33
        targetSdk = 36
        versionCode = 14
        versionName = "1.4.0"
        ndk { abiFilters += (findProperty("abi") ?: "arm64-v8a").toString() } // -Pabi=x86_64: for the emulator
    }
    buildTypes {
        // Not debuggable, so that Android runs it at full speed. The same key as the debug build: one replaces the other
        release { signingConfig = signingConfigs.getByName("debug") }
    }
    lint {
        fatal += "NewApi" // the release build stops at a call that Android 13 does not have
        checkDependencies = true
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.coroutines.core)
    implementation(libs.maplibre)
    implementation(libs.okhttp) // the one of MapLibre: its requests follow the rule of the driver too
}
