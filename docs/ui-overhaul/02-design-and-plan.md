# Komori: a quiet shelf

Komori should feel like opening a well-kept personal bookshelf: paper or charcoal, flat jade accents, and covers as the only visual emphasis. Operational views read like a compact ledger, while the reader frame goes dark and recedes.

The installed UI UX Pro Max CLI generated `design-system/komori/MASTER.md`; its landing-page recommendations are retained there only as provenance, not as implementation requirements. Compose and UX searches covered gesture conflicts, dense lists, truncation, loading/empty/error, chips, filters and semantics. Retain meaningful labels, stable lazy keys, recovery close to errors, scalable typography and no gesture-only actions. Taste Skill was not installed; its GitHub README informed the single visual direction, consistent edges, plain copy, real Android review and restraint. No web scripts, effects or software installation. No ornamental moments; the Continue cover is the one accent.

The Compose index specifically recommended virtualized lists, theme typography, semantic descriptions and local-only remembered UI state. It did not return Compose-specific entries for pointer input, font scale or FilterChip, so those decisions use existing Android APIs and app behavior rather than web recommendations. The UX index suggested separate recovery and empty states, reduced motion, and 44px web targets; use Android's 48dp target instead. Keep source swipes on populated catalogs as a secondary shortcut, alongside explicit source tabs and RTL-aware direction.

| Foreground / background | Light | Dark |
|---|---|---|
| Main ink / canvas | `#121713` / `#F6F8F5` 16.99:1 | `#E6EEE8` / `#121713` 15.34:1 |
| Muted / resting surface | `#56665D` / `#FFFFFF` 6.08:1 | `#B1C0B7` / `#1B241E` 8.42:1 |
| Primary button text / fill | `#FFFFFF` / `#1F6256` 7.14:1 | `#102E25` / `#9ED6C3` 8.93:1 |
| Selected text / fill | `#17483F` / `#D8ECE1` 8.36:1 | `#C5EBDE` / `#28483C` 7.83:1 |
| Control outline / canvas | `#748477` / `#F6F8F5` 3.70:1 | `#87998D` / `#121713` 6.02:1 |

Ratios are WCAG relative luminance on opaque colors; artwork overlays, error roles and disabled states are separate. Use system sans: 23/30 screen headings, 20/27 section titles, 16/22 primary rows, 14/21 body, 12/18 supporting text, medium emphasis and normal body. Scale via system sp; labels wrap except where deliberately bounded. Use 4/8/12/16/24dp spacing; target 48dp, icons 24dp (20dp in dense controls). Shapes 6/10/14/18/24dp. No decorative elevation or animation; use normal Material focus, ripple and progress under Android duration scaling. Horizontal positioning is start/end; reader direction stays user-controlled.

Cover cards: 7:10 crops, visible title outside art, semantic full title, neutral placeholder and separate Read button. Chips: selected text/icon and fill, scrollable where necessary; keep active constraints visible. Rows: wraps, modest dividers, subordinate metadata. Buttons: one jade primary per group, text alternatives for recovery. Bars: aligned gutters, bottom destinations stable and selection explicit. Dialogs use theme roles and scrolling lists. Banners use a short heading, useful next action and live region only when status changes. Progress distinguishes indeterminate fetch from measured bytes.

```text
Library   BEFORE: [actions] [multiple strips] [banner] [grid] (floating nav)
          AFTER:  Library / [search and sort] [shelf tabs] / [resume] [covers] / fixed destinations
Title     BEFORE: Title details / cover + many competing actions / chapters
          AFTER:  Back / cover + title / read and save / Chapters + filters / compact chapter rows
Reader    BEFORE: black pages + independently styled chrome
          AFTER:  Back + chapter / untouched page surface / page and actions with dark roles
Downloads BEFORE: header + queue views + visually competing cards
          AFTER:  Downloads / storage and queue views / status first + named recovery actions
```

| Batch | Files | Guard |
|---|---|---|
| Theme and shared | `DesignSystem.kt`, `KomoriScreen.kt`, previews | No persistence edits; old-install fixture and build checks |
| Library | `LibraryScreen.kt`, shared grid | Original callbacks, keyed grids and selection |
| Discovery | `KomoriScreen.kt` | Source IDs, query, retry, verification unchanged |
| Title | `TitleDetailsScreen.kt` | Same release keys, filters and chapter callbacks |
| Downloads | `DownloadsScreen.kt` | No worker, file or manifest changes |
| Settings | `SettingsScreen.kt` | Same settings callbacks, no new keys |
| Reader chrome | `ReaderScreen.kt` | Position and tiled/strip code unchanged |
| States and polish | Shared components, previews and diagnostics | Data-diff review and real runtime matrix |

Assumptions: scope is Android 0.8.25 and the actual enabled source catalog, not adding the example Comix source. Existing Outfit is a baseline discrepancy; system sans meets the brief without adding a font. No release or push is implied by creating the branch.
