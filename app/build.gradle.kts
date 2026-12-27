plugins { alias(libs.plugins.android.application) }

android {
    namespace = "dev.roundgauge.map"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.roundgauge.map"
        minSdk = 33
        targetSdk = 36
        versionCode = 3
        versionName = "0.3"
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(libs.maplibre)
    implementation(libs.valhalla)
    implementation(libs.valhalla.config)
}
