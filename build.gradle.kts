import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.dokka) apply false
    alias(libs.plugins.vanniktech.maven.publish) apply false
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
    plugins.withId("com.vanniktech.maven.publish") {
        // Prefix the standalone version with v so Gradle won't infer a Maven "release" classifier.
        extensions.configure<BasePluginExtension> {
            archivesName.set("${project.name}-v${libs.versions.soundpack.get()}")
        }

        val repositoryUrl = "https://github.com/atsushieno/soundpack-provider-for-android"
        extensions.configure<MavenPublishBaseExtension> {
            publishToMavenCentral()
            if (providers.gradleProperty("mavenCentralUsername").isPresent) {
                signAllPublications()
            }
            pom {
                name.set(project.name)
                description.set(project.description)
                url.set(repositoryUrl)
                scm {
                    url.set(repositoryUrl)
                    connection.set("scm:git:$repositoryUrl.git")
                    developerConnection.set("scm:git:ssh://git@github.com/atsushieno/soundpack-provider-for-android.git")
                }
                licenses {
                    license {
                        name.set("MIT")
                        url.set("https://opensource.org/license/mit/")
                    }
                }
                developers {
                    developer {
                        id.set("atsushieno")
                        name.set("Atsushi Eno")
                        email.set("atsushieno@gmail.com")
                    }
                }
            }
        }
    }
}
