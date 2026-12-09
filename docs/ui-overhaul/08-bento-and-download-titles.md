# Bento Settings, grouped Downloads, and compact title details

- Settings opens as four bento tiles (Reading, Sources, App, Support). Tiles adapt to content and fall back to a single column on especially narrow windows.
- Downloads opens in title view. Each title card shows its cover, completed/total tracked chapters, and aggregate committed-page progress when all tracked page totals are known. When a total is unknown, progress uses completed chapters instead. Queue and Offline filter which titles and chapters appear; a title's summary still reflects all its tracked downloads. Tap a title for its chapter list and existing actions. Long-press retains title-level selection, and the queue menu still offers a flat queue-order view.
- Discover indexes saved title names outside individual cover cells, skips recentering an already-visible source chip, and removes excess space under short captions. Navigation updates layout once per destination and animates only the selection indicator and label for 150 ms.
- Title details takes the smaller cover, compact summary disclosure, chapter filter pills and bordered chapter rows from the two references. Ratings and timestamps aren't invented. Save, Libraries, Like, language labels, chapter filters and reader behavior are retained.

## Screenshot review checklist

1. **Discover search:** Reopening an existing query puts the caret after the final character. Editing or moving the caret while the field is open still works normally.
2. **Custom Library pills:** Use a 28dp visual pill with a 48dp minimum target and 4dp below the row.
3. **Discover header and navbar:** Use an icon-only search control. Shrink the visible active pill to 38dp and the dock footprint to 58dp, excluding system insets, while retaining 48dp navigation targets at standard phone widths.
4. **Browse viewport:** Remove “Browse titles,” keep breathing room below the divider, and clip content at all four corners in the shared cover grid and main app scrolling lists. The search results heading stays. Reader pages are intentionally unmodified.

Title details also reuses the foreground cover to create a low-opacity, softly blurred backdrop behind the hero. The effect fades into the normal theme and does not tint chapter rows, menus or the reader. No additional cover request or dependency is needed; if the cover isn't available as a bitmap, the solid theme remains.

This is visual and navigation work only. No persisted keys, database schema, download progress contract, reader engine, signing, or release workflows changed. Frame-time improvement has not been benchmarked.

## Verification

The final 360×640 capture flow passed in both themes at normal and 200% text on API 30. In addition to checking the presence of the cover backdrop and the Settings tile positions, the normal-text capture deliberately moves the search cursor to the start, closes the field, and verifies that reopening puts it at the end.

[Title Details](evidence/bento/title-backdrop-dark.png) · [Discover](evidence/bento/komori-360x640-dark-discover.png) · [Downloads](evidence/bento/komori-360x640-dark-downloads.png) · [Settings](evidence/bento/komori-360x640-dark-settings.png)
