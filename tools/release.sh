#!/usr/bin/env bash
# Builds the release APKs with our own libVLC and signs them.
# With --publish, also puts them on GitHub, which offers them to everyone who has the app.
set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "$1" >&2; exit 1; }

keystore=${XVPLAYER_KEYSTORE:-$HOME/xvplayer-signing/xvplayer-release.p12}
password=${XVPLAYER_KEYSTORE_PASSWORD_FILE:-$HOME/xvplayer-signing/password.txt}
output=app/build/outputs/release
version=$(sed -nE 's/^ *versionName = "(.*)"/\1/p' app/build.gradle.kts)
code=$(sed -nE 's/^ *versionCode = ([0-9]+)/\1/p' app/build.gradle.kts)
notes=fastlane/metadata/android/en-US/changelogs/$code.txt
repository=$(sed -nE 's#^updateUrl=https://api.github.com/repos/(.+)/releases/latest$#\1#p' gradle.properties)

sdk=${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null || true)}
tools=$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 2>/dev/null | sort -V | tail -1)
[ -n "$tools" ] || fail "Set ANDROID_HOME to the Android SDK."
[ -f "$keystore" ] && [ -f "$password" ] || fail "There is no signing key at $keystore."

case "${1:-}" in
    "") publish=false ;;
    --publish) publish=true ;;
    *) fail "Usage: tools/release.sh [--publish]" ;;
esac

if $publish; then
    [ -n "$repository" ] || fail "updateUrl in gradle.properties isn't a GitHub repository."
    [ -f "$notes" ] || fail "Describe the changes in $notes."
    [ -z "$(git status --porcelain)" ] || fail "Commit your changes first."
    commit=$(git rev-parse HEAD)
    gh api "repos/$repository/commits/$commit" --silent || fail "Push your commits first."
    if gh release view "v$version" -R "$repository" >/dev/null 2>&1; then
        fail "Version $version is already released. Raise versionCode and versionName."
    fi
fi

./gradlew :app:assembleRelease -PlibVlc=source

rm -rf "$output"
mkdir -p "$output"
for abi in arm64-v8a armeabi-v7a x86_64 x86 universal; do
    # The app looks for the end of these names, see GitHubReleases.kt.
    apk=$output/xvplayer-v$version-$abi.apk
    "$tools/zipalign" -P 16 4 "app/build/outputs/apk/release/app-$abi-release-unsigned.apk" "$apk"
    "$tools/apksigner" sign --ks "$keystore" --ks-pass "file:$password" --v4-signing-enabled false "$apk"
    "$tools/apksigner" verify "$apk"
done
ls -lh "$output"

if $publish; then
    gh release create "v$version" "$output"/*.apk -R "$repository" --target "$commit" \
        --title "XvPlayer $version" --notes-file "$notes"
else
    echo "XvPlayer $version ($code) is ready to test. Nothing has been published."
fi
