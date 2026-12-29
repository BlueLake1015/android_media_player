# FFmpeg build used by XvCore. Edit this file to customise it; the next Gradle build picks the
# change up and rebuilds FFmpeg. Files in patches/*.patch are applied in name order.
#
# This copy of FFmpeg reads media information and thumbnails. Playback uses the FFmpeg inside
# libVLC; see xvcore/README.md.

FFMPEG_VERSION=8.1.4
FFMPEG_SHA256=8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac

# Keep this LGPL: do not add --enable-gpl or --enable-nonfree without reviewing the app's licence.
FFMPEG_FEATURES=(
    --disable-everything
    --enable-demuxers
    --enable-parsers
    --enable-decoders
    --enable-bsfs
    --enable-protocol=file,pipe,fd
    --enable-swscale
)
