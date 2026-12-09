# Verification and handoff

Target branch: `ui-overhaul`. Released baseline: `v0.8.25` (`df37f56`), production version code 150. Candidate defaults: 0.8.26 / 151; the release workflow still assigns its normal monotonically increasing code and still uses the existing release signing configuration. No release is part of this work.

## Compatibility

- `scripts/upgrade_preservation.py` builds the released source at the exact tag with test-only instrumentation added, seeds it through the old application, then installs the candidate over it with the same **debug** signing key. It verifies package identity and invokes `UpgradePreservationTest.verifyUpdatedInstall`. This exercises the persistence contracts but is not a production-signed upgrade test.
- **Passed on API 30:** [seedOldInstall](evidence/upgrade-seed-api30.txt) and [verifyUpdatedInstall](evidence/upgrade-verify-api30.txt). Version 150 → 151 was an in-place install with unchanged UID and first-install time. The candidate opened the old Room and DataStore files and verified library membership, Saved/Liked/Reading flags, history and progress, follows, language/reader preferences, settings and saved search, MangaDex and source-specific IDs, manifest and page digests, and offline access without transport.
- The protected path diff against `v0.8.25` is empty for the Room schemas, data/domain code, manifest, FileProvider XML and workflows. The Android application build diff is limited to version defaults. The tiled reader class, strip cache, normalized position code and painter bindings are not replaced; `ReaderScreen.kt` changes the chrome around them.
- No persisted settings or entity changes are needed. No startup migration, clear, import, or data reset was added. Existing user-initiated settings actions remain in place.

## Runtime checks

`testDebugUnitTest`: 271 discovered, 262 passed, 9 skipped, no failures. `lintRelease`, `assembleRelease`, `assembleDebug` and `assembleDebugAndroidTest` succeeded. All 14 Python script tests passed. The 0.8.26 changelog renders through the existing release-notes validator. No existing test assertions or protected production files were edited to obtain those results.

[14 targeted API 30 tests passed](evidence/device-regressions-api30.txt): palette contrast, Library/Queue UX (including narrow large-text RTL selection), title library assignment, Discover metadata retry, reader controls and updater coordination. This is not a full OS/device matrix. The screen implementation batches are separate commits, but their runtime upgrade check and release lint/build were run on the integrated candidate, not independently at each intermediate commit.

Use `scripts/capture_overhaul.py` with the assembled app and instrumentation APKs on a disposable API 30 emulator. Use 160dpi so `360×640`, `411×891` and `800×1024` pixels correspond to the requested layout dp sizes. The fixtures use synthetic content and a deterministic source error, not live manga artwork. Use `--large` for a 200% text + animations-disabled run.

**Native screenshot evidence:** [100% at all three sizes](evidence/screens/normal/), [130% at 360×640](evidence/screens/130-percent/) and [200% at 360×640 with animations off](evidence/screens/200-percent/). Each theme/size covers Library, Discover, Authors, title, reader controls, Downloads and Settings, plus empty Library and a MangaDex error. The reader stays dark in both themes. Captures verify that the destinations and reader close control have 48dp targets. A first capture attempt encountered an Android system-bar transition when checking Close; the test now waits for the real control to be visible before checking its width. At 200%, some destination labels wrap and the Library masthead scrolls separately to keep the covers reachable; the Continue strip may initially sit below that masthead's viewport.

These captures and semantics checks are not a manual TalkBack or Switch Access walkthrough. Full keyboard/D-pad focus traversal, live source verification, all modal and native picker states, non-API-30 devices, and physical low-memory performance remain unverified. The Compose previews compile as part of the app but were not separately rendered in Android Studio.

Measure results separately: unsigned shrunk APK vs signed release size is an approximate size comparison; `am start -S -W` is first activity draw, not time to a populated Library; reader PSS depends on source artwork, decode mode, and cache state. Do not extrapolate emulator measurements to physical devices, or a cold-launch number to offline page latency.

The published signed APK is **2,896,092 bytes**. The shrunk unsigned 0.8.26 APK is **2,883,804 bytes**. With the same local, test-only signer the baseline and candidate shrunk APKs are both **2,904,155 bytes**, under the 30 MB target. The local key was used exclusively for comparison, not in release configuration or for publishing.

The initial signed baseline cold-start sample on API 30 ARM64 at 360×640 with 2 GiB configured was `2854, 2959, 1927, 2291, 2272` ms (median **2291 ms**). Exploratory debug samples gave **6507 ms** before and **2150 ms** after, with active background work during testing. These are not a defensible speedup measurement and do not establish the two-second usable-Library target; they time activity launch, not readiness of the populated app.

In the same emulator and signing setup for both shrunk builds, after one warm-up, five force-stopped cold starts gave `1104, 868, 1014, 757, 794` ms for 0.8.25 (**868 ms median**) and `1154, 961, 878, 688, 590` ms for 0.8.26 (**878 ms median**). The 10 ms difference is smaller than the run-to-run spread. This is an empty-Library first-draw measurement. The first launches after installing the APKs were slower (2211 and 2380 ms respectively); neither sample certifies a populated Library, a 2 GB physical phone or time to decode a downloaded chapter.

`scripts/measure_overhaul_reader.py` installed the two locally signed shrunk APKs in place on a second, clean API 30 emulator with 2 GiB configured. It opened the same three-page 1200×1800 offline fixture and sampled total process proportional set size after page display. [Raw measurements](evidence/reader-pss-api30.json): **36.7 MiB** median before, **33.3 MiB** after. The [candidate frame](evidence/reader-minified-candidate-api30.png) shows the decoded synthetic page. Both samples are below 150 MB for this paged fixture, not for a worst-case Webtoon or physical device. The debug screenshot runs include a test runner, other screens and fixture catalogs (roughly 199–215 MiB); their process sizes are not comparable to the shrunk reader benchmark.

## Remaining visual literals

Source marks in `SourceIcon.kt`, edge and gesture geometry in reader code, fixed cover proportions and dimensions, one-pixel-like strokes, and status/readability imagery overlays intentionally keep component-local values. The native verification WebView, embedded updater/backup/picker dialogs, reorder affordances and pre-existing author/filter surfaces are not all separately rethemed beyond inheritance of the shared theme. Existing Material and Coil progress behavior remains; no bespoke animated transition was added.

## Backup before a production upgrade

Use Settings → App → Backups to export a reviewed metadata backup and copy it outside the device. Export irreplaceable downloaded/imported comics as CBZ and copy saved pictures separately. Metadata backup does not carry managed download bytes, device settings or source sessions. Keep a record of settings you depend on, and do not uninstall the existing app to install an update.
