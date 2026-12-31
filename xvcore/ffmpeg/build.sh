#!/usr/bin/env bash
# Builds static FFmpeg libraries for one Android ABI.
# Usage: build.sh <abi> <min-sdk> <ndk-dir> <cache-dir>
# Prints the install prefix on the last line. Called by CMakeLists.txt.
set -euo pipefail

abi=$1 min_sdk=$2 ndk=$3 cache=$4
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=config.sh
source "$here/config.sh"

shopt -s nullglob
patches=("$here"/patches/*.patch)
key=$(cat "$here/config.sh" "$here/build.sh" "${patches[@]}" <(echo "$min_sdk $ndk") | sha256sum | cut -c1-12)
prefix="$cache/$abi-$key"
if [[ -f "$prefix/.complete" ]]; then echo "$prefix"; exit 0; fi

case "$(uname -s)" in Darwin) host=darwin-x86_64 ;; *) host=linux-x86_64 ;; esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
extra=()
case "$abi" in
    arm64-v8a)   arch=aarch64 triple=aarch64-linux-android ;;
    armeabi-v7a) arch=arm     triple=armv7a-linux-androideabi; extra+=(--cpu=armv7-a) ;;
    x86_64)      arch=x86_64  triple=x86_64-linux-android ;;
    # The 32-bit x86 assembly needs text relocations, which Android rejects.
    x86)         arch=x86     triple=i686-linux-android; extra+=(--disable-asm) ;;
    *) echo "Unsupported ABI: $abi" >&2; exit 1 ;;
esac
if [[ "$abi" == x86_64 ]] && ! command -v nasm >/dev/null; then extra+=(--disable-x86asm); fi

mkdir -p "$cache"
archive="$here/../sources/ffmpeg-$FFMPEG_VERSION.tar.xz"
hash_of() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }
if [[ ! -f "$archive" ]]; then
    # Only after a version change. Commit the new archive, so that builds work without a network.
    # ABIs build in parallel, so download to a private name and move it into place.
    curl -fsSL --retry 3 -o "$archive.$$" "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz"
    mv -f "$archive.$$" "$archive"
fi
[[ "$(hash_of "$archive")" == "$FFMPEG_SHA256" ]] || { echo "Checksum mismatch: $archive" >&2; exit 1; }

work=$(mktemp -d "$cache/build-$abi.XXXXXX")
trap 'rm -rf "$work"' EXIT
tar --no-same-owner -xf "$archive" -C "$work" --strip-components=1
cd "$work"
for patch in "${patches[@]}"; do patch -p1 < "$patch" >&2; done

rm -rf "$prefix"
{
    ./configure --prefix="$prefix" --target-os=android --enable-cross-compile \
        --arch="$arch" --cc="$bin/$triple$min_sdk-clang" --cxx="$bin/$triple$min_sdk-clang++" \
        --ar="$bin/llvm-ar" --ranlib="$bin/llvm-ranlib" --nm="$bin/llvm-nm" --strip="$bin/llvm-strip" \
        --enable-static --disable-shared --enable-pic --disable-programs --disable-doc \
        --disable-debug --disable-avdevice --disable-avfilter --disable-network \
        --extra-cflags="-ffunction-sections -fdata-sections" \
        "${extra[@]}" "${FFMPEG_FEATURES[@]}"
    make -j"${XV_BUILD_JOBS:-$(getconf _NPROCESSORS_ONLN)}"
    make install
} > "$cache/$abi.log" 2>&1 || { tail -40 "$cache/$abi.log" >&2; exit 1; }
touch "$prefix/.complete"
echo "$prefix"
