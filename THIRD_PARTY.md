# Third-party software

## Bundled in the app

| What | Licence | Where from |
|---|---|---|
| youtubedl-android 0.18.1 (library, ffmpeg, common) | GPL-3.0 | https://github.com/yausername/youtubedl-android |
| yt-dlp | Unlicense | https://github.com/yt-dlp/yt-dlp |
| FFmpeg, built with x264 and x265 | GPL (FFmpeg itself is LGPL-2.1-or-later; the GPL parts make the whole build GPL) | https://ffmpeg.org |
| x264, x265 | GPL-2.0-or-later | https://www.videolan.org |
| Python 3.12 | PSF-2.0 | https://www.python.org |
| QuickJS | MIT | https://bellard.org/quickjs |
| OpenSSL 3 | Apache-2.0 | https://www.openssl.org |
| PyCryptodome | BSD-2-Clause and public domain | https://www.pycryptodome.org |
| Mutagen | GPL-2.0-or-later | https://github.com/quodlibet/mutagen |
| AndroidX, Media3, WorkManager, Biometric | Apache-2.0 | https://developer.android.com/jetpack |
| Material Components for Android | Apache-2.0 | https://github.com/material-components/material-components-android |
| Coil | Apache-2.0 | https://github.com/coil-kt/coil |
| OkHttp, Okio | Apache-2.0 | https://square.github.io/okhttp |
| Kotlin and coroutines | Apache-2.0 | https://kotlinlang.org |
| Jackson | Apache-2.0 | https://github.com/FasterXML/jackson |
| Apache Commons Compress and Commons IO | Apache-2.0 | https://commons.apache.org |
| Guava | Apache-2.0 | https://github.com/google/guava |
| RTMP client | Apache-2.0 | https://github.com/ant-media/LibRtmp-Client-for-Android |

The FFmpeg and Python packages come prebuilt from youtubedl-android and also contain their usual companion libraries (codecs, fonts, compression, TLS), each under its own licence. Source and build recipes are linked from that project.

## Only in the `full` version

| What | Licence |
|---|---|
| Google Cast SDK and Google Play services | Proprietary: Android Software Development Kit License |

The `foss` version contains none of this.

## Only for tests

JUnit 4 (EPL-1.0).

## Services the app talks to

Channel lists from [iptv-org](https://github.com/iptv-org/iptv), stations from [radio-browser.info](https://www.radio-browser.info), and, when turned on, segments from [SponsorBlock](https://sponsor.ajay.app). Each has its own terms. Subtitle search uses [OpenSubtitles.org](https://www.opensubtitles.org) when you search for subtitles in the player.
