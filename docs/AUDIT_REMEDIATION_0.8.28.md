# 0.8.28 audit remediation

This is the working validation record for the fixes in [the audit](CODEBASE_AUDIT_0.8.28.md). It distinguishes implemented changes from remaining measurements and release acceptance. Nothing here authorizes resetting a user's settings, removing existing chapter bytes, changing release identity, or publishing a new tag.

## Intended behavior and preservation rules

- Saved, liked, and named-library membership remain independent. The restored Downloaded scope includes unsaved downloads as well as saved ones; no existing stored Library destination is rewritten merely by upgrading.
- Mark unread changes completion flags, not saved positions or History. Mark all read uses the current title/language feed; if only cached metadata is available, the result says so and failures on one title do not stop the rest.
- A source choice, search submission, or facet still makes a navigable route. Correcting a disabled source does not make a new history entry. Existing saved-source access remains separate from Discover visibility and consent for diagnostic entry points.
- Download order among **eligible** chapters is still the user's order. A delayed chapter retains its retry time and may be passed by eligible work. Reader Retry is not the same operation as confirmed repair of persisted downloads.
- Do not replace intact saved pages without proven identity or a staged, validated chapter replacement. Keep existing paths, progress keys, library IDs, app package, and production signer. When preferences are unreadable, keep files and prefer offline-safe access over overwriting the settings file.
- Reader completion requires the reader to actually render the relevant end, except for an explicit finish action. Keep prior offsets and distinguish an outgoing checkpoint from the destination's Continue pointer.

## Build and acceptance

| Audit IDs | Changes and remaining acceptance |
| --- | --- |
| A1–A2 | Preserve stored title detail and reader checkpoints in bulk actions. Mark all read uses an authoritative feed when available and distinguishes cached results and per-title failures. |
| A3–A5, A9, A15 | Repair invalid Discover routes without recording them, reload restored/canceled result sets, separate the search draft from the applied route, and return from an update title to Updates. |
| A6–A8, A10–A13 | Restore Downloaded, distinguish unknown unread counts, scope and revalidate selections, repair Authors navigation, and clarify title actions and settings. Manual TalkBack and landscape checks remain. |
| A14, L1–L2 | Memoize repeated UI work and chapter ordering inputs, avoid committing from a stale library-check snapshot, and accumulate errors across check batches. Cumulative author sorting and physical-device cost remain unmeasured. |
| D1, D4, D10, D12 | Keep delayed retries and provider cooldowns without blocking eligible work, reconcile Wi-Fi constraints, preserve ranking on worker updates, and reduce progress writes. |
| D2–D3, D6, D8–D9, D11 | Keep transient retry out of saved-file repair, verify identity before replacement, publish incompatible manifests as staged generations, isolate missing directories, validate export digests, and retain compatibility with legacy paths. |
| D5, D7, D13 | Fall back without rewriting unreadable preferences; distinguish current-feed index from retained history; align backup limits with exported rows and scope restore lookups. |
| S1–S7 | Validate gallery identity, source consent, verification origins, session resets, redirects and pagination. Whole-stream listing failures still surface as errors. Live provider behavior and browser-side reset timing need device checks. |
| S8–S9 | Try other eligible update manifests, recover evicted installer files, and revalidate package, version, hash, and signer before install. |
| V1–V10 | Use rendered-page completion, session-owned transitions, offline restoration, correct animation and replacement geometry, bounded decode, leased image exports, atomic checkpoints, consistent explicit gap warnings, and cache convergence after releasing leases. Physical device memory and fast-fling behavior are not certified. |
| R1–R2 | Require exact trusted-main checks before signing and gate publication on exact signed-APK upgrades. The release-only gate has not been run by this audit branch. Repository protection is still a separate prerequisite. |
| R3 | Expand fixture and frame/timing evidence; enforced performance budgets, Discover and long-Webtoon traces, and physical-device measurements remain open. |
| I1–I8 | Local prototype changes only. Swift parsing and the macOS harness are not substitutes for UIKit, simulator, package-suite, or device validation. |

Local unit, instrumentation, app build, and lint results must be recorded from the integrated revision. An unsigned local build is not evidence of a production-signed upgrade. The GitHub release policy changes require external repository rules to be checked separately; this work does not push a release tag or deploy signing changes on GitHub by itself.

Live source changes, physical-device performance, TalkBack and signing-key controls cannot be certified by passing unit tests. The local iOS prototype is not tracked in Android commits and its validation is separate.

The release workflow now separates trusted-main provenance, unsigned Gradle build, signing, and exact-APK upgrade smoke tests. It does not change the production signer. GitHub-side rules and signing-environment restrictions still need an owner review; repository-level secrets alone do not establish that boundary. Do not use a tag to test these changes until main and its acceptance checks are green.

The local iOS audit pass has a reversible backup and passed Swift parsing plus seven macOS harness checks (including offline retry, restoration isolation and paging behavior). It still needs an iOS SDK, full package dependencies, simulator tests and real-device measurement. It is excluded from the Android commit.
