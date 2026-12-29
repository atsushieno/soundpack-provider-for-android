plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
}

subprojects {
    group = "org.androidaudioplugin.soundpack"

    // Keep our launcher artwork out of the libraries consumed by other apps.
    plugins.withId("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            sourceSets.getByName("main") {
                res.directories.add("$rootDir/shared/app/res")
                assets.directories.add("$rootDir/shared/app/assets")
            }
        }
    }

    // Only public libraries get versioned archives and Maven publications.
    if (name.startsWith("soundpack-")) {
        apply(plugin = "maven-publish")
        plugins.withId("com.android.library") {
            // Prefix the standalone version with v so Gradle won't infer a Maven "release" classifier.
            extensions.configure<BasePluginExtension> {
                archivesName.set("${project.name}-v${libs.versions.soundpack.get()}")
            }
            extensions.configure<com.android.build.api.dsl.LibraryExtension> {
                publishing {
                    singleVariant("release") { withSourcesJar() }
                }
            }
            afterEvaluate {
                extensions.configure<PublishingExtension> {
                    publications {
                        create<MavenPublication>("release") {
                            from(components["release"])
                        }
                    }
                }
            }
        }
    }
}
