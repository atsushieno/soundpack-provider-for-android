plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.androidaudioplugin.soundpack.icon"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
}
