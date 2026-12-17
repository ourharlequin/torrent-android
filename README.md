# Torrent for Android

An ad-free torrent client built with Kotlin, Jetpack Compose and [libtorrent4j](https://github.com/aldenml/libtorrent4j).

- Opens `.torrent` files and magnet links, and lets you pick files before downloading
- Downloads in the background and resumes after a reboot
- Wi-Fi only mode, speed limits, optional seeding
- Video thumbnails and a dark theme
- English and Russian interface, following the system language

## Install

Download the APK from [Releases](https://github.com/ourharlequin/torrent-android/releases), open it and allow installation from that source. Requires Android 12 or later on an arm64 device. Tested on a CMF Phone 1 with Android 16.

Files are saved to `Download/Torrent` unless you choose another folder in the settings.

## Build

You need JDK 21 and the Android SDK with platform 37.1. Set `sdk.dir` in `local.properties`, then run:

    ./gradlew assembleRelease          # arm64 phone
    ./gradlew assembleRelease -Px86    # x86_64 emulator

The APK is written to `app/build/outputs/apk/release/`.

To sign it, create `keystore.properties` in the project root:

    storeFile=release.jks
    alias=torrent
    password=...

Without this file the APK is left unsigned. Keep the key safe: an update only installs over an existing app when it is signed with the same key. Increase `versionCode` for every release.

## License

[MIT](LICENSE). libtorrent4j (MIT), libtorrent (BSD 3-Clause) and the other bundled libraries are covered by their own licenses.
