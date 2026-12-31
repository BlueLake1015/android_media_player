# Fetches and patches the sources. Shared by build.sh and save-patch.sh, which set $here and $cache.
# shellcheck source=config.sh
source "$here/config.sh"
export XV_LIBVLC_CONFIG="$here/config.sh"

# Holds everything a build needs, so it works without a network. After a version change the build
# downloads what is missing into this folder. Commit that, and delete what it replaces.
sources="$(dirname "$here")/sources"

libvlcjni="$cache/libvlcjni"
vlc="$libvlcjni/vlc"
git_xv() { git -c user.name=XvCore -c user.email=xvcore@localhost -c commit.gpgsign=false "$@"; }

patches_for() { # <vlc|libvlcjni>: VideoLAN's own patches for VLC come first
    [[ $1 == vlc ]] && ls "$libvlcjni"/libvlc/patches/*.patch
    find "$here/patches/$1" -name '*.patch' | sort
}

commit_for() { [[ $1 == vlc ]] && echo "$VLC_COMMIT" || echo "$LIBVLCJNI_COMMIT"; }

# Says which commit and patches a source folder should contain.
wanted_state() { { commit_for "$1"; patches_for "$1" | tr '\n' '\0' | xargs -0 cat; } | sha256sum | cut -c1-40; }

download_source() { # <vlc|libvlcjni> <commit> <archive>
    local repository
    repository=$(mktemp -d "$cache/download.XXXXXX")
    echo "Downloading the source of $1"
    git init -q --bare "$repository"
    git -C "$repository" fetch -q --depth 1 "https://code.videolan.org/videolan/$1.git" "$2"
    git -C "$repository" archive "$2" | xz -9 > "$3.part"
    mv "$3.part" "$3"
    rm -rf "$repository"
}

import_source() { # <repository> <archive> <tag>: adds the content of the archive as a tagged commit
    local work tree
    work=$(mktemp -d "$cache/import.XXXXXX")
    tar -xf "$2" -C "$work"
    export GIT_INDEX_FILE="$work.index"
    git -C "$1" --work-tree="$work" add -A -f .
    tree=$(git -C "$1" write-tree)
    unset GIT_INDEX_FILE
    git -C "$1" tag "$3" "$(git_xv -C "$1" commit-tree "$tree" -m "$3")"
    rm -rf "$work" "$work.index"
}

prepare_source() { # <vlc|libvlcjni>
    local name=$1 dir=${!1} commit state archive
    commit=$(commit_for "$name")
    archive="$sources/$name-$commit.tar.xz"
    [[ -d "$dir/.git" ]] || git init -q "$dir"
    state=$(wanted_state "$name")
    # Unchanged settings keep the source as it is, including edits you are trying out.
    [[ $(cat "$dir/.git/xvcore-state" 2>/dev/null) == "$state" ]] && return
    if git -C "$dir" rev-parse -q --verify HEAD >/dev/null &&
        [[ -n $(git -C "$dir" status --porcelain --untracked-files=no) ]]; then
        echo "The version or patches of $name changed, but you have unsaved edits in $dir." >&2
        echo "Keep them with xvcore/libvlc/save-patch.sh, or drop them with: git -C $dir reset --hard" >&2
        exit 1
    fi
    echo "Preparing the source of $name"
    [[ -f "$archive" ]] || download_source "$name" "$commit" "$archive"
    git -C "$dir" rev-parse -q --verify "refs/tags/source-$commit" >/dev/null ||
        import_source "$dir" "$archive" "source-$commit"
    git -C "$dir" checkout -q -f -B xvcore "source-$commit"
    while IFS= read -r patch; do
        if grep -q '^From: ' "$patch"; then
            git_xv -C "$dir" am -q --message-id "$patch" || { git -C "$dir" am --abort; exit 1; }
        else
            git -C "$dir" apply --index "$patch"
            git_xv -C "$dir" commit -q -m "$(basename "$patch" .patch)"
        fi
    done < <(patches_for "$name")
    echo "$state" > "$dir/.git/xvcore-state"
}
