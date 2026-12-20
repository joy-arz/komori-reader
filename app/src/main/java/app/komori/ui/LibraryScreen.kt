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
import kotlinx.coroutines.launch

@Composable
internal fun Library(vm: ReaderViewModel, discover: () -> Unit) {
    val updatesVisible by vm.updatesVisible.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val dao = vm.app.dao
    // Room's first real result can be empty; distinguish it from the placeholder.
    val mangaSnapshot: List<Manga>? by remember(dao) { dao.observeManga() }.collectAsStateWithLifecycle(initialValue = null)
    val shelfSnapshot: List<Shelf>? by remember(dao) { dao.observeShelf() }.collectAsStateWithLifecycle(initialValue = null)
    val downloadsSnapshot: List<Download>? by remember(dao) { dao.observeDownloads() }.collectAsStateWithLifecycle(initialValue = null)
    val membershipsSnapshot: List<CategoryMembership>? by remember(dao) { dao.observeMemberships() }.collectAsStateWithLifecycle(initialValue = null)
    val categoriesSnapshot: List<LibraryCategory>? by remember(dao) { dao.observeCategories() }.collectAsStateWithLifecycle(initialValue = null)
    val countsSnapshot: List<LibraryCount>? by key(settings.language) {
        remember(dao, settings.language) { dao.observeLibraryCounts(settings.language) }
            .collectAsStateWithLifecycle(initialValue = null)
    }
    val manga = mangaSnapshot.orEmpty()
    val shelf = shelfSnapshot.orEmpty()
    val downloads = downloadsSnapshot.orEmpty()
    val counts = countsSnapshot.orEmpty()
    val memberships = membershipsSnapshot.orEmpty()
    val categoryNames = categoriesSnapshot.orEmpty()
    val countById = remember(counts) { counts.associateBy { it.mangaId } }
    val mangaById = remember(manga) { manga.associateBy { it.id } }
    val shelfById = remember(shelf) { shelf.associateBy { it.mangaId } }
    var librarySection by rememberSaveable { mutableStateOf(false) }
    var imagesSection by rememberSaveable { mutableStateOf(false) }
    var initialized by rememberSaveable { mutableStateOf(false) }
    val libraryGrid = rememberLazyGridState()
    val uiScope = rememberCoroutineScope()
    var collectionName by rememberSaveable { mutableStateOf("Saved") }
    val collection = LibraryCollection.fromRoute("collection:$collectionName")
    var filters by rememberSaveable(stateSaver = LibraryFiltersSaver) { mutableStateOf(LibraryFilters()) }
    var showLibraryFilters by remember { mutableStateOf(false) }
    var manageLibraries by remember { mutableStateOf(false) }
    if (manageLibraries) CategoryManagerDialog(vm) { manageLibraries = false }
    LaunchedEffect(initialized, categoriesSnapshot, filters.category) {
        if (initialized && categoriesSnapshot != null && filters.category != null && categoryNames.none { it.id == filters.category }) {
            filters = filters.copy(category = null)
        }
    }
    if (showLibraryFilters) LibraryFilterDialog(vm, filters, { filters = it }, { showLibraryFilters = false })
    val offlineByTitle = remember(downloads) {
        buildMap {
            downloads.forEach { if (it.done > 0 && it.mangaId !in this) put(it.mangaId, it) }
        }
    }
    val downloadedIds = offlineByTitle.keys
    fun openLibraryTitle(title: Manga, immediately: Boolean) {
        val offline =
            if ((!librarySection && collection == LibraryCollection.DOWNLOADED) ||
                filters.download == LibraryDownloadFilter.DOWNLOADED)
                offlineByTitle[title.id]
            else null
        if (offline != null) vm.readOffline(offline, immediately, chooseStart = true)
        else vm.open(title, immediately)
    }
    LaunchedEffect(categoriesSnapshot, initialized) {
        val startupCategories = categoriesSnapshot
        if (initialized || startupCategories == null) return@LaunchedEffect
        val saved = vm.app.settings.flow.first().let { if (it.libraryStart == "last") it.lastLibraryView else it.libraryStart }
        librarySection = saved.startsWith("library:")
        if (librarySection) {
            val id = saved.removePrefix("library:")
            filters = filters.copy(category = id.takeIf { key -> startupCategories.any { it.id == key } })
        } else {
            collectionName = LibraryCollection.fromRoute(saved).label
        }
        initialized = true
    }
    val persistedLibrarySelection = filters.category.orEmpty()
    val shuffledLibraries by vm.libraryShuffle.collectAsStateWithLifecycle()
    val shuffleOrder = filters.category?.takeIf { librarySection && !imagesSection }?.let(shuffledLibraries::get)
    val libraryTitles = remember(filters.category, manga, memberships, settings.libraryAlphabetical) {
        val category = filters.category
        if (category == null) emptyList() else {
            val ids = memberships.asSequence().filter { it.categoryId == category }.map { it.mangaId }.toSet()
            manga.filter { it.id in ids }.let { if (settings.libraryAlphabetical) it.sortedBy { book -> book.title.lowercase() } else it }
        }
    }
    val route = if (librarySection) "library:$persistedLibrarySelection" else "collection:${collection.label}"
    LaunchedEffect(initialized, route) {
        if (initialized) vm.libraryView(route)
    }
    var query by rememberSaveable { mutableStateOf("") }
    var dismissedResume by rememberSaveable { mutableStateOf<String?>(null) }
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
        LibraryUpdatesScreen(vm, vm::closeLibraryUpdates)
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
                    IconButton(
                        onClick = { showLibraryFilters = true },
                        modifier = Modifier.size(ShelfSpacing.Target),
                    ) {
                        Icon(KomoriIcons.Tune, "Filter library")
                    }
                }
                RefreshControl("Refresh library", checking, vm::checkLibraryNow)
                if (!imagesSection && !searchExpanded) IconButton(
                    onClick = { searchExpanded = true },
                    modifier = Modifier.size(ShelfSpacing.Target),
                ) {
                    Icon(KomoriIcons.Search, "Search library")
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
            val collectionCounts = remember(shelf, downloadedIds) {
                var saved = 0
                var liked = 0
                var history = 0
                for (entry in shelf) {
                    if (entry.saved) saved++
                    if (entry.liked) liked++
                    if (entry.lastRelease != null) history++
                }
                listOf(saved, liked, history, downloadedIds.size)
            }
            LibraryCollection.entries.forEachIndexed { index, tab ->
                LibraryTab(tab.label, collection == tab, collectionCounts[index]) { collectionName = tab.label }
            }
        } else Row(
            Modifier.fillMaxWidth().padding(start = ShelfSpacing.Gutter, end = ShelfSpacing.Small, bottom = ShelfSpacing.Tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val selectedIndex = categoryNames.indexOfFirst { it.id == persistedLibrarySelection }
            val libraryTabs = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0))
            LaunchedEffect(persistedLibrarySelection, selectedIndex) {
                // Wait for the new row's first layout before revealing the restored tab.
                if (selectedIndex >= 0) libraryTabs.scrollToItem(selectedIndex)
            }
            LazyRow(
                Modifier.weight(1f).selectableGroup(),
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
            filters.category?.let { category ->
                IconButton(
                    onClick = {
                        vm.toggleLibraryShuffle(category, libraryTitles.map { it.id })
                        uiScope.launch { libraryGrid.scrollToItem(0) }
                    },
                    enabled = shuffleOrder != null || libraryTitles.size >= 2,
                    modifier = Modifier.size(ShelfSpacing.Target),
                ) {
                    if (shuffleOrder == null) Icon(KomoriIcons.Shuffle, "Shuffle library")
                    else Icon(KomoriIcons.Sort, "Restore library order")
                }
            }
            if (filters.category != null) IconButton(
                onClick = { filters = filters.copy(category = null) },
                modifier = Modifier.size(ShelfSpacing.Target),
            ) {
                Icon(KomoriIcons.Close, "Clear library selection")
            }
            IconButton(
                onClick = { manageLibraries = true },
                modifier = Modifier.size(ShelfSpacing.Target),
            ) {
                Icon(KomoriIcons.CollectionsBookmark, "Manage libraries")
            }
        }
        if (librarySection && filters.category == null) {
            if (categoriesSnapshot != null && categoryNames.isEmpty()) {
                TextButton(
                    onClick = { manageLibraries = true },
                    modifier = Modifier.padding(horizontal = ShelfSpacing.Gutter).heightIn(min = ShelfSpacing.Target),
                ) { Text("Create your first library") }
            } else {
                Text(
                    "All library titles",
                    Modifier.padding(horizontal = ShelfSpacing.Gutter),
                    style = MaterialTheme.typography.labelMedium,
                )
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
                    onClick = { filters = LibraryFilters(category = filters.category) },
                    modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                ) { Text("Clear all") }
            }
        }
        val recent = shelf.firstOrNull { it.lastRelease != null }
        val book = recent?.let { mangaById[it.mangaId] }
        val resumeId = recent?.let { "${it.mangaId.length}:${it.mangaId}${it.lastRelease}" }
        if (book != null && resumeId != dismissedResume && settings.showContinue && query.isEmpty() &&
            !librarySection && collection == LibraryCollection.SAVED && filters.copy(category = null).isEmpty
        ) {
            LibraryResume(
                book = book,
                onRead = { vm.open(book, true) },
                onDismiss = { dismissedResume = resumeId },
                modifier = Modifier.padding(horizontal = ShelfSpacing.Gutter, vertical = ShelfSpacing.Tight),
            )
        }
    }, body = body@{
        if (imagesSection) {
            SavedImagesSection(vm, Modifier.fillMaxSize().roundedScrollViewport())
            return@body
        }
        run {
            val categoriesByTitle = remember(memberships) { memberships.groupBy { it.mangaId }.mapValues { (_, rows) -> rows.map { it.categoryId }.toSet() } }
            val baseTitles = remember(librarySection, collection, manga, shelf, downloadedIds, mangaById) {
                if (librarySection) manga
                else collectionTitles(collection, manga, shelf, downloadedIds, mangaById)
            }
            // The remembered custom-library selection only narrows the Libraries tab.
            val appliedFilters = if (librarySection) filters else filters.copy(category = null)
            val titles = remember(baseTitles, query, shelfById, countById, downloadedIds, categoriesByTitle, appliedFilters, settings.libraryAlphabetical, shuffleOrder) {
                filterLibraryTitles(
                    baseTitles.filter { it.title.contains(query, true) },
                    shelfById,
                    countById,
                    downloadedIds,
                    categoriesByTitle,
                    appliedFilters,
                ).let {
                    if (shuffleOrder != null)
                        it.sortedBy { book -> shuffleOrder[book.id] ?: Int.MAX_VALUE }
                    else if (settings.libraryAlphabetical)
                        it.sortedBy { book -> book.title.lowercase() }
                    else it
                }
            }
            val unreadCounts = remember(countById) { countById.mapValues { it.value.unread } }
            val selectionReady = mangaSnapshot != null && shelfSnapshot != null && downloadsSnapshot != null &&
                (appliedFilters.category == null || membershipsSnapshot != null) &&
                (appliedFilters.read == LibraryReadFilter.ALL || countsSnapshot != null)
            val selectionScope = remember(route, appliedFilters, query, settings.language) {
                // Length-prefixed parts avoid collisions from arbitrary searches or library IDs.
                listOf(
                    route, appliedFilters.download.name, appliedFilters.read.name, appliedFilters.favoritesOnly.toString(),
                    appliedFilters.statuses.sorted().joinToString("\u001F"),
                    appliedFilters.sources.sorted().joinToString("\u001F"),
                    settings.language.takeIf { appliedFilters.read != LibraryReadFilter.ALL }.orEmpty(), query,
                ).joinToString("") { "${it.length}:$it" }
            }
            MangaGrid(
                vm,
                titles,
                onOpen = { title -> openLibraryTitle(title, settings.direct) },
                onRead = { title -> openLibraryTitle(title, true) },
                unreadCounts = unreadCounts,
                subtitle = { title -> shelfById[title.id]?.status.orEmpty() },
                gridState = libraryGrid,
                selectionScope = selectionScope,
                selectionReady = selectionReady,
                openActionLabel = if (settings.direct) "Read title" else "Open title details",
                emptyContent = {
                    val filtered = query.isNotEmpty() || !appliedFilters.isEmpty
                    if (!selectionReady) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        LibraryEmptyShelf(
                            if (filtered) "No matching titles"
                            else if (!librarySection && collection == LibraryCollection.DOWNLOADED) "No downloaded titles"
                            else "Your next story starts here",
                            if (filtered) "Try another library or clear your filters." else "Browse a source or download chapters to read offline.",
                            if (filtered) "Clear all filters" else "Explore sources",
                            if (filtered) ({ query = ""; filters = LibraryFilters(category = if (librarySection) null else filters.category) }) else discover,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                },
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
            IconButton(onDismiss, Modifier.size(ShelfSpacing.Target)) { Icon(KomoriIcons.Close, "Dismiss this suggestion") }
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

