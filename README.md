# StreamQube

Save, watch and organise video, audio and photos on Android, in one app with no ads, no account and no tracking.

## Features

- **Download** videos, reels, stories and photos by pasting a link, sharing to the app or browsing a site inside it. Uses [yt-dlp](https://github.com/yt-dlp/yt-dlp), with a choice of quality, audio only, playlists, subtitles and sponsor skipping.
- **Watch** with a player that has swipe gestures, speed control, background play, picture-in-picture, subtitles and an equalizer. Chromecast in the `full` version.
- **Live TV and radio** from public lists ([iptv-org](https://github.com/iptv-org/iptv), [radio-browser](https://www.radio-browser.info)) or your own playlists, with a TV guide and stream recording.
- **Library and file manager** with grid and list views, search, copy, move, ZIP and more.
- **Vault** that hides files behind a PIN or fingerprint. Files in it are hidden, not encrypted.
- **Edit**: trim, compress, turn into MP3 or GIF, with FFmpeg.
- **Extras**: follow channels, save WhatsApp statuses, transfer over Wi-Fi, clean up storage, back up settings.

Needs Android 10 or newer. The app id is `com.vtoxi.streamqube`.

## Install

Download an APK from [Releases](https://github.com/vtoxi/StreamQube/releases):

- `arm64-v8a` for almost every phone from recent years
- `armeabi-v7a` for older 32-bit phones
- `x86_64` for emulators and Chromebooks

Every release is signed with the same key. Its certificate SHA-256 is:

```
d6d5da76e7151e224dda0e4f1ee6b869c3c63e47aaf419bf76b453cd96fe499e
```

### Moving from a test build (`app.prism.personal`)

Early test builds used a different app id, so StreamQube 2.8 installs beside them, not over them. Your saved files in Download/StreamQube stay where they are; the new app lists your videos and music from there once you allow media access. To bring over favourites, playlists, history and settings, use Settings > Back up in the old app, then Settings > Restore in the new one. Sign in to accounts again. To keep vault files, restore them to their folders in the old app before uninstalling it.

## Screenshots

See [`fastlane/metadata/android/en-US/images`](fastlane/metadata/android/en-US/images/README.md) for the list still to be added.

## Two versions

| | `full` | `foss` |
|---|---|---|
| Everything above | yes | yes |
| Chromecast | yes | no |
| Google Play services | needed for Chromecast only | not included |
| yt-dlp updates | on by default, from GitHub | off until you allow it in Settings |

Both use the same app id, so they cannot be installed side by side. Each is built for `arm64-v8a` (nearly every phone), `armeabi-v7a` (older phones) and `x86_64` (emulators and Chromebooks).

## Building

You need JDK 17 or newer (21 is used in development) and the Android SDK (platform 36). Point Gradle at the SDK with `ANDROID_HOME`, or `sdk.dir` in `local.properties`.

```sh
./gradlew :app:testFullDebugUnitTest :app:testFossDebugUnitTest   # unit tests
./gradlew :app:assembleFullRelease                                # with Chromecast
./gradlew :app:assembleFossRelease                                # without any Google code
```

The wrapper fetches Gradle 8.14.5 by itself. On Windows, use `gradlew.bat`. APKs land in `app/build/outputs/apk/<full or foss>/release/`.

### Signing (optional)

Without a key, release builds are signed with your own Android debug key. To use a release key, create `keystore.properties` next to this file. It is ignored by git; never commit it. It needs four fields:

```properties
storeFile=
storePassword=
keyAlias=
keyPassword=
```

## Permissions

- **All files access** is for the file manager, the vault and finding videos saved by other apps. It is only asked for when you use them.
- **Display over other apps** and **accessibility** are for the optional floating download button. Both are off until you turn them on.
- **Install packages** is for opening an APK from the file manager.

The app has no server of its own. It contacts the sites you use, the public channel lists, OpenSubtitles.org when you search for subtitles, and GitHub to update yt-dlp (Settings > Update the download engine automatically). Because it fetches yt-dlp from GitHub, F-Droid labels the app with the Non-Free Network Services anti-feature.

## Your responsibility

StreamQube is a general-purpose tool. You are responsible for respecting copyright and the terms of the sites you use it with. Only download what you have the right to. Signing in to a site to download from it can get that account restricted. StreamQube is not affiliated with any site, app or channel named here.

## Licence

Copyright (C) 2026 the StreamQube contributors.

StreamQube is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. It comes with no warranty. See [LICENSE](LICENSE).

It is built on other people's work. See [THIRD_PARTY.md](THIRD_PARTY.md).
