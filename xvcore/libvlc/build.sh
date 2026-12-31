#!/usr/bin/env bash
# Builds libVLC for one Android ABI. Called by build.gradle.kts, one ABI at a time.
# Usage: build.sh <abi> <android-sdk-dir> <ndk-dir> <cache-dir>
# The finished libraries are in <cache-dir>/out/<abi>.
set -euo pipefail

abi=$1 sdk=$2 ndk=$3 cache=$4
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
mkdir -p "$cache"
cache=$(cd "$cache" && pwd)
# ABIs share the source folder and use all processors, so they take turns.
exec 9> "$cache/lock"
flock 9

# shellcheck source=sources.sh
source "$here/sources.sh"

case "$abi" in
    arm64-v8a)   tuple=aarch64-linux-android ;;
    x86_64)      tuple=x86_64-linux-android ;;
    armeabi-v7a) tuple=arm-linux-androideabi ;;
    x86)         tuple=i686-linux-android ;;
    *) echo "Unsupported ABI: $abi" >&2; exit 1 ;;
esac
case "$abi" in armeabi-v7a|x86)
    ndk="$sdk/ndk/$NDK_32BIT"
    [[ -d "$ndk" ]] || { echo "Missing NDK. Install it with: sdkmanager \"ndk;$NDK_32BIT\"" >&2; exit 1; } ;;
esac

prepare_source libvlcjni
prepare_source vlc
# FFmpeg patches belong to one of VLC's library recipes, see patches/vlc.
rm -rf "$vlc/contrib/src/ffmpeg/xvcore"
mkdir -p "$vlc/contrib/src/ffmpeg/xvcore"
find "$here/patches/ffmpeg" -name '*.patch' -exec cp {} "$vlc/contrib/src/ffmpeg/xvcore/" \;

# The git tree of a folder as it is on disk, including unsaved edits.
tree_of() { # <repository> <folder>
    local index="$cache/index.$$"
    GIT_INDEX_FILE=$index git -C "$1" read-tree HEAD
    GIT_INDEX_FILE=$index git -C "$1" add -A -- "$2"
    GIT_INDEX_FILE=$index git -C "$1" write-tree --prefix="$2"
    rm -f "$index"
}
hash_of() { sha256sum | cut -c1-40; }

out="$cache/out/$abi"
libraries=$(tree_of "$vlc" contrib/src/)
setup=$({ echo "$ndk $VLC_LIBRARIES"; cat "$libvlcjni/buildsystem/compile-libvlc.sh"; } | hash_of)
key=$({ echo "$ndk $libraries"; cat "$here"/*.sh
    for folder in bin compat extras/tools include lib modules src share; do tree_of "$vlc" "$folder/"; done
    cat "$vlc/configure.ac" "$vlc/Makefile.am"
    for folder in libvlc/jni buildsystem; do tree_of "$libvlcjni" "$folder/"; done; } | hash_of)
[[ $(cat "$out/.key" 2>/dev/null) == "$key" ]] && exit 0

# VLC's build doesn't notice all changes, so clear what has to be made again.
built="$vlc/contrib/contrib-android-$tuple"
if [[ -f "$built/.xvcore" ]]; then
    read -r old_setup old_libraries old_features < "$built/.xvcore"
    if [[ "$old_libraries $old_features" != "$libraries $VLC_FEATURES" ]]; then
        rm -f "$vlc/build-android-$tuple/config.h"
    fi
    if [[ $old_setup != "$setup" ]]; then
        rm -rf "$built" "$vlc/contrib/$tuple" "$vlc/build-android-$tuple"
    elif [[ $old_libraries != "$libraries" ]]; then
        while IFS= read -r library; do
            rm -rf "${built:?}/$library" "$built/.$library" "$built/.sum-$library"
        done < <(git -C "$vlc" diff --name-only "$old_libraries" "$libraries" | cut -d/ -f1 | sort -u)
    fi
fi

export ANDROID_NDK=$ndk VLC_TARBALLS="$sources/libraries" XV_LIBVLC_SETTINGS="$here/settings.sh"
export MAKEFLAGS="-j${XV_BUILD_JOBS:-$(getconf _NPROCESSORS_ONLN)}"
mkdir -p "$cache/out"
# VLC builds the tools that this computer lacks.
for archive in "$sources"/tools/*; do
    [[ -f "$vlc/extras/tools/${archive##*/}" ]] || cp -p "$archive" "$vlc/extras/tools/"
done
# Debian and Ubuntu ship autopoint apart from gettext, so it is often missing. VLC can build it.
tools="$vlc/extras/tools"
if ! PATH="$tools/build/bin:$PATH" command -v autopoint >/dev/null; then
    (cd "$tools" && ./bootstrap && make .buildgettext) > "$cache/tools.log" 2>&1 ||
        { tail -20 "$cache/tools.log" >&2; exit 1; }
fi

echo "Building libVLC for $abi. The first time takes long; follow it in $cache/$abi.log"
(cd "$libvlcjni" && sh buildsystem/compile-libvlc.sh -a "$abi" --release) > "$cache/$abi.log" 2>&1 ||
    { tail -40 "$cache/$abi.log" >&2; echo "Full log: $cache/$abi.log" >&2; exit 1; }

echo "$setup $libraries $VLC_FEATURES" > "$built/.xvcore"
rm -rf "$out"
mkdir -p "$out/lib/$abi"
cp "$libvlcjni/libvlc/jni/libs/$abi"/lib*.so "$out/lib/$abi/"
echo "$key" > "$out/.key"
