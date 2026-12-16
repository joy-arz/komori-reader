@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.komori.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.data.*
import app.komori.domain.DownloadDeleteIntent
import app.komori.domain.DownloadPolicy

@Composable
internal fun Downloads(vm: ReaderViewModel, exportComic: (Download) -> Unit = rememberComicExporter(vm)) {
    val transfers by vm.downloadTransfers.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val manga by vm.library.collectAsStateWithLifecycle()
    var queueView by rememberSaveable { mutableStateOf("All") }
    var openTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var groupByTitle by rememberSaveable { mutableStateOf(true) }
    val titleId = openTitle
    val titleOverview = groupByTitle && titleId == null
    val scopedDownloads = remember(downloads, queueView) { downloads.filter {
        when (queueView) { "Queue" -> it.state != "Complete"; "Offline" -> it.state == "Complete"; else -> true }
    } }
    val visibleDownloads = remember(scopedDownloads, titleId) {
        if (titleId == null) scopedDownloads else scopedDownloads.filter { it.mangaId == titleId }
    }
    val downloadIds = visibleDownloads.map { it.releaseId }
    val selection = rememberMultiSelection(downloadIds)
    fun closeTitle() { openTitle = null; selection.clear() }
    BackHandler(titleId != null) { closeTitle() }
    var deleting by remember { mutableStateOf<Download?>(null) }
    val active = downloads.count { it.state in DownloadPolicy.activeStates }
    val complete = downloads.count { it.state == "Complete" }
    val canResume =
        downloads.any {
            it.state in listOf("Paused", "Failed", "Verification required", "Needs repair")
        }
    val stoppedCount = downloads.count { DownloadPolicy.canDelete(it.state, DownloadDeleteIntent.StoppedOnly) }
    val unfinishedCount = downloads.count { DownloadPolicy.canDelete(it.state, DownloadDeleteIntent.Unfinished) }
    var queueMenu by remember { mutableStateOf(false) }
    var clearDialog by remember { mutableStateOf(false) }
    var backgroundDialog by remember { mutableStateOf(false) }
    if (backgroundDialog) AlertDialog(onDismissRequest = { backgroundDialog = false },
        title = { Text("Background downloads") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { BackgroundDownloadSettings() } },
        confirmButton = { TextButton(onClick = { backgroundDialog = false }) { Text("Done") } })
    var storageDialog by remember { mutableStateOf(false) }
    if (storageDialog) DownloadMaintenanceDialog({ storageDialog = false })
    if (clearDialog)
        AlertDialog(
            onDismissRequest = { clearDialog = false },
            title = { Text("Clear download queue") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
                ) {
                    Text("Removes queue entries and their saved pages from this device. Completed downloads, Library entries and reading progress are kept.")
                    if (stoppedCount > 0)
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                clearDialog = false
                                vm.clearDownloads(DownloadDeleteIntent.StoppedOnly)
                            },
                        ) { Text("Clear stopped · $stoppedCount") }
                    if (unfinishedCount > 0)
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                clearDialog = false
                                vm.clearDownloads(DownloadDeleteIntent.Unfinished)
                            },
                        ) { Text("Clear all unfinished · $unfinishedCount") }
                    Text(
                        "Stopped means cancelled, failed, paused, awaiting verification or needing repair.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { clearDialog = false }) { Text("Cancel") } },
        )
    val environment by remember(vm.app) { downloadEnvironment(vm.app) }.collectAsStateWithLifecycle(DownloadEnvironment())
    val mangaById = remember(manga) { manga.associateBy { it.id } }
    val ordered = remember(visibleDownloads) { visibleDownloads.sortedWith(compareBy<Download> { it.state == "Complete" }.thenBy { it.queuePosition }.thenBy { it.releaseId }) }
    val queuePositions = remember(scopedDownloads) {
        scopedDownloads.sortedWith(compareBy<Download> { it.state == "Complete" }.thenBy { it.queuePosition }.thenBy { it.releaseId })
            .withIndex().associate { (index, item) -> item.releaseId to index + 1 }
    }
    val groups = remember(ordered) { ordered.groupBy { it.mangaId } }
    val summaries = remember(downloads) { downloads.groupBy { it.mangaId }.mapValues { (_, list) -> titleDownloadProgress(list) } }
    val overviewScroll = rememberLazyListState()
    val chapterScroll = key(titleId) { rememberLazyListState() }
    LazyColumn(
        state = if (titleId == null) overviewScroll else chapterScroll,
        modifier = Modifier.fillMaxSize().padding(horizontal = ShelfSpacing.Gutter).roundedScrollViewport(),
        contentPadding = PaddingValues(
            top = ShelfSpacing.Medium,
            bottom = ShelfSpacing.Section,
        ),
        verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
    ) {
        if (titleId != null) item(key = "title-header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RoundControl(KomoriIcons.ArrowBack, "Back to download titles", ::closeTitle)
                Column(Modifier.weight(1f)) {
                    Text(mangaById[titleId]?.title ?: "Downloaded title",
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    Text("$queueView · ${visibleDownloads.size} chapters",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else item {
            DownloadHeading(active, complete) {
                Box {
                    IconButton(
                        onClick = { queueMenu = true },
                        modifier = Modifier.size(ShelfSpacing.Target),
                    ) {
                        Icon(KomoriIcons.More, "Queue options", Modifier.size(ShelfSpacing.Icon))
                    }
                    DropdownMenu(queueMenu, { queueMenu = false }) {
                        DropdownMenuItem(text = { Text("Background downloads") }, onClick = { queueMenu = false; backgroundDialog = true })
                        DropdownMenuItem(text = { Text("Storage & integrity") }, onClick = { queueMenu = false; storageDialog = true })
                        DropdownMenuItem(text = { Text(if (groupByTitle) "Show queue order" else "Group by title") },
                            onClick = { groupByTitle = !groupByTitle; queueMenu = false })
                        if (active > 0)
                            DropdownMenuItem(
                                text = { Text("Pause queue") },
                                onClick = {
                                    vm.pauseAll()
                                    queueMenu = false
                                },
                            )
                        if (canResume)
                            DropdownMenuItem(
                                text = { Text("Resume / retry all") },
                                onClick = {
                                    vm.resumeAll()
                                    queueMenu = false
                                },
                            )
                        if (unfinishedCount > 0)
                            DropdownMenuItem(
                                text = { Text("Clear queue…") },
                                onClick = {
                                    queueMenu = false
                                    clearDialog = true
                                },
                            )
                    }
                }
            }
            Spacer(Modifier.height(ShelfSpacing.Small))
            DownloadFilters(
                view = queueView,
                total = downloads.size,
                complete = complete,
                choose = { queueView = it; selection.clear() },
            )
            if (queueView != "Offline" && (active > 0 || canResume)) {
                DownloadActions {
                    if (active > 0) DownloadAction("Pause queue", vm::pauseAll)
                    if (canResume) DownloadAction("Resume / retry", vm::resumeAll)
                }
            }
        }
        if (visibleDownloads.isEmpty()) {
            item { DownloadEmptyState(queueView == "Queue") }
        } else {
            if (selection.active) {
                stickyHeader(key = "download-selection") {
                    DownloadSelectionBar(
                        selection,
                        downloadIds,
                        listOf(
                            BatchAction("Pause selected") { vm.batchDownloads(it, "Pause") },
                            BatchAction("Resume selected") { vm.batchDownloads(it, "Resume") },
                            BatchAction("Cancel selected") { vm.batchDownloads(it, "Cancel") },
                            BatchAction("Delete downloads", true) {
                                vm.batchDownloads(it, "Delete downloads")
                            },
                        ),
                    )
                }
            }
            if (titleOverview) {
                items(groups.keys.toList(), key = { "title-$it" }) { mangaId ->
                    val groupIds = groups.getValue(mangaId).map { it.releaseId }
                    val checked = groupIds.all { it in selection.ids }
                    DownloadTitleCard(
                        manga = mangaById[mangaId],
                        progress = summaries.getValue(mangaId),
                        checked = checked,
                        selecting = selection.active,
                        toggle = {
                            selection.active = true
                            selection.ids = if (checked) selection.ids - groupIds.toSet() else (selection.ids + groupIds).distinct()
                        },
                        open = { openTitle = mangaId },
                    )
                }
            } else {
                items(
                    ordered,
                    key = { it.releaseId },
                ) { download ->
                    val displayState = downloadDisplayState(download, environment, settings.wifi, download.releaseId in transfers)
                    var itemMenu by remember { mutableStateOf(false) }
                    val checked = download.releaseId in selection.ids
                    val transfer = transfers[download.releaseId]?.takeIf { download.state == "Downloading" }
                    val detail = when {
                        transfer?.resolving == true -> "Finding chapter images…"
                        transfer != null ->
                            "Page ${transfer.page} · ${transfer.bytes / 1024} KB" +
                                if (transfer.totalBytes > 0) " / ${transfer.totalBytes / 1024} KB"
                                else " received"
                        displayState.startsWith("Waiting") -> displayState
                        download.state == "Queued" -> "Queued · position ${queuePositions[download.releaseId] ?: 0}"
                        download.state == "Retrying" -> "Retry scheduled · ${download.done} pages saved"
                        else -> "${download.done} / ${download.total} pages"
                    }
                    DownloadListRow(
                        title = if (titleId != null) download.label else mangaById[download.mangaId]?.title ?: download.label,
                        state = displayState,
                        statusLabel = if (titleId != null) displayState else "${download.label} · $displayState",
                        detail = detail,
                        error = download.error,
                        cover = if (titleId == null) mangaById[download.mangaId] else null,
                        checked = checked,
                        modifier = Modifier.combinedClickable(
                            onLongClickLabel = "Select download",
                            onLongClick = { selection.toggle(download.releaseId) },
                            onClick = { if (selection.active) selection.toggle(download.releaseId) },
                        ).semantics { if (selection.active) selected = checked },
                        checkbox = if (selection.active) {
                            {
                                Checkbox(
                                    checked,
                                    { selection.toggle(download.releaseId) },
                                    Modifier.size(ShelfSpacing.Target).semantics {
                                        contentDescription = "Select download ${download.label}"
                                    },
                                )
                            }
                        } else null,
                        progress = if (download.state != "Complete" && (download.done > 0 || transfer != null)) {
                            {
                                if (transfer != null && (transfer.resolving || transfer.totalBytes <= 0)) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                } else {
                                    LinearProgressIndicator(
                                        progress = {
                                            val fraction = if (transfer != null && transfer.totalBytes > 0)
                                                (transfer.bytes.toFloat() / transfer.totalBytes).coerceIn(0f, 1f)
                                            else 0f
                                            if (download.total == 0) 0f
                                            else (((transfer?.completedPages ?: download.done) + fraction) / download.total)
                                                .coerceIn(0f, 1f)
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        } else null,
                        actions = {
                            if (download.state == "Verification required")
                                VerifySourceButton(vm, sourceKey(download.mangaId))
                            if (download.state in listOf("Paused", "Failed", "Verification required", "Needs repair", "Cancelled")) {
                                DownloadAction(if (download.state == "Needs repair") "Repair" else "Resume") {
                                    vm.resume(download)
                                }
                            } else if (download.state != "Complete") {
                                DownloadAction("Pause") { vm.pause(download) }
                            }
                            if (download.done > 0) {
                                DownloadAction(if (download.state == "Complete") "Read offline" else "Read saved pages") {
                                    vm.readOffline(download)
                                }
                            }
                            Box {
                                DownloadAction("More") { itemMenu = true }
                                DropdownMenu(itemMenu, { itemMenu = false }) {
                                    if (download.state in DownloadPolicy.activeStates) {
                                        DropdownMenuItem(text = { Text("Download now") }, onClick = { vm.moveDownload(download); itemMenu = false })
                                        DropdownMenuItem(text = { Text("Move up") }, onClick = { vm.moveDownload(download, -1); itemMenu = false })
                                        DropdownMenuItem(text = { Text("Move down") }, onClick = { vm.moveDownload(download, 1); itemMenu = false })
                                        DropdownMenuItem(text = { Text("Cancel, keep pages") }, onClick = { vm.cancelDownload(download); itemMenu = false })
                                    }
                                    if (download.state == "Complete") DropdownMenuItem(text = { Text("Export CBZ") }, onClick = { exportComic(download); itemMenu = false })
                                    DropdownMenuItem(text = { Text("Delete downloads") }, onClick = { deleting = download; itemMenu = false })
                                }
                            }
                        },
                    )
                }
            }
        }
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete downloaded chapter?") },
            text = { Text("Your reading progress and library entry will stay saved.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteDownload(item)
                        deleting = null
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

internal data class TitleDownloadProgress(
    val complete: Int, val chapters: Int, val savedPages: Long, val totalPages: Long?,
) {
    val fraction: Float get() = totalPages?.let { savedPages.toFloat() / it }
        ?: if (chapters == 0) 0f else complete.toFloat() / chapters
}

internal fun titleDownloadProgress(downloads: List<Download>): TitleDownloadProgress {
    val complete = downloads.count { it.state == "Complete" }
    val known = downloads.isNotEmpty() && downloads.all { it.total > 0 } && complete < downloads.size
    return TitleDownloadProgress(
        complete, downloads.size,
        if (known) downloads.sumOf {
            (if (it.state == "Complete") it.total else it.done.coerceIn(0, it.total)).toLong()
        } else 0L,
        if (known) downloads.sumOf { it.total.toLong() } else null,
    )
}

@Composable
private fun DownloadTitleCard(
    manga: Manga?, progress: TitleDownloadProgress, checked: Boolean,
    selecting: Boolean, toggle: () -> Unit, open: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ShelfCard(selected = checked) {
        Row(
            Modifier.fillMaxWidth().combinedClickable(
                role = Role.Button, onClickLabel = if (selecting) "Toggle title selection" else "View chapters",
                onClick = if (selecting) toggle else open,
                onLongClickLabel = "Select title downloads", onLongClick = toggle,
            ).semantics { if (selecting) selected = checked }.padding(ShelfSpacing.Small),
            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (manga != null) MangaCover(manga, null, Modifier.size(44.dp, 63.dp).clip(MaterialTheme.shapes.extraSmall))
            else Box(Modifier.size(44.dp, 63.dp), contentAlignment = Alignment.Center) {
                Icon(KomoriIcons.MenuBook, null, tint = colors.onSurfaceVariant)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                Text(manga?.title ?: "Downloaded title", style = MaterialTheme.typography.titleSmall)
                Text("${progress.complete} of ${progress.chapters} chapters downloaded",
                    style = MaterialTheme.typography.labelMedium)
                if (progress.totalPages != null) Text("${progress.savedPages} / ${progress.totalPages} pages",
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
            }
            if (selecting) Checkbox(checked, null)
            else Icon(KomoriIcons.ChevronRight, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DownloadHeading(active: Int, complete: Int, options: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
            Text("Downloads", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text(
                "$active in queue · $complete ready offline",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        options()
    }
}

@Composable
internal fun DownloadFilters(
    view: String,
    total: Int,
    complete: Int,
    choose: (String) -> Unit,
) {
    ShelfCard {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Tight),
            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
        ) {
            listOf("All" to total, "Queue" to total - complete, "Offline" to complete).forEach { (label, count) ->
                ShelfPillTab(view == label, { choose(label) }) {
                    Text(label)
                    Text(count.toString(), style = MaterialTheme.typography.labelSmall,
                        color = if (view == label) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun DownloadSelectionBar(selection: MultiSelection, available: List<String>, actions: List<BatchAction>) {
    var menu by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<BatchAction, List<String>>?>(null) }
    val allSelected = selection.ids.size == available.size
    FlowRow(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = ShelfSpacing.Tight),
        horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = selection::clear, modifier = Modifier.size(ShelfSpacing.Target)) {
                Icon(KomoriIcons.Close, "End selection", Modifier.size(ShelfSpacing.Icon))
            }
            Text(
                "${selection.ids.size} selected",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelLarge,
            )
        }
        DownloadAction(if (allSelected && available.isNotEmpty()) "Clear" else "Select all") {
            selection.ids = if (allSelected) emptyList() else available
        }
        Box {
            TextButton(enabled = selection.ids.isNotEmpty(), onClick = { menu = true },
                modifier = Modifier.heightIn(min = ShelfSpacing.Target)) {
                Text("Actions")
            }
            DropdownMenu(menu, { menu = false }) {
                actions.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(action.label) },
                        onClick = {
                            menu = false
                            val ids = selection.ids.toList()
                            if (action.destructive) pending = action to ids
                            else {
                                action.run(ids)
                                selection.clear()
                            }
                        },
                    )
                }
            }
        }
    }
    pending?.let { (action, ids) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(action.label) },
            text = { Text("Apply to ${ids.size} selected items?") },
            confirmButton = {
                TextButton(onClick = {
                    action.run(ids)
                    pending = null
                    selection.clear()
                }) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun DownloadListRow(
    title: String,
    state: String,
    statusLabel: String,
    detail: String,
    error: String = "",
    cover: Manga? = null,
    checked: Boolean = false,
    modifier: Modifier = Modifier,
    checkbox: (@Composable () -> Unit)? = null,
    progress: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val textColor = if (checked) colors.onSecondaryContainer else colors.onSurface
    ShelfCard(selected = checked) {
        Column(modifier.fillMaxWidth().padding(ShelfSpacing.Small)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                checkbox?.invoke()
                if (cover != null && checkbox == null) MangaCover(
                    cover, null, Modifier.size(40.dp, 57.dp).clip(MaterialTheme.shapes.extraSmall),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = textColor)
                    Text(
                        statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            checked -> colors.onSecondaryContainer
                            state in listOf("Failed", "Needs repair", "Verification required") -> colors.error
                            state == "Complete" || state == "Downloading" -> colors.primary
                            else -> colors.onSurfaceVariant
                        },
                    )
                    if (progress != null) Box(Modifier.padding(vertical = 2.dp)) { progress() }
                    if (detail != statusLabel) Text(detail, style = MaterialTheme.typography.bodySmall,
                        color = if (checked) colors.onSecondaryContainer else colors.onSurfaceVariant)
                    if (error.isNotEmpty()) Text(error, style = MaterialTheme.typography.bodySmall,
                        color = if (checked) textColor else colors.error)
                }
            }
            DownloadActions(actions)
        }
    }
}

@Composable
private fun DownloadActions(content: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
        content()
    }
}

@Composable
internal fun DownloadAction(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = ShelfSpacing.Target),
        contentPadding = PaddingValues(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Small),
    ) { Text(label) }
}

@Composable
internal fun DownloadEmptyState(queue: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = ShelfSpacing.Section, horizontal = ShelfSpacing.Medium),
        verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
    ) {
        Icon(KomoriIcons.Download, null, Modifier.size(ShelfSpacing.Icon), tint = MaterialTheme.colorScheme.primary)
        Text(
            if (queue) "Queue is clear" else "Take a few chapters with you",
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            "Download from a title's chapter list. Finished downloads remain available offline.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

