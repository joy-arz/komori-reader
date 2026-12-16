# Phase E — Android catalog and author-update reliability

## E.1 / C1 — Titles for unsaved author updates

- Started on `d1453fd` after the authorized v0.8.35 release. Compress leaves catalog identities, source access, author snapshots, and saved-search semantics unchanged; no Phase E scope adjustment is needed.
- v0.8.35 includes merged Phase A–D and Compress. The signed [release run](https://github.com/joy-arz/komori-reader/actions/runs/49748887979) passed provenance, build, signing, API 26 and API 36 upgrades, and publication. Verified the public APK against `SHA256SUMS.txt`, `update.json`, and the v0.8.34 signer.
- Baseline fixture: two unsaved works from the same author, one saved title, one orphan update, and no live source calls. Test the real Updates headings, counts and click action without adding the works to the main Library.
- **Red:** Disposable API 30 baseline failed at the assertion that the first unsaved author's work has its real heading (`Birds at Dawn`).
- **Candidate:** Left-join titles into an update-only Room projection. Keep the main Library query and notification-worker queries intact, show an unavailable fallback for missing metadata, and disable orphan article links. A stale tap rechecks the title through Room.
- Independent review cleared the projection, ordering, orphan handling, and unchanged Library membership. No schema or migration changes.
- **Local verification:** Disposable, network-disabled API 30 **24/24**, including the unsaved/saved/orphan title fixture, update-dismissal navigation, offline Library and discovery permission controls. Both debug APKs, JVM **332 passed / 9 skipped**, lint and `git diff --check` passed. No live catalog or signed release test for this unit.
