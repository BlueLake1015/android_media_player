![XvPlayer banner](fastlane/metadata/android/en-US/images/featureGraphic.png)

# XvPlayer

XvPlayer is an Android native video player written in Kotlin. It provides a simple and easy-to-use interface for users to play videos on their
Android devices

It is a modified copy of [Next Player](https://github.com/anilbeesetti/nextplayer) v0.22.0 by Anil Kumar Beesetti and its
contributors, and isn't affiliated with that project. Report bugs in [this repository](../../issues), not to Next Player.

## Screenshots

They show the films Big Buck Bunny and Sintel, © Blender Foundation, [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/).

### Phone

<div style="width:100%; display:flex; justify-content:space-between; flex-wrap:wrap; gap:8px;">

[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width=19% alt="Home folders">](fastlane/metadata/android/en-US/images/phoneScreenshots/1.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width=19% alt="Videos in a folder">](fastlane/metadata/android/en-US/images/phoneScreenshots/2.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width=19% alt="Quick settings">](fastlane/metadata/android/en-US/images/phoneScreenshots/3.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width=19% alt="Grid view">](fastlane/metadata/android/en-US/images/phoneScreenshots/4.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" width=19% alt="Search results">](fastlane/metadata/android/en-US/images/phoneScreenshots/6.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7.png" width=19% alt="Add network connection">](fastlane/metadata/android/en-US/images/phoneScreenshots/7.png)
[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/8.png" width=19% alt="Appearance settings">](fastlane/metadata/android/en-US/images/phoneScreenshots/8.png)
</div>

### Player UI

<div style="width:100%; display:flex; justify-content:space-between;">

[<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width=49% alt="Phone player controls">](fastlane/metadata/android/en-US/images/phoneScreenshots/5.png)
[<img src="fastlane/metadata/android/en-US/images/tvScreenshots/3.png" width=49% alt="TV player controls">](fastlane/metadata/android/en-US/images/tvScreenshots/3.png)
</div>

### Android TV

<div style="width:100%; display:flex; justify-content:space-between; flex-wrap:wrap; gap:8px;">

[<img src="fastlane/metadata/android/en-US/images/tvScreenshots/1.png" width=49% alt="TV home folders">](fastlane/metadata/android/en-US/images/tvScreenshots/1.png)
[<img src="fastlane/metadata/android/en-US/images/tvScreenshots/2.png" width=49% alt="TV videos in a folder">](fastlane/metadata/android/en-US/images/tvScreenshots/2.png)
[<img src="fastlane/metadata/android/en-US/images/tvScreenshots/4.png" width=49% alt="TV appearance settings">](fastlane/metadata/android/en-US/images/tvScreenshots/4.png)
</div>

## Player intent API

XvPlayer supports MX Player-compatible VIEW intents, with additional playback
speed and direct background-play options. See the [Player intent API reference](PLAYER_API.md)
for integration examples, supported extras, URI permissions, playback results,
and compatibility details.

## Playback engine

Next Player's ExoPlayer is replaced by **[XvCore](xvcore/README.md)**, a library in this repository that
plays through libVLC and FFmpeg. Its README explains how to customise playback, FFmpeg and libVLC.

## All files access

Android 11 and later hide videos they don't recognise, such as RMVB, VOB and ISO, from apps. To list them, XvPlayer
offers Android's "All files access" permission when it is first opened, and in Settings > Media library.
Everything else works without it.

Google Play accepts this permission only for some kinds of app and reviews each request. For a build
without it, remove `MANAGE_EXTERNAL_STORAGE` from `app/src/main/AndroidManifest.xml`, and
`AllFilesAccessDialog` and the settings switch that lead to it.

## Updates

Release APKs look for a new version once a day and offer to install it. Settings > About has a button to
check now and a switch to turn the daily check off. Android only replaces the app with one signed with the same key.

The new versions come from [our own update server](update-server/README.md). Its address is `updateUrl` in
`gradle.properties`. Apps keep using the address they were built with. While it is empty, the app doesn't look for
updates. Debug builds and the bundle for Google Play never do.

To make a release:

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, and describe the changes in
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`. Commit and push.
2. Run `tools/release.sh`. It builds the APKs with [our own libVLC](xvcore/README.md#our-own-libvlc), signs them
   and writes `update.json`, all in `app/build/outputs/release`. Test the APKs.
3. Run `tools/publish.py user@updates.example.com:/srv/updates/xvplayer` to upload them. From then on, everyone who
   has the app is offered the update.

`release.sh` expects the signing key in `~/xvplayer-signing`; `XVPLAYER_KEYSTORE` and
`XVPLAYER_KEYSTORE_PASSWORD_FILE` change that.

This is what `update.json` looks like. Any server that answers like this works. `files` needs one of the processor
types `arm64-v8a`, `armeabi-v7a`, `x86_64` and `x86`, or `universal` for all of them. A `url` can also be a full
address elsewhere.

```json
{
  "versionCode": 80,
  "versionName": "0.23.0",
  "notes": "What has changed",
  "files": {
    "arm64-v8a": {
      "url": "xvplayer-v0.23.0-arm64-v8a.apk",
      "size": 78270796,
      "sha256": "a71130c5aacfbaf08d597831413a4389afb96830bfdbad7d57a4668cfca253e1"
    }
  }
}
```

## Building without a network

The source of VLC, FFmpeg and the codec libraries is part of the repository, in `xvcore/sources`. Gradle, the
Android libraries and the Android SDK aren't, because they take several gigabytes. To build on a computer
that has no network:

1. On a computer with a network, run `tools/offline-setup.sh`. It builds the app once and collects everything
   else in the folder `offline`.
2. Copy a fresh clone of the repository to the other computer, and put the folder `offline` into it. That
   computer must run Linux on x86_64 and have the [build tools for libVLC](xvcore/README.md#our-own-libvlc).
3. There, use `tools/offline-build.sh` in place of `./gradlew`, for example `tools/offline-build.sh assembleDebug`.

Repeat this after changing a dependency.

## Features

- Native Android app with simple and easy-to-use interface
- Completely free and open source and without any ads
- Hardware decoding, with FFmpeg software decoding for everything else
- Plays the files and network streams that VLC plays, including HLS, DASH, RTSP, RTMP, SRT and UDP
- Opens M3U, PLS, XSPF and ASX playlists
- Lists every video type it can play, see [All files access](#all-files-access)
- Audio/Subtitle track selection
- Vertical swipe to change brightness (left) / volume (right)
- Horizontal swipe to seek through video
- [Material 3 (You)](https://m3.material.io/) support
- Media picker with tree, folder and file view modes
- Play videos from url
- Play videos from storage access framework (Android Document picker)
- Control playback speed
- External Subtitle support
- Zoom gesture
- Picture-in-picture mode
- Background playback
- Android TV version
- Search Functionality
- Subtitle delay
- Network storage support (SMB/FTP/SFTP/WebDAV)
- Installs its own [updates](#updates)

## Planned Features

- External Audio support
- Online subtitles download

## Contributing

Contributions are welcome!

### Developer documentation

- [XvCore playback library](xvcore/README.md)

## Credits

### Open Source Projects

- [Next Player](https://github.com/anilbeesetti/nextplayer)
- [VLC and libVLC](https://www.videolan.org/)
- [FFmpeg](https://ffmpeg.org/)
- [Findroid](https://github.com/jarnedemeulemeester/findroid)
- [Just (Video) Player](https://github.com/moneytoo/Player)
- [LibreTube](https://github.com/libre-tube/LibreTube)
- [ReadYou](https://github.com/Ashinch/ReadYou)
- [Seal](https://github.com/JunkFood02/Seal)
- ...

### Special Thanks

Thanks to the translators of Next Player on [Weblate](https://hosted.weblate.org/engage/next-player/).

## License

XvPlayer, like Next Player, is licensed under the GNU General Public License v3.0. See the [LICENSE](LICENSE) file for more information.
