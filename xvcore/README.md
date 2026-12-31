# XvCore

XvCore is the media library behind this app. It plays through **libVLC** and reads media
information and thumbnails with its own build of **FFmpeg**. The rest of the app sees a normal Media3
`Player`, so the UI, notifications and background playback don't know which engine is underneath.

| Part | What it does | Where to change it |
| --- | --- | --- |
| `XvPlayer` | Playlist, shuffle, repeat, audio focus, Media3 behaviour | `XvPlayer.kt` |
| `XvVlcEngine` | Plays one item with libVLC | `XvVlcEngine.kt`, `XvVlcOptions.kt` |
| `XvSources` | Decides how libVLC reaches an address | `XvSources.kt` |
| `XvMediaBridge` | Feeds libVLC from sources that only exist inside the app | `XvMediaBridge.kt` |
| `XvMediaInfo`, `XvFrameGrabber` | File details and thumbnails | `src/main/cpp/xvcore_ffmpeg.c` |

## What it plays

libVLC opens every address itself, so anything it supports works without a list to maintain here:
HTTP, HLS, DASH, RTSP, RTP, UDP multicast, RTMP, RIST, MMS, NFS, UPnP and so on. Playlist files (M3U,
PLS, XSPF, ASX), ZIP archives and links that redirect are expanded, and their entries become the
queue. DVD images (ISO) play too.

SRT plays too, because we [build our own libVLC](#our-own-libvlc). YouTube links don't play.

There are three exceptions, all in `XvSources`:

- `content://` files are opened by path when Android allows it, otherwise through a file handle.
- Schemes given to `setDataSourceFactory` go through the app. The app does this for its saved SMB,
  FTP, SFTP and WebDAV connections, because it holds their passwords and trusted keys.
- HTTP requests with headers other than `User-Agent` and `Referer`, which libVLC can't send. This
  works for single files, not for HLS or DASH.

libVLC can't ask for a password or whether to trust a certificate, because the app has no screen for
it. Such streams fail with that message. Put the login in the address: `rtsp://user:password@host/`.

There are two copies of FFmpeg. The one that decodes during playback is inside `libvlc.so`. The one
built here, inside `libxvcore.so`, only reads information and thumbnails. They don't share symbols.

## First launch

libVLC draws text with the phone's fonts, and lists them once after installation, which takes several
seconds. Call `XvCore.prepare(context)` in the background when the app starts, so the list is usually
ready before anyone opens a video. A video opened earlier waits for it; audio files don't.

## Customising

**Playback settings.** Pass libVLC options for the whole player, or for one item:

```kotlin
val player = XvPlayer.Builder(context)
    .setConfig(XvConfig(vlcOptions = listOf("--deinterlace=1", "--video-filter=adjust", "--contrast=1.2")))
    .setItemOptionsProvider { item -> XvItemOptions(decoderMode = XvDecoderMode.FFMPEG) }
    .build()
```

The app sets its options in `feature/player/.../service/XvCoreSettings.kt`.

Video filters, and deinterlacing, need `XvDecoderMode.FFMPEG` or `HARDWARE_COPY`. With `AUTO`, hardware
decoded pictures go straight to the screen, so filters change nothing. libVLC ignores options and filters
it doesn't have; to see which modules it loads, add `-vv` to the options and read the log.

**A different engine.** Implement `XvEngine` and pass it to `XvPlayer.Builder.setEngine`. Tests do
this with `FakeEngine`.

**FFmpeg.** Edit `ffmpeg/config.sh` to change the version, codecs or build flags, and put source
changes in `ffmpeg/patches/*.patch`. The next Gradle build rebuilds FFmpeg by itself.

**libVLC.** The app has its own build of VLC and of the FFmpeg that plays video, see below.

## Our own libVLC

Every build uses libVLC compiled from source (`libVlc=source` in `gradle.properties`). The first build
compiles all of it. Later builds only redo what changed.

The source is part of the repository, in `sources`, so this needs no network:

| Folder or file | Content |
| --- | --- |
| `vlc-*.tar.xz`, `libvlcjni-*.tar.xz` | VLC and its Android wrapper, exactly as VideoLAN's commits in `libvlc/config.sh` |
| `libraries` | FFmpeg for playback, dav1d and the other libraries that VLC is built with |
| `tools` | Build tools that VLC compiles when the computer has none, or too old ones |
| `ffmpeg-*.tar.xz` | The FFmpeg that reads media information and thumbnails |

The build checks the libraries against VLC's checksums. The archive of libmysofa is ours: it lacks 240 MB of
test recordings, see `libvlc/patches/vlc`.

| To change | Do this |
| --- | --- |
| Modules, libraries and features | Edit `libvlc/config.sh` |
| VLC | Edit the source in `.libvlc/libvlcjni/vlc` and build |
| VLC's Java classes and JNI | Edit the source in `.libvlc/libvlcjni/libvlc` and build |
| The FFmpeg that plays video | Put changes to its source in `libvlc/patches/ffmpeg/*.patch`. Its build flags are in `vlc/contrib/src/ffmpeg/rules.mak` |
| The VLC version | Set both commits in `libvlc/config.sh`; `VLC_TESTED_HASH` in libvlcjni's `buildsystem/get-vlc.sh` names the VLC commit that goes with a libvlcjni commit. Build once with a network, which adds the new archives to `sources`. Commit them and delete the old ones |

The build unpacks the source into `.libvlc`, which isn't part of the repository. So save your edits as a
patch. Every build applies the patches in `libvlc/patches`:

```sh
xvcore/libvlc/save-patch.sh vlc "Fix the clock of live streams"
```

Our build differs from VideoLAN's published library in five ways:

- It plays `srt://` streams.
- It has the `sharpen` video filter.
- It decodes AV1 in hardware on phones that can (Android 10 and later). Otherwise, and always with the
  published library, dav1d decodes AV1 in software.
- `XvDecoderMode.HARDWARE_COPY` really uses the hardware decoder. The published library asks for a size of
  0, which recent Android versions refuse, and then FFmpeg decodes the video.
- It fixes a race that once in a while keeps a hardware decoder from ever stopping. With the published
  library, playback then hangs until the player's surface changes.

It needs Linux with the usual build tools (`autoconf automake libtool make cmake meson ninja-build gettext
flex bison gperf nasm patch pkg-config unzip`), a JDK, and the NDK named in `gradle/libs.versions.toml`. The
32-bit CPU types also need the older NDK named in `libvlc/config.sh`:
`sdkmanager "ndk;21.4.7075529"`.

The first build takes about 10 minutes per CPU type on a 32-core computer, and about 4 GB of disk space
for each. Build one type while developing, with `-PxvcoreAbis=arm64-v8a`; a small change then takes a
minute or two.

A computer that can't compile it can use VideoLAN's published library, without the changes above:

```sh
./gradlew assembleDebug -PlibVlc=published
```

That library's version is `libvlc` in `gradle/libs.versions.toml`.

## Diagnosing

`adb shell setprop log.tag.XvCore DEBUG` logs every libVLC event under the tag `XvCore`.

## Building

Needs the Android NDK version named in `gradle/libs.versions.toml`, `make`, `nasm` for x86_64 assembly, and
what [our own libVLC](#our-own-libvlc) needs. The first build compiles libVLC and FFmpeg for four CPU types;
later builds reuse `xvcore/.libvlc` and `xvcore/.ffmpeg`. While developing, build one type only:

```sh
./gradlew :app:assembleDebug -PxvcoreAbis=arm64-v8a
```

## Differences from ExoPlayer

libVLC has no equivalent for these, so the app no longer offers them: skip silence, subtitle speed,
tunneled playback, a separate audio decoder, and switching HDR off. libVLC draws subtitles into the
picture itself, so they can't be dragged to a new position. DRM-protected streams don't play.

## Licences

libVLC is LGPL-2.1 and this FFmpeg build is LGPL-2.1 or later. libVLC is compiled with libraries under the
GPL, such as the ones that play DVDs, so the compiled library as a whole falls under the GPL. The app is
GPL-3.0, like Next Player.
