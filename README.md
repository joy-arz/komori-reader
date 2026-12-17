# Komori

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="Komori icon">

A free Android reader for manga and comics, built with Kotlin and Jetpack Compose. No account, ads, or analytics.

[![Release](https://img.shields.io/badge/release-0.8.36-A3E635)](https://github.com/joy-arz/komori-reader/releases/latest)

[Install](#install) · [Features](#features) · [Sources](#sources) · [Backup](#backup) · [Build](#build) · [Release process](#release-process) · [Changelog](CHANGELOG.md)

## Install

**Komori 0.8.36 is available.** Requires Android 8.0 or newer.

### [Download komori-0.8.36.apk](https://github.com/joy-arz/komori-reader/releases/download/v0.8.36/komori-0.8.36.apk)

Install the signed APK over your existing copy to keep your library, reading progress, and downloads. In [GitHub Releases](https://github.com/joy-arz/komori-reader/releases), choose the APK under **Assets**, not a source archive.

The in-app updater checks the package, version, file size, checksum, and signing certificate before handing the APK to Android for confirmation. Stable excludes prereleases; Preview includes them.

<!-- VIRUSTOTAL:START -->
### VirusTotal scan · 0.8.36

[![VirusTotal result for Komori 0.8.36](docs/security/virustotal/0.8.36.svg)](https://www.virustotal.com/gui/file/83a23891b70217b63d97d18038f46725c7c05ef81122a0057b8afa8711565d9c/detection)

**0 malicious · 0 suspicious · 67 undetected.** [Open this APK’s VirusTotal report](https://www.virustotal.com/gui/file/83a23891b70217b63d97d18038f46725c7c05ef81122a0057b8afa8711565d9c/detection).

APK: `komori-0.8.36.apk` · SHA-256: `83a23891b70217b63d97d18038f46725c7c05ef81122a0057b8afa8711565d9c`.

This is a point-in-time result for this exact APK, separate from Google Play Protect’s installation checks.
<!-- VIRUSTOTAL:END -->

## Features

<img src="docs/images/readme-discover.webp" width="180" alt="Discover">&nbsp;
<img src="docs/images/readme-title-details.webp" width="180" alt="Title details">&nbsp;
<img src="docs/images/readme-downloads.webp" width="180" alt="Downloads">

- **Read:** Paged left-to-right or right-to-left, or continuous Webtoon. Resume at a saved page or scroll position, zoom, and use per-title language and reader preferences.
- **Organize:** Save and like titles, create custom libraries, and follow creators. Library, history, and progress stay on your device. Optional background checks can surface new chapters and works by followed authors.
- **Browse:** Search, filter, and save searches. Language, genres, author browsing, and sort options depend on the source.
- **Read offline:** Queue chapters, pause or resume transfers, and open completed downloads without a source refresh. Import local CBZ files or folders and export completed chapters as CBZ. Android can delay or stop background work.
- **Compress:** The tab sits immediately before **Settings**. Compression works offline, one downloaded chapter at a time. The app verifies a smaller replacement before removing originals. Library entries, downloaded status, and progress stay intact. JPEG recompression can reduce quality; animated and unsupported pages stay unchanged.

## Sources

Fresh installs enable AsuraScans, HiveToons, DemonicScans, WeebCentral, and Atsumaru. Manage the order and enable MangaDex or optional adult catalogs under **Settings → Sources**. The first adult-source activation requires 18+ confirmation. Disabling a source does not remove existing library data or downloaded chapters.

| Catalogs | Sources |
| --- | --- |
| Comics | AsuraScans, HiveToons, DemonicScans, WeebCentral, Atsumaru, MangaDex |
| Optional · 18+ | Atsumaru 18+, HentaiZap, ImHentai, Nhentai, Manhwa18.com, Manhwa18.cc |

Source availability can change. Locked chapters stay unavailable, and MangaDex external-only chapters open via their external links. WeebCentral has parser and request tests but limited live verification. When a source requires browser verification, use **Verify source**, complete the check, then select **Retry native access**.

Komori is independent of the listed sites. Bundled icons belong to their respective owners; see the [source artwork provenance](docs/images/source-icons/provenance.json).

## Backup

Go to **Settings → App → Library backup** to export or restore UTF-8 JSON. Backups include library metadata, reading positions, followed creators, custom libraries, and per-title preferences. They exclude device settings, source sessions, download jobs, and image files. Export completed chapters as CBZ and keep separate copies of imported comics.

Restore validates the whole file, previews the merge, and keeps existing values by default. It matches entries by source identifier and applies metadata in one database transaction. Format `komori.metadata.backup` version 2 accepts version 1 files and has a 16 MiB file limit.

Optional daily or weekly backups keep 3, 7, or 14 verified copies per installation in your chosen folder. Komori only rotates its own verified automatic backups. Keep separate copies of any legacy backups an older installation might rotate.

## Build

Use JDK 17, Android SDK platform 36, and build-tools 35.0.0. Set `ANDROID_HOME` or add `sdk.dir` to an untracked `local.properties`.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
python3 -m unittest discover -s scripts -p 'test_*.py'
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. Use a disposable emulator for instrumentation. GitHub runs the Android build and API 26, 30, 34, and 36 device checks; pull requests also run targeted API 36 selection tests.

## Release process

1. Add a complete version entry to [CHANGELOG.md](CHANGELOG.md). Merge the PR and verify the build and device checks on the exact `main` commit.
2. Push an immutable version tag, such as `v0.8.36`, on that commit. Tags with a suffix publish prereleases. Release version codes are `100 + github.run_number`; keep the workflow's numbering monotonic.
3. The workflow builds an unsigned APK, signs it with the production key, and tests upgrades from current stable on API 26 and 36 before publishing the APK, `SHA256SUMS.txt`, and `update.json`. Rerun any failed checks on their original commit; never move a published tag.

CI signing uses `ANDROID_KEYSTORE_BASE64`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`. Keep the production key and credentials in an encrypted backup outside Git. For local signing, use `scripts/sign_release.py check` and `scripts/sign_release.py build --version-code <code> --version-name <version>` with the existing key.

The optional `VIRUSTOTAL_API_KEY` enables release scan results; without it, new APKs show as scan pending. Keep the scan markers above so the release workflow can update the exact-version download and scan details.

## Community

[Discord](https://dsc.gg/komori-reader) · [Report a bug](https://github.com/joy-arz/komori-reader/issues) · [Support on Ko-fi](https://ko-fi.com/joyarz) · [Contributors](https://github.com/joy-arz/komori-reader/graphs/contributors)
