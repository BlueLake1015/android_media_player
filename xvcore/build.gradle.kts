import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.androidLibrary)
}

android {
    namespace = "dev.xvcore"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    ndkVersion = libs.versions.android.ndk.get()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        externalNativeBuild {
            cmake {
                // Compiled FFmpeg libraries are kept here between builds, one folder per setup.
                arguments += "-DXV_FFMPEG_CACHE=${projectDir.resolve(".ffmpeg")}"
            }
        }
        // Build one CPU type while developing: -PxvcoreAbis=arm64-v8a
        val abis = providers.gradleProperty("xvcoreAbis").orNull?.split(',')
            ?: listOf(
                "armeabi-v7a",
                "arm64-v8a",
                "x86",
                "x86_64",
            )
        ndk { abiFilters += abis }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.android.jvm.get().toInt())
        targetCompatibility = JavaVersion.toVersion(libs.versions.android.jvm.get().toInt())
    }

    // FakeEngine, for testing code that uses XvPlayer without a device.
    testFixtures {
        enable = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(libs.versions.android.jvm.get()))
        optIn.add("androidx.media3.common.util.UnstableApi")
    }
}

dependencies {
    api(libs.androidx.media3.common)
    api(libs.androidx.media3.datasource)
    // Only for the Chapter metadata type that the player UI reads.
    api(libs.androidx.media3.extractor)
    // Our own libVLC, or VideoLAN's library with -PlibVlc=published. See README.md.
    if (findProject(":libvlc") != null) {
        implementation(project(":libvlc"))
    } else {
        implementation(libs.videolan.libvlc)
    }
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.test.rules)
}
