#!/usr/bin/env bash
# Builds the release APKs with our own libVLC, signs them and describes them in an update.json.
# tools/publish.py uploads the result.
set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "$1" >&2; exit 1; }

keystore=${XVPLAYER_KEYSTORE:-$HOME/xvplayer-signing/xvplayer-release.p12}
password=${XVPLAYER_KEYSTORE_PASSWORD_FILE:-$HOME/xvplayer-signing/password.txt}
output=app/build/outputs/release
version=$(sed -nE 's/^ *versionName = "(.*)"/\1/p' app/build.gradle.kts)
code=$(sed -nE 's/^ *versionCode = ([0-9]+)/\1/p' app/build.gradle.kts)
notes=fastlane/metadata/android/en-US/changelogs/$code.txt

sdk=${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null || true)}
tools=$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 2>/dev/null | sort -V | tail -1)
[ -n "$tools" ] || fail "Set ANDROID_HOME to the Android SDK."
[ -f "$keystore" ] && [ -f "$password" ] || fail "There is no signing key at $keystore."
[ -f "$notes" ] || fail "Describe the changes in $notes."

./gradlew :app:assembleRelease -PlibVlc=source

rm -rf "$output"
mkdir -p "$output"
for abi in arm64-v8a armeabi-v7a x86_64 x86 universal; do
    apk=$output/xvplayer-v$version-$abi.apk
    "$tools/zipalign" -P 16 4 "app/build/outputs/apk/release/app-$abi-release-unsigned.apk" "$apk"
    "$tools/apksigner" sign --ks "$keystore" --ks-pass "file:$password" --v4-signing-enabled false "$apk"
    "$tools/apksigner" verify "$apk"
done

permissions=$("$tools/aapt2" dump permissions "$output/xvplayer-v$version-universal.apk")
if [[ $permissions != *REQUEST_INSTALL_PACKAGES* ]]; then
    ls -lh "$output"
    echo "XvPlayer $version ($code) is in $output."
    echo "It won't look for updates, because updateUrl in gradle.properties is empty. So it can't be published."
    exit
fi

python3 - "$output" "$version" "$code" "$notes" <<'PYTHON'
import hashlib, json, pathlib, sys

output, version, code, notes = sys.argv[1:]
files = {}
for apk in sorted(pathlib.Path(output).glob("*.apk")):
    abi = apk.stem.removeprefix(f"xvplayer-v{version}-")
    content = apk.read_bytes()
    files[abi] = {"url": apk.name, "size": len(content), "sha256": hashlib.sha256(content).hexdigest()}
description = {
    "versionCode": int(code),
    "versionName": version,
    "notes": pathlib.Path(notes).read_text().strip(),
    "files": files,
}
pathlib.Path(output, "update.json").write_text(json.dumps(description, indent=2, ensure_ascii=False) + "\n")
PYTHON

ls -lh "$output"
echo "XvPlayer $version ($code) is in $output. Test it, then upload it with tools/publish.py."
