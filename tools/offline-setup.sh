#!/usr/bin/env bash
# Collects what a build needs and the repository doesn't contain: Gradle, its JDK, the Android libraries
# and the Android SDK. Needs a network. Everything goes into the folder offline/, which git ignores.
# Then put it into a fresh clone on the computer without a network and build with tools/offline-build.sh.
set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "$1" >&2; exit 1; }
version() { sed -nE "s/^$1 = \"(.*)\"/\1/p" gradle/libs.versions.toml; }

sdk=${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null || true)}
[ -d "$sdk" ] || fail "Set ANDROID_HOME to the Android SDK."
# shellcheck source=../xvcore/libvlc/config.sh
source xvcore/libvlc/config.sh

mkdir -p offline/sdk offline/gradle/init.d
for part in licenses platforms build-tools platform-tools cmake "ndk/$(version android-ndk)" "ndk/$NDK_32BIT"; do
    [ -d "$sdk/$part" ] || fail "The Android SDK lacks $part."
    rsync -aR "$sdk/./$part" offline/sdk/
done

# Robolectric downloads the Android versions that the tests simulate by itself, not through Gradle.
cat > offline/gradle/init.d/robolectric.gradle.kts <<'KOTLIN'
val androidVersions = gradle.gradleUserHomeDir.resolve("robolectric")
allprojects {
    tasks.withType<Test>().configureEach { systemProperty("maven.repo.local", androidVersions.path) }
}
KOTLIN

# Building everything once makes Gradle download everything. One CPU type is enough for that. In one go
# Gradle would run out of memory.
export GRADLE_USER_HOME=$PWD/offline/gradle
for tasks in "assembleDebug ktlintCheck" "assembleRelease :app:bundleRelease" test assembleDebugAndroidTest; do
    # shellcheck disable=SC2086
    ./gradlew --max-workers=8 -PxvcoreAbis=x86_64 $tasks
done
./gradlew --stop

# Gradle makes the rest again.
clean() {
    find offline/gradle -mindepth 1 -maxdepth 1 ! -name wrapper ! -name jdks ! -name caches ! -name robolectric \
        ! -name init.d -exec rm -rf {} + &&
        find offline/gradle/caches -mindepth 1 -maxdepth 1 ! -name modules-2 -exec rm -rf {} + &&
        rm -f offline/gradle/jdks/*.tar.gz
}
clean || { sleep 10; clean; } # Gradle may still be closing its files.

du -sh offline
echo "Ready. Put the folder offline into a clone on the other computer and run tools/offline-build.sh there."
