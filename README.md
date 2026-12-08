# XtraKick TV

An unofficial open-source **Kick.com** client for **Android TV**, used with the remote only.

A fork of [XtraATV / XtraPlus](https://github.com/razeNFR/XtraPlus) (TV interface) with the Kick.com support of
[Xtra-Kick](https://github.com/tibor1234567895/Xtra-Kick), both based on [Xtra](https://github.com/crackededed/Xtra).
Not affiliated with Kick.

## Download

**Downloader app on the TV: code `5356074`**

Or get the APK from the [Releases](https://github.com/mmenzyns/XtraKickTV/releases/latest) page. This link always
downloads the newest version:
[`XtraKickTV.apk`](https://github.com/mmenzyns/XtraKickTV/releases/latest/download/XtraKickTV.apk).

From a computer:

```
adb install -r XtraKickTV.apk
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

## Releases and versioning

Releases are automatic: every push to `master` runs [semantic-release](https://github.com/semantic-release/semantic-release)
(`.github/workflows/release.yml`, `.releaserc.json`). The commit messages since the last release decide the next
[semantic version](https://semver.org), so they follow [Conventional Commits](https://www.conventionalcommits.org):

| Commit message | Release |
|---|---|
| `fix: VOD stays black after seeking` | patch, 1.1.0 → 1.1.1 |
| `feat: chat replies with the remote` | minor, 1.1.0 → 1.2.0 |
| `feat!: …` or a `BREAKING CHANGE:` footer | major, 1.1.0 → 2.0.0 |
| `chore:`, `ci:`, `docs:`, `refactor:`, `test:` … | no release |

A release builds the APK with that version (`versionCode` = major × 1 000 000 + minor × 1 000 + patch), tags
`v<version>`, publishes the GitHub release with `XtraKickTV-<version>.apk` and `XtraKickTV.apk`, and commits
`CHANGELOG.md` and the in-app release notes (`docs/release-notes.md`). Local builds are `<last release>-dev`.

## License

[GNU AGPL v3](LICENSE).
