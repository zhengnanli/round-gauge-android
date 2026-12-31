plugins { alias(libs.plugins.android.application) }

android {
    namespace = "dev.roundgauge.map"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.roundgauge.map"
        minSdk = 33
        targetSdk = 36
        versionCode = 12
        versionName = "1.3.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes {
        // Not debuggable, so that Android runs it at full speed. The same key as the debug build: one replaces the other
        release { signingConfig = signingConfigs.getByName("debug") }
    }
    lint { fatal += "NewApi" } // the release build stops at a call that Android 13 does not have
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(libs.maplibre)
    implementation(libs.okhttp) // the one of MapLibre: its requests go through Internet.java
    implementation(libs.valhalla)
    implementation(libs.valhalla.config)
}
