#!/usr/bin/env bash
# Turns your edits in the downloaded source into a patch that every build applies.
# Usage: save-patch.sh <vlc|libvlcjni> "<what the change does>"
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
cache=${XV_LIBVLC_CACHE:-$here/../.libvlc}
[[ $# == 2 && ( $1 == vlc || $1 == libvlcjni ) ]] || { sed -n '2,3s/^# //p' "${BASH_SOURCE[0]}" >&2; exit 1; }
# shellcheck source=sources.sh
source "$here/sources.sh"

dir=${!1}
git -C "$dir" add -A
git -C "$dir" diff --cached --quiet && { echo "No edits in $dir" >&2; exit 1; }
git_xv -C "$dir" commit -q -m "$2"
last=$(find "$here/patches/$1" -name '[0-9]*.patch' -printf '%f\n' | sort | tail -1 | cut -c1-4)
git -C "$dir" format-patch -q -1 --zero-commit --start-number $((10#${last:-0} + 1)) -o "$here/patches/$1"
wanted_state "$1" > "$dir/.git/xvcore-state"
ls -t "$here/patches/$1"/*.patch | head -1
