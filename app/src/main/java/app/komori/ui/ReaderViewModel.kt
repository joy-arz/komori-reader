package app.komori.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import androidx.room.withTransaction
import app.komori.KomoriApp
import app.komori.data.*
import app.komori.domain.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

class ReaderViewModel(
    application: Application,
    private val authorPage: (suspend (Creator, Int, BrowseFilter) -> BrowsePage)?,
    private val savedState: SavedStateHandle,
    private val pageSource: Sources? = null,
    private val discoverySettings: Flow<Settings> = (application as KomoriApp).settings.flow,
    private val database: LibraryDatabase = (application as KomoriApp).database,
    private val online: () -> Boolean = { hasInternetConnection(application) },
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, null, SavedStateHandle())
    constructor(application: Application, savedState: SavedStateHandle) : this(application, null, savedState)
    constructor(application: Application, authorPage: (suspend (Creator, Int, BrowseFilter) -> BrowsePage)?) : this(application, authorPage, SavedStateHandle())

    internal constructor(application: Application, source: Sources, online: () -> Boolean = { hasInternetConnection(application) }) : this(application, null, SavedStateHandle(), source, online = online)

    val app = application as KomoriApp
    private val dao = database.dao()
    private val discovery = DiscoveryAccess(discoverySettings)
    private val allowedDiscoverySources = MutableStateFlow<List<String>?>(null)
    internal val discoverySources = allowedDiscoverySources.asStateFlow()
    private val downloadCoordinator = DownloadCoordinator(app)
    val shelf = dao.observeShelf().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val library = dao.observeManga().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val creators =
        dao.observeCreators().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val downloads =
        dao.observeDownloads().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    // Display order only: deliberately exclude it from SavedStateHandle and settings.
    private val shuffledLibraries = MutableStateFlow<Map<String, Map<String, Int>>>(emptyMap())
    internal val libraryShuffle = shuffledLibraries.asStateFlow()

    internal fun toggleLibraryShuffle(categoryId: String, normalIds: List<String>) {
        shuffledLibraries.update { current ->
            when {
                categoryId in current -> current - categoryId
                normalIds.size < 2 -> current
                else -> {
                    // A shuffle button should visibly change the order, including for two titles.
                    val random = normalIds.shuffled()
                    val order = if (random == normalIds) random.drop(1) + random.first() else random
                    current + (categoryId to order.withIndex().associate { it.value to it.index })
                }
            }
        }
    }
    val savedImages =
        dao.observeSavedImages().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val uncheckedSavedImages = MutableStateFlow(emptySet<String>())
    internal val savedImagesToRecheck = uncheckedSavedImages.asStateFlow()
    private var savedImageCheck: Job? = null
    val savingImage = MutableStateFlow(false)
    val selected = MutableStateFlow<Manga?>(null)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val progress = selected.map { it?.id.orEmpty() }.distinctUntilChanged()
        .flatMapLatest { dao.observeProgressForManga(it) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val preferences =
        dao.observeTitlePreferences().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings = app.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val migrationLinks = dao.observeMigrationLinks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val categories = dao.observeCategories().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val memberships = dao.observeMemberships().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val libraryCounts = settings.map { it.language }.distinctUntilChanged()
        .flatMapLatest { dao.observeLibraryCounts(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), emptyList())
    val libraryRefreshing = WorkManager.getInstance(app).getWorkInfosByTagFlow("library-manual-refresh")
        .map { rows -> rows.any { !it.state.isFinished } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val libraryUpdates = dao.observeNamedLibraryUpdates().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val results = MutableStateFlow<List<Manga>>(emptyList())
    val incompleteBrowseMetadata = MutableStateFlow<List<Manga>>(emptyList())
    private var browseGeneration = 0L
    private var browseNeedsReload = false
    private val browseDisplayOrder = linkedSetOf<String>()
    private var browseContinuation: BrowseContinuation? = null
    val activeSource = MutableStateFlow("")
    val browseFilter = MutableStateFlow(BrowseFilter())
    internal data class BrowseTagOptions(val source: String = "", val options: List<SourceTag> = emptyList()) {
        fun forSource(key: String) = if (key == source) options else emptyList()
    }
    internal val tags = MutableStateFlow(BrowseTagOptions())
    private var tagsJob: Job? = null
    private var tagGeneration = 0L
    val tagsLoading = MutableStateFlow(false)
    val tagsError = MutableStateFlow<String?>(null)
    val chapters = MutableStateFlow<List<Release>>(emptyList())
    val chapterStatus = MutableStateFlow("")
    val sourceLanguages = MutableStateFlow<List<String>>(emptyList())
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val notice = MutableStateFlow<String?>(null)
    val reader = MutableStateFlow<Release?>(null)
    val readerSession = MutableStateFlow(0)
    val readerGapTarget = MutableStateFlow<Release?>(null)
    val bulkStatus = MutableStateFlow<String?>(null)
    val updatesVisible = MutableStateFlow(false)
    val sourceStatus = MutableStateFlow<Map<String, String>>(emptyMap())
    val localFileStatus = MutableStateFlow<String?>(null)
    private var localFileJob: Job? = null
    private var bulkJob: Job? = null

    fun stopAddingDownloads() {
        bulkJob?.cancel()
    }

    val readerPage = MutableStateFlow(0)
    val readerScroll = MutableStateFlow(0f)
    val readerReady = MutableStateFlow(false)
    internal data class ReaderWindowStart(val session: Int, val chapter: Release)
    internal val readerWindowStart = MutableStateFlow<ReaderWindowStart?>(null)
    private val imageFetch = Array(16) { Mutex() }
    private val imageConnections = Semaphore(2)
    val downloadTransfers = DownloadTransfers.progress
    // Each successful load owns its callbacks, including a retry of the same disk path.
    internal class ReaderFrame(val file: File, val releaseId: String, val page: Int, val session: Int)
    internal val readerFrame = MutableStateFlow<ReaderFrame?>(null)
    val readerError = MutableStateFlow<String?>(null)
    private val pageRetries = PageRetryBudget()
    val readerRetryAt = MutableStateFlow(0L)
    val readerSourceAction = MutableStateFlow(false)
    val readerRetryAllowed = MutableStateFlow(true)
    val pageCount = MutableStateFlow(0)
    var canLoadMore = true
        private set

    private var query = ""
    private var offlineLanguage: String? = null
    private var readerCatalog: ReaderCatalog? = null

    private fun showReaderCatalog(catalog: ReaderCatalog, saved: List<Download>) {
        readerCatalog = catalog
        chapters.value = catalog.project(saved)
    }

    private var nextOffset = 1
    private val paginationIds = mutableSetOf<String>()
    private var creatorFilter: Creator? = null
    val activeCreator = MutableStateFlow<Creator?>(null)
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var detailGeneration = 0L
    private var pendingDetailFeed = false
    private var readEntryJob: Job? = null
    private var readEntryGeneration = 0L

    private fun cancelReadEntry() {
        readEntryGeneration++
        readEntryJob?.cancel()
        readEntryJob = null
    }

    private fun cancelDetails() {
        detailGeneration++
        detailJob?.cancel()
        detailJob = null
        pendingDetailFeed = false
    }
    private var pageJob: Job? = null
    private val readerCacheOwner = Any()
    private var prefetchJob: Job? = null
    private var prefetchAnchor: Pair<String, Int>? = null
    @Volatile private var readerInventory: ReaderInventorySession? = null
    private data class ReadRequest(
        val chapter: Release,
        val offline: Boolean,
        val destination: ReaderDestination,
        val index: Int = 0,
        val fraction: Float? = null,
        val completeOnly: Boolean = false,
        val requireConnectionForFetch: Boolean = false,
    )
    private data class ReaderNavigation(val session: Int, val request: ReadRequest)
    private val readerNavigation = MutableStateFlow<ReaderNavigation?>(null)
    private fun readerDataSaver() = readerInventory?.saver ?: settings.value.saver
    private val pageManifests = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
    private class ReaderConnectionRequired(message: String) : ContentFailure(message)
    private data class FailedDelivery(val urls: List<String>, val session: Int)
    private val failedDeliveries = java.util.concurrent.ConcurrentHashMap<Triple<String, Int, Boolean>, FailedDelivery>()
    private val unchangedDeliveryRefresh = mutableMapOf<String, List<String>>()
    private val manifestMutation = Mutex()
    private val manifestInvalidations = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val staleReaderFiles = java.util.concurrent.ConcurrentHashMap.newKeySet<Triple<String, Int, Boolean>>()
    private val deliveryRevisions = MutableStateFlow<Map<Triple<String, Int, Boolean>, Long>>(emptyMap())
    private val deliveryRefreshes = SharedRequests<List<String>>(viewModelScope)
    private var pagedRetry: Job? = null
    private val transientReaderRetries = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, Int>>()
    private val longReaderCacheNames = mutableMapOf<String, String>()

    private fun cachedReaderPage(id: String, page: Int, saver: Boolean): File {
        val suffix = "-$page-$saver.img"
        val original = id + suffix
        val name = if (original.toByteArray(Charsets.UTF_8).size <= 255 && '/' !in id && '\u0000' !in id) original
        else synchronized(longReaderCacheNames) {
            // Bound the memo table as readers can travel across many releases.
            if (longReaderCacheNames.size >= 64) longReaderCacheNames.clear()
            longReaderCacheNames.getOrPut(id) {
                java.security.MessageDigest.getInstance("SHA-256")
                    .digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            } + suffix
        }
        return File(app.cacheDir, "reader/$name")
    }
    private val manifestRequests = SharedRequests<List<String>>(viewModelScope)
    private val mutation = Mutex()
    private val readerProgressStore = ReaderProgressStore(database, mutation)
    private var foregroundReaderTitle: String? = null
    private var webtoonCheckpoint: Pair<Int, () -> Unit>? = null

    internal fun setWebtoonCheckpoint(session: Int, checkpoint: (() -> Unit)?) {
        if (checkpoint == null) {
            if (webtoonCheckpoint?.first == session) webtoonCheckpoint = null
        } else if (readerSession.value == session) webtoonCheckpoint = session to checkpoint
    }

    val currentTab = MutableStateFlow(0)
    val navigationEntry = MutableStateFlow(0L)
    val canNavigateBack = MutableStateFlow(false)
    val searchQuery = MutableStateFlow("")
    val navigationRestored = MutableStateFlow(savedState.get<String>("navigation") == null)
    private var nextEntry = 0L

    private data class NavigationSnapshot(
        val entry: Long,
        val tab: Int,
        val query: String,
        val source: String,
        val filter: BrowseFilter,
        val creator: Creator?,
        val results: List<Manga>,
        val nextOffset: Int,
        val more: Boolean,
        val tags: BrowseTagOptions,
        val title: Manga?,
        val chapters: List<Release>,
        val languages: List<String>,
        val status: String,
        val offlineLanguage: String?,
        val error: String?,
        val paginationIds: Set<String>,
        val incompleteMetadata: List<Manga>,
        val displayOrder: Set<String>,
        val needsReload: Boolean,
        val updates: Boolean,
        val continuation: BrowseContinuation?,
        val pendingDetailFeed: Boolean,
        val readerCatalog: ReaderCatalog?,
    )

    private val history = ArrayDeque<NavigationSnapshot>()

    private fun pushScreen(cancelDetail: Boolean = true) {
        history.addLast(
            NavigationSnapshot(
                navigationEntry.value,
                currentTab.value,
                query,
                activeSource.value,
                browseFilter.value,
                creatorFilter,
                results.value,
                nextOffset,
                canLoadMore,
                tags.value,
                selected.value,
                chapters.value,
                sourceLanguages.value,
                chapterStatus.value,
                offlineLanguage,
                error.value,
                paginationIds.toSet(),
                incompleteBrowseMetadata.value,
                browseDisplayOrder.toSet(),
                browseNeedsReload,
                updatesVisible.value,
                browseContinuation,
                pendingDetailFeed,
                readerCatalog,
            )
        )
        if (history.size > 30) history.removeFirst()
        navigationEntry.value = ++nextEntry
        cancelReadEntry()
        if (cancelDetail) cancelDetails()
        canNavigateBack.value = true
    }

    val authorFeed = MutableStateFlow(AuthorFeed())
    private var authorContext: List<Creator>? = null
    private var authorCatalog: AuthorCatalog? = null
    private data class AuthorCatalogContext(val creators: List<Creator>, val popular: Boolean, val filter: AuthorWorkFilter)
    private data class CachedAuthorCatalog(val catalog: AuthorCatalog, val errors: List<String>)
    private var authorCatalogContext: AuthorCatalogContext? = null
    private val authorCatalogCache = object : LinkedHashMap<AuthorCatalogContext, CachedAuthorCatalog>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AuthorCatalogContext, CachedAuthorCatalog>?) = size > 3
    }
    private var authorWorkFilter = AuthorWorkFilter()
    private var authorSort = AuthorSort.LATEST
    private var authorJob: Job? = null

    fun refreshAuthors() {
        if (authorFeed.value.loading) return
        val current = authorContext ?: return
        authorContext = null
        authorCatalogContext = null
        authorCatalogCache.clear()
        app.source.clearCreatorMetadata()
        showAuthorWorks(current, authorSort, authorWorkFilter)
    }

    fun refreshDiscover() { if (!loading.value) search() }
    fun refreshDetails() { if (!loading.value) selected.value?.let { open(it) } }

    val clearingCache = MutableStateFlow(false)
    fun clearReaderCache() {
        if (clearingCache.value || reader.value != null) return
        clearingCache.value = true
        viewModelScope.launch {
            try {
                prefetchJob?.join()
                pageJob?.join()
                val removed = withContext(Dispatchers.IO) {
                    ReaderCacheFiles.clean(File(app.cacheDir, "reader"), images = true)
                }
                notice.value = "Cleared ${storageLabel(removed)} of cached pages. Downloaded chapters were kept."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice.value = "Could not clear cached pages. Downloaded chapters were kept." }
            finally { clearingCache.value = false }
        }
    }

    val refreshingReader = MutableStateFlow(false)
    fun refreshReader() {
        if (refreshingReader.value) return
        val current = reader.value ?: return
        val page = readerPage.value
        val session = readerSession.value
        val request = readerNavigation.value?.takeIf { it.session == session }?.request ?: return
        val saver = settings.value.saver
        if (!readerReady.value && pageJob?.isActive == true) return
        refreshingReader.value = true
        // Offline pages remain authoritative. Only transient manifests and online cache are refreshed.
        pageRetries.clear()
        prefetchJob?.cancel()
        prefetchAnchor = null
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            try {
                if (streamsReaderEntry(current, request)) {
                    if (!online()) throw ContentFailure("Reconnect before refreshing this chapter.")
                    val key = "${current.id}-$saver"
                    val before = manifestMutation.withLock {
                        unchangedDeliveryRefresh.remove(key)
                        pageManifests[key] ?: readerInventory?.takeIf { it.saver == saver }?.get(current.id)?.urls
                    }
                    if (before != null) {
                        deliveryRefreshes.get("$key-$session") { replaceReaderManifest(current, saver, session, before) }
                    } else clearReaderManifest(current.id, saver)
                }
                withContext(Dispatchers.IO) {
                    imageFetch[("${current.id}-$page".hashCode() and Int.MAX_VALUE) % imageFetch.size].withLock {
                        cachedReaderPage(current.id, page, saver).delete()
                    }
                }
                if (session == readerSession.value && reader.value?.id == current.id)
                    read(request.copy(requireConnectionForFetch = true))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (session == readerSession.value) showReaderFailure(e)
            }
            finally { refreshingReader.value = false }
        }
    }

    fun showAuthorWorks(creators: List<Creator>, sort: AuthorSort = AuthorSort.LATEST, workFilter: AuthorWorkFilter = AuthorWorkFilter()) =
        updateAuthorWorks(creators, sort, workFilter)

    private fun updateAuthorWorks(creators: List<Creator>, sort: AuthorSort, workFilter: AuthorWorkFilter, accessChanged: Boolean = false) {
        if (!accessChanged && authorContext == creators && authorSort == sort && authorWorkFilter == workFilter) return
        val current = authorCatalog
        if (
            !accessChanged && authorContext == creators && authorWorkFilter == workFilter &&
                current != null &&
                (authorSort == AuthorSort.POPULAR) == (sort == AuthorSort.POPULAR)
        ) {
            authorSort = sort
            current.reorder(sort)
            authorFeed.value = authorFeed.value.copy(items = current.items, sort = sort)
            return
        }
        authorJob?.cancel()
        val allowed = allowedDiscoverySources.value
        authorCatalogContext?.takeIf { context -> context.creators.all { sourceKey(it.id) in allowed.orEmpty() } }?.let { context ->
            current?.takeIf { it.retainedTitleCount <= 300 }?.let {
                authorCatalogCache[context] = CachedAuthorCatalog(it, authorFeed.value.errors)
            }
        }
        authorContext = creators.toList()
        authorSort = sort
        authorWorkFilter = workFilter
        val permitted = creators.filter { sourceKey(it.id) in allowed.orEmpty() }
        if (permitted.isEmpty()) {
            authorCatalog = null
            authorCatalogContext = null
            authorFeed.value = AuthorFeed(
                loading = allowed == null && creators.isNotEmpty(),
                errors = if (allowed != null && creators.isNotEmpty())
                    listOf("Enable followed sources in Settings to discover their works.") else emptyList(),
                context = creators.map { it.id }, sort = sort, filter = workFilter,
            )
            return
        }
        val context = AuthorCatalogContext(permitted, sort == AuthorSort.POPULAR, workFilter)
        val cached = authorCatalogCache.remove(context)
        authorCatalogContext = context
        val continuations = java.util.concurrent.ConcurrentHashMap<Pair<String, Int>, BrowseContinuation>()
        authorCatalog =
            cached?.catalog?.also { it.reorder(sort) } ?: AuthorCatalog(permitted, sort, workFilter, enrich = { title ->
                val key = sourceKey(title.id)
                if (authorPage != null || key == "mangadex" && title.metadata().isNotEmpty()) title
                else discovery.request(key) { (pageSource ?: app.source).details(title) }
            }) { creator, page ->
                val key = sourceKey(creator.id)
                require(key in setOf("mangadex", "zap", "nhentai", "imhentai", "asura", "atsu", "atsuadult")) {
                    "This source does not provide a creator catalog."
                }
                val filter = authorBrowseFilter(key, sort, workFilter)
                val result = discovery.request(key) {
                    authorPage?.invoke(creator, page, filter)
                        ?: (pageSource ?: app.source).browse(key, "", page, filter, creator, deferCreatorDetails = true,
                            continuation = continuations[creator.id to page])
                }
                result.continuation?.let { continuations[creator.id to (page + 1)] = it }
                continuations.keys.removeAll { it.first == creator.id && it.second < page }
                result
            }
        authorFeed.value =
            AuthorFeed(
                items = authorCatalog!!.items,
                loading = cached == null && authorCatalog!!.hasMore,
                errors = cached?.errors.orEmpty(),
                incompleteMetadata = authorCatalog!!.incompleteMetadataCount,
                hasMore = authorCatalog!!.hasMore,
                context = creators.map { it.id },
                sort = sort,
                filter = workFilter,
            )
        if (cached == null) loadAuthorWorks()
    }

    fun loadAuthorWorks() {
        val catalog = authorCatalog ?: return
        if (authorJob?.isActive == true || !catalog.hasMore) return
        authorJob =
            viewModelScope.launch {
                authorFeed.value = authorFeed.value.copy(loading = true, errors = emptyList())
                val errors = catalog.loadNext {
                    if (authorCatalog === catalog) authorFeed.value = authorFeed.value.copy(
                        items = catalog.items, hasMore = catalog.hasMore, incompleteMetadata = catalog.incompleteMetadataCount)
                }
                if (authorCatalog === catalog) {
                    authorFeed.value =
                        AuthorFeed(
                            catalog.items,
                            false,
                            catalog.hasMore,
                            errors,
                            authorContext.orEmpty().map { it.id },
                            catalog.sort,
                            authorWorkFilter,
                            catalog.incompleteMetadataCount,
                        )
                }
            }
    }

    fun retryAuthorMetadata() {
        val catalog = authorCatalog ?: return
        if (authorJob?.isActive == true) return
        authorJob = viewModelScope.launch {
            authorFeed.value = authorFeed.value.copy(loading = true)
            catalog.retryMetadata()
            if (authorCatalog === catalog) authorFeed.value = authorFeed.value.copy(
                items = catalog.items, loading = false, incompleteMetadata = catalog.incompleteMetadataCount)
        }
    }

    fun browseCreator(creator: Creator) {
        pushScreen()
        selected.value = null
        chapters.value = emptyList()
        currentTab.value = 1
        browseFilter.value = BrowseFilter()
        search("", creator)
    }

    private fun task(block: suspend () -> Unit) =
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = connectionMessage(e)
            }
        }

    fun search(text: String = query, creator: Creator? = creatorFilter, more: Boolean = false) {
        if (more && (searchJob?.isActive == true || !canLoadMore)) return
        searchJob?.cancel()
        val generation = ++browseGeneration
        if (!more) {
            browseNeedsReload = true
            searchQuery.value = text
            query = text
            if (creator != null && creator.id != creatorFilter?.id)
                browseFilter.value = browseFilter.value.copy(facetPath = "", tags = emptySet())
            creatorFilter = creator
            activeCreator.value = creator
        }
        searchJob = task {
            loading.value = true
            error.value = null
            try {
                if (!more) {
                    results.value = emptyList()
                    incompleteBrowseMetadata.value = emptyList()
                    nextOffset = 1
                    paginationIds.clear()
                    browseDisplayOrder.clear()
                    browseContinuation = null
                    canLoadMore = true
                }
                if (creatorFilter != null) {
                    val creatorSource = sourceKey(creatorFilter!!.id)
                    if (activeSource.value != creatorSource) {
                        browseFilter.value = BrowseFilter()
                    }
                    setBrowseSource(creatorSource)
                }
                if (activeSource.value.isEmpty())
                    setBrowseSource(discovery.sources.first().firstOrNull() ?: throw DiscoveryDenied())
                val key = activeSource.value
                browseFilter.value = browseFilter.value.copy(sort = contextualSearchSort(activeSource.value, query, browseFilter.value.sort))
                val foundPage = discovery.request(key) {
                    (pageSource ?: app.source).browse(
                        key,
                        query,
                        nextOffset,
                        browseFilter.value,
                        creatorFilter,
                        continuation = if (more) browseContinuation else null,
                    )
                }
                currentCoroutineContext().ensureActive()
                if (generation != browseGeneration) return@task
                browseNeedsReload = false
                browseContinuation = foundPage.continuation
                browseDisplayOrder.addAll(foundPage.orderingIds)
                incompleteBrowseMetadata.value = (incompleteBrowseMetadata.value + foundPage.incompleteMetadata).distinctBy { it.id }
                val found = foundPage.titles
                nextOffset += 1
                val previous = if (more) results.value else emptyList()
                val merged = (previous + found).distinctBy { it.id }
                val beforePagination = paginationIds.size
                paginationIds.addAll(foundPage.paginationIds)
                canLoadMore = PaginationPolicy.hasNext(foundPage.hasMore, beforePagination, paginationIds.size)
                results.value = merged
                val visible = merged.map { it.id }.toSet()
                incompleteBrowseMetadata.value = incompleteBrowseMetadata.value.filter { it.id !in visible }
            } catch (e: DiscoveryDenied) {
                if (generation == browseGeneration) clearRevokedBrowse()
            } finally {
                if (generation == browseGeneration) loading.value = false
            }
        }
    }

    fun retryBrowseMetadata() {
        if (searchJob?.isActive == true || incompleteBrowseMetadata.value.isEmpty()) return
        val generation = browseGeneration
        val source = activeSource.value
        val filter = browseFilter.value
        val pending = incompleteBrowseMetadata.value
        val text = query
        val creator = creatorFilter
        searchJob = task {
            loading.value = true
            error.value = null
            try {
                val retried = discovery.request(source) { (pageSource ?: app.source).retryBrowseMetadata(source, pending, filter, text, creator) }
                currentCoroutineContext().ensureActive()
                if (generation != browseGeneration || source != activeSource.value || filter != browseFilter.value) return@task
                val order = browseDisplayOrder.withIndex().associate { it.value to it.index }
                results.value = (results.value + retried.titles).distinctBy { it.id }.sortedBy { order[it.id] ?: Int.MAX_VALUE }
                incompleteBrowseMetadata.value = retried.incompleteMetadata
            } catch (e: DiscoveryDenied) {
                if (generation == browseGeneration) clearRevokedBrowse()
            } finally { if (generation == browseGeneration) loading.value = false }
        }
    }

    fun submitSearch(text: String, type: String = browseFilter.value.searchType) {
        pushScreen()
        if (type != browseFilter.value.searchType && type in sourceSearchTypes(activeSource.value)) setSearchType(type)
        if (text != query)
            browseFilter.value = BrowseFilter(searchType = browseFilter.value.searchType,
                language = browseFilter.value.language, category = browseFilter.value.category)
        else browseFilter.value = browseFilter.value.copy(facetPath = "")
        search(text, null)
    }

    private fun setSearchType(type: String) {
        require(type in sourceSearchTypes(activeSource.value))
        creatorFilter = null
        activeCreator.value = null
        browseFilter.value =
            browseFilter.value.copy(searchType = type, facetPath = "", tags = emptySet(),
                language = if (activeSource.value == "nhentai" || type == "Title") browseFilter.value.language else "",
                category = if (activeSource.value == "nhentai" || type == "Title") browseFilter.value.category else "",
                sort = browseFilter.value.sort.takeIf {
                    it in app.source.sorts(activeSource.value, type != "Title")
                }.orEmpty())
    }

    fun clearFacet() {
        pushScreen()
        browseFilter.value = BrowseFilter()
        search("", null)
    }

    fun retrySource(key: String) {
        val release = reader.value
        val title = selected.value
        if (release != null && sourceKey(release.mangaId) == key)
            readerNavigation.value?.takeIf { it.session == readerSession.value }?.request?.let { read(it) }
        else if (title != null && sourceKey(title.id) == key) open(title)
        else if (activeSource.value == key) search() else chooseSource(key)
    }

    fun browseTag(manga: Manga, tag: SourceTag) {
        pushScreen()
        selected.value = null
        chapters.value = emptyList()
        currentTab.value = 1
        setBrowseSource(sourceKey(manga.id))
        browseFilter.value = when {
            sourceKey(manga.id) in gallerySources -> BrowseFilter(facetPath = tag.id)
            tag.type == "category" -> BrowseFilter(category = tag.id)
            tag.type == "language" -> BrowseFilter(language = tag.id)
            else -> BrowseFilter(tags = setOf(tag.id))
        }
        search("", null)
    }

    fun chooseSource(key: String) {
        if (activeSource.value == key) return
        pushScreen()
        replaceBrowseSource(key)
    }

    private fun replaceBrowseSource(key: String) {
        setBrowseSource(key)
        browseFilter.value = BrowseFilter()
        search("", null)
    }

    private fun setBrowseSource(key: String) {
        if (activeSource.value == key) return
        resetBrowseTags()
        activeSource.value = key
    }

    private fun resetBrowseTags() {
        tagGeneration++
        tagsJob?.cancel()
        tagsJob = null
        tags.value = BrowseTagOptions()
        tagsLoading.value = false
        tagsError.value = null
    }

    private fun clearRevokedBrowse(report: Boolean = true) {
        browseGeneration++
        resetBrowseTags()
        results.value = emptyList()
        incompleteBrowseMetadata.value = emptyList()
        paginationIds.clear()
        browseDisplayOrder.clear()
        browseContinuation = null
        nextOffset = 1
        canLoadMore = false
        browseNeedsReload = true
        if (detailJob?.isActive != true) loading.value = false
        if (report) error.value = DiscoveryDenied().message
    }

    internal fun openDiscoverySettings() {
        pushScreen()
        selected.value = null
        loading.value = false
        currentTab.value = 4
    }

    /** Correcting an invalid source is not a user navigation step. */
    fun ensureDiscoverSource(enabled: List<String>) {
        val current = activeSource.value
        val creator = creatorFilter
        if (creator != null) {
            if (browseNeedsReload && searchJob?.isActive != true) {
                if (sourceKey(creator.id) in enabled) search()
                else if (error.value == null) clearRevokedBrowse()
            }
            return
        }
        if (current.isNotEmpty() && current !in enabled) {
            val replacement = enabled.firstOrNull()
            if (replacement != null) replaceBrowseSource(replacement)
            else {
                browseGeneration++
                searchJob?.cancel()
                setBrowseSource("")
                results.value = emptyList()
                incompleteBrowseMetadata.value = emptyList()
                loading.value = false
                error.value = "Enable a source in Settings to browse titles."
            }
        } else if (searchJob?.isActive != true) {
            if (browseNeedsReload && current.isNotEmpty()) search()
            else if (current.isEmpty() && enabled.isNotEmpty()) replaceBrowseSource(enabled.first())
        }
    }

    fun loadTags() {
        tagsJob?.cancel()
        val generation = ++tagGeneration
        val key = activeSource.value
        tagsLoading.value = true
        tagsError.value = null
        tagsJob = viewModelScope.launch {
            try {
                val result = discovery.request(key) { (pageSource ?: app.source).tags(key) }
                currentCoroutineContext().ensureActive()
                if (generation == tagGeneration && activeSource.value == key) tags.value = BrowseTagOptions(key, result)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (generation == tagGeneration && activeSource.value == key) tagsError.value = connectionMessage(error)
            } finally { if (generation == tagGeneration && activeSource.value == key) tagsLoading.value = false }
        }
    }

    fun applyFilter(filter: BrowseFilter) {
        pushScreen()
        browseFilter.value = filter
        search()
    }

    fun moveSource(key: String, delta: Int) = task {
      mutation.withLock {
        val order = sourceOrder(app.settings.flow.first().sources).filter { it in selectableSourceNames }.toMutableList()
        val index = order.indexOf(key)
        if (index < 0) return@withLock
        val target = (index + delta).coerceIn(0, order.lastIndex)
        order.removeAt(index)
        order.add(target, key)
        app.settings.sources(order.joinToString(","))
      }
    }

    fun readOffline(
        download: Download,
        startReading: Boolean = true,
        chooseStart: Boolean = false,
        dismissUpdates: Boolean = false,
    ): Job {
        cancelReadEntry()
        cancelDetails()
        val generation = detailGeneration
        val initialReadGeneration = readEntryGeneration
        return task {
            val checked = if (chooseStart) null else inspectReaderCopy(download.releaseId) ?: return@task
            currentCoroutineContext().ensureActive()
            if (generation != detailGeneration || initialReadGeneration != readEntryGeneration) return@task
            if (checked?.done == 0) {
                notice.value = if (checked.state == "Needs repair")
                    "No intact saved pages remain. Choose Repair to download them again."
                else "No intact saved pages remain. See this chapter’s status in Downloads."
                return@task
            }
            val book = dao.manga(download.mangaId) ?: return@task
            val rows = dao.chapters(book.id).map { it.release() }
            val saved = dao.observeDownloads().first()
            currentCoroutineContext().ensureActive()
            if (generation != detailGeneration || initialReadGeneration != readEntryGeneration) return@task
            if (selected.value?.id != book.id || dismissUpdates && updatesVisible.value) pushScreen(cancelDetail = false)
            if (dismissUpdates) updatesVisible.value = false
            val entry = navigationEntry.value
            val readGeneration = readEntryGeneration
            selected.value = book
            showReaderCatalog(ReaderCatalog(book.id, emptyList(), rows, offline = true), saved)
            offlineLanguage = if (chooseStart) "*" else chapters.value.find { it.id == download.releaseId }?.language ?: "*"
            val release =
                if (chooseStart) {
                    val complete = saved.filter { it.completeReaderCopy }.mapTo(hashSetOf()) { it.releaseId }
                    val ordered = selectReaderChapters(chapters.value.filter { it.id in complete })
                    ChapterPolicy.start(
                        ordered,
                        dao.shelf(book.id)?.lastRelease,
                        dao.observeProgressForManga(book.id)
                            .first()
                            .filter { it.completed }
                            .map { it.chapterKey }
                            .toSet(),
                        settings.value.reread,
                    ) ?: ordered.firstOrNull()
                } else chapters.value.find { it.id == download.releaseId }
            currentCoroutineContext().ensureActive()
            if (generation != detailGeneration || entry != navigationEntry.value ||
                readGeneration != readEntryGeneration || selected.value?.id != book.id) return@task
            if (release == null) {
                if (startReading) notice.value = "No complete offline chapter is available. Open a partial copy from Downloads."
                return@task
            }
            offlineLanguage = release.language
            chapterStatus.value = "Saved chapter list · Offline"
            if (startReading) read(release, completeOnly = chooseStart)
        }.also { detailJob = it }
    }

    private suspend fun inspectReaderCopy(id: String): Download? = withContext(Dispatchers.IO) {
        val current = dao.download(id)
        if (current == null || current.state in DownloadPolicy.activeStates) return@withContext current
        ChapterFiles.locked(id) {
            reconcileDownload(app, id)
            dao.download(id)
        }
    }

    private suspend fun publishDiscovery(key: String, write: suspend () -> Unit) {
        database.withTransaction {
            // Room can queue this transaction after the provider has already returned.
            discovery.check(key)
            write()
            discovery.check(key)
        }
    }

    fun open(manga: Manga, immediately: Boolean = false): Job = openDetails(manga, immediately)

    private fun openDetails(manga: Manga, immediately: Boolean = false, restoring: Boolean = false): Job {
        if (!restoring && (selected.value?.id != manga.id || updatesVisible.value)) pushScreen()
        searchJob?.cancel()
        offlineLanguage = null
        readerCatalog = null
        cancelReadEntry()
        cancelDetails()
        val generation = detailGeneration
        val entry = navigationEntry.value
        val readGeneration = readEntryGeneration
        val openingSession = readerSession.value
        selected.value = manga
        if (!restoring) chapters.value = emptyList()
        error.value = null
        sourceLanguages.value = emptyList()
        chapterStatus.value = "Loading complete chapter list…"
        pendingDetailFeed = true
        return task {
            fun ownsDetails() = generation == detailGeneration && entry == navigationEntry.value && selected.value?.id == manga.id
            suspend fun checkDetails() {
                currentCoroutineContext().ensureActive()
                if (!ownsDetails()) throw CancellationException()
            }
            fun startIfRequested() {
                if (immediately && readGeneration == readEntryGeneration) startReading()
            }
            fun ownsContinue() = immediately && readGeneration == readEntryGeneration && openingSession == readerSession.value
            suspend fun continueUnread(
                key: String,
                reportCaughtUp: Boolean,
                eligible: (Release) -> Boolean = { true },
            ): Boolean {
                if (!ownsContinue()) return false
                val last = dao.shelf(manga.id)?.lastRelease
                val completed = dao.observeProgressForManga(manga.id).first()
                    .filter { it.completed }.mapTo(hashSetOf()) { it.chapterKey }
                discovery.check(key)
                checkDetails()
                if (!ownsContinue()) return false
                val candidates = selectedChapters().filter(eligible)
                val next = ChapterPolicy.start(candidates, last, completed, reread = false)
                if (next != null) {
                    read(next)
                    return true
                }
                if (reportCaughtUp) reportNoContinue(candidates)
                return false
            }
            loading.value = true
            val source = pageSource ?: app.source
            try {
                val language = sourceReadingLanguage(manga.id, app.settings.flow.first().language, dao.titlePreferences(manga.id)?.language.orEmpty())
                dao.markUpdatesSeen(manga.id)
                val stored = dao.manga(manga.id)
                checkDetails()
                val baseManga = stored ?: manga
                selected.value = baseManga
                val snapshot = dao.feed(manga.id, language)
                val cachedRows = dao.chapters(manga.id)
                val saved = dao.observeDownloads().first()
                val completedDownloads = saved.any { it.mangaId == manga.id && it.completeReaderCopy }
                val localChapters =
                    cachedRows
                        .map { it.release() }
                        .filter { language == "*" || it.language == language }
                checkDetails()
                val active = activeFeedReleases(localChapters, dao.feeds(manga.id))
                checkDetails()
                showReaderCatalog(ReaderCatalog(manga.id, active, localChapters, offline = false), saved)
                val cached = chapters.value
                val key = sourceKey(manga.id)
                if (key == "local") {
                    if (stored == null) dao.putManga(baseManga)
                    checkDetails()
                    pendingDetailFeed = false
                    chapterStatus.value = "Imported comic · Stored on this device"
                    sourceLanguages.value = listOf("en")
                    startIfRequested()
                    return@task
                }
                fun showSavedDownloads(start: Boolean) {
                    pendingDetailFeed = false
                    showReaderCatalog(ReaderCatalog(manga.id, emptyList(), cachedRows.map { it.release() }, offline = true), saved)
                    val available = chapters.value
                    offlineLanguage = language.takeIf { it == "*" || available.any { row -> row.language == it } } ?: "*"
                    chapterStatus.value = "Downloaded chapters · Offline"
                    sourceLanguages.value = available.map { it.language }.distinct()
                    if (start) startIfRequested()
                }
                if (!online() && saved.any { it.mangaId == manga.id && it.done > 0 }) {
                    showSavedDownloads(immediately)
                    return@task
                }
                if (!online() && immediately) {
                    chapterStatus.value = "Offline · Saved chapter list"
                    val saver = settings.value.saver
                    val resumed = discovery.allows(key) && continueUnread(key, reportCaughtUp = false) {
                        pageManifests.containsKey("${it.id}-$saver")
                    }
                    if (!resumed && ownsContinue()) notice.value = "No cached or downloaded chapter is available to continue offline."
                    return@task
                }
                // Saved downloads can start without a fresh feed. Other first starts wait
                // for the full catalog rather than treating a partial legacy cache as complete.
                loading.value = cached.isEmpty()
                var started = false
                try {
                    discovery.request(key) {
                        if (immediately && cached.isNotEmpty() &&
                            (completedDownloads || snapshot != null && dao.shelf(manga.id)?.lastRelease != null)
                        ) {
                            started = continueUnread(key, reportCaughtUp = false)
                            if (started) {
                                // MangaDex serializes API calls. Let the cached destination
                                // resolve its manifest before a slow feed can take that slot.
                                val opening = pageJob
                                withTimeoutOrNull(5_000) { opening?.join() }
                                checkDetails()
                            }
                        }
                        var refreshed = false
                        try {
                            val fresh = if (!started && ownsContinue()) {
                                withTimeoutOrNull(15_000) { source.chapters(manga.id, language) }
                                    ?: throw IOException("Chapter refresh timed out. Try refreshing again.")
                            } else source.chapters(manga.id, language)
                            publishDiscovery(key) {
                                checkDetails()
                                if (dao.manga(manga.id) == null) dao.putManga(baseManga)
                                dao.saveFeed(manga.id, language, fresh)
                                checkDetails()
                            }
                            discovery.check(key)
                            checkDetails()
                            val live = dao.observeDownloads().first()
                            checkDetails()
                            showReaderCatalog(ReaderCatalog(manga.id, fresh.map { it.release() }, localChapters, offline = false), live)
                            chapterStatus.value = "${fresh.size} releases returned by ${sourceName(manga.id)} · Updated now"
                            refreshed = true
                        } catch (e: DiscoveryDenied) {
                            throw e
                        } catch (e: IOException) {
                            checkDetails()
                            chapterStatus.value =
                                if (snapshot != null) "Saved chapter list · Refresh failed"
                                else "Refresh failed · Cached list may be incomplete"
                            if (cached.isEmpty()) throw e
                            notice.value = "Using saved chapters. ${connectionMessage(e)}"
                        }
                        discovery.check(key)
                        checkDetails()
                        pendingDetailFeed = false
                        if (!started) started = continueUnread(key, reportCaughtUp = refreshed)
                        // Metadata language hints are not proof that a readable chapter exists.
                        try {
                            val languages = source.languages(manga.id)
                            discovery.check(key)
                            checkDetails()
                            sourceLanguages.value = languages
                            val details = source.details(baseManga)
                            publishDiscovery(key) {
                                checkDetails()
                                dao.putManga(details)
                                checkDetails()
                            }
                            discovery.check(key)
                            checkDetails()
                            selected.value = details
                            try { OfflineTitleAssets.retain(app, details, source) } catch (_: IOException) { }
                        } catch (e: DiscoveryDenied) {
                            throw e
                        } catch (e: IOException) {
                            checkDetails()
                            if (!ownsContinue()) notice.value = "Metadata refresh failed. ${connectionMessage(e)}"
                        }
                    }
                } catch (_: DiscoveryDenied) {
                    checkDetails()
                    if (saved.any { it.mangaId == manga.id && it.done > 0 }) showSavedDownloads(immediately && !started)
                    else {
                        sourceLanguages.value = emptyList()
                        chapterStatus.value = "Source disabled · Saved chapters only"
                    }
                }
            } finally {
                if (ownsDetails()) {
                    pendingDetailFeed = false
                    loading.value = false
                }
            }
        }.also { detailJob = it }
    }

    fun back() {
        browseGeneration++
        cancelReadEntry()
        cancelDetails()
        searchJob?.cancel()
        resetBrowseTags()
        loading.value = false
        val enabled = discoverySources.value
        var previous = history.removeLastOrNull()
        while (previous != null && previous.tab == 1 && previous.title == null &&
            enabled != null && previous.source.isNotEmpty() && previous.source !in enabled) {
            previous = history.removeLastOrNull()
        }
        if (previous == null) {
            readerCatalog = null
            selected.value = null
            chapters.value = emptyList()
            error.value = null
        } else {
            currentTab.value = previous.tab
            query = previous.query
            searchQuery.value = previous.query
            setBrowseSource(previous.source)
            browseFilter.value = previous.filter
            creatorFilter = previous.creator
            activeCreator.value = previous.creator
            results.value = previous.results
            incompleteBrowseMetadata.value = previous.incompleteMetadata
            browseNeedsReload = previous.needsReload
            browseDisplayOrder.clear()
            browseDisplayOrder.addAll(previous.displayOrder)
            browseContinuation = previous.continuation
            nextOffset = previous.nextOffset
            paginationIds.clear()
            paginationIds.addAll(previous.paginationIds)
            canLoadMore = previous.more
            tags.value = previous.tags
            selected.value = previous.title
            chapters.value = previous.chapters
            previous.readerCatalog?.let { showReaderCatalog(it, downloads.value) } ?: run { readerCatalog = null }
            sourceLanguages.value = previous.languages
            chapterStatus.value = previous.status
            offlineLanguage = previous.offlineLanguage
            error.value = previous.error
            navigationEntry.value = previous.entry
            updatesVisible.value = previous.updates
            if (previous.pendingDetailFeed && previous.title != null) openDetails(previous.title, restoring = true)
            else if (previous.needsReload && previous.tab == 1 && previous.title == null && previous.source.isNotEmpty()) search()
        }
        canNavigateBack.value = history.isNotEmpty()
    }

    fun chapterLanguage(): String =
        offlineLanguage
            ?: sourceReadingLanguage(selected.value?.id.orEmpty(), settings.value.language,
                preferences.value.find { it.mangaId == selected.value?.id }?.language.orEmpty())

    fun selectedChapters(): List<Release> = selectReaderChapters(chapters.value)

    private fun selectReaderChapters(rows: List<Release>): List<Release> {
        val pref = preferences.value.find { it.mangaId == selected.value?.id }
        val current = shelf.value.find { it.mangaId == selected.value?.id }?.lastRelease
        return ChapterPolicy.select(
            rows,
            ChapterPreferences(
                chapterLanguage(),
                settings.value.smart,
                pref?.groupId ?: "",
                pref?.strict ?: false,
                settings.value.showUnavailable,
            ),
            current,
        )
    }

    fun batchTitles(titles: List<Manga>, action: String) = task {
        val distinct = titles.distinctBy { it.id }
        var applied = 0
        var cachedOnly = 0
        var failed = 0
        for (title in distinct) {
            try {
                val language = sourceReadingLanguage(title.id, settings.value.language, dao.titlePreferences(title.id)?.language.orEmpty())
                val key = sourceKey(title.id)
                val local = key == "local"
                val refresh = action == "Mark all read" && !local
                val before = if (refresh) dao.feed(title.id, language) else null
                suspend fun apply(fresh: List<Chapter>?): Boolean = mutation.withLock {
                    database.withTransaction {
                        if (fresh != null) discovery.check(key)
                        if (dao.manga(title.id) == null) dao.putManga(title)
                        val old = dao.shelf(title.id) ?: Shelf(title.id)
                        val accepted = fresh?.takeIf { dao.feed(title.id, language) == before }
                        when (action) {
                            "Mark unread" -> dao.observeProgressForManga(title.id).first()
                                .filter { it.completed }.forEach { dao.putProgress(it.copy(completed = false)) }
                            "Mark all read" -> {
                                if (accepted != null) dao.saveFeed(title.id, language, accepted)
                                val rows = when {
                                    accepted != null -> accepted
                                    local -> dao.chapters(title.id)
                                    else -> {
                                        val feed = checkNotNull(dao.feed(title.id, language))
                                        val ids = org.json.JSONArray(feed.releaseIds)
                                        val active = (0 until ids.length()).mapTo(hashSetOf()) { ids.getString(it) }
                                        dao.chapters(title.id).filter { it.id in active }
                                    }
                                }
                                for (release in rows.map { it.release() }) {
                                    if (!release.readable || !(language == "*" || release.language == language || local)) continue
                                    val position = dao.progress(release.id)
                                    dao.putProgress(position?.copy(completed = true)
                                        ?: Progress(release.id, release.mangaId, release.key, completed = true))
                                }
                            }
                        }
                        dao.putShelf(when (action) {
                            "Save" -> old.copy(saved = true)
                            "Remove from Library" -> old.copy(saved = false)
                            "Like" -> old.copy(liked = true)
                            "Unlike" -> old.copy(liked = false)
                            "Mark completed" -> old.copy(saved = true, status = "Completed")
                            "Mark all read" -> old
                            "Mark unread" -> old.copy(status = if (old.status == "Completed") "Reading" else old.status)
                            else -> throw IllegalArgumentException("Unknown title action")
                        })
                        if (fresh != null) discovery.check(key)
                        refresh && accepted == null
                    }
                }
                val usedCached = if (!refresh) apply(null) else try {
                    discovery.request(key) {
                        val fresh = try {
                            (pageSource ?: app.source).chapters(title.id, language)
                        } catch (e: IOException) {
                            if (dao.feed(title.id, language) == null) throw e
                            null
                        }
                        apply(fresh)
                    }
                } catch (_: DiscoveryDenied) {
                    apply(null)
                }
                applied++
                if (usedCached) cachedOnly++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        notice.value = buildString {
            append("$action · $applied of ${distinct.size} titles")
            if (cachedOnly > 0) append(" · $cachedOnly cached only")
            if (failed > 0) append(" · $failed failed")
        }
    }

    fun batchCreators(ids: List<String>) = task {
        for (id in ids.distinct()) dao.removeCreator(id)
        notice.value = "Unfollowed ${ids.size} creators"
    }

    fun batchChapters(releases: List<Release>, completed: Boolean) = task {
        mutation.withLock {
            database.withTransaction {
                if (!completed) {
                    val keys = releases.map { it.key }.distinct()
                    for (chunk in keys.chunked(400)) {
                        dao.progressForKeys(chunk).filter { it.completed }.forEach {
                            dao.putProgress(it.copy(completed = false))
                        }
                    }
                } else for (release in releases.distinctBy { it.id }) {
                    val old = dao.progress(release.id)
                    dao.putProgress(
                        old?.copy(completed = true)
                            ?: Progress(release.id, release.mangaId, release.key, completed = true)
                    )
                }
            }
        }
    }

    fun batchDownloads(ids: List<String>, action: String) = task {
        val targets = ids.distinct()
        when (action) {
            "Pause" -> targets.mapNotNull { dao.download(it) }.forEach { pause(it).join() }
            "Resume" -> targets.mapNotNull { dao.download(it) }.forEach { resume(it).join() }
            "Cancel" -> targets.mapNotNull { dao.download(it) }.forEach { cancelDownload(it).join() }
            "Delete downloads" ->
                if (targets.isNotEmpty()) {
                    if (bulkStatus.value != null) {
                        notice.value = "Another download operation is running. Try again in a moment."
                    } else {
                        bulkJob = currentCoroutineContext().job
                        bulkStatus.value = "Preparing to delete downloads…"
                        try {
                            val report = downloadCoordinator.deleteMany(targets, DownloadDeleteIntent.ExplicitSelection) { bulkStatus.value = it }
                            notice.value = deleteSummary(report)
                        } catch (e: CancellationException) {
                            notice.value = "Stopped deleting downloads. Completed deletions were not undone."
                            throw e
                        } finally {
                            bulkJob = null
                            bulkStatus.value = null
                        }
                    }
                }
        }
    }

    /** Clears stopped rows only, or every unfinished row while keeping completed downloads. */
    fun clearDownloads(intent: DownloadDeleteIntent) {
        require(intent != DownloadDeleteIntent.ExplicitSelection)
        if (bulkStatus.value != null) return
        val ids = downloads.value.filter { DownloadPolicy.canDelete(it.state, intent) }.map { it.releaseId }
        if (ids.isEmpty()) {
            notice.value = "No matching downloads to clear."
            return
        }
        bulkStatus.value = "Preparing to clear downloads…"
        bulkJob = task {
            try {
                val report = downloadCoordinator.deleteMany(ids, intent) { bulkStatus.value = it }
                notice.value = deleteSummary(report)
            } finally {
                bulkStatus.value = null
            }
        }
    }

    private fun deleteSummary(report: DownloadCoordinator.BulkDeleteResult): String =
        buildString {
            append("${report.removed} ${if (report.removed == 1) "download" else "downloads"} removed.")
            if (report.skipped > 0) append(" ${report.skipped} skipped (changed, unavailable, or protected).")
            if (report.failed > 0) append(" ${report.failed} could not be deleted; check free space and retry.")
        }

    fun downloadTitles(titles: List<Manga>, unread: Boolean) {
        if (bulkStatus.value != null) return
        bulkStatus.value = "Preparing selected titles…"
        bulkJob = task {
            var failed = 0
            var denied = 0
            var atsumaruDeferred = false
            var atsumaruSkipped = 0
            try {
                val options = app.settings.flow.first()
                for ((index, title) in titles.distinctBy { it.id }.withIndex()) {
                    bulkStatus.value = "Preparing ${index + 1}/${titles.size}: ${title.title}"
                    val key = sourceKey(title.id)
                    val atsumaru = key in atsumaruSources
                    if (atsumaru && (atsumaruDeferred || dao.hasAtsumaruDownloadWaitingForVerification())) {
                        atsumaruSkipped++
                        continue
                    }
                    try {
                        // Imported comics already live on disk; there is nothing to queue.
                        if (key == "local") continue
                        discovery.request(key) {
                            val source = pageSource ?: app.source
                            val preference = dao.titlePreferences(title.id)
                            val language = sourceReadingLanguage(title.id, options.language, preference?.language.orEmpty())
                            discovery.check(key)
                            val rows = if (atsumaru) withContext(AtsumaruBulkDownload) {
                                source.chapters(title.id, language)
                            } else source.chapters(title.id, language)
                            publishDiscovery(key) {
                                if (dao.manga(title.id) == null) dao.putManga(title)
                                dao.saveFeed(title.id, language, rows)
                            }
                            val releases = ChapterPolicy.select(
                                rows.map { it.release() },
                                ChapterPreferences(
                                    language,
                                    options.smart,
                                    preference?.groupId ?: "",
                                    preference?.strict ?: false,
                                    options.showUnavailable,
                                ),
                            )
                            val read = dao.observeProgressForManga(title.id).first()
                                .filter { it.completed }.map { it.chapterKey }.toSet()
                            val request = currentCoroutineContext()
                            for (release in releases.filter { it.readable && (!unread || it.key !in read) }) {
                                enqueueDownload(app, release, options) {
                                    request.ensureActive()
                                    discovery.check(key)
                                    request.ensureActive()
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: DiscoveryDenied) {
                        // Cached rows remain available, but aren't authority to start new transfers.
                        denied++
                    } catch (e: Exception) {
                        failed++
                        if (atsumaru && AtsumaruBulkDownload.shouldDefer(e)) atsumaruDeferred = true
                        error.value = "${title.title}: ${connectionMessage(e)}"
                    }
                }
                notice.value = when {
                    denied > 0 -> "$denied titles skipped because their source is disabled. Other titles were processed." +
                        (if (failed > 0) " $failed titles could not be queued." else "") +
                        (if (atsumaruSkipped > 0) " $atsumaruSkipped Atsumaru titles await verification." else "")
                    atsumaruSkipped > 0 -> "$atsumaruSkipped Atsumaru titles were skipped. Wait for the source or verify it before retrying."
                    failed == 0 -> "Selected titles queued"
                    else -> "$failed titles could not be queued. Other titles were processed."
                }
            } finally {
                bulkStatus.value = null
            }
        }
    }

    fun toggle(manga: Manga, liked: Boolean = false) = task {
        mutation.withLock { database.withTransaction {
            if (dao.manga(manga.id) == null) dao.putManga(manga)
            val old = dao.shelf(manga.id) ?: Shelf(manga.id)
            dao.putShelf(if (liked) old.copy(liked = !old.liked) else old.copy(saved = !old.saved))
        } }
    }

    fun status(manga: Manga, value: String) = task {
        mutation.withLock {
            val old = dao.shelf(manga.id) ?: Shelf(manga.id)
            dao.putShelf(old.copy(saved = true, status = value))
        }
    }

    fun follow(creator: Creator) = task {
        if (creators.value.any { it.id == creator.id }) dao.removeCreator(creator.id)
        else dao.putCreator(creator)
    }

    fun saveCategory(name: String, id: String? = null) = task {
        val clean = name.trim()
        require(clean.isNotEmpty() && clean.length <= 100) { "Category names must contain 1–100 characters." }
        mutation.withLock {
            val existing = dao.backupCategories()
            require(existing.none { it.id != id && it.name.equals(clean, true) }) { "A category with this name already exists." }
            require(id != null || existing.size < 1000) { "The category limit is 1,000." }
            dao.putCategory(LibraryCategory(id ?: java.util.UUID.randomUUID().toString(), clean,
                existing.find { it.id == id }?.position ?: ((existing.maxOfOrNull { it.position } ?: -1) + 1)))
        }
    }

    fun libraryView(value: String, default: Boolean = false) = task { app.settings.libraryView(value, default) }

    fun moveCategory(id: String, step: Int) = task {
        mutation.withLock {
            database.withTransaction {
                val rows = dao.backupCategories().toMutableList()
                val index = rows.indexOfFirst { it.id == id }
                if (index < 0) return@withTransaction
                val destination = (index + step).coerceIn(0, rows.lastIndex)
                rows.add(destination, rows.removeAt(index))
                rows.forEachIndexed { rank, row -> dao.putCategory(row.copy(position = rank)) }
            }
        }
    }

    fun deleteCategory(id: String) = task {
        dao.deleteCategory(id)
        val current = app.settings.flow.first()
        if (current.libraryStart == "library:$id") app.settings.libraryView("library:", true)
        if (current.lastLibraryView == "library:$id") app.settings.libraryView("library:")
    }

    fun changeCategories(ids: List<String>, changes: Map<String, Boolean>, titles: List<Manga> = emptyList()) = task {
        mutation.withLock {
            database.withTransaction {
                val known = dao.backupCategories().map { it.id }.toSet()
                require(changes.keys.all { it in known }) { "This library no longer exists." }
                for (id in ids.distinct()) {
                    if (changes.values.any { it }) {
                        val title = dao.manga(id) ?: titles.find { it.id == id }
                            ?: throw IllegalArgumentException("This title is no longer available. Refresh and try again.")
                        // Custom libraries are independent from Saved. Persist the title metadata
                        // so the membership has something to display without changing the shelf.
                        dao.putManga(title)
                    }
                    for ((category, add) in changes) {
                        if (add) dao.putMembership(CategoryMembership(id, category)) else dao.removeMembership(id, category)
                    }
                }
            }
        }
    }

    fun titleLanguage(value: String) = task {
        val id = selected.value?.id ?: return@task
        require(value.isEmpty() || value == "*" || value.matches(Regex("[a-z]{2,3}(?:-[A-Za-z]{2,8})*"))) { "Invalid language." }
        mutation.withLock {
            dao.putTitlePreferences((dao.titlePreferences(id) ?: TitlePreferences(id)).copy(language = value))
        }
        selected.value?.let { open(it) }
    }

    fun group(id: String, strict: Boolean = false) {
        val mangaId = selected.value?.id ?: return
        task {
            mutation.withLock {
                val old = dao.titlePreferences(mangaId) ?: TitlePreferences(mangaId)
                dao.putTitlePreferences(old.copy(groupId = id, strict = strict))
            }
        }
    }

    fun titleReaderMode(mode: String) {
        val mangaId = reader.value?.mangaId ?: return
        task {
            mutation.withLock {
                val old = dao.titlePreferences(mangaId) ?: TitlePreferences(mangaId)
                dao.putTitlePreferences(old.copy(readerMode = mode))
            }
        }
    }

    fun setting(key: String, value: Boolean) = task {
        if (key == "wifi") downloadCoordinator.setWifiOnly(value)
        else app.settings.set(key, value)
        if (key == "checkWifi") LibraryCheckScheduler.schedule(app, app.settings.flow.first())
    }

    fun language(value: String) = task {
        app.settings.language(value)
        settings.first { it.language == value }
        selected.value?.let { open(it) }
    }

    private fun reportNoContinue(candidates: List<Release>) {
        notice.value = if (candidates.none { it.readable })
            "No chapters match your language and group preferences."
        else "You're caught up. Use Read again to start at the beginning."
    }

    fun startReading(fromBeginning: Boolean = false): Job {
        cancelReadEntry()
        val generation = readEntryGeneration
        val entry = navigationEntry.value
        val title = selected.value?.id
        val session = readerSession.value
        return task {
            val available = if (offlineLanguage == null || sourceKey(title.orEmpty()) == "local") selectedChapters() else {
                val complete = dao.observeDownloads().first().filter { it.completeReaderCopy }.mapTo(hashSetOf()) { it.releaseId }
                selectReaderChapters(chapters.value.filter { it.id in complete })
            }
            val last = shelf.value.find { it.mangaId == title }?.lastRelease
            val completed = dao.observeProgressForManga(title.orEmpty()).first()
                .filter { it.completed }.map { it.chapterKey }.toSet()
            currentCoroutineContext().ensureActive()
            if (generation != readEntryGeneration || entry != navigationEntry.value ||
                title != selected.value?.id || session != readerSession.value) return@task
            val next =
                if (fromBeginning) available.firstOrNull { it.readable }
                else ChapterPolicy.start(available, last, completed,
                    reread = offlineLanguage != null || sourceKey(title.orEmpty()) == "local")
            if (next == null) {
                reportNoContinue(available)
                return@task
            }
            readEntryJob = null
            read(next, restart = fromBeginning || next.key in completed, completeOnly = offlineLanguage != null)
        }.also { readEntryJob = it }
    }

    fun read(chapter: Release, restart: Boolean = false, preserveRetries: Boolean = false, requestedPage: Int? = null,
        completeOnly: Boolean = false,
    ) =
        read(ReadRequest(chapter, offlineLanguage != null, when {
            requestedPage == Int.MAX_VALUE -> ReaderDestination.LAST
            requestedPage != null -> ReaderDestination.PAGE
            restart -> ReaderDestination.FIRST
            else -> ReaderDestination.RESUME
        }, index = requestedPage?.takeUnless { it == Int.MAX_VALUE }?.coerceAtLeast(0) ?: 0,
            completeOnly = completeOnly), preserveRetries)

    private fun read(request: ReadRequest, preserveRetries: Boolean = false) {
        val input = request.chapter
        val sourceRow = readerCatalog?.takeIf { !it.offline && !request.offline }?.active?.find { it.id == input.id }
        if (!input.readable) {
            notice.value =
                if (input.unavailable)
                    "${sourceName(input.id)} marks this chapter unavailable. Open its source page for access information."
                else
                    "This chapter has no native reader pages. Open its external link from the chapter row if available."
            return
        }
        val chapter = sourceRow ?: input
        cancelReadEntry()
        pagedRetry?.cancel()
        deliveryRefreshes.cancel()
        failedDeliveries.clear()
        deliveryRevisions.value = emptyMap()
        webtoonCheckpoint?.takeIf { it.first == readerSession.value }?.second?.invoke()
        val outgoing = reader.value?.takeIf { readerReady.value && it.id != chapter.id }
        val outgoingPage = readerPage.value
        val outgoingScroll = readerScroll.value
        if (outgoing != null) task {
            readerProgressStore.save(outgoing, outgoingPage, false, outgoingScroll,
                preserveCompleted = true, flush = true)
        }
        offlineLanguage = chapter.language.takeIf { request.offline }
        prefetchJob?.cancel()
        prefetchAnchor = null
        pageJob?.cancel()
        readerReady.value = false
        readerWindowStart.value = null
        if (!preserveRetries) pageRetries.clear()
        readerGapTarget.value = null
        readerSession.value += 1
        val session = readerSession.value
        readerInventory = ReaderInventorySession(settings.value.saver)
        readerNavigation.value = ReaderNavigation(session, request)
        persistNavigation()
        ChapterFiles.beginReaderSession(readerCacheOwner)
        reader.value = chapter
        readerPage.value = 0
        readerScroll.value = 0f
        readerFrame.value = null
        readerError.value = null
        readerRetryAllowed.value = true
        readerRetryAt.value = 0L
        readerSourceAction.value = false
        pageCount.value = 0
        pageJob =
            viewModelScope.launch {
                try {
                    val imported = sourceKey(chapter.mangaId) == "local"
                    val saved = dao.download(chapter.id)
                    val savedOnly = !imported && (request.offline || !canStreamChapter(chapter))
                    if (request.completeOnly && !imported && saved?.completeReaderCopy != true)
                        throw ContentFailure("This copy is no longer complete. Choose Repair or explicitly open its saved pages.")
                    if (!chapter.readable && saved?.completeReaderCopy != true)
                        throw ContentFailure("This chapter is no longer available to read.")
                    val standalone = !request.offline && saved == null && standaloneLocalChapter(chapter)
                    if (savedOnly && !standalone && (saved == null || saved.done == 0 || saved.total <= 0))
                        throw ContentFailure("The saved chapter is unavailable. Repair the download or open it online.")
                    val resolved = resolveChapter(chapter, session = session, offlineOnly = savedOnly, allowPartial = !request.completeOnly)
                    val previous = dao.progress(chapter.id)
                    currentCoroutineContext().ensureActive()
                    if (session != readerSession.value) return@launch
                    reader.value = resolved
                    pageCount.value = resolved.pages
                    val resume = settings.value.resume && previous?.completed != true
                    val page = when (request.destination) {
                        ReaderDestination.FIRST -> 0
                        ReaderDestination.LAST -> resolved.pages - 1
                        ReaderDestination.PAGE, ReaderDestination.CHECKPOINT -> request.index
                        ReaderDestination.RESUME -> if (resume) previous?.page ?: 0 else 0
                    }
                    val bounded = page.coerceIn(0, (resolved.pages - 1).coerceAtLeast(0))
                    val opening = if (savedOnly && saved != null && !saved.completeReaderCopy) withContext(Dispatchers.IO) {
                        fun intact(index: Int) = !repairMarker(app, chapter.id, index).exists() && validImage(pageFile(app, chapter.id, index))
                        bounded.takeIf(::intact) ?: (0 until resolved.pages).firstOrNull {
                            currentCoroutineContext().ensureActive()
                            intact(it)
                        } ?: throw ContentFailure("No intact saved pages remain. Repair the download.")
                    } else bounded
                    currentCoroutineContext().ensureActive()
                    if (session != readerSession.value) return@launch
                    readerPage.value = opening
                    pinReaderPages(readerCacheOwner, listOf(resolved to readerPage.value))
                    readerScroll.value = when {
                        request.fraction != null && page == readerPage.value -> request.fraction
                        request.destination != ReaderDestination.FIRST && resume && readerPage.value == previous?.page -> previous.scroll
                        else -> 0f
                    }
                    savePage(resolved, readerPage.value, scroll = readerScroll.value,
                        preserveCompleted = request.destination == ReaderDestination.CHECKPOINT,
                        continueUpdate = if (foregroundReaderTitle == resolved.mangaId) ContinueUpdate.Chapter else ContinueUpdate.Visit)
                    currentCoroutineContext().ensureActive()
                    if (session != readerSession.value) return@launch
                    foregroundReaderTitle = resolved.mangaId
                    readerWindowStart.value = ReaderWindowStart(session, resolved)
                    rememberReaderCheckpoint(resolved, session)
                    readerReady.value = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (session != readerSession.value) return@launch
                    readerRetryAllowed.value = automaticRetryAllowed(e)
                    readerRetryAt.value = retryAtMillis(e)
                    readerSourceAction.value = requiresSourceAction(e)
                    readerError.value = connectionMessage(e)
                }
            }
    }

    private fun rememberReaderCheckpoint(chapter: Release, session: Int = readerSession.value) {
        if (session != readerSession.value || reader.value?.id != chapter.id) return
        readerNavigation.value = ReaderNavigation(session, ReadRequest(
            chapter, offlineLanguage != null, ReaderDestination.CHECKPOINT, readerPage.value, readerScroll.value,
            completeOnly = readerNavigation.value?.request?.completeOnly == true,
            requireConnectionForFetch = readerNavigation.value?.request?.requireConnectionForFetch == true,
        ))
        persistNavigation()
    }

    private fun rememberPages(key: String, urls: List<String>) {
        pageManifests[key] = urls
        val active = reader.value?.id
        pageManifests.keys
            .filter { it != key && (active == null || !it.startsWith("$active-")) }
            .take((pageManifests.size - 6).coerceAtLeast(0))
            .forEach {
                pageManifests.remove(it)
                unchangedDeliveryRefresh.remove(it)
            }
    }

    private suspend fun manifestFor(
        id: String, saver: Boolean, shared: Boolean = true, requireConnection: Boolean = false,
    ): List<String> {
        val key = "$id-$saver"
        suspend fun fetch(): List<String> {
            pageManifests[key]?.let { return it }
            val revision = manifestInvalidations[key]
            if (requireConnection && !online()) throw ReaderConnectionRequired("Reconnect before loading this chapter.")
            val urls = fetchReaderManifest(id, saver)
            return manifestMutation.withLock {
                currentCoroutineContext().ensureActive()
                if (revision != manifestInvalidations[key]) throw CancellationException()
                pageManifests[key] ?: urls.also { rememberPages(key, it) }
            }
        }
        // Window edge loads have a single renderer owner and must cancel with it.
        return pageManifests[key] ?: if (shared) manifestRequests.get(key) { fetch() } else fetch()
    }

    private suspend fun fetchReaderManifest(id: String, saver: Boolean): List<String> =
        (pageSource ?: app.source).pages(id, saver).also {
            if (it.isEmpty()) throw ContentFailure("This chapter has no available pages.")
        }

    private suspend fun clearReaderManifest(id: String, saver: Boolean) = manifestMutation.withLock {
        val key = "$id-$saver"
        manifestInvalidations.compute(key) { _, old -> (old ?: 0L) + 1 }
        manifestRequests.invalidate(key)
        deliveryRefreshes.invalidate("$key-${readerSession.value}")
        pageManifests.remove(key)
        unchangedDeliveryRefresh.remove(key)
        failedDeliveries.keys.removeAll { it.first == id && it.third == saver }
    }

    private fun requireCurrentManifest(key: String, urls: List<String>, session: Int) {
        if (readerSession.value != session || pageManifests[key]?.let { it !== urls } == true)
            throw CancellationException("Reader manifest was superseded.")
    }

    private suspend fun streamsReaderEntry(chapter: Release, request: ReadRequest?) =
        request?.offline != true && sourceKey(chapter.mangaId) != "local" && canStreamChapter(chapter) &&
            readerInventory?.get(chapter.id)?.savedOnly != true && dao.download(chapter.id)?.completeReaderCopy != true

    private suspend fun replaceReaderManifest(chapter: Release, saver: Boolean, session: Int, previous: List<String>): List<String> {
        val manifestKey = "${chapter.id}-$saver"
        if (!online()) throw ContentFailure("Reconnect before refreshing this page list.")
        val fresh = try {
            withTimeoutOrNull(15_000) { fetchReaderManifest(chapter.id, saver) }
                ?: throw ContentFailure("Page list refresh timed out. Try again or choose another release.")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw PageDeliveryRefreshFailure(e) }
        val source = sourceKey(chapter.id)
        val changed = previous.indices.filter { index ->
            val newUrl = fresh.getOrNull(index)
            newUrl == null || PageContentIdentity.page(source, newUrl) != PageContentIdentity.page(source, previous[index])
        }
        manifestMutation.withLock {
            // Session changes and the renderer notification are serialized on Main.
            withContext(Dispatchers.Main.immediate) {
                requireCurrentManifest(manifestKey, previous, session)
                if (fresh == previous) {
                    unchangedDeliveryRefresh[manifestKey] = previous
                } else {
                    val revision = (manifestInvalidations[manifestKey] ?: 0L) + 1
                    val keys = changed.map { Triple(chapter.id, it, saver) }
                    staleReaderFiles.addAll(keys)
                    manifestInvalidations[manifestKey] = revision
                    rememberPages(manifestKey, fresh)
                    readerInventory?.takeIf { it.saver == saver }?.let { inventory ->
                        inventory[chapter.id]?.let {
                            inventory.put(chapter.id, it.copy(urls = fresh, authoritative = it.authoritative && it.count == fresh.size))
                        }
                    }
                    previous.indices.filter { previous[it] != fresh.getOrNull(it) }.forEach {
                        pageRetries.reset("${chapter.id}-$it-$saver")
                    }
                    deliveryRevisions.value = deliveryRevisions.value + keys.associateWith { revision }
                }
            }
            withContext(Dispatchers.IO) {
                for (index in changed) {
                    val file = cachedReaderPage(chapter.id, index, saver)
                    if (file.delete() || !file.exists()) staleReaderFiles.remove(Triple(chapter.id, index, saver))
                }
            }
        }
        return fresh
    }

    internal suspend fun preparePageRetry(chapter: Release, page: Int, manual: Boolean) {
        val saver = readerDataSaver()
        val session = readerSession.value
        val manifestKey = "${chapter.id}-$saver"
        val failure = failedDeliveries[Triple(chapter.id, page, saver)]
        val savedOnly = readerNavigation.value?.request?.offline == true || readerInventory?.get(chapter.id)?.savedOnly == true ||
            sourceKey(chapter.mangaId) == "local" || !canStreamChapter(chapter)
        if (savedOnly) {
            invalidateCachedPage(chapter, page)
            return
        }
        if (!online()) throw ContentFailure("Reconnect before retrying this page.")
        if (!manual || failure?.session != session) {
            if (!manual && failure?.session == session)
                throw ContentFailure("This delivery link failed. Retry manually to refresh the page list.")
            invalidateCachedPage(chapter, page)
            return
        }
        val urls = deliveryRefreshes.get("$manifestKey-$session") {
            manifestMutation.withLock {
                if (readerSession.value != session) throw CancellationException()
                pageManifests[manifestKey]?.takeIf { it !== failure.urls }?.let { return@get it }
                unchangedDeliveryRefresh[manifestKey]?.takeIf { it === failure.urls }?.let { return@get it }
            }
            replaceReaderManifest(chapter, saver, session, failure.urls)
        }
        currentCoroutineContext().ensureActive()
        if (session != readerSession.value) throw CancellationException()
        if (urls.size != failure.urls.size)
            throw ContentFailure("The page count changed. Reopen the chapter before reading it.")
        if (urls.getOrNull(page) == failure.urls.getOrNull(page))
            throw ContentFailure("The source returned the same unavailable image link. Refresh the chapter or choose another release.")
    }

    internal val pageDeliveryRevisions = deliveryRevisions.asStateFlow()
    internal fun pageDeliveryRevision(
        chapter: Release, page: Int, revisions: Map<Triple<String, Int, Boolean>, Long> = deliveryRevisions.value,
    ): Long = revisions[Triple(chapter.id, page, readerDataSaver())] ?: 0L

    private fun canStreamChapter(chapter: Release): Boolean {
        val catalog = readerCatalog?.takeIf { !it.offline && it.titleId == chapter.mangaId }
        val active = catalog?.active?.find { it.id == chapter.id }
        return when {
            active != null -> active.copy(local = false).readable
            catalog?.retained?.any { it.id == chapter.id } == true -> false
            else -> !chapter.local && chapter.readable
        }
    }

    private fun standaloneLocalChapter(chapter: Release): Boolean =
        chapter.local && chapter.pages > 0 && readerCatalog?.titleId != chapter.mangaId

    suspend fun resolveChapter(
        chapter: Release, speculative: Boolean = false, session: Int = readerSession.value,
        offlineOnly: Boolean = readerNavigation.value?.request?.offline == true,
        allowPartial: Boolean = false,
        windowOwned: Boolean = false,
    ): Release {
        if (session != readerSession.value) throw CancellationException()
        val inventory = readerInventory
        if (!offlineOnly || allowPartial)
            inventory?.get(chapter.id)?.let { return chapter.copy(pages = it.count, local = it.savedOnly || offlineOnly) }
        val saver = inventory?.saver ?: settings.value.saver
        val imported = sourceKey(chapter.mangaId) == "local"
        val savedOnly = offlineOnly || imported || !canStreamChapter(chapter)
        val saved = if (offlineOnly && !allowPartial && !imported && !speculative) inspectReaderCopy(chapter.id) else dao.download(chapter.id)
        if (offlineOnly && !allowPartial && !imported && saved?.completeReaderCopy != true)
            throw ContentFailure("This copy is no longer complete. Choose Repair or explicitly open its saved pages.")
        val offline = when {
            saved?.completeReaderCopy == true ->
                ReaderInventorySession.Chapter(saved.total, authoritative = true)
            savedOnly && !imported && !(saved == null && standaloneLocalChapter(chapter)) &&
                (saved == null || saved.done == 0 || saved.total <= 0) ->
                throw ContentFailure("The saved chapter is unavailable. Repair the download or open it online.")
            savedOnly -> ReaderInventorySession.Chapter(
                saved?.total?.takeIf { it > 0 } ?: chapter.pages,
                authoritative = imported && saved == null,
            )
            else -> null
        }
        val key = "manifest-${chapter.id}-$saver"
        val requireConnection = readerNavigation.value?.request?.requireConnectionForFetch == true
        if (offline == null && requireConnection && !online())
            throw ContentFailure("Reconnect before loading this chapter.")
        if (offline == null && !speculative) pageRetries.check(key)
        val resolved = offline ?: try {
            val pages = manifestFor(chapter.id, saver, shared = !windowOwned, requireConnection = requireConnection)
            ReaderInventorySession.Chapter(pages.size, authoritative = true, urls = pages)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (session != readerSession.value) throw CancellationException()
            throw if (speculative || e is ReaderConnectionRequired) e else pageRetries.failed(key, e)
        }
        currentCoroutineContext().ensureActive()
        if (session != readerSession.value || inventory !== readerInventory) throw CancellationException()
        if (!speculative) inventory?.put(chapter.id, resolved.copy(savedOnly = savedOnly))
        return chapter.copy(pages = resolved.count, local = savedOnly)
    }

    internal fun knownReaderPageCount(chapter: Release): Int? =
        readerInventory?.get(chapter.id)?.count?.takeIf { it > 0 }

    internal fun hasReaderEnd(chapter: Release, session: Int): Boolean =
        session == readerSession.value && readerInventory?.get(chapter.id)?.let {
            it.authoritative && it.count > 0 && it.count == chapter.pages
        } == true

    fun resetPageRetries(chapter: Release, page: Int) {
        pageRetries.reset("${chapter.id}-$page-${readerDataSaver()}")
        resetChapterRetries(chapter)
    }

    fun resetChapterRetries(chapter: Release) {
        pageRetries.reset("manifest-${chapter.id}-${readerDataSaver()}")
    }

    fun previousChapter(chapter: Release): Release? = ReaderContinuity.previous(continuationChapters(chapter), chapter)

    fun jumpTo(chapter: Release, page: Int = 0) = read(chapter, requestedPage = page.coerceAtLeast(0))

    fun previousChapter() {
        val current = reader.value ?: return
        previousChapter(current)?.let { read(it, requestedPage = Int.MAX_VALUE, completeOnly = offlineLanguage != null) }
    }

    fun numberSetting(key: String, value: Int) = task {
        app.settings.number(key, value)
        if (key == "libraryCheckHours") LibraryCheckScheduler.schedule(app, app.settings.flow.first())
        if (key == "readerCacheMb") withContext(Dispatchers.IO) {
            ReaderCacheFiles.trim(File(app.cacheDir, "reader"), value.toLong() * 1024 * 1024)
        }
    }
    fun checkLibraryNow() = task { LibraryCheckScheduler.now(app, app.settings.flow.first()); notice.value = "Library refresh queued. Your chapter-check Wi-Fi and battery constraints still apply." }
    fun markUpdatesSeen(id: String) = task { dao.markUpdatesSeen(id) }
    fun markAllUpdatesSeen() = task { dao.markAllUpdatesSeen() }
    fun closeLibraryUpdates() {
        cancelReadEntry()
        updatesVisible.value = false
    }

    fun openLibraryUpdate(update: LibraryUpdate): Job {
        cancelReadEntry()
        val generation = readEntryGeneration
        val entry = navigationEntry.value
        val selection = selected.value?.id
        val session = readerSession.value
        return task {
            val title = dao.manga(update.mangaId)
            val release = if (title != null && update.kind == "chapter") dao.chapter(update.releaseId)?.release() else null
            val saved = release?.let { dao.download(it.id) }
            currentCoroutineContext().ensureActive()
            if (generation != readEntryGeneration || entry != navigationEntry.value ||
                selection != selected.value?.id || session != readerSession.value) return@task
            readEntryJob = null
            if (title == null) {
                notice.value = "This title is no longer available."
                return@task
            }
            if (release?.mangaId == title.id && !online() && saved != null && saved.done > 0) {
                readOffline(saved, dismissUpdates = true)
            } else {
                open(title)
                updatesVisible.value = false
                release?.takeIf { it.mangaId == title.id }?.let {
                    if (!online() && sourceKey(title.id) != "local") {
                        notice.value = "The chapter is not available offline."
                    } else read(if (saved?.completeReaderCopy == true) it.copy(pages = saved.total, local = true) else it)
                }
            }
        }.also { readEntryJob = it }
    }
    val pendingAdultSource = MutableStateFlow<String?>(null)
    private val sourceConsentMutation = Mutex()
    fun enableSource(key: String, enabled: Boolean) = task {
        sourceConsentMutation.withLock {
            val current = app.settings.flow.first()
            if (SourceConsentPolicy.needsConfirmation(key, enabled, current.adultSourcesConfirmed))
                pendingAdultSource.value = key
            else app.settings.enableSource(key, enabled)
        }
    }
    fun dismissAdultSource() { pendingAdultSource.value = null }
    fun confirmAdultSource() = task {
        sourceConsentMutation.withLock {
            val key = pendingAdultSource.value ?: return@withLock
            app.settings.confirmAdultSource(key)
            if (pendingAdultSource.value == key) pendingAdultSource.value = null
        }
    }
    fun choiceSetting(key: String, value: String) = task { app.settings.choice(key, value) }

    private fun continuationChapters(chapter: Release): List<Release> {
        if (offlineLanguage == null || sourceKey(chapter.mangaId) == "local") return selectedChapters()
        val complete = downloads.value.filter { it.completeReaderCopy }.mapTo(hashSetOf()) { it.releaseId }
        return selectReaderChapters(chapters.value.filter { it.id == chapter.id || it.id in complete })
    }

    fun nextChapter(chapter: Release): Release? =
        continuationChapters(chapter)
            .dropWhile { it.id != chapter.id }
            .drop(1)
            .firstOrNull { it.key != chapter.key && it.readable }

    internal fun advanceFromWebtoonTail(tail: Release, expected: Release, session: Int, allowGap: Boolean) {
        if (session != readerSession.value || !readerReady.value || !settings.value.continuousChapters) return
        val next = nextChapter(tail)?.takeIf { it.id == expected.id } ?: return
        if (!allowGap && settings.value.gapWarnings && ReaderContinuity.gap(tail, next) != null) return
        read(next, restart = true, completeOnly = offlineLanguage != null)
    }

    internal fun retreatFromWebtoonHead(head: Release, expected: Release, session: Int) {
        if (session != readerSession.value || !readerReady.value || !settings.value.continuousChapters) return
        val previous = previousChapter(head)?.takeIf { it.id == expected.id } ?: return
        read(previous, requestedPage = Int.MAX_VALUE, completeOnly = offlineLanguage != null)
    }

    fun scrollChapterPosition(chapter: Release, page: Int, fraction: Float, session: Int, flush: Boolean = false) {
        if (!readerReady.value || session != readerSession.value) return
        val previous = reader.value
        if (previous == null) return
        val chapterChanged = previous.id != chapter.id
        if (chapterChanged) {
            reader.value = chapter
            pageCount.value = chapter.pages
            readerWindowStart.value = ReaderWindowStart(session, chapter)
            readerFrame.value = null
            readerError.value = null
            readerRetryAllowed.value = true
            readerRetryAt.value = 0L
            readerSourceAction.value = false
        }
        readerPage.value = page
        pinReaderPages(readerCacheOwner, listOf(chapter to page))
        readerScroll.value = fraction.coerceIn(0f, 1f)
        rememberReaderCheckpoint(chapter, session)
        if (prefetchAnchor != (chapter.id to page)) prefetchAfter(chapter, page, acrossChapters = false)
        task {
            if (!flush && session != readerSession.value) return@task
            savePage(chapter, page, scroll = fraction.coerceIn(0f, 1f), preserveCompleted = true, flush = flush,
                // Exit may supersede a queued chapter transition. Reassert the accepted
                // destination without touching recency; an unchanged pointer is a no-op.
                continueUpdate = if (chapterChanged || flush) ContinueUpdate.Chapter else ContinueUpdate.None)
        }
    }

    suspend fun invalidateCachedPage(chapter: Release, page: Int) =
        withContext(Dispatchers.IO) {
            cachedReaderPage(chapter.id, page, readerDataSaver()).delete()
            val key = chapter.id to page
            if (!chapter.local && sourceKey(chapter.mangaId) != "local" && online())
                transientReaderRetries.add(key)
            else transientReaderRetries.remove(key)
            Unit
        }

    fun retryPage(manual: Boolean = true) {
        val chapter = reader.value ?: return
        val index = readerPage.value
        val session = readerSession.value
        val request = readerNavigation.value?.takeIf { it.session == session }?.request
        if (manual) resetPageRetries(chapter, index)
        if (pagedRetry?.isActive == true) return
        pagedRetry = viewModelScope.launch {
            if (session != readerSession.value || reader.value?.id != chapter.id) return@launch
            try {
                if (!readerReady.value) {
                    if (!online() && streamsReaderEntry(chapter, request))
                        throw ContentFailure("Reconnect before retrying this chapter.")
                    clearReaderManifest(chapter.id, readerDataSaver())
                    if (session == readerSession.value && reader.value?.id == chapter.id)
                        request?.let { read(it.copy(requireConnectionForFetch = true), preserveRetries = true) }
                    return@launch
                }
                preparePageRetry(chapter, index, manual)
                if (session == readerSession.value && reader.value?.id == chapter.id && readerPage.value == index)
                    page(index, requireConnection = true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (session == readerSession.value && reader.value?.id == chapter.id && readerPage.value == index) {
                    showReaderFailure(e)
                }
            }
        }
    }

    private fun showReaderFailure(error: Exception) {
        readerRetryAllowed.value = automaticRetryAllowed(error)
        readerRetryAt.value = retryAtMillis(error)
        readerSourceAction.value = requiresSourceAction(error)
        readerError.value = connectionMessage(error)
    }

    private fun fileTask(cancelMessage: () -> String = { "Import stopped." }, block: suspend () -> Unit) {
        if (localFileJob?.isCompleted == false) { notice.value = "A file operation is already running."; return }
        localFileJob = viewModelScope.launch {
            localFileStatus.value = "Preparing files…"
            try { block(); notice.value = "File operation completed" }
            catch (e: CancellationException) {
                notice.value = cancelMessage()
                throw e
            }
            catch (e: Exception) {
                error.value = connectionMessage(e)
            }
            finally { localFileStatus.value = null }
        }
    }
    fun importComic(uri: android.net.Uri, folder: Boolean) = fileTask {
        if (folder) LocalFiles.importFolder(app, uri) { localFileStatus.value = it }
        else LocalFiles.importArchive(app, uri) { localFileStatus.value = it }
        currentTab.value = 0
    }
    internal val exportPicker = ExportPickerState(savedState)

    internal fun beginComicExport(download: Download, usePreferredFolder: Boolean) {
        when {
            localFileJob?.isCompleted == false -> notice.value = "A file operation is already running."
            exportPicker.pending.value != null -> notice.value = "Finish choosing the current export destination first."
            usePreferredFolder -> exportComic(download.releaseId, null)
            !exportPicker.begin(download.releaseId, LocalFiles.exportName(download)) ->
                notice.value = "Finish choosing the current export destination first."
        }
    }

    internal fun completeComicExport(token: String, uri: android.net.Uri?) {
        val releaseId = exportPicker.consume(token) ?: return
        when {
            uri == null -> notice.value = "CBZ export cancelled."
            releaseId.isBlank() -> notice.value = "The export request was lost. Choose Export CBZ again. The selected document was not changed."
            localFileJob?.isCompleted == false ->
                notice.value = "Another file operation is running. The selected document was not changed; retry the export."
            else -> exportComic(releaseId, uri)
        }
    }

    internal fun comicExportPickerUnavailable(token: String) {
        if (exportPicker.consume(token) != null) notice.value = "No document picker is available. Choose an export folder or retry."
    }

    private fun exportComic(releaseId: String, uri: android.net.Uri?) {
        var destinationAccessed = false
        fileTask(cancelMessage = {
            if (destinationAccessed) "Export stopped. The export destination may be incomplete."
            else "Export stopped before writing to the destination."
        }) {
            val download = dao.download(releaseId)
                ?: throw ContentFailure("This download no longer exists. The selected document was not changed.")
            if (download.state != "Complete" || download.total <= 0)
                throw ContentFailure("This chapter is no longer complete. The selected document was not changed.")
            val tree = if (uri == null) {
                app.settings.flow.first().exportFolder.takeIf { it.isNotEmpty() }?.let(android.net.Uri::parse)
                    ?: throw ContentFailure("The preferred export folder is no longer selected. Retry the export.")
            } else null
            LocalFiles.export(app, download, uri, tree, onDestinationAccess = { destinationAccessed = true }) {
                localFileStatus.value = it
            }
        }
    }
    fun exportFolder(uri: android.net.Uri?) = task { app.settings.exportFolder(uri?.toString().orEmpty()) }
    fun cancelFileOperation() { localFileJob?.cancel() }

    private var compressionJob: Job? = null
    private val compressionStatus = MutableStateFlow(CompressionUiState())
    private val compressionRevision = MutableStateFlow(0)
    private val compressionTitles = combine(downloads, library, compressionRevision) { rows, books, _ ->
        withContext(Dispatchers.IO) {
            val titles = books.associateBy { it.id }
            rows.mapNotNull { row ->
                val pending = ChapterCompression.hasJournal(chapterStorageRoot(app, row.releaseId))
                if (row.canCompress || pending) row to pending else null
            }.groupBy { (row, _) -> row.mangaId }
                .map { (id, chapters) ->
                    val complete = chapters.map { (row, _) -> row }.filter { it.canCompress }
                    val compressed = complete.count { ChapterCompression.isCompressed(app, it.releaseId) }
                    val pending = chapters.count { (_, pending) -> pending }
                    CompressionTitle(id, titles[id]?.title ?: chapters.first().first.label, complete.size - compressed, compressed, pending)
                }.sortedBy { it.name.lowercase(java.util.Locale.ROOT) }
        }
    }
    private val Download.canCompress get() = state == "Complete" && total > 0 && done == total
    internal val compression = combine(compressionTitles, compressionStatus) { titles, status -> status.copy(titles = titles) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CompressionUiState())

    internal fun startCompression() {
        if (compressionJob?.isCompleted == false) return
        compressionJob = viewModelScope.launch {
            var saved = 0L
            var changed = 0
            var kept = 0
            var failed = 0
            var lastFailure: String? = null
            try {
                compressionStatus.value = CompressionUiState(running = true, message = "Checking downloaded chapters…")
                val rows = withContext(Dispatchers.IO) {
                    app.dao.observeDownloads().first().mapNotNull { row ->
                        val pending = ChapterCompression.hasJournal(chapterStorageRoot(app, row.releaseId))
                        if (pending || (row.canCompress && !ChapterCompression.isCompressed(app, row.releaseId)))
                            row to pending else null
                    }.sortedByDescending { (_, pending) -> pending }.map { (row, _) -> row }
                }
                compressionStatus.update { it.copy(total = rows.size) }
                for ((index, row) in rows.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    compressionStatus.update { it.copy(message = "Preparing ${row.label}…") }
                    try {
                        val result = ChapterCompression.compress(app, row.releaseId) { status ->
                            compressionStatus.update { it.copy(message = "${row.label} · $status") }
                        }
                        if (result.savedBytes > 0) {
                            saved += result.savedBytes
                            changed++
                        } else kept++
                    } catch (e: IOException) {
                        failed++
                        lastFailure = connectionMessage(e)
                        val stillPending = withContext(Dispatchers.IO) {
                            ChapterCompression.hasJournal(chapterStorageRoot(app, row.releaseId))
                        }
                        if (stillPending && e !is CompressionCleanupNeedsRepair) {
                            lastFailure = "Compression paused because ${row.label} still needs cleanup. $lastFailure"
                            break
                        }
                    } finally {
                        compressionStatus.update { it.copy(completed = index + 1) }
                    }
                }
                val summary = if (rows.isEmpty()) "No completed downloads need compression."
                else "$changed compressed · $kept kept as-is · $failed not completed · " +
                    "${android.text.format.Formatter.formatShortFileSize(app, saved)} saved."
                compressionStatus.update { it.copy(message = listOfNotNull(summary, lastFailure).joinToString(" ")) }
            } catch (e: CancellationException) {
                compressionStatus.update { it.copy(message = "Compression stopped. Completed replacements remain available offline.") }
                throw e
            } catch (e: Exception) {
                compressionStatus.update { it.copy(message = connectionMessage(e)) }
            } finally {
                compressionStatus.update { it.copy(running = false) }
                compressionRevision.update { it + 1 }
            }
        }
    }

    internal fun cancelCompression() { compressionJob?.cancel() }

    internal fun currentSearchSnapshot() =
        NavigationState(tab = 1, source = activeSource.value, query = query, filter = browseFilter.value, creator = creatorFilter)

    internal suspend fun saveSearch(name: String, state: NavigationState) {
        require(state.source in sourceNames) { "Choose a source first." }
        discovery.check(state.source)
        app.settings.saveSearch(SavedSearch(java.util.UUID.randomUUID().toString(), name.trim(), state))
        notice.value = "Search saved"
    }
    fun removeSavedSearch(id: String) = task { app.settings.removeSearch(id) }
    fun restoreSearch(saved: SavedSearch) = task {
        discovery.check(saved.navigation.source)
        pushScreen()
        selected.value = null
        setBrowseSource(saved.navigation.source)
        browseFilter.value = saved.navigation.filter
        creatorFilter = saved.navigation.creator
        search(saved.navigation.query, saved.navigation.creator)
        currentTab.value = 1
    }
    fun testSource(key: String) = task {
        if (!SourceConsentPolicy.canUseSourceTools(key, app.settings.flow.first())) {
            sourceStatus.value = sourceStatus.value + (key to "Check source settings before testing this catalog.")
            return@task
        }
        sourceStatus.value = sourceStatus.value + (key to "Checking native access…")
        try {
            val page = app.source.browse(key, "", 1, BrowseFilter(), null)
            sourceStatus.value = sourceStatus.value + (key to if (page.titles.isEmpty()) "Responded, but no titles were parsed. Access is not confirmed." else "Native catalog available · ${page.titles.size} titles returned")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { sourceStatus.value = sourceStatus.value + (key to connectionMessage(e)) }
    }

    fun resetSourceOrder() = task { app.settings.sources(selectableSourceNames.keys.joinToString(",")) }

    fun retryInterval(seconds: Int) = task { app.settings.retrySeconds(seconds) }

    fun downloadCandidates(choice: DownloadChoice, first: Int = 1, last: Int = Int.MAX_VALUE): List<Release> {
        val existing = downloads.value.associate { it.releaseId to it.state }
        return if (choice == DownloadChoice.RANGE) DownloadPolicy.range(selectedChapters(), existing, first, last)
        else DownloadPolicy.select(selectedChapters(), progress.value.filter { it.completed }.map { it.chapterKey }.toSet(), existing, choice)
    }

    fun downloadBatch(releases: List<Release>) {
        if (bulkStatus.value != null) return
        bulkStatus.value = "Preparing download queue…"
        bulkJob = task {
            try {
                val options = app.settings.flow.first()
                var queued = 0
                for (chapter in releases.distinctBy { it.id }) {
                    currentCoroutineContext().ensureActive()
                    val existing = dao.download(chapter.id)
                    if (
                        chapter.readable &&
                            existing?.state !in DownloadPolicy.activeStates + "Complete"
                    ) {
                        enqueueDownload(app, chapter, options)
                        queued++
                    }
                    bulkStatus.value = "Queued $queued / ${releases.size} chapters"
                }
                notice.value =
                    "$queued chapters queued. " +
                        if (options.wifi) "Downloads use an unmetered connection."
                        else "Downloads use your current connection."
            } finally {
                bulkStatus.value = null
            }
        }
    }

    fun pauseAll() = task {
        for (download in downloads.value.filter { it.state in DownloadPolicy.activeStates }) pause(
                download
            )
            .join()
    }

    fun resumeAll() = task {
        for (download in
            downloads.value.filter {
                it.state in listOf("Paused", "Failed", "Verification required", "Needs repair")
            }) resume(download).join()
    }

    private suspend fun savePage(
        chapter: Release,
        page: Int,
        completed: Boolean = false,
        scroll: Float = 0f,
        preserveCompleted: Boolean = false,
        flush: Boolean = false,
        continueUpdate: ContinueUpdate = ContinueUpdate.None,
    ) {
        readerProgressStore.save(chapter, page, completed, scroll, preserveCompleted, flush, continueUpdate)
    }

    fun pinReaderPages(owner: Any, pages: List<Pair<Release, Int>>) {
        if (reader.value == null) { ReaderCacheFiles.release(owner); ChapterFiles.releaseReader(owner); return }
        ChapterFiles.reading(owner, pages.map { it.first.id }, readerCacheOwner)
        ReaderCacheFiles.pin(owner, pages.flatMap { (chapter, page) ->
            listOf(true, false).map { saver -> cachedReaderPage(chapter.id, page, saver) }
        }, readerCacheOwner)
    }

    fun releaseReaderPages(owner: Any) { ReaderCacheFiles.release(owner); ChapterFiles.releaseReader(owner) }

    fun savePageImage(chapter: Release, page: Int) {
        if (!savingImage.compareAndSet(expect = false, update = true)) {
            notice.value = "Another page image is still being saved."
            return
        }
        viewModelScope.launch {
            val owner = Any()
            ChapterFiles.reading(owner, listOf(chapter.id))
            ReaderCacheFiles.pin(owner, listOf(true, false).map { saver ->
                cachedReaderPage(chapter.id, page, saver)
            })
            try {
                if (chapter.pages > 0 && page !in 0 until chapter.pages)
                    throw ContentFailure("This page is no longer available.")
                val source = localSavePageFile(chapter, page, originalOnly = true) ?: try {
                    // Data-saver pages are smaller than the source. Fetch the original page
                    // rather than reusing the visible data-saver copy when one is available.
                    pageFileFor(chapter, page, dataSaver = false, ignoreDownload = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (originalError: Exception) {
                    try {
                        localSavePageFile(chapter, page, originalOnly = false)
                            ?: pageFileFor(chapter, page, ignoreDownload = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (fallbackError: Exception) {
                        if (fallbackError !== originalError) fallbackError.addSuppressed(originalError)
                        throw fallbackError
                    }
                }
                val info = withContext(Dispatchers.IO) { ImageFormats.info(source) }
                    ?: throw ContentFailure("This page is not a readable image.")
                val title = dao.manga(chapter.mangaId)?.title.orEmpty()
                val image = SavedImages.save(
                    app,
                    source,
                    info,
                    SavedImages.Draft(
                        mangaId = chapter.mangaId,
                        releaseId = chapter.id,
                        mangaTitle = title,
                        chapterLabel = chapter.label,
                        page = page,
                    ),
                )
                try {
                    dao.putSavedImage(image)
                } catch (e: Exception) {
                    runCatching { SavedImages.delete(app, image) }
                    throw e
                }
                notice.value = "Saved page ${page + 1} to Pictures/${SavedImages.ALBUM}."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice.value = connectionMessage(e)
            } finally {
                ReaderCacheFiles.release(owner)
                ChapterFiles.releaseReader(owner)
                savingImage.value = false
            }
        }
    }

    fun deleteSavedImage(id: String) = task {
        if (!SavedImages.remove(app, dao, id)) return@task
        notice.value = "Saved image deleted. Chapter downloads were not changed."
    }

    fun pruneMissingSavedImages(notify: Boolean = false) {
        if (savingImage.value || savedImageCheck?.isActive == true) return
        savedImageCheck = task {
            val result = pruneMissingSavedImageReferences(dao) { SavedImages.presence(app, it) }
            uncheckedSavedImages.value = result.unchecked
            if (notify && result.removed > 0)
                notice.value =
                    "Removed ${result.removed} saved image ${if (result.removed == 1) "entry" else "entries"} that were deleted outside Komori."
        }
    }

    private suspend fun localSavePageFile(
        chapter: Release,
        page: Int,
        originalOnly: Boolean,
    ): File? =
        withContext(Dispatchers.IO) {
            val saver = settings.value.saver
            val mangadex = sourceKey(chapter.mangaId) == "mangadex"
            val download = dao.download(chapter.id)
            val downloadedIsOriginal = !mangadex || download?.dataSaver != true
            val repairPending = repairMarker(app, chapter.id, page).exists()
            val candidates = buildList {
                add(cachedReaderPage(chapter.id, page, false))
                if (!repairPending && (!originalOnly || downloadedIsOriginal))
                    add(pageFile(app, chapter.id, page))
                // Other sources ignore the data-saver manifest, so their saver cache is original.
                if ((!originalOnly || !saver || !mangadex) && saver)
                    add(cachedReaderPage(chapter.id, page, saver))
            }
            candidates.distinctBy { it.path }.firstOrNull { validImage(it) }
        }

    suspend fun pageFileFor(
        chapter: Release,
        page: Int,
        speculative: Boolean = false,
        dataSaver: Boolean = readerDataSaver(),
        ignoreDownload: Boolean = false,
        requireConnection: Boolean = false,
    ): File {
        val saver = dataSaver
        val session = readerSession.value
        val manifestKey = "${chapter.id}-$saver"
        val offlineOnly = readerInventory?.get(chapter.id)?.savedOnly == true ||
            readerNavigation.value?.request?.offline == true || !canStreamChapter(chapter)
        val imported = sourceKey(chapter.mangaId) == "local"
        val inventory = readerInventory?.takeIf { it.saver == saver }?.get(chapter.id)
        val inventoryUrls = inventory?.urls
        val deliveryKey = Triple(chapter.id, page, saver)
        val useSaved = !ignoreDownload && (chapter.id to page) !in transientReaderRetries
        // Disk hits must never queue behind an unrelated slow network request.
        val cached = withContext(Dispatchers.IO) {
            if (repairMarker(app, chapter.id, page).exists()) return@withContext null
            val offline = pageFile(app, chapter.id, page)
            val cachedPage = cachedReaderPage(chapter.id, page, saver)
            when {
                useSaved && validImage(offline) -> offline
                inventoryUrls != null && (pageManifests[manifestKey] ?: inventoryUrls).size != inventory.count -> null
                deliveryKey in staleReaderFiles -> null
                !offlineOnly && !imported && validImage(cachedPage) -> cachedPage.also { ReaderCacheAccess.touch(it) }
                else -> null
            }
        }
        if (cached != null) return cached
        val key = "${chapter.id}-$page"
        return imageFetch[(key.hashCode() and Int.MAX_VALUE) % imageFetch.size].withLock {
            withContext(Dispatchers.IO) {
                val downloaded = pageFile(app, chapter.id, page)
                if (useSaved && !repairMarker(app, chapter.id, page).exists() && validImage(downloaded)) {
                    return@withContext downloaded
                }
                // A missing or invalid file in a completed remote download is different from a transient decoder retry.
                if (useSaved && !speculative && !imported &&
                    dao.download(chapter.id)?.state == "Complete") {
                    ChapterFiles.locked(chapter.id) {
                        if (dao.download(chapter.id)?.state == "Complete" &&
                            !validImage(pageFile(app, chapter.id, page))) {
                            ChapterFiles.invalidate(chapter.id)
                            markPageForRepair(app, chapter.id, page)
                        }
                    }
                }
                val repairVersion = ChapterFiles.version(chapter.id)
                if (imported)
                    throw ContentFailure("This local page is unavailable. Import the comic again to restore its files.")
                if (offlineOnly)
                    throw ContentFailure("This saved page is unavailable. Repair the download to restore it.")
                val cacheDir = File(app.cacheDir, "reader").apply { mkdirs() }
                val target = cachedReaderPage(chapter.id, page, saver)
                val currentCount = (pageManifests[manifestKey] ?: inventoryUrls)?.size
                if (inventoryUrls != null && currentCount != inventory.count)
                    throw ContentFailure("The page count changed. Reopen the chapter before reading it.")
                if (deliveryKey !in staleReaderFiles && validImage(target) && !repairMarker(app, chapter.id, page).exists()) {
                    ReaderCacheAccess.touch(target)
                    return@withContext target
                }
                val checkConnection = requireConnection || readerNavigation.value?.request?.requireConnectionForFetch == true
                fun requireOnline() {
                    if (checkConnection && !online()) throw ReaderConnectionRequired("Reconnect before loading this page.")
                }
                requireOnline()
                val retryKey = "$key-${saver}"
                if (!speculative) pageRetries.check(retryKey)
                val manifestSnapshot = manifestMutation.withLock {
                    val liveInventory = readerInventory?.takeIf { it.saver == saver }?.get(chapter.id)
                    Triple(manifestInvalidations[manifestKey], pageManifests[manifestKey] ?: liveInventory?.urls,
                        liveInventory?.takeIf { it.urls != null }?.count)
                }
                var revision = manifestSnapshot.first
                fun checkPublication() {
                    if (readerSession.value != session) throw CancellationException()
                    if (revision != manifestInvalidations[manifestKey]) throw SupersededPageDelivery()
                }
                try {
                    val pageUrls = manifestSnapshot.second ?: run {
                        requireOnline()
                        val fetched = manifestFor(chapter.id, saver, requireConnection = checkConnection)
                        manifestMutation.withLock {
                            val committed = pageManifests[manifestKey]
                            if (committed == null && revision != manifestInvalidations[manifestKey]) throw SupersededPageDelivery()
                            revision = manifestInvalidations[manifestKey]
                            committed ?: fetched
                        }
                    }
                    if (manifestSnapshot.third?.let { it != pageUrls.size } == true)
                        throw ContentFailure("The page count changed. Reopen the chapter before reading it.")
                    val url =
                        pageUrls.getOrNull(page)
                            ?: throw ContentFailure(
                                "Page is no longer available. Reopen the chapter."
                            )
                    val temporary = storageOperation {
                        ReaderCacheFiles.temporary(cacheDir)
                    }
                    try {
                        try {
                            imageConnections.withPermit {
                                requireOnline()
                                (pageSource ?: app.source).transferPage(chapter.id, url, temporary)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            if (!speculative && e !is ReaderConnectionRequired) manifestMutation.withLock {
                                checkPublication()
                                if (mayRefreshPageDelivery(e)) failedDeliveries[deliveryKey] = FailedDelivery(pageUrls, session)
                                else failedDeliveries.remove(deliveryKey)
                            }
                            throw e
                        }
                        coroutineContext.ensureActive()
                        if (useSaved && !speculative && repairMarker(app, chapter.id, page).exists())
                            ChapterFiles.locked(chapter.id) {
                                val saved = dao.download(chapter.id)
                                val manifest = File(downloaded.parentFile, "manifest")
                                val matches = saved != null && saved.dataSaver == saver && saved.total == pageUrls.size &&
                                    saved.state !in DownloadPolicy.activeStates &&
                                    readRepairManifestMatches(manifest, sourceKey(chapter.id), pageUrls)
                                if (
                                    ChapterFiles.version(chapter.id) == repairVersion &&
                                        matches &&
                                        pageFile(app, chapter.id, page) == downloaded &&
                                        repairMarker(app, chapter.id, page).exists()
                                ) {
                                    val repaired =
                                        File.createTempFile(
                                            "repair-",
                                            ".part",
                                            downloaded.parentFile,
                                        )
                                    try {
                                        storageOperation {
                                            temporary.copyTo(repaired, overwrite = true)
                                        }
                                        coroutineContext.ensureActive()
                                        manifestMutation.withLock {
                                            checkPublication()
                                            if (!repaired.renameTo(downloaded))
                                                throw StorageFailure("Could not repair the downloaded page.")
                                            writePageDigest(downloaded)
                                            repairMarker(app, chapter.id, page).delete()
                                            reconcileDownload(app, chapter.id)
                                        }
                                    } finally {
                                        repaired.delete()
                                    }
                                }
                            }
                        manifestMutation.withLock {
                            checkPublication()
                            ReaderCacheFiles.publish(temporary, target, settings.value.readerCacheMb.toLong() * 1024 * 1024)
                            staleReaderFiles.remove(deliveryKey)
                            if (!speculative) failedDeliveries.remove(deliveryKey)
                        }
                        target
                    } finally {
                        ReaderCacheFiles.discard(temporary)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (speculative || e is SupersededPageDelivery || e is ReaderConnectionRequired) throw e
                    throw manifestMutation.withLock {
                        checkPublication()
                        pageRetries.failed(retryKey, e)
                    }
                }
            }
        }
    }

    private fun readRepairManifestMatches(file: File, source: String, urls: List<String>): Boolean =
        runCatching {
            file.isFile && file.length() <= 2L * 1024 * 1024 &&
                file.readText().let { it == PageContentIdentity.manifest(source, urls) || PageContentIdentity.legacyCompatible(source, it, urls) }
        }.getOrDefault(false)

    private suspend fun loadPage(chapter: Release, page: Int, requireConnection: Boolean = false) {
        val session = readerSession.value
        readerFrame.value = null
        readerError.value = null
        readerRetryAllowed.value = true
        readerRetryAt.value = 0L
        readerSourceAction.value = false
        val file = pageFileFor(chapter, page, requireConnection = requireConnection)
        currentCoroutineContext().ensureActive()
        if (session != readerSession.value || reader.value?.id != chapter.id || readerPage.value != page) return
        readerFrame.value = ReaderFrame(file, chapter.id, page, session)
        if (settings.value.detectWebtoon && preferences.value.none { it.mangaId == chapter.mangaId && it.readerMode.isNotEmpty() }) {
            val dimensions = withContext(Dispatchers.IO) { ImageFormats.info(file) }
            if (dimensions != null && dimensions.height.toLong() > dimensions.width * 3L)
                titleReaderMode("webtoon")
        }
        prefetchAfter(chapter, page)
    }

    fun prefetchAfter(chapter: Release, page: Int, acrossChapters: Boolean = true) {
        if (reader.value?.id != chapter.id || page != readerPage.value) return
        val anchor = chapter.id to page
        if (prefetchAnchor == anchor && prefetchJob?.isActive == true) return
        prefetchJob?.cancel()
        prefetchAnchor = anchor
        val session = readerSession.value
        val count = settings.value.preloadPages.coerceIn(0, 10)
        prefetchJob = viewModelScope.launch {
            try {
                if (count == 0) return@launch
                pageFileFor(chapter, page, speculative = true)
                prefetchReaderPages(chapter, page, count,
                    nextChapter = { current ->
                        if (!acrossChapters || !settings.value.continuousChapters || readerSession.value != session) null
                        else nextChapter(current)?.takeUnless {
                            settings.value.gapWarnings && ReaderContinuity.gap(current, it) != null
                        }
                    },
                    resolve = { resolveChapter(it, speculative = true, session = session) },
                    fetch = { target, nextPage -> pageFileFor(target, nextPage, speculative = true); Unit },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Speculation never changes the visible page or its error state.
            }
        }
    }

    fun scrollPosition(chapter: Release, page: Int, fraction: Float) {
        if (!readerReady.value || reader.value?.id != chapter.id) return
        readerPage.value = page
        pinReaderPages(readerCacheOwner, listOf(chapter to page))
        readerScroll.value = fraction.coerceIn(0f, 1f)
        rememberReaderCheckpoint(chapter)
        if (prefetchAnchor != (chapter.id to page)) prefetchAfter(chapter, page)
        task {
            savePage(chapter, page, scroll = fraction.coerceIn(0f, 1f), preserveCompleted = true)
        }
    }

    fun page(index: Int, requireConnection: Boolean = false) {
        val chapter = reader.value ?: return
        if (!readerReady.value || index !in 0 until pageCount.value) return
        prefetchJob?.cancel()
        prefetchAnchor = null
        pageJob?.cancel()
        readerFrame.value = null
        readerPage.value = index
        pinReaderPages(readerCacheOwner, listOf(chapter to index))
        readerScroll.value = 0f
        rememberReaderCheckpoint(chapter)
        pageJob =
            viewModelScope.launch {
                try {
                    savePage(chapter, index, preserveCompleted = true)
                    loadPage(chapter, index, requireConnection)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    readerRetryAllowed.value = automaticRetryAllowed(e)
                    readerRetryAt.value = retryAtMillis(e)
                    readerSourceAction.value = requiresSourceAction(e)
                    readerError.value = connectionMessage(e)
                }
            }
    }

    private var finishingSession: Int? = null

    fun finishChapter(allowGap: Boolean = false): Job {
        val session = readerSession.value
        val chapter = reader.value
        return task {
            if (chapter == null || !readerReady.value || session != readerSession.value || reader.value?.id != chapter.id ||
                finishingSession == session || readerGapTarget.value != null) return@task
            val next = nextChapter(chapter)
            if (!allowGap && settings.value.gapWarnings && next != null && ReaderContinuity.gap(chapter, next) != null) {
                readerGapTarget.value = next
                return@task
            }
            finishingSession = session
            try {
                // Advancing is navigation, not evidence of a rendered final page.
                if (session != readerSession.value || reader.value?.id != chapter.id) return@task
                if (next != null) read(next, restart = true, completeOnly = offlineLanguage != null)
                else {
                    closeReader()
                    notice.value = "You're caught up with the available chapters."
                }
            } finally {
                if (finishingSession == session) finishingSession = null
            }
        }
    }

    internal fun completeRenderedPage(frame: ReaderFrame, rendererActive: () -> Boolean = { true }): Job? {
        val chapter = reader.value ?: return null
        if (chapter.id != frame.releaseId || frame.page != chapter.pages - 1 ||
            readerFrame.value !== frame || readerPage.value != frame.page ||
            readerError.value != null || !rendererActive()) return null
        return acceptRenderedEnd(chapter, frame.session)
    }

    internal fun completeVisibleChapter(chapter: Release, session: Int, onPersisted: () -> Unit): Job? =
        acceptRenderedEnd(chapter, session, onPersisted)

    private fun acceptRenderedEnd(chapter: Release, session: Int, onPersisted: () -> Unit = {}): Job? {
        if (!readerReady.value || !hasReaderEnd(chapter, session) || reader.value?.mangaId != chapter.mangaId) return null
        // Proof was current when delivered. Do not retract it if the reader advances
        // while Room is busy; callbacks delivered after a frame/session change fail above.
        return task {
            readerProgressStore.completeWithoutMovingCheckpoint(chapter)
            onPersisted()
        }
    }

    fun navigateReader(delta: Int) {
        val chapter = reader.value ?: return
        val count = pageCount.value
        val page = readerPage.value
        if (!readerReady.value || count <= 0 || readerGapTarget.value != null) return
        if (delta < 0 && page == 0) previousChapter()
        else if (delta > 0 && page + 1 >= count) finishChapter()
        else {
            val override = preferences.value.find { it.mangaId == chapter.mangaId }?.readerMode.orEmpty()
            val mode = ReadingMode.resolve(override, settings.value.webtoon, settings.value.rtl)
            if (mode == ReadingMode.WEBTOON) jumpTo(chapter, page + delta) else page(page + delta)
        }
    }

    override fun onCleared() {
        disposeReader()
        super.onCleared()
    }

    fun closeReader() {
        disposeReader()
        persistNavigation()
    }

    private fun disposeReader() {
        cancelReadEntry()
        pagedRetry?.cancel()
        deliveryRefreshes.cancel()
        failedDeliveries.clear()
        deliveryRevisions.value = emptyMap()
        webtoonCheckpoint?.takeIf { it.first == readerSession.value }?.second?.invoke()
        webtoonCheckpoint = null
        readerSession.value += 1
        readerReady.value = false
        readerWindowStart.value = null
        readerGapTarget.value = null
        prefetchJob?.cancel()
        prefetchAnchor = null
        pageJob?.cancel()
        manifestRequests.cancel()
        readerInventory = null
        foregroundReaderTitle = null
        readerNavigation.value = null
        transientReaderRetries.clear()
        reader.value = null
        ReaderCacheFiles.releaseGroup(readerCacheOwner); ChapterFiles.releaseReaders(readerCacheOwner)
        ChapterFiles.endReaderSession(readerCacheOwner)
        readerFrame.value = null
    }

    fun download(chapter: Release) = task {
        if (!chapter.readable) {
            notice.value = "This release does not provide downloadable pages."
            return@task
        }
        enqueueDownload(app, chapter, settings.value)
        notice.value =
            if (settings.value.wifi) "Queued. Downloads start on an unmetered connection."
            else "Chapter queued for download."
    }

    fun pause(download: Download) = task { stopDownload(download, "Paused") }

    private suspend fun stopDownload(download: Download, state: String) = downloadCoordinator.stop(download, state)

    fun cancelDownload(download: Download) = task {
        if (download.state == "Complete") return@task
        stopDownload(download, "Cancelled")
    }

    fun moveDownload(download: Download, step: Int? = null) = task {
        downloadCoordinator.move(download, step)
        notice.value = "Queue order updated. The current chapter finishes first."
    }

    fun resume(download: Download) = task {
        dao.chapter(download.releaseId)?.release()?.let { enqueueDownload(app, it, settings.value) }
    }

    fun deleteDownload(download: Download) = task { downloadCoordinator.delete(download) }

    private fun persistNavigation() {
        val request = readerNavigation.value?.request
        savedState["navigation"] = NavigationState(
            tab = currentTab.value, source = activeSource.value, query = searchQuery.value, filter = browseFilter.value,
            title = request?.chapter?.mangaId ?: selected.value?.id.orEmpty(),
            reader = request?.chapter?.id.orEmpty(), page = request?.index ?: 0, creator = activeCreator.value,
            readerDestination = request?.destination ?: ReaderDestination.CHECKPOINT,
            readerOffline = request?.offline, readerFraction = request?.fraction,
            readerCompleteOnly = request?.completeOnly == true,
        ).encode()
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun observeNavigation() {
        viewModelScope.launch {
            combine(currentTab, activeSource, searchQuery, browseFilter, selected) { _, _, _, _, _ -> Unit }
                .combine(activeCreator) { _, _ -> Unit }
                .debounce(150).collect { persistNavigation() }
        }
    }

    init {
        viewModelScope.launch {
            downloads.collect { saved ->
                readerCatalog?.takeIf { it.titleId == selected.value?.id }?.let { chapters.value = it.project(saved) }
            }
        }
        viewModelScope.launch {
            discovery.sources.collect { keys ->
                val previous = allowedDiscoverySources.value
                val revoked = previous.orEmpty().toSet() - keys.toSet()
                allowedDiscoverySources.value = keys
                if (revoked.isNotEmpty()) {
                    authorCatalogCache.keys.removeAll { context -> context.creators.any { sourceKey(it.id) in revoked } }
                    history.removeAll { it.tab == 1 && it.title == null && it.source in revoked }
                    canNavigateBack.value = history.isNotEmpty()
                    if (activeSource.value in revoked) {
                        searchJob?.cancel()
                        clearRevokedBrowse(report = currentTab.value == 1 && selected.value == null)
                    }
                }
                authorContext?.takeIf { creators ->
                    previous == null || creators.any { (sourceKey(it.id) in previous) != (sourceKey(it.id) in keys) }
                }?.let { updateAuthorWorks(it, authorSort, authorWorkFilter, accessChanged = true) }
            }
        }
        viewModelScope.launch {
            try {
                NavigationState.decode(savedState["navigation"])?.let { restoreNavigation(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = connectionMessage(e)
            } finally {
                navigationRestored.value = true
            }
            observeNavigation()
        }
    }

    private suspend fun restoreNavigation(restored: NavigationState) {
        app.settings.flow.first()
        currentTab.value = restored.tab
        setBrowseSource(restored.source.takeIf { it in sourceNames }.orEmpty())
        browseNeedsReload = activeSource.value.isNotEmpty()
        browseFilter.value = restored.filter
        searchQuery.value = restored.query
        query = restored.query
        creatorFilter = restored.creator
        activeCreator.value = restored.creator
        val title = restored.title.takeIf { it.isNotEmpty() }?.let { dao.manga(it) } ?: return
        selected.value = title
        val rows = dao.chapters(title.id).map { it.release() }
        val release = restored.reader.takeIf { it.isNotEmpty() }?.let { dao.chapter(it)?.release() }
        if (release == null || release.mangaId != title.id) {
            if (restored.readerOffline == true) notice.value = "The saved chapter is no longer available offline."
            else open(title)
            return
        }
        val saved = dao.observeDownloads().first()
        val downloaded = saved.firstOrNull { it.releaseId == release.id }
        val offline = restored.readerOffline ?: (downloaded?.completeReaderCopy == true && !online())
        val imported = sourceKey(title.id) == "local"
        val active = activeFeedReleases(rows, dao.feeds(title.id))
        showReaderCatalog(ReaderCatalog(title.id, active, rows, offline && !imported), saved)
        if (offline) {
            if (chapters.value.none { it.id == release.id } && !imported) {
                notice.value = "The saved chapter is no longer available offline."
                return
            }
            offlineLanguage = release.language
            chapterStatus.value = "Saved chapter list · Offline"
        }
        read(ReadRequest(chapters.value.find { it.id == release.id } ?: release, offline,
            restored.readerDestination, restored.page, restored.readerFraction, completeOnly = restored.readerCompleteOnly))
    }
}
