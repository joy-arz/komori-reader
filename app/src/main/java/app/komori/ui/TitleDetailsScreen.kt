@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.komori.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.data.*
import app.komori.domain.Release
import org.json.JSONArray

@Composable
internal fun Details(
    vm: ReaderViewModel,
    manga: Manga,
    browseTag: (SourceTag) -> Unit,
    browseCreator: (Creator) -> Unit,
) {
    val shelf by vm.shelf.collectAsStateWithLifecycle()
    val followed by vm.creators.collectAsStateWithLifecycle()
    val raw by vm.chapters.collectAsStateWithLifecycle()
    val chapterStatus by vm.chapterStatus.collectAsStateWithLifecycle()
    val sourceLanguages by vm.sourceLanguages.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val duplicates = duplicateTitles(manga, library, shelf)
    var showLibraries by remember(manga.id) { mutableStateOf(false) }
    if (showLibraries) CategoryAssignmentDialog(vm, listOf(manga.id), listOf(manga)) { showLibraries = false }
    var confirmDuplicate by remember(manga.id) { mutableStateOf(false) }
    if (confirmDuplicate)
        AlertDialog(
            onDismissRequest = { confirmDuplicate = false },
            title = { Text("Already in your library?") },
            text = {
                Text(
                    "A matching title is saved from ${duplicates.joinToString { sourceName(it.id) }}. Keep both if these are different editions or translations."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.toggle(manga)
                        confirmDuplicate = false
                    }
                ) {
                    Text("Add anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDuplicate = false }) { Text("Cancel") }
            },
        )
    val entry = shelf.find { it.mangaId == manga.id }
    val pref = preferences.find { it.mangaId == manga.id }
    val selected = remember(raw, preferences, settings, shelf) { vm.selectedChapters() }
    var showBulkDownloads by remember { mutableStateOf(false) }
    val bulkStatus by vm.bulkStatus.collectAsStateWithLifecycle()
    if (showBulkDownloads) BulkDownloadDialog(vm) { showBulkDownloads = false }
    var showLanguages by remember { mutableStateOf(false) }
    var chapterFilter by remember(manga.id) { mutableStateOf("All") }
    val visibleChapters =
        (if (chapterFilter == "Downloaded")
                app.komori.domain.ChapterPolicy.readingOrder(
                    raw.filter { chapter ->
                        downloads.any { it.releaseId == chapter.id && it.state == "Complete" }
                    }
                )
            else selected)
            .filter { chapter ->
                when (chapterFilter) {
                    "Unread" -> progress.none { it.chapterKey == chapter.key && it.completed }
                    "Downloaded" ->
                        downloads.any { it.releaseId == chapter.id && it.state == "Complete" }
                    else -> true
                }
            }
            .let { if (settings.newestFirst) it.reversed() else it }
    val chapterIds = visibleChapters.map { it.id }
    val chapterSelection = rememberMultiSelection(chapterIds)
    var showGroups by remember { mutableStateOf(false) }
    var alternateFor by remember { mutableStateOf<Release?>(null) }
    var showMigration by remember { mutableStateOf(false) }
    val migrationLinks by vm.migrationLinks.collectAsStateWithLifecycle()
    var showStatus by remember { mutableStateOf(false) }
    var aboutExpanded by rememberSaveable(manga.id) { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val creators =
        remember(manga.creatorsJson) {
            JSONArray(manga.creatorsJson)
                .objects()
                .map { Creator(it.getString("id"), it.getString("name"), it.getString("role")) }
                .distinctBy { it.id }
        }
    val metadata = remember(manga.tagsJson) { manga.metadata() }
    val currentRelease = remember(raw, entry?.lastRelease) { raw.find { it.id == entry?.lastRelease } }
    val completed = remember(progress) { progress.filter { it.completed }.mapTo(mutableSetOf()) { it.chapterKey } }
    val downloadsByRelease = remember(downloads) { downloads.associateBy { it.releaseId } }
    val releaseCountByKey = remember(raw) { raw.groupingBy { it.key }.eachCount() }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = ShelfSpacing.Gutter).roundedScrollViewport(),
        contentPadding = PaddingValues(
            top = ShelfSpacing.Small,
            bottom = ShelfSpacing.Section,
        ),
    ) {
        item(key = "detail-title") {
            EditorialTitleHeader(
                manga = manga,
                resumeLabel = currentRelease?.takeIf { release ->
                    release.key !in completed && selected.any { it.id == release.id && it.readable }
                }?.label,
            )
            FlowRow(
                Modifier.fillMaxWidth().padding(top = ShelfSpacing.Tight),
                horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
            ) {
                Button(
                    onClick = { vm.startReading() },
                    enabled = selected.any { it.readable } && !loading,
                    modifier = Modifier.heightIn(min = ShelfSpacing.Target).align(Alignment.CenterVertically),
                    shape = MaterialTheme.shapes.extraSmall,
                ) {
                    Icon(KomoriIcons.PlayArrow, null, Modifier.size(ShelfSpacing.Icon))
                    Spacer(Modifier.width(ShelfSpacing.Small))
                    Text(if (entry?.lastRelease != null) "Continue" else "Start reading")
                }
                Row(Modifier.align(Alignment.CenterVertically)) {
                    IconButton(
                        onClick = {
                            if (entry?.saved != true && duplicates.isNotEmpty()) confirmDuplicate = true
                            else vm.toggle(manga)
                        },
                        modifier = Modifier.size(ShelfSpacing.Target),
                    ) {
                        Icon(
                            if (entry?.saved == true) KomoriIcons.BookmarkAdded else KomoriIcons.BookmarkAdd,
                            if (entry?.saved == true) "Remove from library" else "Add to library",
                            tint =
                                if (entry?.saved == true) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = { showLibraries = true },
                        modifier = Modifier.size(ShelfSpacing.Target),
                    ) {
                        Icon(KomoriIcons.CollectionsBookmark, "Add to libraries")
                    }
                    IconButton(
                        onClick = { vm.toggle(manga, true) },
                        modifier = Modifier.size(ShelfSpacing.Target),
                    ) {
                        Icon(
                            KomoriIcons.FavoriteBorder,
                            if (entry?.liked == true) "Unlike" else "Like",
                            tint =
                                if (entry?.liked == true) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                DetailTextAction("Read from first chapter", onClick = { vm.startReading(true) })
                DetailTextAction(entry?.status ?: "Set status", onClick = { showStatus = true })
            }
        }
        if (manga.description.isNotBlank() || metadata.isNotEmpty() || creators.isNotEmpty()) {
            item(key = "detail-about") {
                ShelfCard(Modifier.padding(vertical = ShelfSpacing.Tight)) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = ShelfSpacing.Target)
                            .clickable(role = Role.Button) { aboutExpanded = !aboutExpanded }
                            .semantics { stateDescription = if (aboutExpanded) "Expanded" else "Collapsed" }
                            .padding(horizontal = ShelfSpacing.Medium, vertical = ShelfSpacing.Small),
                        horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("About this title", style = MaterialTheme.typography.titleSmall)
                            if (!aboutExpanded && metadata.isNotEmpty()) Text(
                                metadata.take(4).joinToString(" · ") { it.name },
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(if (aboutExpanded) "−" else "+", Modifier.clearAndSetSemantics {})
                    }
                }
            }
            if (aboutExpanded) {
                if (manga.description.isNotBlank()) item(key = "detail-description") {
                    Text(
                        manga.description,
                        Modifier.padding(bottom = ShelfSpacing.Medium),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                item(key = "detail-tags") {
                    listOf("parody" to "Parodies", "language" to "Languages", "category" to "Categories", "tag" to "Tags")
                        .forEach { (type, sectionLabel) ->
                            val entries = metadata.filter { it.type == type }
                            if (entries.isNotEmpty()) {
                                Text(
                                    if (type == "tag" && sourceKey(manga.id) !in SourceConsentPolicy.adultSources) "Genres" else sectionLabel,
                                    Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small)) {
                                    entries.forEach { tag ->
                                        DetailMetadataTag(tag.name) { browseTag(tag) }
                                    }
                                }
                            }
                        }
                }
                items(creators, key = { it.id }) { creator ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).clickable(role = Role.Button) { browseCreator(creator) }
                                .heightIn(min = ShelfSpacing.Target).padding(vertical = ShelfSpacing.Tight),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(creator.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                creator.role.replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        DetailTextAction(
                            if (followed.any { it.id == creator.id }) "Following" else "Follow locally",
                            onClick = { vm.follow(creator) },
                            modifier = Modifier.widthIn(max = 136.dp),
                        )
                    }
                }
            }
        }
        item(key = "detail-chapters") {
            HorizontalDivider()
            FlowRow(
                Modifier.fillMaxWidth().padding(top = ShelfSpacing.Tight),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Chapters",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.align(Alignment.CenterVertically).semantics { heading() },
                )
                TextButton(
                    onClick = { showGroups = true },
                    modifier = Modifier.heightIn(min = ShelfSpacing.Target).align(Alignment.CenterVertically),
                ) {
                    Icon(KomoriIcons.FilterList, null)
                    Spacer(Modifier.width(ShelfSpacing.Small))
                    Text("Filters")
                }
            }
            Text(
                "${visibleChapters.size} shown / ${raw.size} releases found · ${languageName(vm.chapterLanguage())}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ChapterModeSummary(settings.smart, chapterFilter == "Downloaded")
            if (chapterStatus.isNotBlank()) Text(
                chapterStatus,
                Modifier.padding(top = ShelfSpacing.Tight),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (pref?.strict == true && !pref.groupId.isBlank())
                Text(
                    "Only preferred group is enabled; other groups are hidden.",
                    Modifier.padding(top = ShelfSpacing.Tight),
                    style = MaterialTheme.typography.bodySmall,
                )
            FlowRow(
                Modifier.padding(top = ShelfSpacing.Tight),
                horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
            ) {
                listOf("All", "Unread", "Downloaded").forEach { label ->
                    ShelfPillTab(chapterFilter == label, { chapterFilter = label }) { Text(label) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                DetailTextAction("Language", onClick = { showLanguages = true })
                DetailTextAction(
                    if (settings.newestFirst) "Newest first ↓" else "Oldest first ↑",
                    onClick = { vm.setting("newestFirst", !settings.newestFirst) },
                )
                DetailTextAction(
                    "Download chapters",
                    onClick = { showBulkDownloads = true },
                    enabled = !loading && bulkStatus == null,
                )
            }
            bulkStatus?.let {
                Text(it, style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            HorizontalDivider()
        }
        if (visibleChapters.isEmpty())
            item {
                Text(
                    if (loading) "Loading chapters…"
                    else if (raw.isEmpty())
                        "No chapters are available for this language. Check the refresh status above, or choose another language. Smart Chapters cannot restore source-removed chapters."
                    else
                        "Chapters are hidden by your filters. Choose All, disable Only preferred group, or show unavailable chapters in Filters.",
                    Modifier.padding(vertical = ShelfSpacing.Medium),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        if (chapterSelection.active) stickyHeader {
            SelectionBar(
                chapterSelection,
                chapterIds,
                listOf(
                    BatchAction("Download selected") { ids ->
                        vm.downloadBatch(visibleChapters.filter { it.id in ids })
                    },
                    BatchAction("Mark read") { ids ->
                        vm.batchChapters(visibleChapters.filter { it.id in ids }, true)
                    },
                    BatchAction("Mark unread") { ids ->
                        vm.batchChapters(visibleChapters.filter { it.id in ids }, false)
                    },
                    BatchAction("Delete downloads", true) { ids ->
                        vm.batchDownloads(ids, "Delete downloads")
                    },
                ),
            )
        }
        items(visibleChapters, key = { it.id }, contentType = { "chapter" }) { chapter ->
            val downloaded = downloadsByRelease[chapter.id]
            val alternatives = (releaseCountByKey[chapter.key] ?: 0) > 1
            EditorialChapterRow(
                chapter = chapter,
                download = downloaded,
                read = chapter.key in completed,
                selected = chapter.id in chapterSelection.ids,
                hasWideActions = !chapterSelection.active &&
                    (alternatives || downloaded?.state in listOf("Paused", "Verification required", "Needs repair", "Failed")),
                onLongPress = { chapterSelection.toggle(chapter.id) },
                onOpen = {
                    if (chapterSelection.active) chapterSelection.toggle(chapter.id)
                    else if (
                        !chapter.local &&
                            !chapter.unavailable &&
                            chapter.externalUrl?.startsWith("https://") == true
                    )
                        uri.openUri(chapter.externalUrl)
                    else vm.read(chapter)
                },
                actions = {
                    if (chapterSelection.active) {
                        Checkbox(
                            chapter.id in chapterSelection.ids,
                            { chapterSelection.toggle(chapter.id) },
                            Modifier.size(ShelfSpacing.Target).semantics { contentDescription = "Select ${chapter.label}" },
                        )
                    } else {
                        if (alternatives) DetailTextAction("Releases", onClick = { alternateFor = chapter })
                        Box(Modifier.defaultMinSize(minWidth = ShelfSpacing.Target, minHeight = ShelfSpacing.Target), contentAlignment = Alignment.Center) {
                            ChapterDownloadControl(vm, chapter, downloaded)
                        }
                    }
                },
            )
        }
        item(key = "detail-other-editions") {
            DetailTextAction("Find another edition / source", onClick = { showMigration = true })
            migrationLinks.filter { it.fromId == manga.id || it.toId == manga.id }.forEach { link ->
                val other = if (link.fromId == manga.id) link.toId else link.fromId
                library.find { it.id == other }?.let { linked ->
                    DetailTextAction("Linked: ${sourceName(other)} · ${linked.title}", onClick = { vm.open(linked) })
                }
            }
            if (sourceKey(manga.id) != "local") DetailTextAction(
                "View on ${sourceName(manga.id)}",
                onClick = { uri.openUri(sourcePageUrl(manga.id)) },
            )
            Text(
                "Chapters credited to the scanlation groups shown above.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (showStatus)
        AlertDialog(
            onDismissRequest = { showStatus = false },
            title = { Text("Reading status") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    listOf("Plan to read", "Reading", "On hold", "Completed", "Dropped").forEach {
                        value ->
                        DetailTextAction(
                            value,
                            onClick = {
                                vm.status(manga, value)
                                showStatus = false
                            },
                        )
                    }
                }
            },
            confirmButton = {},
        )
    if (showMigration) MigrationDialog(vm, manga, dismiss = { showMigration = false })
    alternateFor?.let { chosen ->
        val alternatives = raw.filter { it.key == chosen.key }
        AlertDialog(onDismissRequest = { alternateFor = null }, title = { Text("${chosen.label} releases") },
            text = { Column {
                Text(
                    if (!settings.smart) "Choose a readable release below."
                    else "Smart Chapters shows one release per numbered chapter. Choose a different readable release below.",
                    style = MaterialTheme.typography.bodySmall,
                )
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(alternatives, key = { it.id }) { release ->
                        ListItem(headlineContent = { Text(release.groupNames) },
                            supportingContent = { Text("${release.language.uppercase()} · ${if (release.readable) if (release.local) "Downloaded" else "Readable" else "Unavailable"}") },
                            leadingContent = { RadioButton(release.id == chosen.id, null) },
                             modifier = Modifier.heightIn(min = ShelfSpacing.Target).clickable(enabled = release.readable) {
                                 alternateFor = null
                                 vm.read(release)
                             })
                    }
                }
            } }, confirmButton = { DetailTextAction("Close", onClick = { alternateFor = null }) })
    }
    if (showLanguages)
        LanguagePicker(vm.chapterLanguage(), sourceLanguages, { showLanguages = false }, titleOnly = true) {
            vm.titleLanguage(it)
            showLanguages = false
        }
    if (showGroups)
        ModalBottomSheet(onDismissRequest = { showGroups = false }) {
            LazyColumn(contentPadding = PaddingValues(horizontal = ShelfSpacing.Gutter, vertical = ShelfSpacing.Small)) {
                item {
                    Text("Chapter filters", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "These controls change what you see in the chapter list. They don't remove chapters or downloads.",
                        Modifier.padding(vertical = ShelfSpacing.Medium),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                item {
                    DetailFilterToggle(
                        "Smart Chapters",
                        "Shows one release per numbered chapter in each language. It favors readable releases, then your current release and preferred group.",
                        settings.smart,
                    ) {
                        vm.setting("smart", it)
                    }
                }
                item {
                    DetailFilterToggle(
                        "Show unavailable chapters",
                        "Display source-unavailable entries with an explanation",
                        settings.showUnavailable,
                    ) {
                        vm.setting("showUnavailable", it)
                    }
                }
                item {
                    Text(
                        "Scanlation group",
                        Modifier.padding(top = ShelfSpacing.Medium).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    DetailTextAction(
                        "Automatic selection",
                        onClick = {
                            vm.group("")
                            showGroups = false
                        }
                    )
                }
                items(
                    raw.flatMap { r -> r.groups.map { it to r.groupNames } }.distinctBy { it.first }
                ) { (id, name) ->
                    DetailTextAction(
                        if (pref?.groupId == id) "✓ $name" else name,
                        onClick = {
                            vm.group(id, pref?.strict ?: false)
                            showGroups = false
                        }
                    )
                }
                item {
                    DetailFilterToggle(
                        "Only preferred group",
                        "Leave gaps instead of using another scanlation",
                        pref?.strict ?: false,
                    ) {
                        vm.group(pref?.groupId ?: "", it)
                    }
                    Spacer(Modifier.height(ShelfSpacing.Section))
                }
            }
        }
}

@Composable
private fun DetailMetadataTag(label: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.sizeIn(minWidth = ShelfSpacing.Target, minHeight = ShelfSpacing.Target)
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = colors.surfaceContainerLow,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Text(
                label,
                Modifier.padding(horizontal = ShelfSpacing.Small, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun EditorialTitleHeader(manga: Manga, resumeLabel: String?) {
    var backdrop by remember(manga.id, manga.cover) { mutableStateOf<android.graphics.Bitmap?>(null) }
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)) {
        TitleCoverBackdrop(backdrop, Modifier.matchParentSize())
        Row(
            Modifier.fillMaxWidth().padding(ShelfSpacing.Small),
            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MangaCover(
                manga,
                null,
                Modifier.size(78.dp, 112.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(MaterialTheme.colorScheme.surfaceContainer),
                contentScale = ContentScale.Crop,
                onCoverLoaded = { backdrop = sampleTitleCover(it) },
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                Text(manga.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                Text(sourceName(manga.id), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (manga.status.isNotBlank()) Text(
                    manga.status.replaceFirstChar { it.uppercase() },
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
                if (resumeLabel != null) Text(
                    "Resume · $resumeLabel",
                    Modifier.padding(top = ShelfSpacing.Tight),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun DetailTextAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = ShelfSpacing.Target),
        contentPadding = PaddingValues(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Tight),
    ) { Text(label) }
}

@Composable
private fun ChapterModeSummary(smart: Boolean, downloadedOnly: Boolean) {
    val title = when {
        downloadedOnly -> "Downloaded releases"
        smart -> "Smart Chapters"
        else -> "All releases"
    }
    val description = when {
        downloadedOnly -> "Shows your downloads, including alternate releases."
        smart -> "One release per numbered chapter and language. Use Releases to pick an alternate."
        else -> "Shows eligible releases, including alternate versions of the same chapter."
    }
    Column(Modifier.padding(top = ShelfSpacing.Small), verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EditorialChapterRow(
    chapter: Release,
    download: Download?,
    read: Boolean,
    selected: Boolean,
    hasWideActions: Boolean,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    actions: @Composable () -> Unit,
) {
    val stackActions = hasWideActions && LocalDensity.current.fontScale >= 1.5f
    val colors = MaterialTheme.colorScheme
    ShelfCard(Modifier.padding(vertical = 2.dp), selected = selected) {
    Column(
        Modifier.fillMaxWidth()
            .combinedClickable(role = Role.Button, onClick = onOpen, onLongClick = onLongPress, onLongClickLabel = "Select chapter")
            .semantics { stateDescription = if (read) "Read" else "Unread" }
            .padding(start = ShelfSpacing.Small),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = ShelfSpacing.Target),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (read) KomoriIcons.CheckCircle else KomoriIcons.MenuBook,
                null,
                Modifier.size(18.dp),
                tint = if (read) colors.primary else colors.onSurfaceVariant,
            )
            Column(
                Modifier.weight(1f).padding(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Tight),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(chapter.label, style = MaterialTheme.typography.titleSmall)
                if (chapter.title.isNotBlank() && chapter.title != chapter.label) Text(
                    chapter.title,
                    style = MaterialTheme.typography.bodyMedium,
                )
                val credit = listOf(chapter.language.uppercase(), chapter.groupNames).filter { it.isNotBlank() }.joinToString(" · ")
                if (credit.isNotEmpty()) Text(credit, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                val availability = when {
                    chapter.local -> "Downloaded · Read offline"
                    chapter.unavailable -> "Unavailable on ${sourceName(chapter.id)}"
                    chapter.externalUrl != null -> "Open external source"
                    else -> null
                }
                if (availability != null) Text(availability, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (download != null && download.state != "Complete") Text(
                    if (download.total > 0) "${download.state} · ${download.done}/${download.total} pages" else download.state,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (download.state == "Failed") colors.error else colors.primary,
                )
            }
            if (!stackActions) actions()
        }
        if (stackActions) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) { actions() }
        }
    }
    }
}

@Composable
private fun DetailFilterToggle(title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ShelfSpacing.Target)
            .toggleable(value = checked, role = Role.Switch, onValueChange = change)
            .padding(vertical = ShelfSpacing.Small),
        horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, null)
    }
    HorizontalDivider()
}

@ShelfPreview
@Composable
private fun EditorialTitlePreview() {
    ShelfPreviewTheme {
        Surface {
            Column(Modifier.fillMaxWidth().padding(ShelfSpacing.Gutter), verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small)) {
                EditorialTitleHeader(
                    Manga("local:preview", "Letters from the Winter Garden", "", "", status = "Ongoing"),
                    resumeLabel = "Ch. 4",
                )
                HorizontalDivider()
                Text("Chapters", style = MaterialTheme.typography.titleLarge)
                ChapterModeSummary(smart = true, downloadedOnly = false)
                EditorialChapterRow(
                    chapter = Release("ch4", "local:preview", "4", null, "", "en", emptyList(), "Winter Garden Group", 29),
                    download = null,
                    read = false,
                    selected = false,
                    hasWideActions = true,
                    onOpen = {},
                    onLongPress = {},
                ) {
                    DetailTextAction("Releases", onClick = {})
                    IconButton(onClick = {}, modifier = Modifier.size(ShelfSpacing.Target)) {
                        Icon(KomoriIcons.Download, "Download Ch. 4")
                    }
                }
            }
        }
    }
}

