# libVLC build used by XvCore when the app is built with libVlc=source. Edit this file to customise
# it; the next Gradle build picks the change up. See xvcore/README.md.
#
# Patches in patches/vlc, patches/libvlcjni and patches/ffmpeg are applied in name order.

# These two belong together: libVLC 3.7.8 and the VLC 3.0.25 source it is made from.
LIBVLCJNI_COMMIT=0c32e70aff29b01a67f5c734f9f7fd72070bbe7b
VLC_COMMIT=84177b2273abc5c4300234e6e18b55a4d2dd5a03

# The 32-bit CPU types need this older Android NDK. The others use the project's own.
NDK_32BIT=21.4.7075529

# Modules that VideoLAN leaves out of its Android build and this one includes.
# The full list is VLC_MODULE_BLACKLIST in libvlcjni's buildsystem/compile-libvlc.sh.
VLC_ADD_MODULES="sharpen"

# Modules to leave out, for a smaller app.
VLC_REMOVE_MODULES=""

# Libraries to build for VLC (names from vlc/contrib/src) and features to compile
# (from vlc/configure --help). These replace VideoLAN's choice for the same name.
VLC_LIBRARIES="--enable-srt"
VLC_FEATURES="--enable-srt"
