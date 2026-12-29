// libVLC built from source. It takes the place of VideoLAN's published library when the app is built
// with libVlc=source, see xvcore/README.md.
plugins {
    alias(libs.plugins.androidLibrary)
}

val cache = file("../.libvlc")
val libvlcjni = cache.resolve("libvlcjni")
val share = libvlcjni.resolve("vlc/share")
val scriptsAndSounds = layout.buildDirectory.dir("vlcAssets")

val abis = providers.gradleProperty("xvcoreAbis").orNull?.split(',')
    ?: listOf(
        "armeabi-v7a",
        "arm64-v8a",
        "x86",
        "x86_64",
    )

android {
    namespace = "org.videolan"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    ndkVersion = libs.versions.android.ndk.get()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
        ndk { abiFilters += abis }
    }

    buildFeatures {
        buildConfig = true
    }

    sourceSets.getByName("main") {
        java.directories += libvlcjni.resolve("libvlc/src").path
        res.directories += libvlcjni.resolve("libvlc/res").path
        assets.directories += scriptsAndSounds.get().asFile.path
        jniLibs.directories += abis.map { cache.resolve("out/$it/lib").path }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.android.jvm.get().toInt())
        targetCompatibility = JavaVersion.toVersion(libs.versions.android.jvm.get().toInt())
    }
}

val buildLibVlc = abis.map { abi ->
    tasks.register<Exec>("buildLibVlc-$abi") {
        description = "Builds libVLC for $abi, unless it is up to date."
        commandLine(
            file("build.sh").path,
            abi,
            androidComponents.sdkComponents.sdkDirectory.get().asFile.path,
            androidComponents.sdkComponents.ndkDirectory.get().asFile.path,
            cache.path,
        )
    }
}

val copyVlcAssets = tasks.register<Sync>("copyVlcAssets") {
    dependsOn(buildLibVlc)
    into(scriptsAndSounds)
    from(share.resolve("hrtfs")) { into("hrtfs") }
    from(share.resolve("lua")) {
        into("lua")
        include(
            "playlist/**",
            "meta/**",
            "modules/**",
        )
        exclude("**/*.txt")
    }
}

tasks.named("preBuild") { dependsOn(copyVlcAssets) }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.livedata)
}
