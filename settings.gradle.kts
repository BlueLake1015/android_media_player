pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "NextPlayer"
include(":app")
include(":core:common")
include(":core:data")
include(":core:database")
include(":core:datastore")
include(":core:domain")
include(":core:media")
include(":core:model")
include(":core:ui")
include(":feature:network")
include(":feature:playlist")
include(":feature:player")
include(":feature:settings")
include(":feature:videopicker")
include(":xvcore")
// Builds libVLC from source instead of using VideoLAN's published library, see xvcore/README.md.
if (providers.gradleProperty("libVlc").orNull == "source") {
    include(":libvlc")
    project(":libvlc").projectDir = file("xvcore/libvlc")
}
include(":ktlint-rules")
project(":ktlint-rules").projectDir = file("tools/ktlint-rules")
