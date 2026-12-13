@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.komori.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.BuildConfig
import app.komori.SourceVerificationActivity
import app.komori.data.*
import app.komori.domain.DownloadChoice
import app.komori.domain.DownloadPolicy
import coil.compose.AsyncImage
import org.json.JSONArray

@Composable
internal fun Authors(vm: ReaderViewModel) {
    val dao = vm.app.dao
    val creatorsSnapshot: List<Creator>? by remember(dao) { dao.observeCreators() }
        .collectAsStateWithLifecycle(initialValue = null)
    val creators = creatorsSnapshot.orEmpty()
    val permittedSources by vm.discoverySources.collectAsStateWithLifecycle()
    val shelf by vm.shelf.collectAsStateWithLifecycle()
    var encodedFilter by rememberSaveable { mutableStateOf(AuthorWorkFilter().encode()) }
    val workFilter = remember(encodedFilter) { AuthorWorkFilter.decode(encodedFilter) }
    var filterOpen by remember { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var manage by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val catalogCreators = remember(creators, workFilter.sources) {
        creators.filter { workFilter.includesSource(it.id) }
    }
    if (filterOpen) AuthorFiltersDialog(workFilter, creators.map { sourceKey(it.id) }.distinct(),
        {
            if (selectedId?.let(it::includesSource) == false) selectedId = null
            encodedFilter = it.encode()
            filterOpen = false
        }, { filterOpen = false })
    LaunchedEffect(creatorsSnapshot, selectedId) {
        if (creatorsSnapshot != null && selectedId != null && creators.none { it.id == selectedId }) selectedId = null
    }
    var sortName by rememberSaveable { mutableStateOf(AuthorSort.LATEST.name) }
    val sort = AuthorSort.valueOf(sortName)
    var sortMenu by remember { mutableStateOf(false) }
    val selected = remember(catalogCreators, selectedId) { catalogCreators.find { it.id == selectedId } }
    val visible = remember(creators, query) { creators.filter { it.name.contains(query, true) } }
    val visibleIds = remember(visible) { visible.map { it.id } }
    BackHandler(!manage && selectedId != null) { selectedId = null }
    BackHandler(manage) { manage = false; query = "" }
    // Registered after the Manage handler so Back ends selection before leaving Manage.
    val creatorSelection = rememberMultiSelection(
        visibleIds.takeIf { creatorsSnapshot != null && manage },
        scope = if (manage) "manage:$query" else "authors",
    )
    val selecting = creatorSelection.active
    val selectedCreators = creatorSelection.ids.toSet()
    val feedCreators = remember(selected, catalogCreators) { selected?.let { listOf(it) } ?: catalogCreators }
    val context = remember(feedCreators) { feedCreators.map { it.id } }
    val currentFeed by vm.authorFeed.collectAsStateWithLifecycle()
    val feed =
        if (currentFeed.context == context && currentFeed.sort == sort && currentFeed.filter == workFilter) currentFeed
        else AuthorFeed(loading = true)
    LaunchedEffect(creatorsSnapshot != null, feedCreators, sort, workFilter) {
        if (creatorsSnapshot != null) vm.showAuthorWorks(feedCreators, sort, workFilter)
    }
    val shelfById = remember(shelf) { shelf.associateBy { it.mangaId } }
    val works = remember(feed.items, workFilter, shelfById) { feed.items.filter { workFilter.matchesLibrary(shelfById[it.id]) } }
    Column(Modifier.fillMaxSize()) {
        AuthorsToolbar { stacked ->
            Column(if (stacked) Modifier.fillMaxWidth() else Modifier.weight(1f)) {
                Text(
                    if (manage) "Manage following" else "Authors",
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                )
                if (!manage) Row(horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                    Text(
                        "Following",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "· " + sort.label + if (workFilter.active) " · Filtered" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!manage && creators.isNotEmpty()) RoundControl(KomoriIcons.Tune, "Filter author works", { filterOpen = true }, Modifier.semantics {
                this.selected = workFilter.active
                stateDescription = if (workFilter.active) "Filters active" else "No filters"
            })
            if (!manage && creators.isNotEmpty()) RefreshControl("Refresh author works", feed.loading, vm::refreshAuthors)
            if (!manage && creators.isNotEmpty())
                Box {
                    RoundControl(KomoriIcons.Sort, "Sort author works", { sortMenu = true })
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        AuthorSort.entries.forEach { order ->
                            DropdownMenuItem(
                                text = { Text(order.label) },
                                modifier = Modifier.semantics { this.selected = sort == order },
                                onClick = {
                                    sortName = order.name
                                    sortMenu = false
                                },
                                trailingIcon = { if (sort == order) Text("✓") },
                            )
                        }
                        Text(
                            "Latest and popularity blend each creator’s source ranking. All orders update as more works load.",
                            Modifier.widthIn(max = 260.dp).padding(16.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            key(manage) {
                TextButton(
                    onClick = {
                        manage = !manage
                        creatorSelection.clear()
                        query = ""
                    }
                ) {
                    Text(if (manage) "Done" else "Manage")
                }
            }
        }
        if (creatorsSnapshot == null) {
            CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(ShelfSpacing.Medium))
        } else if (creators.isEmpty() && !manage) {
            EmptyState(
                KomoriIcons.PersonOutline,
                "Follow your favorite creators",
                "Follow an author or artist from a title. Explore their works here, including titles outside your Library.",
                "Browse titles",
                onAction = { vm.currentTab.value = 1 },
            )
        } else if (manage) {
            SelectionBar(
                creatorSelection,
                visibleIds,
                listOf(BatchAction("Unfollow selected", true) { vm.batchCreators(it) }),
            )
            OutlinedTextField(
                query,
                { query = it; creatorSelection.clear() },
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                placeholder = { Text("Find a creator") },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                colors = ShelfSearchColors(),
            )
            LazyColumn(Modifier.roundedScrollViewport()) {
                items(visible, key = { it.id }) { creator ->
                    AuthorManagementRow(creator, selecting, creator.id in selectedCreators,
                        toggle = { creatorSelection.toggle(creator.id) },
                        open = {
                            encodedFilter = workFilter.forCreator(creator.id).encode()
                            selectedId = creator.id
                            manage = false
                            query = ""
                        },
                        unfollow = { vm.follow(creator) })
                }
            }
        } else {
            if (workFilter.active) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Filters active", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { encodedFilter = AuthorWorkFilter().encode() }) { Text("Reset filters") }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item { ShelfPillTab(selected == null, { selectedId = null }) { Text("All") } }
                items(catalogCreators, key = { it.id }) { creator ->
                    ShelfPillTab(selected?.id == creator.id, { selectedId = creator.id }, Modifier.widthIn(max = 210.dp)) {
                        Icon(KomoriIcons.PersonOutline, null, Modifier.size(14.dp))
                        Text(creator.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (works.isNotEmpty()) ShelfSection("Works & manga")
            key(context, sort, workFilter) {
                val grid = rememberLazyGridState()
                val nearEnd by remember {
                    derivedStateOf {
                        val info = grid.layoutInfo
                        info.totalItemsCount > 0 &&
                            (info.visibleItemsInfo.lastOrNull()?.index ?: -1) >=
                                info.totalItemsCount - 5
                    }
                }
                LaunchedEffect(nearEnd, feed) {
                    if (
                        nearEnd && feed.items.isNotEmpty() && !feed.loading && feed.errors.isEmpty()
                    )
                        vm.loadAuthorWorks()
                }
                MangaGrid(
                    vm,
                    works,
                    { vm.open(it) },
                    { vm.open(it, true) },
                    gridState = grid,
                    selectionScope = remember(context, workFilter) {
                        (context + workFilter.encode()).joinToString("") { "${it.length}:$it" }
                    },
                    selectionReady = !feed.loading,
                    footer = {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (feed.loading) CircularProgressIndicator(Modifier.padding(16.dp))
                            if (feed.incompleteMetadata > 0) {
                                Text("Partial results: ${feed.incompleteMetadata} titles need metadata. Later pages are still available.",
                                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = vm::retryAuthorMetadata, enabled = !feed.loading) { Text("Retry incomplete metadata") }
                            }
                            if (feed.errors.isNotEmpty()) {
                                Text(
                                    feed.errors.joinToString("\n"),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (!feed.loading && feed.hasMore)
                                TextButton(onClick = vm::loadAuthorWorks) {
                                    Text(
                                        if (feed.errors.isEmpty()) "Load more works"
                                        else "Retry / load more"
                                    )
                                }
                            if (!feed.loading && !feed.hasMore && works.isEmpty())
                                if (permittedSources != null && feedCreators.isNotEmpty() && feedCreators.none {
                                    sourceKey(it.id) in permittedSources.orEmpty()
                                }) TextButton(onClick = vm::openDiscoverySettings) { Text("Open Settings") }
                                else Text(if (feed.incompleteMetadata > 0) "No verified matches yet. Retry incomplete metadata." else if (workFilter.active) "No works match these filters." else "No works found.")
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun AuthorsToolbar(content: @Composable FlowRowScope.(stacked: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Gutter, vertical = ShelfSpacing.Tight)) {
        val stacked = maxWidth < 304.dp || LocalDensity.current.fontScale > 1.3f
        FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
            content(stacked)
        }
    }
}

