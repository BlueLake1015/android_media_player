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

VideoLAN's Android build has no SRT and no YouTube support, so those need a libVLC build of your own.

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
    .setConfig(XvConfig(vlcOptions = listOf("--deinterlace=1", "--video-filter=sharpen")))
    .setItemOptionsProvider { item -> XvItemOptions(decoderMode = XvDecoderMode.FFMPEG) }
    .build()
```

The app sets its options in `feature/player/.../service/XvCoreSettings.kt`.

**A different engine.** Implement `XvEngine` and pass it to `XvPlayer.Builder.setEngine`. Tests do
this with `FakeEngine`.

**FFmpeg.** Edit `ffmpeg/config.sh` to change the version, codecs or build flags, and put source
changes in `ffmpeg/patches/*.patch`. The next Gradle build rebuilds FFmpeg by itself.

**libVLC.** The app uses VideoLAN's published build, set by `libvlc` in
`gradle/libs.versions.toml`. To change VLC itself, or the FFmpeg that plays video, build
[libvlcjni](https://code.videolan.org/videolan/libvlcjni) (branch `libvlcjni-3.x`), publish it to a
Maven folder, then build the app with:

```sh
./gradlew assembleDebug -PlibVlcRepo=/path/to/maven/repo
```

Give your build its own version number and use it for `libvlc`, or Gradle may pick the published one.

## Diagnosing

`adb shell setprop log.tag.XvCore DEBUG` logs every libVLC event under the tag `XvCore`.

## Building

Needs the Android NDK version named in `gradle/libs.versions.toml`, `make`, `curl` and, for x86_64
assembly, `nasm`. The first build compiles FFmpeg for four CPU types, which takes a few minutes;
later builds reuse `xvcore/.ffmpeg`. While developing, build one type only:

```sh
./gradlew :app:assembleDebug -PxvcoreAbis=arm64-v8a
```

## Differences from ExoPlayer

libVLC has no equivalent for these, so the app no longer offers them: skip silence, subtitle speed,
tunneled playback, a separate audio decoder, and switching HDR off. libVLC draws subtitles into the
picture itself, so they can't be dragged to a new position. DRM-protected streams don't play.

## Licences

libVLC is LGPL-2.1 and this FFmpeg build is LGPL-2.1 or later. The app is GPL-3.0, like Next Player.
