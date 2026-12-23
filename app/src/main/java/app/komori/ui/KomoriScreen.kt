@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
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
fun KomoriScreen(vm: ReaderViewModel) {
    val exportComic = rememberComicExporter(vm)
    val settings by vm.settings.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val activeSource by vm.activeSource.collectAsStateWithLifecycle()
    val reader by vm.reader.collectAsStateWithLifecycle()
    val readerSession by vm.readerSession.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val bulkStatus by vm.bulkStatus.collectAsStateWithLifecycle()
    val tab by vm.currentTab.collectAsStateWithLifecycle()
    val navigationEntry by vm.navigationEntry.collectAsStateWithLifecycle()
    val canNavigateBack by vm.canNavigateBack.collectAsStateWithLifecycle()
    val dark = when (settings.theme) {
        "system" -> androidx.compose.foundation.isSystemInDarkTheme()
        "light" -> false
        "dark" -> true
        else -> settings.dark
    }
    val screenState = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    val view = LocalView.current
    LaunchedEffect(reader, dark) {
        (view.context as? Activity)?.window?.let { window ->
            view.post {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = reader == null && !dark
                    isAppearanceLightNavigationBars = reader == null && !dark
                }
            }
        }
    }
    LaunchedEffect(notice) {
        notice?.let {
            snackbar.showSnackbar(it)
            vm.notice.value = null
        }
    }
    MaterialTheme(
        colorScheme = if (dark) Night else Day,
        typography = ReaderTypography,
        shapes = ReaderShapes,
    ) {
        UpdateDialog()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            ReaderWindowEffects(reader != null, settings)
            ReaderVolumeKeys(vm, reader != null && settings.volumeKeys)
            if (reader != null)
                key(readerSession) {
                    MaterialTheme(colorScheme = Night) {
                        Surface(color = Color.Black, contentColor = Night.onSurface) {
                            Box {
                                ReaderScreen(vm, reader!!)
                                SnackbarHost(
                                    snackbar,
                                    Modifier.align(Alignment.BottomCenter)
                                        .navigationBarsPadding()
                                        .padding(12.dp),
                                )
                            }
                        }
                    }
                }
            else {
                BackHandler(selected != null || tab != 0) {
                    if (selected != null || (tab == 1 && canNavigateBack)) vm.back() else vm.currentTab.value = 0
                }
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbar) },
                    containerColor = MaterialTheme.colorScheme.background,
                    topBar = {
                        if (selected != null || tab == 4 || tab == NavigationState.COMPRESS_TAB)
                            AppHeading(
                                when {
                                    selected != null -> "Title details"
                                    tab == NavigationState.COMPRESS_TAB -> "Compress"
                                    else -> "Settings"
                                },
                                "",
                                if (selected != null) vm::back else null,
                                refresh = if (selected != null) ({ RefreshControl("Refresh title details", loading, vm::refreshDetails) }) else null,
                            )
                    },
                    bottomBar = {
                        if (selected == null) ShelfNavigation(tab) { vm.currentTab.value = it }
                    },
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        if (settings.preferencesUnavailable) Text(
                            "Settings couldn’t be read. Saved files weren’t changed. Restart Komori to retry.",
                            Modifier.padding(ShelfSpacing.Medium),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        UpdateBanner()
                        bulkStatus?.let { status ->
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    status,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                TextButton(onClick = vm::stopAddingDownloads) {
                                    Text("Stop")
                                }
                            }
                        }
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        error?.takeIf { selected != null || tab != 1 }?.let { message ->
                            Surface(color = MaterialTheme.colorScheme.errorContainer) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Gutter)) {
                                    Text(
                                        message,
                                        modifier = Modifier.padding(top = ShelfSpacing.Small)
                                            .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Row {
                                        VerifySourceButton(vm, selected?.id?.let(::sourceKey) ?: activeSource)
                                        TextButton(onClick = { vm.error.value = null }) { Text("Dismiss") }
                                    }
                                }
                            }
                        }
                        screenState.SaveableStateProvider("$navigationEntry-$tab") {
                            if (selected != null)
                                Details(
                                    vm,
                                    selected!!,
                                    browseTag = { tag ->
                                        vm.browseTag(selected!!, tag)
                                        vm.currentTab.value = 1
                                    },
                                ) { creator ->
                                    vm.browseCreator(creator)
                                }
                            else
                                when (tab) {
                                    0 -> Library(vm, { vm.currentTab.value = 1 })
                                    1 -> Discover(vm)
                                    2 -> Authors(vm)
                                    3 -> Downloads(vm, exportComic)
                                    4 -> SettingsScreen(vm, settings)
                                    NavigationState.COMPRESS_TAB -> CompressScreen(vm)
                                }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun coverRequest(manga: Manga): coil.request.ImageRequest {
    val context = LocalContext.current
    return remember(context, manga.id, manga.cover) {
        coverImageRequest(context, manga)
    }
}

@Composable
internal fun EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    action: String? = null,
    recovery: @Composable (() -> Unit)? = null,
    onAction: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = ShelfSpacing.Gutter, vertical = ShelfSpacing.Section),
        verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
    ) {
        Icon(icon, null, Modifier.size(ShelfSpacing.DenseIcon), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (action != null) ActionButton(onClick = onAction) { Text(action) }
        recovery?.invoke()
    }
}

@Composable
internal fun MangaCover(
    manga: Manga,
    description: String?,
    modifier: Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    showSource: Boolean = false,
    onCoverLoaded: ((android.graphics.drawable.Drawable?) -> Unit)? = null,
) {
    val baseRequest = coverRequest(manga)
    val wantsBackdrop = onCoverLoaded != null
    val request = remember(baseRequest, wantsBackdrop) {
        if (wantsBackdrop) baseRequest.newBuilder().allowHardware(false).build() else baseRequest
    }
    var coverState by remember(manga.id, manga.cover, request.data) {
        mutableIntStateOf(if (request.data.toString().isEmpty()) 2 else 0)
    }
    val languages = remember(manga.tagsJson) { manga.coverLanguages() }
    Box(modifier.clipToBounds()) {
        AsyncImage(request, description, Modifier.matchParentSize(), contentScale = contentScale,
            onLoading = { coverState = 0; onCoverLoaded?.invoke(null) },
            onSuccess = { coverState = 1; onCoverLoaded?.invoke(it.result.drawable) },
            onError = { coverState = 2; onCoverLoaded?.invoke(null) })
        if (coverState != 1) {
            Icon(
                KomoriIcons.Image,
                if (coverState == 2) "No cover available" else null,
                Modifier.align(Alignment.Center).size(ShelfSpacing.Icon),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showSource) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)
            .semantics { contentDescription = "Source: ${sourceName(manga.id)}" }) {
            if (sourceKey(manga.id) in sourceNames) SourceIcon(sourceKey(manga.id), 22.dp)
            else Text(if (sourceKey(manga.id) == "local") "Local" else "?",
                Modifier.clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = .95f))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
        if (languages.isNotEmpty()) {
            Text(
                languages.joinToString(" / ") { it.code },
                Modifier.align(Alignment.TopStart).padding(6.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.95f))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
                    .semantics { contentDescription = "Language: ${languages.joinToString { it.name }}" },
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun VerifySourceButton(vm: ReaderViewModel, source: String) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.getStringExtra("source")?.let(vm::retrySource)
            }
        }
    if (source in sourceOrigins && app.komori.data.SourceConsentPolicy.canUseSourceTools(source, settings))
        TextButton(
            onClick = {
                launcher.launch(
                    Intent(context, SourceVerificationActivity::class.java)
                        .putExtra("source", source)
                )
            }
        ) {
            Text("Verify source")
        }
}

@Composable
internal fun Discover(vm: ReaderViewModel) {
    val incompleteMetadata by vm.incompleteBrowseMetadata.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val activeSource by vm.activeSource.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val shelf by vm.shelf.collectAsStateWithLifecycle()
    val filter by vm.browseFilter.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val activeCreator by vm.activeCreator.collectAsStateWithLifecycle()
    val browseError by vm.error.collectAsStateWithLifecycle()
    val grid = rememberLazyGridState()
    val nearEnd by remember {
        derivedStateOf {
            val info = grid.layoutInfo
            info.totalItemsCount > 0 &&
                (info.visibleItemsInfo.lastOrNull()?.index ?: -1) >= info.totalItemsCount - 5
        }
    }
    LaunchedEffect(nearEnd, results.size, loading, browseError, activeSource, filter) {
        if (nearEnd && !loading && browseError == null && results.isNotEmpty())
            vm.search(more = true)
    }

    var showFilters by remember { mutableStateOf(false) }
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    var query by rememberSaveable(activeSource, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(searchQuery, TextRange(searchQuery.length)))
    }
    var submittedQuery by rememberSaveable(activeSource) { mutableStateOf(searchQuery) }
    LaunchedEffect(searchQuery) {
        if (query.text != searchQuery) query = TextFieldValue(searchQuery, TextRange(searchQuery.length))
        submittedQuery = searchQuery
    }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    var draftSearchType by rememberSaveable(activeSource) { mutableStateOf(filter.searchType) }
    var sourceMenu by remember { mutableStateOf(false) }
    var searchToSave by remember { mutableStateOf<NavigationState?>(null) }
    var showSavedSearches by remember { mutableStateOf(false) }
    searchToSave?.let { SaveSearchDialog(vm, it) { searchToSave = null } }
    if (showSavedSearches) SavedSearchDialog(vm) { showSavedSearches = false }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val permittedSources by vm.discoverySources.collectAsStateWithLifecycle()
    val sources = permittedSources.orEmpty()
    val navigationRestored by vm.navigationRestored.collectAsStateWithLifecycle()
    LaunchedEffect(permittedSources, activeSource, activeCreator, navigationRestored) {
        if (navigationRestored && permittedSources != null) vm.ensureDiscoverSource(sources)
    }
    val sourceTabs = rememberLazyListState()
    val discoverLabels = remember(results, library, shelf) {
        val saved = shelf.asSequence().filter { it.saved }.map { it.mangaId }.toHashSet()
        val byName = library.asSequence().filter { it.id in saved }
            .groupBy { normalizedTitle(it.title) }
        results.associate { title ->
            val name = normalizedTitle(title.title)
            title.id to when {
                title.id in saved -> "In your library"
                name.isNotEmpty() && byName[name]?.any { it.id != title.id } == true -> "Possible duplicate in library"
                else -> ""
            }
        }
    }
    val searchColors = MaterialTheme.colorScheme
    val swipeThreshold = with(LocalDensity.current) { 72.dp.toPx() }
    val reverseSwipe = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    LaunchedEffect(activeSource, sources) {
        val index = sources.indexOf(activeSource)
        if (index >= 0 && sourceTabs.layoutInfo.visibleItemsInfo.none {
            it.index == index && it.offset >= sourceTabs.layoutInfo.viewportStartOffset &&
                it.offset + it.size <= sourceTabs.layoutInfo.viewportEndOffset
        }) sourceTabs.scrollToItem(index)
    }
    fun closeSearch() {
        searchExpanded = false
        focusManager.clearFocus(force = true)
        keyboard?.hide()
    }
    fun submitSearch() {
        submittedQuery = query.text
        vm.submitSearch(query.text, draftSearchType)
        closeSearch()
    }
    BackHandler(searchExpanded) { closeSearch() }
    LaunchedEffect(searchExpanded) { if (searchExpanded) focusRequester.requestFocus() }
    LaunchedEffect(activeSource) { closeSearch(); showFilters = false }
    if (showFilters && activeSource !in indonesianSources) key(activeSource) {
        SourceFilters(vm, activeSource, filter, tags.forSource(activeSource)) { showFilters = false }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = ShelfSpacing.Gutter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (searchExpanded) {
                IconButton(onClick = { closeSearch() }) {
                    Icon(KomoriIcons.ArrowBack, "Close search")
                }
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.weight(1f).focusRequester(focusRequester),
                    label = { Text("Search titles") },
                    placeholder = { Text("Search by ${filter.searchType.lowercase()}") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    colors = ShelfSearchColors(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                )
                IconButton(onClick = { submitSearch() }) {
                    Icon(KomoriIcons.Search, "Search source")
                }
            } else {
                Column(Modifier.weight(1f).padding(vertical = ShelfSpacing.Tight)) {
                    Text(
                        "Discover",
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        submittedQuery.ifBlank {
                            filter.sort.ifEmpty {
                                vm.app.source.sorts(activeSource).firstOrNull().orEmpty()
                            }
                        } +
                            (if (filter.tags.isNotEmpty()) " · ${filter.tags.size} tags" else "") +
                            listOfNotNull(
                                    sourceBrowseLanguages(activeSource)
                                        .firstOrNull { it.id == filter.language }
                                        ?.name,
                                    sourceBrowseCategories(activeSource)
                                        .firstOrNull { it.id == filter.category }
                                        ?.name,
                                )
                                .joinToString(separator = " · ", prefix = " · ")
                                .takeIf {
                                    filter.language.isNotEmpty() || filter.category.isNotEmpty()
                                }
                                .orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    Modifier.size(ShelfSpacing.Target)
                        .clickable(role = Role.Button) {
                            query = query.copy(selection = TextRange(query.text.length), composition = null)
                            draftSearchType = filter.searchType
                            searchExpanded = true
                        }
                        .semantics { contentDescription = "Open search" },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(shape = MaterialTheme.shapes.small, color = searchColors.surfaceContainer,
                        border = BorderStroke(1.dp, searchColors.outlineVariant)) {
                        Row(
                            Modifier.size(32.dp),
                            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(KomoriIcons.Search, null, Modifier.size(16.dp), tint = searchColors.primary)
                        }
                    }
                }
                RefreshControl("Refresh discover", loading, vm::refreshDiscover, activeSource.isNotEmpty())
                if (activeSource !in indonesianSources) RoundControl(
                    KomoriIcons.FilterList,
                    "Filters and sorting",
                    {
                        showFilters = true
                        vm.loadTags()
                    },
                )
                Box {
                    RoundControl(KomoriIcons.More, "Source options", { sourceMenu = true })
                    DropdownMenu(sourceMenu, { sourceMenu = false }) {
                        VerifySourceButton(vm, activeSource)
                        DropdownMenuItem(text = { Text("Save this search") }, onClick = {
                            sourceMenu = false
                            searchToSave = vm.currentSearchSnapshot()
                        })
                        DropdownMenuItem(text = { Text("Saved searches") }, onClick = { sourceMenu = false; showSavedSearches = true })
                        DropdownMenuItem(
                            text = { Text("Reset search") },
                            onClick = {
                                query = TextFieldValue()
                                submittedQuery = ""
                                vm.submitSearch("")
                                sourceMenu = false
                            },
                        )
                    }
                }
            }
        }
        LazyRow(
            state = sourceTabs,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = ShelfSpacing.Gutter),
            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
        ) {
            items(sources, key = { it }) { key ->
                ShelfPillTab(activeSource == key, { vm.chooseSource(key) }) {
                    SourceIcon(key, 18.dp)
                    Text(sourceNames.getValue(key))
                }
            }
        }
        if (results.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(horizontal = ShelfSpacing.Medium))
            if (submittedQuery.isBlank()) Spacer(Modifier.height(ShelfSpacing.Small))
            else ShelfSection("Search results")
        }
        if (searchExpanded && activeSource in listOf("zap", "nhentai", "imhentai")) {
            Row(
                Modifier.padding(horizontal = 20.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                sourceSearchTypes(activeSource).forEach { type ->
                    FilterChip(
                        draftSearchType == type,
                        { draftSearchType = type },
                        label = { Text(type) },
                    )
                }
            }
        }
        if (activeCreator != null || filter.facetPath.isNotEmpty()) {
            Row(
                Modifier.padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    activeCreator?.name
                        ?: android.net.Uri.decode(filter.facetPath.trim('/').substringAfter('/')),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                )
                TextButton(onClick = vm::clearFacet) { Text("Clear") }
            }
        }
        if (incompleteMetadata.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Partial results · metadata unavailable for ${incompleteMetadata.size} ${if (incompleteMetadata.size == 1) "title" else "titles"}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
                TextButton(onClick = vm::retryBrowseMetadata, enabled = !loading) { Text("Retry metadata") }
            }
        }
        if (results.isNotEmpty() && browseError != null) {
            Surface(color = MaterialTheme.colorScheme.errorContainer) {
                Column(Modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Gutter)) {
                    Text(browseError.orEmpty(),
                        Modifier.padding(top = ShelfSpacing.Small).semantics {
                            liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
                        },
                        style = MaterialTheme.typography.bodySmall)
                    Row {
                        VerifySourceButton(vm, activeSource)
                        TextButton(onClick = { vm.error.value = null }) { Text("Dismiss") }
                    }
                }
            }
        }
        var sourceDrag by remember { mutableFloatStateOf(0f) }
        Box(Modifier.weight(1f).fillMaxWidth().draggable(
            orientation = Orientation.Horizontal,
            enabled = sources.size > 1 && results.isNotEmpty(),
            state = rememberDraggableState { sourceDrag += it },
            reverseDirection = reverseSwipe,
            onDragStarted = { sourceDrag = 0f },
            onDragStopped = {
                val index = sources.indexOf(activeSource)
                val next = when {
                    sourceDrag < -swipeThreshold -> index + 1
                    sourceDrag > swipeThreshold -> index - 1
                    else -> index
                }
                if (index >= 0 && next != index && next in sources.indices) vm.chooseSource(sources[next])
                sourceDrag = 0f
            },
        )) {
            if (results.isEmpty() && loading) {
                OutlinePanel(Modifier.padding(18.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Loading titles…", style = MaterialTheme.typography.titleSmall)
                    }
                    Text(
                        sourceNames[activeSource].orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (results.isEmpty())
                EmptyState(
                    KomoriIcons.Search,
                    if (activeSource.isEmpty()) "No sources enabled"
                    else if (browseError != null) "Couldn’t load ${sourceNames[activeSource] ?: "this source"}"
                    else "No titles to show",
                    browseError ?: if (vm.canLoadMore) "No matches on this page. You can keep searching."
                    else if (activeSource.isEmpty()) "Choose a source in Settings to browse titles."
                    else "Try another search or adjust the filters.",
                    if (activeSource.isEmpty()) "Open settings" else if (browseError != null) "Retry"
                    else if (vm.canLoadMore) "Continue searching"
                    else if (activeSource in indonesianSources) "Search titles" else "Open filters",
                    onAction = {
                        if (activeSource.isEmpty()) vm.currentTab.value = 4
                        else if (browseError != null || vm.canLoadMore) vm.search(more = vm.canLoadMore && browseError == null)
                        else if (activeSource in indonesianSources) searchExpanded = true
                        else { showFilters = true; vm.loadTags() }
                    },
                    recovery = if (browseError != null && activeSource in sourceOrigins) {
                        { VerifySourceButton(vm, activeSource) }
                    } else null,
                )
            else
                MangaGrid(
                    vm,
                    results,
                    gridState = grid,
                    selectionScope = "$activeSource|$submittedQuery|$filter|${activeCreator?.id.orEmpty()}",
                    selectionReady = !loading || results.isNotEmpty(),
                    onOpen = { vm.open(it) },
                    onRead = { vm.open(it, true) },
                    subtitle = { title -> discoverLabels[title.id].orEmpty() },
                    footer = {
                        if (vm.canLoadMore && results.isNotEmpty())
                            TextButton(
                                enabled = !loading,
                                onClick = { vm.search(more = true) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    if (loading) "Loading more titles…"
                                    else if (browseError != null) "Retry loading titles"
                                    else "Load more titles"
                                )
                            }
                    },
                )
        }
    }
}

@Composable
internal fun MangaGrid(
    vm: ReaderViewModel,
    manga: List<Manga>,
    onOpen: (Manga) -> Unit,
    onRead: (Manga) -> Unit,
    subtitle: (Manga) -> String = { "" },
    footer: @Composable () -> Unit = {},
    unreadCounts: Map<String, Int> = emptyMap(),
    gridState: LazyGridState = rememberLazyGridState(),
    selectionScope: String = "",
    selectionReady: Boolean = true,
    openActionLabel: String = "Open title details",
    emptyContent: (@Composable () -> Unit)? = null,
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    var categorySelection by remember { mutableStateOf<List<String>?>(null) }
    val available = remember(manga) { manga.map { it.id } }
    val selection = rememberMultiSelection(available.takeIf { selectionReady }, scope = selectionScope)
    val selectedIds = remember(selection.ids) { selection.ids.toHashSet() }
    fun selectedTitles(ids: List<String>): List<Manga> {
        val wanted = ids.toHashSet()
        return manga.filter { it.id in wanted }
    }
    val actions =
        listOf("Save", "Like", "Unlike", "Remove from Library", "Mark completed", "Mark all read", "Mark unread").map { label ->
            BatchAction(label, label == "Remove from Library") { ids ->
                vm.batchTitles(selectedTitles(ids), label)
            }
        } +
            listOf(
                BatchAction("Set libraries") { categorySelection = it },
                BatchAction("Download all chapters") { ids ->
                    vm.downloadTitles(selectedTitles(ids), false)
                },
                BatchAction("Download unread") { ids ->
                    vm.downloadTitles(selectedTitles(ids), true)
                },
                BatchAction("Delete downloads", true) { ids ->
                    vm.batchDownloads(
                        vm.downloads.value.filter { it.mangaId in ids }.map { it.releaseId },
                        "Delete downloads",
                    )
                },
            )
    categorySelection?.let { ids -> CategoryAssignmentDialog(vm, ids, manga.filter { it.id in ids }) { categorySelection = null } }
    val tightGrid = settings.compact && LocalDensity.current.fontScale <= 1.3f
    val gridEdge = if (tightGrid) ShelfSpacing.Medium else ShelfSpacing.Gutter
    Column(Modifier.fillMaxSize()) {
        SelectionBar(selection, available, actions)
        if (manga.isEmpty() && emptyContent != null) {
            Box(Modifier.weight(1f)) { emptyContent() }
            return@Column
        }
        LazyVerticalGrid(
            GridCells.Adaptive(if (tightGrid) ShelfSpacing.CompactCoverMin else ShelfSpacing.CoverMin),
            state = gridState,
            modifier = Modifier.weight(1f).padding(horizontal = gridEdge).roundedScrollViewport(),
            contentPadding = PaddingValues(bottom = ShelfSpacing.Medium),
            horizontalArrangement = Arrangement.spacedBy(if (tightGrid) ShelfSpacing.Small else ShelfSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
        ) {
            items(manga, key = { it.id }, contentType = { "manga" }) { title ->
                val detail = subtitle(title)
                val selected = title.id in selectedIds
                val unread = unreadCounts[title.id] ?: 0
                Column(if (selection.active) Modifier
                    .semantics { this.selected = selected }
                    .combinedClickable(onClickLabel = "Toggle selection", onClick = { selection.toggle(title.id) })
                else Modifier) {
                    Box {
                        MangaCover(
                            title,
                            title.title,
                            Modifier.fillMaxWidth()
                                .aspectRatio(0.7f)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.extraSmall) else Modifier)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .then(if (selection.active) Modifier else Modifier.combinedClickable(
                                    onClickLabel = openActionLabel,
                                    onLongClickLabel = "Select title",
                                    onLongClick = { selection.toggle(title.id) },
                                    onClick = { onOpen(title) },
                                )),
                            contentScale = ContentScale.Crop,
                            showSource = !selection.active,
                        )
                        if (selection.active)
                            Checkbox(selected, onCheckedChange = null, Modifier.align(Alignment.TopEnd))
                        else
                            IconButton(
                                onClick = { onRead(title) },
                                modifier =
                                    Modifier.align(Alignment.BottomEnd).size(ShelfSpacing.Target),
                            ) {
                                Surface(shape = androidx.compose.foundation.shape.CircleShape,
                                    color = Color(0xE60B1A12),
                                    contentColor = Color(0xFFF0F9F2)) {
                                    Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                                        Icon(KomoriIcons.PlayArrow, "Read ${title.title}", Modifier.size(16.dp))
                                    }
                                }
                            }
                    }
                    Column(
                        Modifier.fillMaxWidth().then(if (selection.active) Modifier else Modifier.combinedClickable(
                            onClickLabel = openActionLabel,
                            onLongClickLabel = "Select title",
                            onLongClick = { selection.toggle(title.id) },
                            onClick = { onOpen(title) },
                        )).padding(top = ShelfSpacing.Tight, bottom = 2.dp),
                    ) {
                        Text(
                            title.title,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = if (tightGrid) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall,
                        )
                        if (unread > 0) Text(
                            "$unread unread",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (detail.isNotEmpty()) Text(
                            detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { footer() }
        }
    }
}

@ShelfPreview
@Composable
private fun DiscoveryFailurePreview() = ShelfPreviewTheme {
    EmptyState(
        KomoriIcons.Search,
        "Couldn’t load MangaDex",
        "The source did not respond. Check your connection, then try again.",
        "Retry",
    )
}

internal fun languageName(code: String): String =
    if (code == "*") "All languages"
    else if (code == "es-la") "Spanish (Latin America)"
    else if (code == "zh-hk") "Chinese (Traditional)"
    else
        java.util.Locale.forLanguageTag(code).getDisplayName(java.util.Locale.ENGLISH).ifBlank {
            code
        }

@Composable
internal fun LanguagePicker(
    current: String,
    sourceLanguages: List<String>,
    dismiss: () -> Unit,
    titleOnly: Boolean = false,
    choose: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Chapter language") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                item {
                    Text(
                        if (titleOnly) "Applies to this title. Source language hints can include removed translations." else "Applies across the app. MangaDex language metadata can include translations that are no longer available.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                items(
                    (listOf("*", current, "en", "id", "ja") +
                            sourceLanguages +
                            listOf(
                                "es",
                                "es-la",
                                "pt-br",
                                "fr",
                                "ko",
                                "zh",
                                "zh-hk",
                                "ru",
                                "vi",
                                "th",
                                "de",
                                "it",
                                "ar",
                                "tr",
                                "pl",
                            ))
                        .distinct()
                ) { code ->
                    TextButton(onClick = { choose(code) }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (code == current) "✓ " else "") + languageName(code))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}

@Composable
internal fun BrowseChoice(
    title: String,
    allLabel: String,
    choices: List<SourceTag>,
    selected: String,
    choose: (String) -> Unit,
) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected.isEmpty(), { choose("") }, label = { Text(allLabel) })
        choices.forEach { option ->
            FilterChip(selected == option.id, { choose(option.id) }, label = { Text(option.name) })
        }
    }
}

@Composable
internal fun SourceFilters(
    vm: ReaderViewModel,
    source: String,
    filter: BrowseFilter,
    tags: List<SourceTag>,
    close: () -> Unit,
) {
    val creator by vm.activeCreator.collectAsStateWithLifecycle()
    val tagsLoading by vm.tagsLoading.collectAsStateWithLifecycle()
    val tagsError by vm.tagsError.collectAsStateWithLifecycle()
    val facetBrowse = source in gallerySources &&
        (creator != null || filter.facetPath.isNotEmpty() || filter.searchType != "Title")
    val localMetadata = source in setOf("zap", "imhentai") && facetBrowse
    val currentQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val pageSearch = source in setOf("demonic", "manhwa18cc") && currentQuery.isNotBlank()
    val sorts = if (pageSearch) listOf("Source order", "Title (this page)") else vm.app.source.sorts(source, facetBrowse)
    var sort by remember { mutableStateOf(filter.sort.takeIf { it in sorts } ?: sorts.firstOrNull().orEmpty()) }
    var language by remember { mutableStateOf(filter.language) }
    var category by remember { mutableStateOf(filter.category) }
    var draftTags by remember(source, filter.tags) { mutableStateOf(filter.tags) }
    val chosen = remember(source, draftTags, tags) { selectedBrowseTagIds(source, draftTags, tags) }
    var tagQuery by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(filter.status) }
    var ratings by remember { mutableStateOf(filter.ratings) }
    val initialFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = close,
        title = {
            LaunchedEffect(Unit) { initialFocus.requestFocus() }
            Text("Browse filters", Modifier.focusRequester(initialFocus).focusable())
        },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sort", style = MaterialTheme.typography.titleSmall)
                if (pageSearch) Text("This site's text search has no catalog ranking. Alphabetical sorting applies to the current result page.", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    sorts.forEach { value ->
                        FilterChip(sort == value, { sort = value }, label = { Text(value) })
                    }
                }
                if (source !in gallerySources) {
                    BrowseChoice("Chapter language", "All available languages", sourceBrowseLanguages(source), language) { language = it }
                    if (sourceBrowseCategories(source).isNotEmpty())
                        BrowseChoice(if (source == "mangadex") "Original language / origin" else "Category", "All categories", sourceBrowseCategories(source), category) { category = it }
                    if (source == "mangadex" || source in manhwaSources || source in atsumaruSources || source in setOf("weeb", "hive"))
                        BrowseChoice("Publication status", "All statuses", listOf("ongoing", "completed", "hiatus", "cancelled").filter { source == "mangadex" || source in atsumaruSources || source == "weeb" || source == "hive" || it != "cancelled" }.map { SourceTag(it, it.replaceFirstChar(Char::uppercase)) }, status) { status = it }
                    if (source == "mangadex") {
                        Text("Content rating", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("safe", "suggestive", "erotica", "pornographic").forEach { value ->
                                FilterChip(value in ratings, { if (value in ratings && ratings.size > 1) ratings = ratings - value else ratings = ratings + value }, { Text(value.replaceFirstChar(Char::uppercase)) })
                            }
                        }
                    }
                    if (source == "manhwa18cc") Text("Genre, category and status refine the current result page during text search. More pages continue loading; this is not a whole-catalog sort.", style = MaterialTheme.typography.bodySmall)
                }
                if (source in gallerySources) {
                    if (localMetadata) Text(
                        "Language and category refine the current metadata result page using gallery details. More pages continue loading.",
                        style = MaterialTheme.typography.bodySmall)
                    run {
                        BrowseChoice("Language", "All languages", sourceBrowseLanguages(source), language) { language = it }
                        BrowseChoice("Category", "All categories", sourceBrowseCategories(source), category) { category = it }
                    }
                    Text("Use Parody search for an exact source name, or tap Parodies on title details.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (source == "demonic") Text(
                    "Genres also refine the current title-search results using title metadata.",
                    style = MaterialTheme.typography.bodySmall)
                if (source !in setOf("zap", "imhentai")) {
                    if (source !in SourceConsentPolicy.adultSources && chosen.isNotEmpty()) {
                        Text("${chosen.size} ${if (chosen.size == 1) "genre" else "genres"} selected", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            chosen.forEach { id ->
                                val name = tags.find { it.id == id }?.name ?: id
                                InputChip(selected = true, onClick = { draftTags = chosen - id }, label = { Text(name) },
                                    trailingIcon = { Icon(KomoriIcons.Close, "Remove $name", Modifier.size(16.dp)) })
                            }
                        }
                        TextButton(onClick = { draftTags = emptySet() }) { Text("Clear genres") }
                    }
                    OutlinedTextField(tagQuery, { tagQuery = it }, label = { Text("Find a genre or tag") }, singleLine = true)
                    LazyColumn(Modifier.heightIn(max = 220.dp)) {
                        items(tags.filter { it.name.contains(tagQuery, true) }, key = { it.id }) { tag ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                                draftTags = if (tag.id in chosen) chosen - tag.id else chosen + tag.id
                            }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(tag.id in chosen, null)
                                Text(tag.name)
                            }
                        }
                        if (tags.isEmpty()) item { Text(if (tagsLoading) "Loading genres and tags…" else "No genres or tags available.") }
                    }
                    if (tagsLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (tagsError != null) Text(tagsError!!, style = MaterialTheme.typography.bodySmall)
                    if (!tagsLoading && (tagsError != null || tags.isEmpty())) {
                        TextButton(onClick = vm::loadTags) { Text("Retry genres and tags") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.applyFilter(filter.copy(sort = sort,
                    tags = if (source in setOf("zap", "imhentai")) emptySet() else chosen,
                    language = language,
                    category = category,
                    status = status, ratings = ratings))
                close()
            }) { Text("Apply") }
        },
        dismissButton = {
            TextButton(onClick = { vm.applyFilter(BrowseFilter()); close() }) { Text("Reset") }
        },
    )
}

@Composable
internal fun BulkDownloadDialog(vm: ReaderViewModel, close: () -> Unit) {
    var choice by remember { mutableStateOf(DownloadChoice.NEXT_5) }
    var first by rememberSaveable { mutableStateOf("1") }
    var last by rememberSaveable { mutableStateOf("10") }
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val shelf by vm.shelf.collectAsStateWithLifecycle()
    val candidates =
        remember(choice, first, last, downloads, progress, chapters, preferences, settings, shelf) {
            vm.downloadCandidates(choice, first.toIntOrNull() ?: 0, last.toIntOrNull() ?: 0)
        }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Download chapters") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Uses your language and Smart Chapter preferences. Completed and active downloads are skipped.",
                    style = MaterialTheme.typography.bodySmall,
                )
                DownloadChoice.entries.forEach { value ->
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = choice == value,
                                role = Role.RadioButton,
                                onClick = { choice = value },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(choice == value, null)
                        Text(value.label)
                    }
                }
                if (choice == DownloadChoice.RANGE) {
                    val readable = vm.selectedChapters().filter { it.readable }
                    Text("Choose list positions in reading order, including extras (1–${readable.size}).", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(first, { first = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f), label = { Text("From position") },
                            keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), singleLine = true)
                        OutlinedTextField(last, { last = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f), label = { Text("To position") },
                            keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), singleLine = true)
                    }
                    val from = first.toIntOrNull()?.let { readable.getOrNull(it - 1) }
                    val to = last.toIntOrNull()?.let { readable.getOrNull(it - 1) }
                    if (from != null && to != null) Text("${from.label} → ${to.label}", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "${candidates.size} chapters to queue",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = candidates.isNotEmpty(),
                onClick = {
                    vm.downloadBatch(vm.downloadCandidates(choice, first.toIntOrNull() ?: 0, last.toIntOrNull() ?: 0))
                    close()
                },
            ) {
                Text("Queue ${candidates.size}")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
internal fun ChapterDownloadControl(
    vm: ReaderViewModel,
    chapter: app.komori.domain.Release,
    download: Download?,
) {
    when (download?.state) {
        "Complete" ->
            IconButton(onClick = { vm.readOffline(download) }) {
                Icon(KomoriIcons.OfflinePin, "Read downloaded ${chapter.label}")
            }
        "Queued",
        "Downloading",
        "Retrying" ->
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (download.state == "Downloading" && download.total > 0)
                    CircularProgressIndicator(
                        progress = { download.done.toFloat() / download.total },
                        modifier = Modifier.size(38.dp),
                        strokeWidth = 2.dp,
                    )
                else CircularProgressIndicator(Modifier.size(38.dp), strokeWidth = 2.dp)
                TextButton(
                    onClick = { vm.pause(download) },
                    modifier =
                        Modifier.semantics {
                            contentDescription = "Pause download ${chapter.label}"
                        },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text("Ⅱ")
                }
            }
        "Paused",
        "Verification required",
        "Needs repair",
        "Failed" ->
            TextButton(onClick = { vm.resume(download) }) {
                Text(
                    if (download.state == "Needs repair") "Repair"
                    else if (download.state == "Failed") "Retry" else "Resume"
                )
            }
        else ->
            IconButton(onClick = { vm.download(chapter) }, enabled = chapter.readable) {
                Icon(KomoriIcons.Download, "Download ${chapter.label}")
            }
    }
}
