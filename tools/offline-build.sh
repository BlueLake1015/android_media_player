#!/usr/bin/env bash
# Runs Gradle without a network, with what tools/offline-setup.sh collected in the folder offline/.
# Usage: tools/offline-build.sh assembleDebug
set -euo pipefail
cd "$(dirname "$0")/.."

compiler=$(find offline/gradle/jdks -path '*/bin/javac' 2>/dev/null | head -1)
if [ -z "$compiler" ]; then
    echo "Run tools/offline-setup.sh on a computer with a network first, then copy its folder offline here." >&2
    exit 1
fi

export GRADLE_USER_HOME=$PWD/offline/gradle JAVA_HOME=$PWD/${compiler%/bin/javac} ANDROID_HOME=$PWD/offline/sdk
# Gradle prefers the SDK in local.properties, but that folder may only exist on the other computer.
if [ -f local.properties ] && [ ! -d "$(sed -n 's/^sdk.dir=//p' local.properties)" ]; then
    sed -i '/^sdk.dir=/d' local.properties
fi

exec ./gradlew --offline "$@"
