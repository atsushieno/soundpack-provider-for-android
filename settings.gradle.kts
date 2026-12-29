pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "soundpack-provider-for-android"

// Public AARs.
include(":soundpack-common", ":soundpack-ui-compose", ":soundpack-testkit")

// Sample pack APKs, one per built-in kind.
include(":samples:sample-sfz-pack", ":samples:sample-sf2-pack", ":samples:sample-jsfx-pack")
include(":samples:embedded-client", ":samples:native-client")

// Soundpack Manager.
include(":app")

// Phase 0 platform experiments are only needed to rerun docs/spikes.md.
if (providers.gradleProperty("includeSpikes").orNull.toBoolean()) {
    include(":spikes:common", ":spikes:client", ":spikes:hub", ":spikes:pack", ":spikes:invisible")
}
