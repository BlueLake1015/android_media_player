# Fetches and patches the sources. Shared by build.sh and save-patch.sh, which set $here and $cache.
# shellcheck source=config.sh
source "$here/config.sh"
export XV_LIBVLC_CONFIG="$here/config.sh"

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

prepare_source() { # <vlc|libvlcjni>
    local name=$1 dir=${!1} commit state
    commit=$(commit_for "$name")
    if [[ ! -d "$dir/.git" ]]; then
        git init -q "$dir"
        git -C "$dir" remote add origin "https://code.videolan.org/videolan/$name.git"
    fi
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
    git -C "$dir" cat-file -e "$commit^{commit}" 2>/dev/null ||
        git -C "$dir" fetch -q --depth 1 origin "$commit"
    git -C "$dir" checkout -q -f -B xvcore "$commit"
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
