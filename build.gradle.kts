plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
}

subprojects {
    group = "org.androidaudioplugin.soundpack"

    // Keep our launcher artwork out of the libraries consumed by other apps.
    plugins.withId("com.android.application") {
        dependencies.add("implementation", project(":app-icon"))
    }

    // Prefix the standalone version with v so Gradle won't infer a Maven "release" classifier.
    plugins.withId("com.android.library") {
        extensions.configure<BasePluginExtension> {
            archivesName.set("${project.name}-v${libs.versions.soundpack.get()}")
        }
    }

    // Only the public Soundpack libraries participate in publishToMavenLocal.
    if (name.startsWith("soundpack-")) {
        apply(plugin = "maven-publish")
        plugins.withId("com.android.library") {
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
