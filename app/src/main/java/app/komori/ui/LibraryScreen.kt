@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.komori.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.data.*
import kotlinx.coroutines.flow.first

@Composable
internal fun Library(vm: ReaderViewModel, discover: () -> Unit) {
    val updatesVisible by vm.updatesVisible.collectAsStateWithLifecycle()
    val manga by vm.library.collectAsStateWithLifecycle()
    val shelf by vm.shelf.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val counts by vm.libraryCounts.collectAsStateWithLifecycle()
    val memberships by vm.memberships.collectAsStateWithLifecycle()
    val categoryNames by vm.categories.collectAsStateWithLifecycle()
    val countById = remember(counts) { counts.associateBy { it.mangaId } }
    val mangaById = remember(manga) { manga.associateBy { it.id } }
    val shelfById = remember(shelf) { shelf.associateBy { it.mangaId } }
    var librarySection by rememberSaveable { mutableStateOf(false) }
    var imagesSection by rememberSaveable { mutableStateOf(false) }
    var initialized by rememberSaveable { mutableStateOf(false) }
    val libraryTabs = rememberLazyListState()
    val libraryGrid = rememberLazyGridState()
    var filter by rememberSaveable { mutableStateOf("Saved") }
    var filters by rememberSaveable(stateSaver = LibraryFiltersSaver) { mutableStateOf(LibraryFilters()) }
    var showLibraryFilters by remember { mutableStateOf(false) }
    var manageLibraries by remember { mutableStateOf(false) }
    if (manageLibraries) CategoryManagerDialog(vm) { manageLibraries = false }
    var knownLibraries by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(categoryNames, filters.category) {
        val current = categoryNames.map { it.id }.toSet()
        // Wait for the first library load before pruning a restored selection, but still
        // clear the filter when its library is deleted while the app is running.
        if (
            filters.category != null && filters.category !in current &&
            (current.isNotEmpty() || knownLibraries.isNotEmpty())
        ) filters = filters.copy(category = null)
        knownLibraries = current
    }
    if (showLibraryFilters) LibraryFilterDialog(vm, filters, { filters = it }, { showLibraryFilters = false })
    val downloadedIds = remember(downloads) { downloadedMangaIds(downloads) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    fun openLibraryTitle(title: Manga, immediately: Boolean) {
        val offline =
            if (filters.download == LibraryDownloadFilter.DOWNLOADED)
                downloads.firstOrNull { it.mangaId == title.id && it.done > 0 }
            else null
        if (offline != null) vm.readOffline(offline, immediately, chooseStart = true)
        else vm.open(title, immediately)
    }
    LaunchedEffect(Unit) {
        if (!initialized) {
            val saved = vm.app.settings.flow.first().let { if (it.libraryStart == "last") it.lastLibraryView else it.libraryStart }
            librarySection = saved.startsWith("library:")
            if (librarySection) {
                val id = saved.removePrefix("library:")
                filters = filters.copy(
                    category = id.takeIf { it.isNotEmpty() && vm.app.dao.backupCategories().any { row -> row.id == it } },
                )
            } else {
                filter = saved.removePrefix("collection:").takeIf { it in listOf("Saved", "Liked", "History") } ?: "Saved"
            }
            initialized = true
        }
    }
    val persistedLibrarySelection = filters.category.orEmpty()
    LaunchedEffect(initialized, librarySection, persistedLibrarySelection, filter) {
        if (initialized) vm.libraryView(if (librarySection) "library:$persistedLibrarySelection" else "collection:$filter")
    }
    LaunchedEffect(initialized, librarySection, persistedLibrarySelection, categoryNames) {
        if (initialized && librarySection) {
            val index = categoryNames.indexOfFirst { it.id == persistedLibrarySelection }
            if (index >= 0) libraryTabs.scrollToItem(index)
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    fun closeSearch() {
        searchExpanded = false
        query = ""
        focusManager.clearFocus(force = true)
        keyboard?.hide()
    }
    BackHandler(imagesSection) { imagesSection = false }
    BackHandler(searchExpanded && !imagesSection) { closeSearch() }
    LaunchedEffect(searchExpanded, initialized, updatesVisible) {
        if (searchExpanded && initialized && !updatesVisible) focus.requestFocus()
    }
    if (!initialized) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (updatesVisible) {
        LibraryUpdatesScreen(vm) { vm.updatesVisible.value = false }
        return
    }
    LibraryFrame(header = header@{
        val checking by vm.libraryRefreshing.collectAsStateWithLifecycle()
        FlowRow(
            Modifier.fillMaxWidth().padding(start = ShelfSpacing.Gutter, end = ShelfSpacing.Small, top = ShelfSpacing.Small),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Your library",
                Modifier.align(Alignment.CenterVertically).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
            )
            Row(Modifier.align(Alignment.CenterVertically)) {
                if (!imagesSection) {
                    if (!searchExpanded) IconButton(
                        onClick = { searchExpanded = true },
                        modifier = Modifier.size(ShelfSpacing.Target),
                    ) {
                        Icon(KomoriIcons.Search, "Search library")
                    }
                    IconButton(
                        onClick = { showLibraryFilters = true },
                        modifier = Modifier.size(ShelfSpacing.Target),
                    ) {
                        Icon(KomoriIcons.Tune, "Filter library")
                    }
                }
                RefreshControl("Refresh library", checking, vm::checkLibraryNow)
                IconButton(
                    onClick = { vm.updatesVisible.value = true },
                    modifier = Modifier.size(ShelfSpacing.Target),
                ) {
                    Icon(KomoriIcons.CheckCircle, "Library updates")
                }
            }
        }
        if (!imagesSection && searchExpanded)
            OutlinedTextField(
                query,
                { query = it },
                Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Gutter).focusRequester(focus),
                label = { Text("Search titles") },
                leadingIcon = {
                    IconButton(onClick = { closeSearch() }, modifier = Modifier.size(ShelfSpacing.Target)) {
                        Icon(KomoriIcons.ArrowBack, "Close library search")
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.small,
                colors = ShelfSearchColors(),
            )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Medium)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = ShelfSpacing.Tight).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
        ) {
            LibraryTab("Collection", !librarySection && !imagesSection) { librarySection = false; imagesSection = false }
            LibraryTab("Libraries", librarySection && !imagesSection) { librarySection = true; imagesSection = false }
            LibraryTab("Images", imagesSection) {
                imagesSection = true
                librarySection = false
                closeSearch()
            }
        }
        if (imagesSection) return@header
        if (!librarySection) FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Gutter).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
        ) {
            val counts = remember(shelf) {
                var saved = 0
                var liked = 0
                var history = 0
                for (entry in shelf) {
                    if (entry.saved) saved++
                    if (entry.liked) liked++
                    if (entry.lastRelease != null) history++
                }
                listOf("Saved" to saved, "Liked" to liked, "History" to history)
            }
            counts.forEach { (label, count) ->
                LibraryTab(label, filter == label, count) { filter = label }
            }
        } else Row(
            Modifier.fillMaxWidth().padding(start = ShelfSpacing.Gutter, end = ShelfSpacing.Small, bottom = ShelfSpacing.Tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                Modifier.weight(1f),
                state = libraryTabs,
                horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
            ) {
                items(categoryNames, key = { it.id }) { library ->
                    ShelfPillTab(
                        selected = filters.category == library.id,
                        onClick = {
                            filters = filters.copy(category = nextLibrarySelection(filters.category, library.id))
                        },
                        modifier = Modifier.widthIn(max = 200.dp),
                        compact = true,
                    ) { Text(library.name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
            }
            IconButton(
                onClick = { manageLibraries = true },
                modifier = Modifier.size(ShelfSpacing.Target),
            ) {
                Icon(KomoriIcons.CollectionsBookmark, "Manage libraries")
            }
        }
        val activeFilters = buildList {
            if (filters.download != LibraryDownloadFilter.ALL)
                add(filters.download.label to { filters = filters.copy(download = LibraryDownloadFilter.ALL) })
            if (filters.read != LibraryReadFilter.ALL)
                add(filters.read.label to { filters = filters.copy(read = LibraryReadFilter.ALL) })
            filters.statuses.forEach { status -> add(status to { filters = filters.copy(statuses = filters.statuses - status) }) }
            filters.sources.forEach { key ->
                add(librarySourceLabel(key) to { filters = filters.copy(sources = filters.sources - key) })
            }
            if (filters.favoritesOnly) add("Favorites" to { filters = filters.copy(favoritesOnly = false) })
        }
        if (activeFilters.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Gutter),
                horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
            ) {
                activeFilters.forEach { (label, remove) ->
                    InputChip(
                        selected = true,
                        onClick = remove,
                        label = { Text(label) },
                        trailingIcon = { Icon(KomoriIcons.Close, "Remove $label", Modifier.size(ShelfSpacing.Medium)) },
                        modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                    )
                }
                TextButton(
                    onClick = {
                        filters = LibraryFilters()
                        if (!librarySection) filter = "Saved"
                    },
                    modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                ) { Text("Clear all") }
            }
        }
        val recent = shelf.firstOrNull { it.lastRelease != null }
        val book = recent?.let { mangaById[it.mangaId] }
        if (book != null && settings.showContinue && query.isEmpty() && !librarySection && filter == "Saved" && filters.copy(category = null).isEmpty) {
            LibraryResume(
                book = book,
                onRead = { vm.open(book, true) },
                onDismiss = { vm.setting("showContinue", false) },
                modifier = Modifier.padding(horizontal = ShelfSpacing.Gutter, vertical = ShelfSpacing.Tight),
            )
        }
    }, body = body@{
        if (imagesSection) {
            SavedImagesSection(vm, Modifier.fillMaxSize().roundedScrollViewport())
            return@body
        }
        run {
            val entries =
                if (librarySection) shelf
                else shelf.filter {
                    when (filter) {
                        "Liked" -> it.liked
                        "History" -> it.lastRelease != null
                        else -> it.saved
                    }
                }
            val categoriesByTitle = remember(memberships) { memberships.groupBy { it.mangaId }.mapValues { (_, rows) -> rows.map { it.categoryId }.toSet() } }
            val baseTitles =
                if (librarySection) manga
                else entries.mapNotNull { entry -> mangaById[entry.mangaId] }
            // A custom-library selection only narrows the Libraries tab. Saved, Liked and
            // History stay independent even while a library chip is rememberSaveable.
            val appliedFilters = if (librarySection) filters else filters.copy(category = null)
            val titles =
                filterLibraryTitles(
                    baseTitles.filter { it.title.contains(query, true) },
                    shelfById,
                    countById,
                    downloadedIds,
                    categoriesByTitle,
                    appliedFilters,
                ).let {
                    if (settings.libraryAlphabetical)
                        it.sortedBy { book -> book.title.lowercase() }
                    else it
                }
            if (titles.isEmpty()) {
                val filtered = query.isNotEmpty() || !appliedFilters.isEmpty
                LibraryEmptyShelf(
                    if (filtered) "No matching titles" else "Your next story starts here",
                    if (filtered) "Try another library or clear your filters." else "Browse a source or download chapters to read offline.",
                    if (filtered) "Clear all filters" else "Explore sources",
                    if (filtered) ({
                        query = ""
                        filters = LibraryFilters()
                        if (!librarySection) filter = "Saved"
                    }) else discover,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else
                MangaGrid(
                    vm,
                    titles,
                    onOpen = { title -> openLibraryTitle(title, settings.direct) },
                    onRead = { title -> openLibraryTitle(title, true) },
                    unreadCounts = countById.mapValues { it.value.unread },
                    subtitle = { title -> shelfById[title.id]?.status.orEmpty() },
                    gridState = libraryGrid,
                )
        }
    })
}

@Composable
private fun LibraryFrame(header: @Composable () -> Unit, body: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Keep the shelf reachable on short windows and while the search keyboard is open.
        val mastheadLimit = maxHeight * 0.65f
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().heightIn(max = mastheadLimit).verticalScroll(rememberScrollState())) {
                header()
            }
            Box(Modifier.fillMaxWidth().weight(1f)) { body() }
        }
    }
}

@Composable
private fun LibraryTab(label: String, selected: Boolean, count: Int? = null, onClick: () -> Unit) {
    ShelfPillTab(
        selected, onClick,
        Modifier.semantics { if (count != null) stateDescription = "$count titles" },
    ) {
        val icon = when (label) {
            "Collection" -> KomoriIcons.CollectionsBookmark
            "Libraries" -> KomoriIcons.MenuBook
            "Images" -> KomoriIcons.Image
            else -> null
        }
        if (icon != null) Icon(icon, null, Modifier.size(14.dp))
        Text(label)
        if (count != null && selected) Text(
            count.toString(),
            Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

@Composable
private fun LibraryResume(book: Manga, onRead: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.background(
                Brush.horizontalGradient(
                    listOf(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.surfaceContainerLow),
                ),
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).clickable(role = Role.Button, onClick = onRead)
                    .padding(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Tight),
                horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MangaCover(
                    book,
                    null,
                    Modifier.size(30.dp, 42.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(MaterialTheme.colorScheme.surface),
                    contentScale = ContentScale.Crop,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                    Text("Continue reading", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Box(
                    Modifier.size(32.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(KomoriIcons.PlayArrow, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
            IconButton(onDismiss, Modifier.size(ShelfSpacing.Target)) { Icon(KomoriIcons.Close, "Dismiss") }
        }
    }
}

@Composable
private fun LibraryEmptyShelf(title: String, subtitle: String, action: String, onAction: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(ShelfSpacing.Gutter),
        verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
    ) {
        Icon(KomoriIcons.MenuBook, null, Modifier.size(ShelfSpacing.Icon), tint = MaterialTheme.colorScheme.primary)
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(
            onClick = onAction,
            modifier = Modifier.heightIn(min = ShelfSpacing.Target),
            shape = MaterialTheme.shapes.extraSmall,
        ) { Text(action) }
    }
}

@ShelfPreview
@Composable
private fun LibraryShelfPreview() {
    ShelfPreviewTheme {
        Surface {
            Column(Modifier.fillMaxWidth().padding(vertical = ShelfSpacing.Small)) {
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Gutter),
                    horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
                ) {
                    LibraryTab("Collection", true) {}
                    LibraryTab("Libraries", false) {}
                    LibraryTab("Images", false) {}
                }
                HorizontalDivider()
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Gutter),
                    horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
                ) {
                    LibraryTab("Saved", true, 6) {}
                    LibraryTab("Liked", false, 2) {}
                    LibraryTab("History", false, 14) {}
                }
                LibraryResume(
                    Manga("local:preview", "Letters from the Winter Garden", "", ""),
                    onRead = {},
                    onDismiss = {},
                    modifier = Modifier.padding(horizontal = ShelfSpacing.Gutter),
                )
            }
        }
    }
}

