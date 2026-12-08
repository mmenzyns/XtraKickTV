# XtraKick TV

An unofficial open-source **Kick.com** client for **Android TV**, used with the remote only.

A fork of [XtraATV / XtraPlus](https://github.com/razeNFR/XtraPlus) (TV interface) with the Kick.com support of
[Xtra-Kick](https://github.com/tibor1234567895/Xtra-Kick), both based on [Xtra](https://github.com/crackededed/Xtra).
Not affiliated with Kick.

## Download

**Downloader app on the TV: code `7244187`**

Get the APK from the [Releases](https://github.com/mmenzyns/XtraKickTV/releases/latest) page and install it on the TV
(for example with the Downloader app), or from a computer:

```
adb install -r XtraKickTV-1.0.0.apk
```

It installs next to Xtra, XtraATV and XtraPlus (package `com.xtrakick.tv`).

The APKs are signed with the debug key that is part of this repository, like the project it is forked from: install
them only from the Releases page of this repository.

## Build

JDK 21 and the Android SDK:

```
./gradlew assembleRelease
```

`local.properties` may set `KICK_CLIENT_ID` (public value). Never put a client secret in the app.

## License

[GNU AGPL v3](LICENSE).
