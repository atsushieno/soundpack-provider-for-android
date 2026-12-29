plugins {
    alias(libs.plugins.android.library)
}

version = libs.versions.soundpack.get()

android {
    namespace = "org.androidaudioplugin.soundpack.sdk"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":soundpack-contract"))
}
