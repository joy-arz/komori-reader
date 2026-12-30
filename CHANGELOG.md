# Komori changelog

## 0.8.45

- **Downloaded** honors the saved reread setting. **Direct Read** still opens completed local imports, while remote **Offline Continue** no longer restarts completed chapters or clears their progress.
- Protect published chapter files during download replacement, deletion, and compression recovery. Keep interrupted replacements from deleting the previous readable copy before the new one is ready.
- Save Library title edits together and reject backup or edition-transfer references that would attach reading history to the wrong title.
- Preserve search pagination through ManhwaDesu pages without comic results, reject mismatched Indonesian catalog redirects, and improve Nhentai pagination and cover selection. Native Nhentai access can still be blocked by the source's verification challenge.
- Apply source consent consistently and prevent stale verification sessions from restoring cookies after a session reset.

## 0.8.44

- Remove embedded metadata from the README logo and support banner without changing the artwork.
- Leave the Android app and its features unchanged from 0.8.43.

## 0.8.43

- Show an empty result for MangaPoi searches with no matches. Keep valid KomikDewasa pages hosted on the source itself and reject malformed page lists or catalog redirects that return the wrong page.
- Use a ManhwaDesu backup reader only when it has a complete page list with the expected count. Reject chapter lists that fall short after duplicate and foreign links are removed.
- Keep the last good chapter list, downloads, and reading progress when a refresh or edition transfer encounters a chapter ID that belongs to another title.
- Handle malformed Nhentai catalog links and lazy-loaded covers, and distinguish a verification challenge from a connection failure. Native Nhentai access may still be unavailable even when the website loads in the browser.

## 0.8.42

- Open older KomikDewasa and Madloki chapters that use plain single-segment reader links instead of `/slug-chapter-N/` addresses, while still rejecting foreign or non-chapter links.
- Read KomikDewasa pages from the innermost reader area and skip loading, donation, and other source-hosted graphics; chapters without public image pages now fail cleanly.
- Restore missing KomikDewasa thumbnails, including search results with no cover and thumbnails that fail to load, from the title page.

## 0.8.41

- Keep nonnumeric ManhwaDesu and MangaPoi chapter labels, including `END` chapters and whitespace-padded titles, as readable unnumbered releases instead of dropping them, and select any complete ManhwaDesu reader source while preferring the manifest default.
- Extract ManhwaDesu and MangaPoi status and genre metadata, open genre tags in genre browsing with pagination, and reject unsupported filter combinations before making a source request.
- Add KomikDewasa as an optional 18+ Indonesian source with catalog browsing, title search, clickable genre browsing, chapter lists with `END` and unnumbered labels, public image chapters, and a bundled source icon.

## 0.8.40

- Add ManhwaDesu and MangaPoi as optional 18+ sources for Indonesian title search and public image chapters, with bundled source icons.
- Remove MangaDex from Discover and source selection while keeping existing Library entries, reading progress, downloads, and legacy reading support.
- Persist compression batches so Resume compression continues from the saved chapter after an interruption or app restart, and recover replacements that were already verified and committed.
- Make native connection failures easier to diagnose by clarifying whether a retried source dropped before receiving a response or while reading it.

## 0.8.39

- Shuffle titles in a custom library without changing its saved order. Tap Restore library order to undo the shuffle, or restart Komori to reset it.
- Compress finishes pending cleanup before staging another chapter. If cleanup can't safely finish, it pauses the batch and keeps the files for a retry.
- Download replacements are synced before old files are removed. After an interruption, Komori can finish cleanup for a verified replacement that was already marked complete.
- HentaiZap Discover keeps English and Popular selected while following numbered pages. Duplicate gallery links are consolidated and malformed links no longer break the results page.
- Nhentai retries interrupted catalog and page-list responses that end early, and explains when the retry also fails.

## 0.8.38

- Komori uses Android's DNS settings for catalogs and images. The in-app DNS-over-HTTPS provider picker has been removed.
- Source lookups no longer wait for the app's saved DNS provider on startup. Android Private DNS and HTTPS certificate verification are unaffected.

## 0.8.37

- Settings puts Reading above side-by-side Sources and App cards, with Support below. Cards stack on narrow layouts when text needs more room. A Komori illustration appears only when it fits below the cards.
- Choose Cloudflare, Google, OpenDNS, Quad9, AdGuard DNS (unfiltered), or Device DNS under **Settings → Sources**. The choice is saved and applies to new native catalog and image lookups.

## 0.8.36

- Find **Compress** immediately before **Settings**, now the last item in the navigation bar.
- See actual titles in author updates even for works you haven't saved. Followed authors' first checks and overlapping refreshes preserve seen updates and avoid false first-check discoveries.
- Browse the newest works first on both Atsumaru catalogs. Author language and required-tag filters use each source's supported choices or verified title details.
- Reuse Asura and Manhwa genres from title details and saved searches. Komori rejects searches it cannot save intact and clears old genre options when you switch sources.

## 0.8.35

- Use the new **Compress** tab to free space without removing manga from your Library or Downloads. Komori works offline, verifies each chapter before replacing its original files, and preserves reading progress and offline access. JPEG recompression can reduce image quality.
- Keep unfinished downloads stopped when you cancel them, validate chapter and page lists before using them, and only mark a chapter read after its final page renders.
- Open the intended chapter and page more reliably across offline entry, Continue, rereading, Webtoon continuity, refresh, and expired image links.
- Keep replacement downloads bounded without discarding protected pages, reject incomplete CBZ and cloud-folder imports, and continue CBZ export when Android recreates the destination picker.

## 0.8.34

- Keep saved gallery images and their references when storage cannot be checked. A failed legacy delete no longer makes a later retry delete a replacement image.
- Protect completed downloads, resumed jobs, and chapters open in the reader from queue cleanup. **Stop** prevents the next bulk-delete batch from starting.
- Respect enabled sources and device-local consent in Discover, Authors, and edition transfer. Turning a source off stops fresh discovery without removing saved titles or downloaded chapters.
- Export and restore multiword DemonicScans and WeebCentral genres without changing the backup format. Older app versions may reject backups containing these values.
- Rotate automatic metadata backups per installation. The new rotation leaves older snapshots alone; keep a separate copy of any legacy snapshots you need if an older app still writes to the same folder.

## 0.8.33

- Find rating-only adult comics in Atsumaru 18+ without exposing them in the regular catalog or changing the age confirmation.
- Read AVIF pages that Android's built-in decoder cannot open, including pages in Atsumaru that have no WebP alternative.
- Pace Atsumaru bulk downloads across both catalogs, honor rate-limit cooldowns, and pause the Atsumaru queue when verification is required without holding up other sources.

## 0.8.31

- Keep saved pages intact when a replacement download fails. A chapter waiting to retry no longer blocks eligible downloads from other sources, and changing Wi-Fi-only settings preserves queue order and retry state.
- Restore complete offline chapters without asking the source for a page count. Mark chapters complete after the final page renders, and preserve page positions and History when marking titles unread.
- Restore the Downloaded Library view, including titles not in Saved. Improve Discover search and Back navigation, and make title and Library actions clearer.
- Improve source verification and session reset behavior. The updater can try another eligible release if a newer listing is unusable, or download the APK again if Android removes the cached copy.

## 0.8.28

- Open Settings in a four-tile grid for Reading, Sources, App and Support.
- Group Downloads by manga, with cover thumbnails and overall progress. Tap a title to see individual chapters and their download controls; the flat queue-order view is still available.
- Reopen Discover search with the cursor at the end of the existing query. Make search icon-only, compact the custom Library chips and floating navigation, and round the edges of the main scrolling areas.
- Shorten the navigation animation and reduce repeated title matching during Discover scrolling.
- Give Title Details a compact layout with a subtle, blurred backdrop from the manga’s own cover. Chapter lists and reader pages keep their solid backgrounds.

## 0.8.27

- Give Library, Discover and Authors a cover-first layout, with three columns at typical phone widths in Compact mode, tighter filters, and a clearer Continue reading card.
- Darken the forest theme while keeping emerald accents and the light theme. The familiar floating navigation bar now has a glass-like finish and a sliding active pill.
- Make title details easier to scan, keep cover language labels accessible, and show download covers, status and offline actions together in compact cards. Open **About this title** to browse source metadata.
- Keep author filters and their reset action reachable on narrow screens with large text, and group Settings into Reading, Sources, App and Support.
- Refresh dark reader controls without changing how pages are drawn or reading positions are stored. Existing libraries, settings, progress and downloads stay in place.

## 0.8.26

- Give Library, Discover and Authors a cover-first layout, with three columns at typical phone widths in Compact mode, tighter filters, and a clearer Continue reading card.
- Darken the forest theme while keeping emerald accents and the light theme. The familiar floating navigation bar now has a glass-like finish and a sliding active pill.
- Make title details easier to scan, explain Smart Chapters alongside chapter filters, and show download covers, status and offline actions together in compact cards.
- Organize Settings into Reading, Sources, App and Support. Refresh the dark reader controls without changing how pages are drawn or reading positions are stored. Existing libraries, settings, progress and downloads stay in place.

## 0.8.25

- Recover older HentaiZap galleries whose page manifest advertises PNG files that are actually JPEG. Retry the JPEG sibling only after the published page is missing or cannot be decoded, and preserve resume identity across the extension or image-host repair.
- Complete Nhentai's date-of-birth age gate automatically with the site's own `age_verified` cookie for both browser verification and native requests, so verification no longer repeats the age form.
- Keep Atsumaru and Atsumaru 18+ pages in the order the source publishes them, including downloaded chapters. Repeated or out-of-order page numbers no longer reorder the reader away from the website's reading sequence.

## 0.8.24

- Preserve the image format Atsumaru publishes instead of rewriting every AVIF page to WebP. AVIF-only chapters download again, while the WebP sibling is retried only when the published AVIF is missing or cannot be decoded on the device.
- Resume Atsumaru downloads across a WebP/AVIF manifest change without discarding pages that already downloaded.
- Retry Manhwa18.cc image transfers that fail with HTTP 505 over HTTP/1.1, and keep using that compatibility protocol for subsequent pages.

## 0.8.23

- Keep Saved and custom libraries independent. Assigning a title to a custom library no longer adds it to Saved, membership-only titles stay visible in Libraries and in metadata backups, and removing an assignment leaves Saved untouched.
- Make custom-library switching single-select: choosing another library replaces the current chip instead of combining filters, tapping the active chip returns to all titles, and the custom-library strip no longer shows a redundant All chip.
- Remove the duplicate Collection and Library selectors from the filter dialog. Use the existing Collection tabs and Libraries strip, which remain available outside the dialog.
- Add a separate Read status filter with All, Unread titles and Read titles, based on actual unread chapter counts and independent from Reading status.
- Show every Library source with its own display name and keep unknown sources readable instead of mislabeling them as MangaDex.

## 0.8.22

- Keep Library covers inside their cards with consistent cropping, stable image state and preserved grid scroll when filters or tabs change.
- Replace the duplicate Downloaded collection with All, Downloaded and Not downloaded states, and allow multiple reading statuses, custom libraries, sources and favorite or unread filters at once. Show every active filter with individual removal, Clear all, and a recoverable empty state.
- Long-press a reader page to save the original image to Pictures/Komori Reader. Add an Images tab to open or delete saved copies; independent Room metadata and the schema 8 migration keep saved images separate from chapter downloads, and files deleted outside Komori are cleaned up.
- Recover Manhwa18.com images when the final image host returns HTTP 526 by retrying the verified current host. Keep persistent 526 failures retryable with a source-side certificate explanation.

## 0.8.21

- Recover Manhwa18.com downloads and reader pages from Cloudflare HTTP 526: retry main-host requests on www, move retired cdn image URLs to the verified current image host, and explain that a persistent 526 is a source-side certificate outage. Keep 526 automatically retryable.
- Treat HTTP 401/403 responses from image CDN hosts as retryable image failures instead of source-verification requests, and send browser-style image `Accept` headers.
- Fix AsuraScans genre browsing to send genre slugs, including older saved numeric genre IDs, and fix HiveToons genre filters to sign stored genre IDs when browsing.
- Add an independent Only downloaded titles filter to the Library. Keep titles with at least one completed chapter while preserving collection tabs, empty states and Continue-reading behavior.
- Add Clear queue actions for stopped or all unfinished downloads. Cancel queued work once per batch, delete rows in chunks with their chapter locks, skip the open reader, and never clear completed downloads. Large queues now clear without a per-chapter database scan.

## 0.8.20

- Send browser-style HTML `Accept` headers on AsuraScans and HiveToons page requests, so the source edge no longer answers title details, chapter lists or reader pages with a Cloudflare challenge.
- Fix metadata refresh for affected Asura titles such as Bad Born Blood; title details, chapter lists, covers and reader pages now load normally while the existing Referer, cookie, TLS and source-verification behavior stays unchanged.

## 0.8.19

- Keep successful filtered Discover results when an individual title's metadata fails. Show a partial-results message and retry only unresolved titles; keep later pages accessible, preserve source order after retries, and cancel obsolete retries when a search changes.
- Retain MangaDex genre tags and origin metadata for title details and Authors filters. Refresh older title records instead of keeping permanently empty metadata.
- Bound MangaDex API responses to 8 MiB after decompression before JSON parsing, including chunked responses.
- Observe Library unread counts only while needed. Reuse the active chapter index and completion snapshots so page and scroll updates do not recalculate full-library counts; preserve duplicate-release grouping and language overrides.
- Default custom libraries to All titles. Keep unsaved members visible, retain optional Saved/Liked/History/Downloaded intersections, show active restrictions, and reset to the unrestricted custom-library view.

## 0.8.18

- Separate Library into compact Collection and Libraries tabs; shorten All libraries to All. Remember the last viewed collection or custom library across app restarts, or choose a fixed starting library in Manage libraries. Fall back to All when that library is deleted.
- Add drag handles for custom-library and source ordering, with tactile feedback, persistent ordering and accessible Move earlier / Move later actions. Keep source switches and the existing adult confirmation independent.
- Add All, Queue and Offline download views, visible grouping and pause/resume controls, clearer selected cards, and a compact selection bar with an announced count and explicit dismissal. Add a Clear filters action to empty filtered libraries.
- Animate GIF pages online and offline, plus animated WebP on Android 9+ (first frame on Android 8); retain tiled decoding for long static pages and add bounded decoder fallback for BMP and device-supported HEIF/AVIF. Import, export and integrity checks recognize the same formats. Animations above 4 megapixels use the first frame to protect memory.
- Use DemonicScans’ advertised alternate image CDN once when its primary returns missing or invalid content. Preserve verification, rate-limit timing, TLS and storage actions from either endpoint. Report empty source images separately from unsupported or damaged files; keep a missing page retryable rather than silently skipping it. The reported Manager Kim chapter 202 page 17 returned an empty primary JPEG response during validation.

- Keep animation decoder failures on manual retry to prevent automatic redownload loops. Preserve the existing cached native decoder for ordinary paged images, and validate Library restoration, lazy-list reordering, selection dismissal and image compatibility across Android API 26, 30, 34 and 36.

## 0.8.17

- Add a Libraries picker beside Save on title details. Assign a title to multiple custom libraries or create one there, saving it on Apply while preserving Cancel and duplicate-title safeguards.
- Load WeebCentral's native genre taxonomy and extract clickable genres, category and language on regular-source title details. Add WeebCentral category/status filtering, selected-genre chips and explicit genre loading/retry feedback.
- Publish followed-author results as each creator page completes, with at most two catalog/enrichment requests at a time. Retain up to three small catalogs when switching between All and individual creators; manual refresh clears them.
- Fix HiveToons requests to use canonical HTTPS paths, avoiding its slashless HTTP redirect without relaxing Android cleartext or TLS checks.

## 0.8.16

- Add compact green circular source badges using the websites' own icons. Show them in Discover, Settings, Authors source filters and cover source badges. Bundle the artwork so icons work offline without a favicon service.
- Add Atsumaru's English comic catalog with search, genre/category/status filters, popularity, recently added, rating and alphabetical sorting. Place Atsumaru after WeebCentral in the default order and enable its regular catalog on fresh installations. Preserve existing source choices and explicit custom ordering on upgrades.
- Add a separate Atsumaru 18+ catalog beside the regular source. It starts disabled and uses the existing one-time 18+ confirmation. The confirmation is shared with other adult sources; existing confirmed users do not receive repeated warnings.
- Fetch Atsumaru's complete chapter list, retaining alternate release groups and numeric chapter order. Use its full chapter-page API, resolve relative image paths through the published CDN, preserve absolute delivery URLs and provide the site's WebP alternatives for older Android image decoders. Novel catalogs are excluded.
- Connect followed AsuraScans and Atsumaru creators to the Authors catalog and map Latest/Popularity to their supported source sorting. Keep normal and adult title, chapter, author and group IDs separate.

## 0.8.15

- Add AsuraScans comics and HiveToons sources, ahead of existing sources in the default tab order. Enable both on fresh installations while retaining existing source-enable and adult-consent choices on upgrade. Asura novels are excluded.
- Support public catalog search, latest/popularity browsing, genres, title metadata, complete chapter lists, reader pages and downloads for the new sources. Asura also supports alphabetical browsing and author/artist catalogs. Preserve locked chapters as unavailable with a source-page link.
- Open downloaded titles with saved metadata and chapters immediately. Offline automatic reading uses complete downloaded chapters; an online refresh no longer blocks starting saved chapters, and failed refreshes keep cached metadata.
- Store downloaded covers outside the evictable image cache and remove them when the title has no downloads left. Library metadata and reading progress remain intact; failed cover requests do not prevent page downloads.
- Turn existing Library categories into visible named library tabs. Create, assign, rename, delete and reorder libraries without deleting titles or downloads. Preserve existing memberships through database migration and retain the order in metadata backups.

## 0.8.14

- Read WeebCentral chapter titles such as "File 34" as numeric chapter numbers, so titles that use file numbering display oldest-first, open the actual first chapter, and keep previous/next navigation in numeric order.
- Preserve existing "Chapter N" and "Ch. N" parsing for other sources, including decimal releases such as "File 27.2", and keep Smart Chapters grouping unchanged.
- Add source parsing coverage that verifies File chapters are ordered 2, 2.5 and 10 rather than by their encoded chapter IDs.

## 0.8.13

- Start fresh installations with DemonicScans and WeebCentral enabled. MangaDex and the five dedicated adult sources start disabled.
- Ask whether the user is 18 or older before enabling the first adult source. Declining or dismissing leaves it disabled; accepting enables that source and saves one confirmation for all adult sources. MangaDex can be enabled without the adult warning.
- Preserve existing source choices during upgrades, including sources previously enabled under the old defaults. Existing adult-source users keep access without a new launch prompt, and the confirmation remains saved after disabling and re-enabling sources.
- Wait for the matching image key, list index, strip height and scroll position before accepting restored reader geometry.
- Keep the continuous reader's chapter window stable during a drag or fling. Remove older chapters after scrolling settles, and retain the visible image strip and pixel offset when updating the window.
- Bound adjacent chapter loading while scrolling and wait for an idle position before inserting a previous chapter. Preserve lazy strip decoding, saved-image geometry, zoom and page preloading.
- Start Continue/Next chapter at the destination's first page, even if an earlier visit left unfinished progress near its end. Opening a chapter directly still resumes its saved position.
- Add downloaded-gesture coverage for chapter-window cleanup and next-chapter entry with old progress. Preserve the existing streaming-placeholder, offline geometry, backward continuity and signing checks. The exact reported Lookism 104 → 105 transition remains a handset acceptance check.

## 0.8.12

Unpublished candidate. Superseded by 0.8.13 after the release acceptance checks found reader-fixture setup failures.

- Start fresh installations with DemonicScans and WeebCentral enabled. MangaDex and the five dedicated adult sources start disabled.
- Ask whether the user is 18 or older before enabling the first adult source. Declining or dismissing leaves it disabled; accepting enables that source and saves one confirmation for all adult sources. MangaDex can be enabled without the adult warning.
- Preserve existing source choices during upgrades, including sources previously enabled under the old defaults. Existing adult-source users keep access without a new launch prompt, and the confirmation remains saved after disabling and re-enabling sources.
- Add real preference migration and UI coverage for defaults, declined confirmation, atomic enablement, persistence and later source switches. Keep existing Library, progress, downloads, package and signing identity.

## 0.8.11

- Stabilize downloaded continuous-reader chapter transitions by reading saved image dimensions before displaying the first chapter or adding the next/previous chapter. Valid completed downloads enter with their final page heights and strip counts, instead of changing from loading placeholders during scrolling.
- Keep image-header preparation off the UI thread, sequential and cancelable. Decode visible strips lazily and retain the existing bounded chapter window, ten-image preload limit, zoom and streaming page anchors.
- Keep cached reading responsive when a download or repair owns the chapter file lock. Missing or damaged saved pages retain their existing retry and repair controls.
- Add multi-page offline coverage across five chapters, including viewport retention, strip counts, progress and removal of older chapters, plus a concurrent-writer regression. Preserve the application package, signing identity and existing Library, progress and downloads.

- Add an explicit penultimate-page regression that holds the same page and pixel offset while the next downloaded chapter is prepared.
- Make Authors acceptance wait for rendered UI and fresh native accessibility data, use a real Compose long press, and collect failure captures before restart probes clear fixture data. Keep all outcome assertions and timeout limits.

## 0.8.10

This candidate was not published: the release gate rejected an existing Authors UI fixture failure. Version 0.8.11 includes the reader changes and corrected acceptance fixture.

- Stabilize downloaded continuous-reader chapter transitions by reading saved image dimensions before displaying the first chapter or adding the next/previous chapter. Valid completed downloads enter with their final page heights and strip counts, instead of changing from loading placeholders during scrolling.
- Keep image-header preparation off the UI thread, sequential and cancelable. Decode visible strips lazily and retain the existing bounded chapter window, ten-image preload limit, zoom and streaming page anchors.
- Keep cached reading responsive when a download or repair owns the chapter file lock. Missing or damaged saved pages retain their existing retry and repair controls.
- Add multi-page offline coverage across five chapters, including viewport retention, strip counts, progress and removal of older chapters, plus a concurrent-writer regression. Preserve the application package, signing identity and existing Library, progress and downloads.

## 0.8.9

- Keep the current continuous-reader page visible when a streamed image replaces a taller loading placeholder. An obsolete placeholder offset can no longer skip unread pages or spill into the next chapter.
- Keep a short final image visible when the list reaches the end of a title and images above it finish loading. Preserve its measured screen position until the next user scroll.
- Apply image geometry and anchor requests together on the UI thread. Wait for the new layout before updating reading progress, chapter-window paging or completion.
- Preserve offsets that still fit tall images, lazy strip decoding, zoom, retries and the ten-image preload limit. Keep ordinary scrolling responsive after correcting a page.
- Add delayed DemonicScans transport fixtures for within-chapter jumps, chapter boundaries, tall images and end-of-title clamping. Keep the existing application package and signing identity for in-place upgrades.

## 0.8.8

- Add Background downloads controls in Settings and the Downloads menu. Show Android's battery restriction status and let users explicitly allow background transfers through system settings.
- Use regular foreground WorkManager transfers for long chapter downloads instead of the expedited-work quota. Preserve persisted queue order, pause intent, retries, integrity checks and foreground notifications.
- Expand download acceptance to Android 14, switching applications, and screen-off Doze with battery exemption, including the next queued chapter.

- Return directly to the title with one system Back press from the reader, whether controls are hidden or visible. Keep center-tap and accessibility actions for toggling controls.

- Keep the original signing identity and package so the APK updates the installed app in place. Existing Library entries, reading progress, downloads and paused queue items remain preserved.
- Harden Authors selection acceptance by checking Compose toggle state and refreshing native accessibility queries after selection/search transitions. Keep all selection, ordinary navigation and unfollow assertions.

## 0.8.7

- Start the reader with controls hidden. A deliberate tap in the middle third of both screen axes shows or hides them in paged and webtoon modes.
- Prevent scrolling, pinching, double taps and taps outside that center region from opening the reader controls. Preserve directional page turns, retry buttons and accessible control actions; keep the corner page count passive.
- Keep Android 11 fullscreen scrolling responsive after brightness/window updates by retaining transient system-bar behavior.
- Use the latest typed page number when Go is pressed immediately after editing the reader jump field.

### Validation and upgrade notes

- Preserve the existing package and signing identity for in-place updates. Library entries, reading progress and downloads remain intact.
- Reader changes passed 196 JVM tests (six optional live-source skips) and all 84 instrumented tests on each API 26, 30 and 36 before merge.
- Post-merge API 36 testing encountered one Authors catalog assertion: the expected final title was not found after scrolling. All reader tests passed. This remains under investigation; it is not established as a reader regression.
- Physical-phone and manual TalkBack acceptance remain pending.

## 0.8.6

This update focuses on clearer Authors browsing, more reliable downloads, and safer update and source-migration flows.

### Authors and filtering

- Make filtering and sorting easier to distinguish: keep one primary filter button and give sorting its own icon and label. Preserve Latest, Popularity/views, Alphabetical and Author ordering, along with all existing filter options.
- Show when author filters are active and provide a clear Reset filters action. Preserve Authors filter state when switching tabs without applying it to unrelated searches.
- Fix stale accessibility roles and labels when entering selection mode or switching between Manage and Done. Keep author selection, unfollowing, ordinary navigation and search changes consistent.
- Improve filter-dialog usability on narrow screens, in landscape, with larger text and with right-to-left layouts. Resize around the on-screen keyboard so filter actions stay reachable while editing.
- Keep successful author results visible when another title's metadata fails to load. A failed title no longer prevents later catalog pages or other followed creators from loading.
- Show incomplete metadata with a targeted retry action. Unknown metadata is not treated as a language, category or tag match, and persistent failures do not trigger an automatic retry loop.
- Improve HentaiZap supplemental author lookups: retain pending candidates until their creator metadata can be verified, rather than accepting unrelated search matches or failing the entire page.

### Downloads and recovery

- Fix manual retries that could compete with a failed worker still finishing. Preserve queue order, intentional pauses, completed pages and retry delays.
- Protect downloaded chapter files while they are being used by the reader. Deleting or replacing those files requires closing the affected reader first.
- Check saved page integrity before reusing it during a resumed download or repair. Refetch damaged pages while retaining valid pages whose content identity is unchanged.
- Avoid unnecessary redownloads when recognized Nhentai image-delivery hosts change but the gallery and page identity stay the same. Continue distinguishing MangaDex content hashes and original/data-saver quality; preserve signed query parameters and unrecognized URL formats.
- Reclaim abandoned per-page transfer files during download recovery.
- Show Waiting for Android when a download is queued for system scheduling, while keeping specific network, Wi-Fi and storage waits visible.
- Update WorkManager to 2.10.5 to address a reproduced foreground-service shutdown race during worker handoff, alongside upstream network-constraint fixes.

### App updates and source migration

- Prevent update checks and APK downloads from running against conflicting release information. Keep progress, errors and verified APK results associated with the release that created them, and ignore stale callbacks.
- Add a cancel action for update checks and keep Stable/Preview channel changes safe. Preserve automatic unmetered downloads, manual downloads, snoozing, cooldowns and Android installation confirmation.
- Preserve APK size, SHA-256, package, version and signing-certificate verification.
- Cancel obsolete migration searches and destination-detail requests when the query, source, selected destination or migration screen changes.
- Prevent outdated destination chapters or mappings from being applied. Preserve reviewed transactional transfers, chapter ownership, language checks, completed reading progress and optional page copying.
- Clean up abandoned updater and temporary CBZ-export files after process death. Protect active transfers and preserve ready APKs and unrelated files.

### Source messages and release quality

- Add source and request-stage context to errors, including catalog/search, title details, chapter lists, page manifests and image transfers.
- Distinguish verification requirements, rate limits, unavailable content, connection failures and unsupported source content, with clearer next actions. Keep diagnostic summaries free of cookies, credentials, tokens and signed delivery URLs.
- Expand automated coverage for update and migration races, partial author catalogs, accessibility, page integrity, interrupted transfers and real WorkManager lifecycle behavior.
- Add large-Library, progress-database, startup and webtoon-cache measurements. These are emulator measurements, not a claim of improved physical-phone performance.
- Add the Discord community link to the README and automate version-specific VirusTotal release evidence and README updates. Unavailable scan results remain explicitly pending; this does not guarantee Google Play Protect approval.

### Validation and upgrade notes

- Automated code validation passed: 194 JVM tests, with six optional live-network tests skipped; 80 instrumented tests on each of Android 8, Android 11 and Android 16; and five complete repeated Android 16 author-selection checks during the original audit.
- Additional release-tag stress testing passed four of five repeated Android 16 selection checks. One native checked-state assertion timed out; its failure screenshot and native hierarchy show both authors selected and checked. This remains an accessibility/test synchronization investigation.
- Startup cleanup and real WorkManager network-loss, screen-off, process-restart, queue-continuation, page-reuse and pause-preservation probes passed on all three Android API levels.
- Android lint reported zero errors and 46 existing warnings. Debug and release compilation with shrinking passed. Signed APK packaging and signature verification run in the release workflow before publication.
- Keep the existing application identity and signing configuration so the signed release can update the installed app in place. Library entries, reading progress and completed downloads remain preserved.
- Older partial MangaDex downloads may refresh their pages once on resume or repair when their legacy manifests cannot prove image-quality compatibility. Completed downloads are not erased at startup.
- Android scheduling, Doze and manufacturer battery restrictions can still defer background work. Physical-phone battery behavior, manual TalkBack, low-memory hardware benchmarks and new live-source acceptance remain unverified. AniList/MAL tracking remains deferred.

## 0.8.5

### Reader reliability and performance

- Recover abandoned reader transfer files after process death, and include reclaimable partial files in Clear cached pages. Active transfers and downloaded chapters are preserved.
- Protect every composed/visible continuous-reader page and active strip decoder from cache eviction; release the session pin when its ViewModel is cleared. Under cache pressure, discard unpinned lookahead before displayed images.
- Reconcile abandoned local import staging and unpublished local chapter folders after restart. Skip chapter files owned by active download or repair work.
- Keep speculative preload failures out of the visible-page retry budget. Retain source cooldowns, verification requirements and the ten-image lookahead limit.
- Share concurrent requests for the same chapter manifest and image quality. Canceling one reader subscriber does not cancel the request needed by another subscriber.
- Fix continuous-reader append/trim oscillation at short chapter boundaries by loading beyond the tail only when that tail is the current visible chapter. Keep one chapter ahead without repeatedly removing and reloading it.
- Accept the final exit scroll checkpoint without reopening a closed reader or accepting callbacks from an older reader session.
- Reduce repeated scroll-position writes, keep final scroll checkpoints exact, and avoid rewriting the Library shelf on every small scroll movement.
- Limit Library title observation to titles referenced by Library, reading progress or downloads instead of retaining every cached Discover result in the active Library list.

### Download recovery

- Continue long chapter downloads with a successful continuation at the execution checkpoint. Planned resumptions no longer consume network-failure retries.
- Use elapsed time for execution windows so changing the wall clock does not change the checkpoint interval.
- Serialize pause/cancel/delete operations with foreground queue recovery. A returning activity or network callback cannot resurrect a download during those mutations.
- Retain completed page files, queue order, verification states and Retry-After delays.

### Library and author improvements

- Use the shared source/title language policy for unread counts and migration. Korean raw editions now have the expected unread badges and Unread-filter visibility without requiring a manual language override.
- Rotate author checks by attempted time and back off repeated failures independently. Three unavailable creators no longer block all other followed creators.
- Add an Authors filter dialog with source selection, title/creator text, language, category, required tags or parodies, saved/not-saved/liked works, and Library status.
- Retrieve additional metadata only when language/category/tag filters need it, with bounded detail-request concurrency.
- Preserve creator pagination through empty filtered result pages. Load more remains available; filters do not imply that the first page is the complete catalog.
- Keep saved works visually neutral and start filtered catalogs at the top. Keep Latest, Popularity/views, Alphabetical and Author ordering; explain that cross-author Latest/Popularity blend source rankings.
- Keep the Authors header compact. The full filter controls are in a scrolling dialog with Apply, Reset and Cancel.

### Local files and updates

- Align CBZ import and export format support for JPEG, PNG, WebP, GIF and AVIF when the device can decode them.
- Align the compressed archive allowance with app-produced exports while retaining the 512 MiB page-data, per-image, page-count, path and entry limits.
- Cancel obsolete update checks when switching Stable/Preview channels and reject stale responses.
- Bind updater network operations to coroutine cancellation and give each transfer its own temporary file.
- Increase the bounded in-app release-note allowance so the full current release notes and the requested 0.8.3/0.8.4 history can be displayed.

- Clear search focus when closing Library or Discover search so a late keyboard opening cannot cover navigation.

### Maintenance, accessibility and release quality

- Split Library, Authors, Downloads, title Details and Settings screens into separate files. Separate download coordination and reader progress persistence from the main reader ViewModel.
- Give continuous-reader image strips explicit page/part descriptions for accessibility services.
- Add regression coverage for cache cleanup and leases, eviction pressure, effective language, author-check fairness, speculative retries, planned continuations, archive bounds, manifest sharing, progress-write reduction, updater cancellation, and Authors filters with large text and RTL layout.
- Extend device CI to Android 8, Android 11 and Android 16. Add an emulator-only process-death/cache-recovery probe after instrumentation.
- Publish complete written changelogs from this file. Missing, link-only or unverified current entries block release-note generation.
- Backfill the complete 0.8.3 and 0.8.4 release notes without changing their APKs or immutable tags.

Validation: 168 JVM tests passed, with six optional live-network skips. All 66 device checks passed on each of Android 8, 11 and 16 (198 total, zero skips), plus three emulator SIGKILL/restart recovery probes. Exact-commit build, lint and signed-release gates passed. Published version code 128; APK size 2,567,819 bytes; SHA-256 4362f62a7d9ec6e62c750487e3a240817b427178f26134258ac46e0ba39fe780. Physical-phone screen-off/manufacturer restrictions, manual TalkBack and low-memory hardware acceptance remain open. Local ARM emulator scrolling remains timing-sensitive and is tracked separately; clean cloud emulator runs passed. Tracking remains deferred.

## 0.8.4

### Reader image blinking fix

- Fix cache-triggered image blinking while scrolling. Reading or preloading an unchanged cached page no longer changes the file modification timestamp used to identify its decoded image strips.
- Track cache access recency separately in a synchronized, bounded 512-entry index. Eviction can still prefer older cache entries without treating an ordinary read as replacement image content.
- Preserve genuine image replacement detection: a changed image file invalidates the previous decoded bitmap and displays the new pixels.
- Keep the ten-image lookahead, continuous chapter loading, source retry rules and background-download recovery introduced in 0.8.3.
- Preserve Library entries, saved/liked state, reading progress, downloaded files and existing preload/cache preferences. No database migration is required.

### Validation and release

- Add device regressions proving that ten repeated reader cache hits retain the same strip key, modification timestamp and decoded bitmap.
- Verify that replacing an image produces a new key, a different bitmap and the replacement pixels.
- Pass 164 JVM tests, with six optional live-network tests skipped.
- Pass 50 of 50 device checks on Android 8 and 50 of 50 on Android 16, including both cache-stability regressions, with zero device-test skips.
- Pass the build, lint and signed release gates at commit 18b194f. Publish version code 127 with the original release signing certificate.
- Verify the published APK package identity, updater metadata, file size and SHA-256 checksum. APK size: 2,551,435 bytes. SHA-256: f62b8f21255845d1af5cf46b06e6bd6c394deee5cfaf85f669fadb00b09fbc73.

## 0.8.3

### Download sleep and foreground recovery

- Reconcile interrupted Queued/Downloading requests when the activity returns to the foreground or connectivity becomes available. Reschedule an enqueued head request when no request for that chapter is running.
- Preserve healthy running requests, user-paused items, completed chapters and intentional Retrying/Retry-After delays.
- Serialize queue recovery scheduling so overlapping foreground and network callbacks do not enqueue duplicate head requests.
- Hold a partial CPU wake lock during foreground chapter transfers, with a nine-minute timeout, and release it after completion or cancellation.
- Keep per-page download checkpoints, persisted queue order, network/storage constraints and the foreground progress notification.
- Android force-stop, system quotas and manufacturer restrictions can still defer or stop work. Sustained screen-off behavior on physical phones was not certified by this release.

### Reader lookahead

- Replace the paged reader's one-to-two-page nested preload with an independent cancellable lookahead job.
- Start sequential image preloading after the current image is available, without waiting for a scroll to compose the next page.
- Enable the same lookahead behavior in continuous/webtoon reading and move the preload window forward with the current page.
- Allow zero to ten images ahead in Settings → Reading. The unset default becomes ten; explicitly saved previous values are preserved.
- Share one ten-image budget across continuous chapter boundaries, respect disabled continuity and chapter gap warnings, and stop at unavailable/empty boundaries.
- Cancel outdated lookahead when changing position, refreshing or leaving the reader. Speculative loading does not move the reading position or mark chapters complete.
- Prefetch image files into the configured disk cache rather than decoding ten full images into memory. Protect the current displayed file from eviction during the preload pass.

### Validation and release

- Add five JVM regressions covering the moving ten-image limit, shared continuous-chapter budget, boundary stopping, cancellation and failed speculation.
- Pass 164 JVM tests, with six optional live-network tests skipped.
- Pass three focused Android 11 reader/background checks, including actual WorkManager interrupted-request replacement and preservation of a delayed retry.
- Pass 48 of 48 device checks on Android 8 and 48 of 48 on Android 16, with zero device-test skips.
- Pass build/lint and signed release gates at commit d9c0b65. Publish version code 126 with the original release signing certificate.
- Verify the published APK package identity, foreground/wake-lock manifest, updater metadata, file size and SHA-256 checksum. APK size: 2,551,435 bytes. SHA-256: 0677fe765d382ae94d3eb66ac21dfdcaa2da82b14544c539f69c45eff66f9a22.
