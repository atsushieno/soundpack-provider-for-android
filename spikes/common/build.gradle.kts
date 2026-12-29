plugins {
    alias(libs.plugins.android.library)
}

version = libs.versions.soundpack.get()

android {
    namespace = "org.androidaudioplugin.soundpack.spike"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
