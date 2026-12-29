plugins {
    alias(libs.plugins.android.library)
}

version = libs.versions.soundpack.get()

// Used from device tests (androidTest) of providers and clients, here and in pack repositories.
android {
    namespace = "org.androidaudioplugin.soundpack.testkit"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":soundpack-common"))

    // The browser fixtures need their own local provider authority, separate from the folder tests.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
