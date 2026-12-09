# Bento Settings, grouped Downloads, and compact title details

- Settings opens as four bento tiles (Reading, Sources, App, Support). Tiles adapt to content and fall back to a single column on especially narrow windows.
- Downloads opens in title view. Each title card shows its cover, completed/total tracked chapters, and aggregate committed-page progress when all tracked page totals are known. When a total is unknown, progress uses completed chapters instead. Queue and Offline filter which titles and chapters appear; a title's summary still reflects all its tracked downloads. Tap a title for its chapter list and existing actions. Long-press retains title-level selection, and the queue menu still offers a flat queue-order view.
- Discover indexes saved title names outside individual cover cells, skips recentering an already-visible source chip, and removes excess space under short captions. Navigation updates layout once per destination and animates only the selection indicator and label for 150 ms.
- Title details takes the smaller cover, compact summary disclosure, chapter filter pills and bordered chapter rows from the two references. Ratings and timestamps aren't invented. Save, Libraries, Like, language labels, chapter filters and reader behavior are retained.

This is visual and navigation work only. No persisted keys, database schema, download progress contract, reader engine, signing, or release workflows changed. Frame-time improvement has not been benchmarked.
