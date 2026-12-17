<div align="center">

<img src="docs/images/komori-icon.png" width="128" alt="Komori: a green bat reading an open manga">

# Komori

**A quiet, lightweight Android manga reader.**
Built with Kotlin and Compose. Native online and offline reading.

<br>

[![Release](https://img.shields.io/badge/release-0.8.36-A3E635?style=for-the-badge&labelColor=0A0A0A)](https://github.com/joy-arz/komori-reader/releases/latest)
[![Android](https://img.shields.io/badge/Android-8.0%2B-A3E635?style=for-the-badge&logo=android&logoColor=A3E635&labelColor=0A0A0A)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-A3E635?style=for-the-badge&logo=kotlin&logoColor=A3E635&labelColor=0A0A0A)](#build)
[![No ads](https://img.shields.io/badge/no%20ads-no%20analytics-A3E635?style=for-the-badge&labelColor=0A0A0A)](#features)

<br>

[Download](#install) · [Features](#features) · [Sources](#sources) · [Build](#build) · [Limits](#current-limits) · [Docs](#documentation) · [Discord](#community) · [Support](#support) · [Contributors](#contributors)

<br>

<img src="docs/images/readme-discover.webp" width="180" alt="Discover with source tabs and a grid of manga covers">&nbsp;
<img src="docs/images/readme-title-details.webp" width="180" alt="Manga title details with reading actions, chapter filters, and chapter list">&nbsp;
<img src="docs/images/readme-downloads.webp" width="180" alt="Downloads grouped by title, with offline chapter counts and progress bars">&nbsp;
<img src="docs/images/readme-support.webp" width="180" alt="Komori's in-app Support page with an optional Ko-fi link">

<sub>Screenshots show a configured installation. Fresh installs keep MangaDex and adult catalogs disabled until you enable them.</sub>

</div>

<br>

> **Komori 0.8.36 is available.** Android 8.0 and newer. Install the signed APK over your existing app to preserve your Library, progress, and downloads.

---

## <img src="https://api.iconify.design/lucide/star.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> At a glance

| | |
|---|---|
| <img src="https://api.iconify.design/lucide/layout-dashboard.svg?color=%23A3E635" width="18" height="18" align="absmiddle">&nbsp; **Design** | Black and lime, Outfit typography, floating navigation |
| <img src="https://api.iconify.design/lucide/book-open.svg?color=%23A3E635" width="18" height="18" align="absmiddle">&nbsp; **Reading** | Paged and Webtoon modes, zoom, immersive controls |
| <img src="https://api.iconify.design/lucide/download.svg?color=%23A3E635" width="18" height="18" align="absmiddle">&nbsp; **Offline** | Persistent downloads with integrity checks and repair |
| <img src="https://api.iconify.design/lucide/search.svg?color=%23A3E635" width="18" height="18" align="absmiddle">&nbsp; **Discover** | Twelve source catalogs, language/category/genre filters and author browsing where supported |
| <img src="https://api.iconify.design/lucide/refresh-cw.svg?color=%23A3E635" width="18" height="18" align="absmiddle">&nbsp; **Updates** | Verified in-app updates from GitHub releases |
| <img src="https://api.iconify.design/lucide/lock.svg?color=%23A3E635" width="18" height="18" align="absmiddle">&nbsp; **Private** | No account, no ads, no analytics. Library and reading progress stay on your device |

---

## <img src="https://api.iconify.design/lucide/layout-dashboard.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Features

### <img src="https://api.iconify.design/lucide/layout-dashboard.svg?color=%23A3E635" width="22" height="22" align="absmiddle"> Design and interface

- Black-and-lime design with Outfit typography, outlined collection, setting and chapter cards, green gradient actions and floating navigation.
- Choose System, Dark or Light appearance and compact or comfortable cover density. Existing appearance preferences are retained.
- Settings are grouped into **Reading**, **Sources**, **App** and a full-page **Support** tab. In Sources, hold a handle to drag the order; accessible move actions are available. The first enabled source opens in Discover.
- Background update checks and downloads use a nonblocking banner. Installation dialogs open from **Review/Install**.
- Compact Library and Discover toolbars with icon-triggered search. Library has separate compact **Collection** (Saved, Liked, History, Downloaded) and **Libraries** tabs, with **All** for custom libraries. Custom libraries default to **All titles**, including unsaved members; optional collection restrictions stay visible. Compact collection counts leave more room for covers.
- Swipe left or right across the catalog to change sources in your Settings order.
- Discover filters live in the toolbar. **Verify source** and **Reset search** sit under Source options. Failed title-metadata requests leave successful filtered results visible, with a targeted **Retry metadata** action.

### Library backup and restore

- **Settings → App → Library backup** exports a versioned JSON file through Android's document picker.
- Optional daily/weekly backups use your chosen folder, verify each saved file before pruning, and retain 3, 7 or 14 verified automatic backups. **Back up now** also works with scheduling Off.
- Backups contain saved/liked titles, history and reading positions, followed authors, chapter metadata and per-title reader/group/language preferences, categories and edition links. Device settings, source sessions, download queues and image files are excluded.
- Restore validates the complete file before showing a preview. New entries merge into the Library; existing values are kept by default. Select **Use backup values for matching entries** to replace them. Unrelated entries remain available.
- [Backup format and merge details](docs/BACKUP.md). Metadata writes commit in one database transaction. Invalid files and conflicting chapter ownership are rejected. The format supports files up to 16 MiB. Completed chapters can be exported as CBZ separately.

### <img src="https://api.iconify.design/lucide/book-open.svg?color=%23A3E635" width="22" height="22" align="absmiddle"> Reading

- Direct reading from cover play buttons and page resume. Completion is recorded without an extra Finish action; Read again starts from the first readable chapter.
- Per-title **Left-to-right**, **Right-to-left** and **Webtoon** modes, with app-default fallback.
- Forward and backward continuous webtoon scrolling across chapters, with saved page and scroll position, bounded neighboring-chapter windows and image strips. Works offline, with a Paged/Webtoon switch.
- Chapter/page jump and seek, numeric chapter-gap warnings, and navigation restoration from saved identifiers.
- Brightness, artwork dimming, orientation lock, optional volume-key navigation, and adjustable preload/cache choices. Images load sequentially up to ten pages ahead in paged and webtoon reading, including continuous chapter boundaries; speculative loading never advances reading progress. Cache hits reuse displayed images without forcing reloads during scrolling.
- GIF pages animate in paged and continuous reading, including offline files. Animated WebP uses Android 9+ animation support; Android 8 displays its first frame. Animations above 4 megapixels display their first frame to limit memory use. JPEG, PNG, WebP and BMP are supported; HEIF/AVIF depend on the device’s Android codecs. Long static pages retain bounded tiled decoding. Empty or damaged source images show a specific error rather than being accepted as pages. DemonicScans can try its advertised alternate CDN once for a missing/invalid image; source verification and rate limits still stop the request.
- **Settings → Reading → Clear cached pages** removes temporary reader images while keeping downloads and imported comics. Close the reader first.
- Webtoon pinch zoom and opt-in tall-page detection; Smart Chapter explanations, alternate releases and per-title language.
- Immersive reading starts with controls hidden. Tap the middle of the screen to show or hide them; scrolling leaves them hidden.
- Direction-aware edge taps and swipes in paged mode.
- Tiled pinch and double-tap zoom, plus optional keep-screen-awake.
- Dismissible **Continue reading** banner (restore it in **Settings → Reading**) and direct **Read offline** from Downloads.

### <img src="https://api.iconify.design/lucide/library.svg?color=%23A3E635" width="22" height="22" align="absmiddle"> Library and organization

- Personal library, likes, categories, unread badges, status filters and history stored locally with Room.
- Opt-in daily/12-hour chapter checks, grouped Updates, and optional notifications. Author checks rotate through up to three follows per cycle, checking their latest source page; the first check establishes a baseline.
- Reviewed source/edition transfer with explicit chapter mapping. Number, volume and language must agree for automatic suggestions; originals and progress remain available.
- The **Downloaded** collection includes titles with saved pages and opens their offline chapter list.
- Downloaded titles open from saved descriptions and chapter metadata without waiting for a network refresh. With no connection, only complete downloaded chapters are offered for automatic reading. Online refresh failures retain the saved information.
- Download covers are stored in app files rather than the evictable image cache. Removing the last download for a title cleans its downloaded cover while retaining Library metadata and reading progress. A failed cover fetch does not discard readable chapter pages; refresh the title online to retry.
- Create multiple named libraries from **Library → Libraries → Manage libraries**. Hold a handle and drag to arrange them; accessibility actions also offer **Move earlier / Move later**. Rename libraries, and assign selected titles through **Set libraries**. Use the **Libraries** button beside Save on a title detail page for direct multiple-library assignment and library creation. Existing categories become libraries without losing membership. Deleting a library keeps its titles, progress and downloads. Library order is included in metadata backups. **On open** in Manage libraries remembers the last viewed collection/library by default, or pins a custom library (or All) as the starting view. Deleting a pinned library falls back to All. The filter sheet retains Saved/Liked/History/Downloaded intersections within a custom library; Collection shortcuts stay independent.
- Long-press a title, chapter, download or followed creator to select it. Batch controls appear only during selection; browsing has no idle Select bar.
- Bulk actions: save, like, download, read-state changes, pause, resume, and confirmed deletion or unfollow. Select all applies to loaded or filtered items.
- Possible-duplicate warnings for normalized matching titles already saved from another source. Titles are never merged automatically.
- Dedicated **Authors** tab with compact creator chips, searchable follow management and paginated source catalogs. Source indexes can omit works. HentaiZap artist browsing supplements its index with exact-creator-verified search candidates, including the reported Kanamirubon case. Latest is the default, with Popularity / views, Alphabetical and Author ordering. Latest/popularity blend each creator’s source-ranked results; alphabetical and author ordering apply to loaded works. Local reordering retains loaded pages. Creator pages appear incrementally with bounded requests. Small loaded catalogs are retained when switching between All and individual creators. Filters cover source, title/creator text, language, category, required tags/parodies, saved/not-saved/liked works and Library status; empty filtered pages retain Load more.
- Saved titles keep their source order and receive no Library highlight.
- Compact language badges overlay thumbnail corners when explicit language metadata is available: `en`, `jp`, `sp`, `fr`, `kr`, `ch` and other recognized languages. Browse flags are retained without fetching every gallery; unknown languages remain unlabelled.

### <img src="https://api.iconify.design/lucide/list-filter.svg?color=%23A3E635" width="22" height="22" align="absmiddle"> Smart Chapters

- Language filtering and conservative duplicate grouping.
- Minimal centered chapter markers separate chapters during continuous scrolling, with subtle divider rules and accessible chapter headings.
- Preferred scanlation with strict or fallback selection.
- Chapter lists show source-returned counts, unavailable entries and active filters.
- Choose **Language** on a title to check another translation or all languages.
- Start reading uses ascending chapter numbers, independent of the list's newest-first display option.
- Smart Chapters keeps the current scanlation where possible. Unread and downloaded filters only affect the visible list.

### <img src="https://api.iconify.design/lucide/download.svg?color=%23A3E635" width="22" height="22" align="absmiddle"> Downloads

- For screen-off downloads, open **Downloads → Queue options → Background downloads** (also in **Settings → App**) and allow background downloads in Android’s confirmation. If Android marks the app restricted, allow background battery/data use in its app settings. The app does not grant itself an exemption.
- Background downloads use persisted WorkManager jobs, a foreground progress notification and a timed CPU wake lock. Returning to the app or regaining connectivity reconciles interrupted queued work while preserving paused downloads and intentional retry delays. Closing the activity does not cancel them. Android Force stop and system/device quotas still apply; Android 13+ notification permission controls drawer visibility.
- Persistent ordered chapter downloads with Download now, reordering, cancel without file deletion, explicit network/storage waits, title grouping, Wi-Fi constraint, retries, pause and resume, original or data-saving images, and offline access.
- **Compress** counts manga with original and compressed downloads; mixed titles appear in both counts. **Compress all** works offline, one completed chapter at a time. It replaces downloaded pages only after verifying that the new chapter is smaller. JPEG recompression can reduce image quality. Animated and unsupported pages stay as-is, and remote chapters without saved checksums are skipped. Chapters stay in the same Library entry and remain downloaded with their reading progress intact.
- Local CBZ/folder import and completed-chapter CBZ export through Android document providers, including a preferred export folder. CBZ imports require a complete, single-file ZIP without encryption or ZIP64 records. Metadata backups exclude local pages.
- Bulk options: custom reading-order ranges, all readable, all unread and next 1, 5, 10 or 25 unread. Active and completed downloads are skipped.
- A compact Downloads header shows queued and offline counts. **All / Queue / Offline** tabs separate waiting work from finished chapters. Group titles and pause/resume actions are visible above the queue; Queue options retain background and storage tools. Completed chapters omit redundant progress bars; active transfers retain detailed progress.
- Configurable visible-image retries (off, 3, 5, 10 or 30 seconds, up to three attempts, 3 seconds by default).
- Integrity checks when opening saved chapters, a persistent **Needs repair** status and targeted repair. Intact pages stay accessible with **Read saved pages**.
- **Queue options → Storage & integrity** shows file totals, scans images/checksums and previews delete-read cleanup. Deletion rechecks completed reading progress and skips active downloads; Library/history remain.

### <img src="https://api.iconify.design/lucide/search.svg?color=%23A3E635" width="22" height="22" align="absmiddle"> Discover and browsing

- Source results load the next page automatically near the end. Failures keep a manual retry, and repeated pages stop automatic loading.
- Compact refresh buttons on Discover, Authors, Library, title details and reading preserve the current browsing context and offline files.
- Failed HentaiZap thumbnails get one gallery-cover fallback without opening the title. Successful thumbnails make no extra gallery request; verification and rate-limit failures stay distinct.
- Exact **Tag**, **Author**, **Parody**, **Language** and **Category** name browsing, alongside title search.
- Language and category are separate browse filters. Nhentai can combine them with tags, parodies and creators.
- HentaiZap and ImHentai retain native title filters and refine metadata-search language/category combinations per fetched page. DemonicScans can refine text search by genre.
- MangaDex adds translated-language availability, original language/origin, publication status and content-rating choices, retaining safe/suggestive defaults. Saved searches preserve the new choices.
- Manhwa18 sources add genre/category/status filters where supported. Page-scoped alphabetical text-search sorting is labelled explicitly; local refinements preserve native pagination.
- Gallery details group tappable tags, parodies, languages and categories, alongside authors and artists.
- Source-native popularity sorting:
  - **HentaiZap:** Popular, Top Rated, Downloaded
  - **Nhentai:** daily, weekly, monthly and all-time popularity
  - These are source rankings, not locally calculated view counts.
- HentaiZap metadata extraction excludes unrelated sidebar and ranking tags and strips entity counts from names. Existing saved tags remain compatible, so no database reset is needed.

### <img src="https://api.iconify.design/lucide/shield-check.svg?color=%23A3E635" width="22" height="22" align="absmiddle"> Source verification and network

- Under **Settings → Sources → DNS over HTTPS**, choose Cloudflare (default), Google, OpenDNS, Quad9, AdGuard DNS (unfiltered), or Device DNS. The choice applies to new native catalog and image lookups. If the provider cannot resolve a name, Komori tries device DNS. Browser verification still uses your device’s network settings, and HTTPS certificate checks stay enabled.
- MangaDex image transfers use the dedicated API client and retain a recovered HTTP/1.1 path for 15 minutes after a bounded reset retry. Empty preferred-quality lists fall back to the available image quality.
- The user-operated **Verify source** screen shares source cookies and user agent with native requests and cover loading.
- Reader retries stop automatically for missing pages, invalid content, storage failures and TLS errors. Transient failures have a page-specific session budget; manual retry resets it.
- HTTP 429 and HTTP 503 honor `Retry-After` (seconds or HTTP date). Rate-limited downloads schedule a durable continuation instead of holding the queue; pause/delete cancels the same work chain.
- HTTP 403 stays distinct from a detected verification challenge. Blocked downloads wait for user action instead of retrying repeatedly.
- Cookies are isolated from unrelated image hosts and excluded from app backup.
- Nhentai catalog and reader-manifest GETs retry reset and EOF failures once through a separate HTTP/1.1 connection pool. The browser session and TLS checks stay in place.
- Persistent transport failures explain the network limitation. Verify source handles browser challenges, not connection resets.

### <img src="https://api.iconify.design/lucide/refresh-cw.svg?color=%23A3E635" width="22" height="22" align="absmiddle"> App updates

- Stable/Preview channels, release notes and 24-hour snooze. Automatic checks persist a six-hour success cooldown and 30-minute failure cooldown; manual checks bypass it. HTTP caching supports conditional revalidation when GitHub supplies validators.
- Automatic APK download on unmetered networks, plus manual checking and downloading.
- Verified same-key upgrades through Android's installer.

---

## <img src="https://api.iconify.design/lucide/library.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Sources

Bundled website icons use green circular frames in Discover, Settings, Authors filters and cover badges. Icons remain available offline. Original artwork and provenance are listed in [source icon credits](docs/images/source-icons/README.md).

Reorderable source tabs: AsuraScans, HiveToons, DemonicScans, WeebCentral, Atsumaru, Atsumaru 18+, MangaDex, HentaiZap, ImHentai, Nhentai, Manhwa18.com and Manhwa18.cc. Asura and Hive lead the default order and are enabled alongside DemonicScans, WeebCentral and regular Atsumaru on fresh installations. Atsumaru follows WeebCentral; its separate 18+ catalog stays disabled until enabled through the shared age confirmation. Newly introduced tabs precede existing sources while preserving their relative order; once arranged, the full custom order is retained. Enable MangaDex or other sources in **Settings → Sources**. Enabling the first dedicated adult source asks for an affirmative 18+ confirmation, saved once for later adult-source toggles. Upgrades retain existing choices.

| Source | Status | Highlights |
|---|---|---|
| **AsuraScans** | Native | Comics only; no novels. Title search, latest/popular/alphabetical browsing, genres, full chapter lists, reading and downloads. Locked chapters stay unavailable. |
| **HiveToons** | Native | Title search, latest/popular browsing, genres, full server-rendered chapter lists, reading and downloads. Locked chapters stay unavailable. |
| **DemonicScans** | Native | Reading and downloads. Views, new and title browsing, genre selection. Genre refinement also works during title search. |
| **WeebCentral** | Experimental | Native paged/webtoon reading and downloads, native genre taxonomy, combined title/genre/category/status filters, and clickable title metadata. Parser and request routing have fixture coverage; live reading acceptance remains pending. |
| **Atsumaru** | Native | Regular English comics. Title/author search, genres, category/status filters, popularity/rating/alphabetical/new sorting, complete chapter lists and alternate groups. |
| **Atsumaru 18+** | Optional · 18+ | Separate adult catalog; disabled initially and protected by the shared one-time age confirmation. |
| **MangaDex** | Native | Search, popularity, rating, update and title sorting, genre, language/origin, publication-status and content-rating filters. |
| **HentaiZap** | Native | Popular, Top Rated and Downloaded sorting. Tag, parody, language and category filters. |
| **ImHentai** | Native | Tag, parody, language and category filter combinations in title browsing. |
| **Nhentai** | Native | Daily, weekly, monthly and all-time popularity. Filters combine with tags, parodies and creators. |
| **Manhwa18.com** | Native | Catalog search, genres/categories, status and ranking; translated/raw chapters and lazy reader images. |
| **Manhwa18.cc** | Native | Catalog ranking, translated/raw feeds, genre routes and page-scoped text-search refinements. |

> **Comix is removed.** Existing source preferences are filtered automatically.

Encrypted DNS addresses the tested network’s DNS redirection. Direct endpoint/IP restrictions and site verification can still affect availability. [Source, filter and background-download details](docs/SOURCES_2026-10-26.md).

MangaDex and scanlation groups are credited in the application. This is an independent client, not an official MangaDex app. Source availability and policy can change.

---

## <img src="https://api.iconify.design/lucide/package.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Install

<div align="center">

### [Download komori-0.8.36.apk](https://github.com/joy-arz/komori-reader/releases/download/v0.8.36/komori-0.8.36.apk)

</div>

Or open [GitHub Releases](https://github.com/joy-arz/komori-reader/releases) and expand **Assets**. Choose the `.apk` file, not the source-code archives.

Full releases and earlier alpha builds use the same private release key. Install over your existing app to keep your Library, downloads and reading progress.

<!-- VIRUSTOTAL:START -->
### VirusTotal scan · 0.8.36

[![VirusTotal result for Komori 0.8.36](docs/security/virustotal/0.8.36.svg)](https://www.virustotal.com/gui/file/83a23891b70217b63d97d18038f46725c7c05ef81122a0057b8afa8711565d9c/detection)

**0 malicious · 0 suspicious · 67 undetected.** [Open this APK’s VirusTotal report](https://www.virustotal.com/gui/file/83a23891b70217b63d97d18038f46725c7c05ef81122a0057b8afa8711565d9c/detection).

APK: `komori-0.8.36.apk` · SHA-256: `83a23891b70217b63d97d18038f46725c7c05ef81122a0057b8afa8711565d9c`.

This is a point-in-time result for this exact APK, separate from Google Play Protect’s installation checks.
<!-- VIRUSTOTAL:END -->

---

## <img src="https://api.iconify.design/lucide/wrench.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Build

**Requirements**

- JDK 17 (JDK 21 also works locally)
- Android SDK platform 36 and build-tools 35.0.0
- `ANDROID_HOME` set, or an untracked `local.properties` containing `sdk.dir=/absolute/path/to/sdk`

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

Release builds use R8 and resource shrinking. An unsigned local release can be built with `./gradlew assembleRelease`. Signed releases require the environment variables documented in [release setup](docs/RELEASING.md).

Local signing is automated through JVM `keytool` validation and Gradle. See [releasing instructions](docs/RELEASING.md).

---

## <img src="https://api.iconify.design/lucide/bot.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Automated releases

Every push to `main` and every pull request runs unit tests, lint, debug and minified release builds, and API 26/30/34/36 instrumentation. Pull requests also run five repeated API 36 selection checks. The manually dispatched **Signed upgrade checks** workflow validates published APKs against the 0.7.5 baseline on API 26 and 36, using synthetic data, process death and offline navigation.

A version tag such as `v0.8.18` automatically tests, builds and signs a release APK plus a SHA-256 checksum and updater metadata (`update.json`). The workflow uploads a signed candidate, then requires successful build and API 26/30/34/36 checks for the exact tagged commit before publication.

- Plain version tags publish full releases and mark them as **Latest**.
- Tags containing a suffix remain prereleases.
- After publication, VirusTotal evidence is refreshed for the exact released APK. Latest stable releases also update the README version, download link, hash and scan summary. New scans require the optional `VIRUSTOTAL_API_KEY` Actions secret; without it, new APKs are explicitly marked **scan pending**. Older screenshots are never presented as evidence for a different APK.

Prepare the version and complete changelog before creating a new release tag. Follow the steps in [RELEASING.md](docs/RELEASING.md).

Signing secrets are already configured in repository Actions secrets. No signing material is committed. See [RELEASING.md](docs/RELEASING.md) for key backup and release details.

---

## <img src="https://api.iconify.design/lucide/refresh-cw.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> How app updates work

If your installed build does not offer in-app updates, install the current signed APK from GitHub Releases. Automatic checks use public GitHub releases with a persistent cooldown. Stable excludes prereleases; Preview includes them.

- Failed update checks do not block reading.
- Automatic APK downloads run on unmetered connections when enabled in Settings. Choose a manual download to use mobile data.
- Android requires permission to install from Komori and confirmation in its installer. This is not a silent system installation.
- The updater verifies expected file size, SHA-256 checksum, package name, release version name, increasing version code and the existing signing certificate before installation.
- No GitHub token is stored in the app.

---

## <img src="https://api.iconify.design/lucide/triangle-alert.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Current limits

<details>
<summary><b>Reader</b></summary>

<br>

- Webtoon mode saves the vertical position within each source page. Paged mode saves the page, not its zoom and pan viewport.
- Continuous chapters can be disabled in Settings. Webtoon zoom is bounded to 3×; tall-page mode detection is opt-in.

</details>

<details>
<summary><b>Library and sync</b></summary>

<br>

- Library metadata and creator follows remain local. Scheduled source checks use best-effort source catalogs; a latest-page author check can miss uploads between runs.
- AniList/MAL tracking is deferred until core acceptance.
- Metadata backups exclude downloaded image files, device settings and source sessions. Export completed chapters as CBZ separately.

</details>

<details>
<summary><b>Chapters and downloads</b></summary>

<br>

- Smart Chapters uses deterministic selection, not translation-quality scoring. Unnumbered releases and different volumes stay separate. Volume metadata inconsistencies may leave duplicates visible.
- Download work is interruptible and Android may delay it. There is no promise of uninterrupted large background transfers. Work checkpoints each page and retries.

</details>

<details>
<summary><b>Performance</b></summary>

<br>

- Low-end performance budgets are goals. They are not yet verified on a physical 2 GB device.

</details>

<details>
<summary><b>Source limitations</b></summary>

<br>

- MangaDex external-only chapters cannot supply pages to the native reader. Start reading skips those entries and chooses the first readable chapter. Their separately labeled external links remain available.
- DemonicScans and WeebCentral pages use the native paged and webtoon reader and the same download storage, not embedded website readers.
- Completed downloads can be opened directly without a source refresh. MangaDex IDs and existing library and download data are retained.
- Source websites may block requests or change their HTML. WeebCentral's parser and request routing have fixture coverage, but live reading has not been verified on the current network.
- For HTTP 403 or a browser-verification prompt, use **Verify source**, complete verification manually, then **Retry native access**.
- Download jobs waiting for verification retain completed pages. Resume them from Downloads after verification.
- In **Verify source**, **Reset this source** clears that source’s used cookies and site storage while retaining other sessions. **Clear all sessions** clears browser cookies and site storage for every source. Library data stays intact.
- Browser verification cannot guarantee that a source will accept native requests. Unsupported sources are not represented as working readers.

</details>

---

## <img src="https://api.iconify.design/lucide/file-text.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Documentation

| Document | Description |
|---|---|
| [Source and session review](docs/SOURCE_SESSION_REVIEW_2026-10-15.md) | Follow-up review of sources and sessions |
| [Implementation plan](docs/PLAN.md) | Roadmap and design decisions |
| [Changelog](CHANGELOG.md) | Full release-by-release changes |
| [Current UI and image validation](docs/reviews/2026-11-06/LIBRARY_QUEUE_IMAGES.md) | Library, Queue, Settings, image compatibility and 0.8.18 delivery evidence |
| [Validation notes](docs/VALIDATION.md) | Earlier test and verification history |
| [Komikku reference review](docs/KOMIKKU_REVIEW.md) | Feature comparison, implemented reader improvements and remaining priorities |
| [Releasing](docs/RELEASING.md) | Signing, key backup and release steps |
| [TODO](docs/TODO.md) | Complete prioritized backlog |

---

## <img src="docs/assets/discord.svg" width="26" height="26" align="absmiddle" alt=""> Community

**[Join the Komori Discord →](https://dsc.gg/komori-reader)**

Ask questions, share feedback, and discuss Komori with the community.

---

## Support

<div align="center">

<a href="https://ko-fi.com/joyarz">
  <img src="docs/assets/support-on-kofi.jpeg" width="100%" alt="Support Komori, the open-source comics and manga reader, on Ko-fi">
</a>

### Help Komori keep growing

Komori is a free, open-source project. If it makes your reading day better,<br>
a coffee helps support continued development, maintenance, and improvements.

<a href="https://ko-fi.com/joyarz">
  <img src="docs/assets/kofi.svg" width="40" height="30" alt="Ko-fi">
</a>

**[Support joyarz on Ko-fi →](https://ko-fi.com/joyarz)**

Support is always optional. Bug reports, translations, and code contributions help too.

You can also find this link in **Settings → Support**.

</div>

---

## <img src="https://api.iconify.design/lucide/users.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Contributors

<a href="https://github.com/joy-arz/komori-reader/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=joy-arz/komori-reader" alt="Komori contributors">
</a>

Maintained by [@joy-arz](https://github.com/joy-arz). Issues and pull requests are welcome.

---

## Star History

<a href="https://www.star-history.com/?repos=joy-arz%2Fkomori-reader&type=date&logscale=&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=joy-arz/komori-reader&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=joy-arz/komori-reader&type=date&theme=dark&legend=top-left" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=joy-arz/komori-reader&type=date&theme=dark&legend=top-left" />
 </picture>
</a>

---

## <img src="https://api.iconify.design/lucide/heart.svg?color=%23A3E635" width="26" height="26" align="absmiddle"> Credits

- **Typography:** Outfit is bundled under the SIL Open Font License. See `app/src/main/assets/licenses/Outfit-OFL.txt`.
- **Icon:** Supplied bat-and-manga artwork, cropped to remove the outer surround. Android applies the launcher shape through an adaptive icon, and the original illustration is preserved.
- **Icons:** [Lucide](https://lucide.dev) via [Iconify](https://iconify.design), ISC license. Discord logo from [Simple Icons](https://simpleicons.org), CC0, colored lime green.
- **Sources:** MangaDex and scanlation groups are credited in the application.

<div align="center">

<br>

*Read quietly.*

</div>
