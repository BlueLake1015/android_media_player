# Applies config.sh to VideoLAN's compile script, which loads this file.
. "$XV_LIBVLC_CONFIG"

xv_options() { # <VideoLAN's options> <ours>: ours replace those with the same name
    options=" $(echo $1) "
    for option in $2; do
        name=${option#--}; name=${name#enable-}; name=${name#disable-}; name=${name%%=*}
        options=$(echo "$options" | sed -E "s/ --(enable|disable|with|without)-$name(=[^ ]*)? / /")
        options="$options$option "
    done
    echo "$options"
}

VLC_CONTRIB_ARGS=$(xv_options "$VLC_CONTRIB_ARGS" "$VLC_LIBRARIES")
VLC_CONFIGURE_ARGS=$(xv_options "$VLC_CONFIGURE_ARGS" "$VLC_FEATURES")
for module in $VLC_ADD_MODULES; do
    VLC_MODULE_BLACKLIST=$(echo $VLC_MODULE_BLACKLIST | tr ' ' '\n' | grep -vxF "$module")
done
VLC_MODULE_BLACKLIST="$VLC_MODULE_BLACKLIST $VLC_REMOVE_MODULES"

# For a release, VideoLAN's script configures VLC every time, which compiles nearly everything again.
# build.sh deletes config.h when that is needed.
if [ -f "$VLC_BUILD_DIR/config.h" ]; then AVLC_RELEASE=0; fi
