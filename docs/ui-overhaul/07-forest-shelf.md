# Forest shelf

The user's five-screen concept is the overall visual reference. Komori takes its near-black forest palette, narrow gutters, cover density, tinted chips, compact download cards, and settings directory. Komori's existing floating dock and shared selection animation are retained instead of copying the reference's static bar. The light theme remains available; the current theme and compact-layout preferences are not reset.

- **Library:** Fit three cover columns at 360dp in compact mode at normal text scale; adapt to larger type and narrower windows. Give the shelf scopes icon chips, keep the saved/liked/history controls, and reduce the height of the real Continue card.
- **Discover and Authors:** Share the compact cover grid. Add a catalog section heading; use the actual enabled sources and followed creators, without importing the reference's catalog, portraits, or follower counts.
- **Downloads:** Keep All, Queue and Offline, download grouping and selection, and all actions. Use existing local covers when available, with the existing status, page counts and transfer information in a bordered card. No fabricated rates or progress.
- **Settings:** Start at a card directory for Reading, Sources, App and Support. The same controls remain in these sections; use the visible All settings action or Android Back to return to the directory. No accounts, avatars, promotional or premium cards.

No images from the concept ship with the app. Verification art is synthetic, generated only by the test fixture. No data schema, settings keys, download contracts, signing, deep links, or reader position calculations changed.

## Native previews

[Library](evidence/forest/komori-360x640-dark-library.png) · [Discover](evidence/forest/komori-360x640-dark-discover.png) · [Authors](evidence/forest/komori-360x640-dark-authors.png) · [Downloads](evidence/forest/komori-360x640-dark-downloads.png) · [Settings](evidence/forest/komori-360x640-dark-settings.png) · [Light Library](evidence/forest/komori-360x640-light-library.png)

Debug and instrumentation builds, debug lint, unit tests (262 passed, 9 skipped), and 14 Python tests passed. API 30 captures passed at 360×640 in both themes at normal and 200% text, with no system animation at 200%. The small-phone test asserts three distinct cover columns in Compact mode and reaches the completed fixture through the Offline scope at both text sizes.

All [seven focused device tests](evidence/forest/device-api30.log) passed after adding cleanup for the paused screenshot fixture. The first run found two chapters named `Chapter 2` because the screenshot and queue fixtures both contributed one. No production behavior or queue assertions changed for the rerun.

The first tagged candidate passed [Android build checks](https://github.com/joy-arz/komori-reader/actions/runs/48248385545), but the [full device matrix](https://github.com/joy-arz/komori-reader/actions/runs/48248389086) found four failures on API 26, 30, 34 and 36. The release was not published. The follow-up wraps the Authors toolbar before large text pushes the filter reset offscreen and restores title-cover language semantics. The device tests now exercise source facets through the visible About disclosure and long-press the download card when a single chapter has no separate group header. Release acceptance remains unchanged.
