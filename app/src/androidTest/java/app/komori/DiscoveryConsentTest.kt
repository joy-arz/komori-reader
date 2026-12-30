package app.komori

import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import app.komori.ui.*
import coil.ImageLoader
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.SuccessResult
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiscoveryConsentTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
    private val original = Manga("original", "Original", "", "")
    private val title = Manga(sourceId("zap", "/gallery/91/"), "Fixture", "", "")
    private val creator = Creator(sourceId("zap", "/artist/fixture/"), "Fixture creator", "artist")

    @Test fun chapterCheckRevocationKeepsBaselineAndBlocksNextRequestUntilReapproved() = runBlocking<Unit> {
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val allowed = approved().copy(libraryCheckHours = 12)
        val settings = MutableStateFlow(allowed)
        val access = libraryCheckAccess(settings, manual = false)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val second = title.copy(id = sourceId("zap", "/gallery/92/"))
        try {
            for (book in listOf(title, second)) {
                db.dao().putManga(book)
                db.dao().putShelf(Shelf(book.id, saved = true))
            }
            db.dao().saveFeed(title.id, "en", emptyList())
            val before = db.dao().feed(title.id, "en")
            val pending = async {
                runCatching {
                    refreshSavedChapters(db, access, title.id, allowed) {
                        entered.complete(Unit)
                        withContext(NonCancellable) { release.await() }
                        emptyList()
                    }
                }.exceptionOrNull()
            }
            withTimeout(5000) { entered.await() }
            settings.value = allowed.copy(enabledSources = "")
            release.complete(Unit)
            assertTrue(withTimeout(5000) { pending.await() } is DiscoveryDenied)
            assertEquals(before, db.dao().feed(title.id, "en"))
            assertTrue(runCatching {
                refreshSavedChapters(db, access, second.id, allowed) { error("A revoked source cannot be fetched") }
            }.exceptionOrNull() is DiscoveryDenied)
            assertTrue(db.dao().observeLibraryUpdates().first().isEmpty())
            settings.value = allowed
            refreshSavedChapters(db, access, second.id, allowed) { emptyList() }
            assertNotNull(db.dao().feed(second.id, "en"))
        } finally {
            release.complete(Unit)
            db.close()
        }
    }

    @Test fun freshSettingsBlockDisabledMigrationDestination() = runBlocking {
        for (denied in listOf(Settings(), Settings(enabledSources = "zap"), Settings(adultSourcesConfirmed = true),
            approved().copy(preferencesUnavailable = true), Settings(enabledSources = ""))) {
            val settings = MutableStateFlow(denied)
            val fake = Requests()
            val vm = onMain { MigrationViewModel(app, fake, settings) }
            try {
                val destinations = withTimeout(5000) { vm.destinations.first { it != null }.orEmpty() }
                onMain { vm.begin(original) }
                assertTrue(vm.state.value.sourceKey.isEmpty() || vm.state.value.sourceKey in destinations)
                assertFalse("zap" in destinations)
                onMain { vm.edit(sourceKey = "zap"); vm.search() }
                withTimeout(5000) { vm.state.first { !it.loading && it.error != null } }
                assertEquals("Disallowed migration destination must not be contacted", 0, fake.browseCalls)
                assertEquals(0, fake.detailCalls)
                assertEquals(0, fake.chapterCalls)
            } finally { onMain { vm.viewModelScope.cancel() } }
        }
    }

    @Test fun freshSettingsBlockCatalogForRestoredFollow() = runBlocking {
        val settings = MutableStateFlow(Settings())
        val restored = creator.copy(id = sourceId("zap", "/artist/${UUID.randomUUID()}/"))
        BackupRepository(app.database).restore(
            MetadataBackup(1, "test", emptyList(), emptyList(), emptyList(), emptyList(), listOf(restored), emptyList()), false,
        )
        var calls = 0
        val vm = onMain {
            ReaderViewModel(app, { _, _, _ -> calls++; BrowsePage(listOf(title), false) },
                SavedStateHandle(), discoverySettings = settings)
        }
        try {
            val follows = withTimeout(5000) { vm.creators.first { restored in it } }
            onMain { vm.showAuthorWorks(follows.filter { it == restored }) }
            withTimeout(5000) { vm.authorFeed.first { !it.loading && it.context == listOf(restored.id) } }
            assertEquals("A restored follow does not grant catalog access", 0, calls)
            assertTrue(restored in vm.creators.value)
        } finally {
            onMain { vm.viewModelScope.cancel() }
            app.dao.removeCreator(restored.id)
        }
    }

    @Test fun migrationApprovesSearchAndChaptersButCancelsRevokedDetailsAndDropsResults() = runBlocking {
        val settings = MutableStateFlow(approved())
        val fake = Requests()
        val vm = onMain { MigrationViewModel(app, fake, settings) }
        try {
            withTimeout(5000) { vm.destinations.first { "zap" in it.orEmpty() } }
            onMain { vm.begin(original); vm.search() }
            withTimeout(5000) { vm.state.first { it.results == listOf(title) } }
            onMain { vm.select(title) }
            withTimeout(5000) { vm.state.first { it.selected == title } }
            assertEquals(1, fake.browseCalls)
            assertEquals(1, fake.detailCalls)
            assertEquals(1, fake.chapterCalls)

            fake.holdDetails = true
            onMain { vm.select(title) }
            withTimeout(5000) { fake.entered.await() }
            settings.value = approved().copy(enabledSources = "")
            withTimeout(5000) { fake.cancelled.await(); vm.state.first { it.results.isEmpty() && !it.loading } }
            assertTrue(vm.state.value.results.isEmpty())
            fake.release.complete(Unit)
            withTimeout(5000) { fake.returned.await() }
            onMain { vm.search(more = true); vm.select(title) }
            assertTrue(vm.state.value.results.isEmpty())
            assertNull(vm.state.value.selected)
            assertTrue(vm.state.value.targets.isEmpty())
            assertEquals(1, fake.browseCalls)
            assertEquals(2, fake.detailCalls)
            assertEquals(1, fake.chapterCalls)
        } finally {
            fake.release.complete(Unit)
            onMain { vm.viewModelScope.cancel() }
        }
    }

    @Test fun authorPaginationCancelsAndReapprovalStartsWithAnEmptyCatalog() = runBlocking {
        val settings = MutableStateFlow(approved())
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val late = title.copy(id = sourceId("zap", "/gallery/99/"), title = "Late work")
        val calls = mutableListOf<Int>()
        val vm = onMain {
            ReaderViewModel(app, { _, page, _ ->
                calls += page
                if (page == 2) {
                    entered.complete(Unit)
                    try { awaitCancellation() } catch (_: CancellationException) {
                        cancelled.complete(Unit)
                        withContext(NonCancellable) { release.await(); returned.complete(Unit) }
                    }
                    BrowsePage(listOf(late), false)
                } else BrowsePage(listOf(title), true)
            }, SavedStateHandle(), discoverySettings = settings)
        }
        try {
            onMain { vm.showAuthorWorks(listOf(creator)) }
            withTimeout(5000) { vm.authorFeed.first { !it.loading && it.items == listOf(title) } }
            onMain { vm.loadAuthorWorks() }
            withTimeout(5000) { entered.await() }
            settings.value = approved().copy(enabledSources = "")
            withTimeout(5000) { cancelled.await(); vm.authorFeed.first { !it.loading && it.items.isEmpty() } }
            release.complete(Unit)
            withTimeout(5000) { returned.await() }
            onMain { vm.loadAuthorWorks(); vm.retryAuthorMetadata() }
            assertEquals(listOf(1, 2), onMain { calls.toList() })
            assertTrue(vm.authorFeed.value.items.isEmpty())
            settings.value = approved()
            withTimeout(5000) { vm.authorFeed.first { !it.loading && it.items == listOf(title) } }
            assertEquals(listOf(1, 2, 1), onMain { calls.toList() })
        } finally {
            release.complete(Unit)
            onMain { vm.viewModelScope.cancel() }
        }
    }

    @Test fun creatorScopedDiscoverAndDisabledTitleDetailsNeverReachAdapter() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            throw java.io.IOException("Fixture must never call network")
        }.build()
        val settings = MutableStateFlow(Settings(adultSourcesConfirmed = true))
        val vm = onMain { ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), discoverySettings = settings) }
        try {
            onMain { vm.browseCreator(creator) }
            withTimeout(5000) { combine(vm.loading, vm.error) { loading, error -> !loading && error != null }.first { it } }
            onMain { vm.search(more = true); vm.retryBrowseMetadata(); vm.loadTags(); vm.open(title) }
            withTimeout(5000) { vm.chapterStatus.first { it.contains("Saved chapters only") } }
            withTimeout(5000) { vm.tagsLoading.first { !it } }
            assertEquals(0, calls.get())
            assertTrue(vm.results.value.isEmpty())
        } finally {
            onMain { vm.viewModelScope.cancel() }
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(title.id))
        }
    }

    @Test fun authorEnrichmentDoesNotRunWhenDeniedAndRunsOnceWhenApproved() = runBlocking {
        val catalog = AtomicInteger()
        val details = AtomicInteger()
        val source = "asura"
        val author = Creator(sourceId(source, "/author/fixture"), "Author", "author")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val html = if (request.url.encodedPath == "/browse/comics") {
                catalog.incrementAndGet()
                """<a href="/comics/fixture"><img src="/cover.png" alt="Fixture"></a>"""
            } else {
                assertEquals("/comics/fixture", request.url.encodedPath)
                details.incrementAndGet()
                """<h1>Enriched</h1><a itemprop="genre" href="/browse/comics?genres=action">Action</a>"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(html.toResponseBody()).build()
        }.build()
        val settings = MutableStateFlow(Settings(enabledSources = ""))
        val vm = onMain { ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), discoverySettings = settings) }
        try {
            onMain { vm.showAuthorWorks(listOf(author), workFilter = AuthorWorkFilter(tags = "Action")) }
            withTimeout(5000) { vm.authorFeed.first { it.context == listOf(author.id) && !it.loading } }
            assertEquals(0, catalog.get())
            assertEquals(0, details.get())
            settings.value = Settings(enabledSources = source)
            withTimeout(5000) { vm.authorFeed.first { !it.loading && it.items.singleOrNull()?.title == "Enriched" } }
            assertEquals(1, catalog.get())
            assertEquals(1, details.get())
        } finally { onMain { vm.viewModelScope.cancel() } }
    }

    @Test fun authorCheckRevokedWhileWaitingForRoomDoesNotPublishCatalog() = runBlocking {
        val settings = MutableStateFlow(approved())
        val access = DiscoveryAccess(settings)
        val executor = Executors.newSingleThreadExecutor()
        val submitted = AtomicReference<CompletableDeferred<Unit>?>(null)
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java)
            .setTransactionExecutor { task ->
                executor.execute(task)
                submitted.getAndSet(null)?.complete(Unit)
            }.build()
        val release = CountDownLatch(1)
        try {
            val dao = db.dao()
            val previous = CreatorSnapshot(creator.id, "[]", 1)
            dao.putCreator(creator)
            dao.putCreatorSnapshot(previous)
            val queued = CompletableDeferred<Unit>()
            var calls = 0
            val browse: suspend () -> BrowsePage = {
                if (++calls == 1) {
                    // The initial snapshot read has finished. Block the upcoming publication.
                    executor.execute { check(release.await(10, TimeUnit.SECONDS)) }
                    submitted.set(queued)
                }
                BrowsePage(listOf(title), false)
            }
            val failure = coroutineScope {
                val refresh = async { runCatching { refreshAuthorCatalog(db, access, creator, browse = browse) }.exceptionOrNull() }
                try {
                    withTimeout(5000) { queued.await() }
                    settings.value = approved().copy(enabledSources = "")
                } finally {
                    release.countDown()
                }
                withTimeout(5000) { refresh.await() }
            }
            assertEquals(1, calls)
            assertNull("Revoked discovery must not persist the title", dao.manga(title.id))
            assertTrue(dao.observeLibraryUpdates().first().isEmpty())
            assertEquals(previous, dao.creatorSnapshot(creator.id))
            assertTrue(failure is DiscoveryDenied)

            settings.value = approved()
            refreshAuthorCatalog(db, access, creator, browse = browse)
            assertEquals(2, calls)
            assertEquals(title, dao.manga(title.id))
            assertEquals(title.id, dao.observeLibraryUpdates().first().single().mangaId)
            assertEquals(setOf(title.id),
                AuthorBaseline.decode(requireNotNull(dao.creatorSnapshot(creator.id)).titleIds).known)
        } finally {
            release.countDown()
            db.close()
            executor.shutdownNow()
        }
    }

    @Test fun markAllReadUsesCachedFeedAfterRevocationAndRefreshesAfterReapproval() = runBlocking {
        val book = Manga(UUID.randomUUID().toString(), "Selected title", "", "")
        fun chapter(number: String): Chapter {
            val id = UUID.randomUUID().toString()
            return Chapter(id, book.id, JSONObject().put("id", id)
                .put("attributes", JSONObject().put("chapter", number).put("pages", 4).put("translatedLanguage", "en"))
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id))).toString())
        }
        val cached = chapter("1")
        val remote = chapter("2")
        val response = JSONObject().put("offset", 0).put("total", 1).put("data", JSONArray().put(JSONObject(remote.json)))
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/manga/${book.id}/feed", request.url.encodedPath)
            calls.incrementAndGet()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(response.toString().toResponseBody()).build()
        }.build()
        val allowed = Settings(enabledSources = "mangadex")
        val settings = MutableStateFlow(allowed)
        val vm = onMain { ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), discoverySettings = settings) }
        val dao = app.dao
        try {
            dao.putManga(book)
            dao.putTitlePreferences(TitlePreferences(book.id, language = "en"))
            dao.saveFeed(book.id, "en", listOf(cached))
            val before = dao.feed(book.id, "en")
            withTimeout(5000) { vm.discoverySources.first { "mangadex" in it.orEmpty() } }

            settings.value = allowed.copy(enabledSources = "")
            onMain { vm.batchTitles(listOf(book), "Mark all read") }.join()
            assertEquals("A stale selection must not call a disabled source", 0, calls.get())
            assertEquals(before, dao.feed(book.id, "en"))
            assertEquals(true, dao.progress(cached.id)?.completed)
            assertNull(dao.progress(remote.id))
            assertEquals("Mark all read · 1 of 1 titles · 1 cached only", vm.notice.value)

            settings.value = allowed
            onMain { vm.batchTitles(listOf(book), "Mark all read") }.join()
            assertEquals(1, calls.get())
            assertEquals(JSONArray().put(remote.id).toString(), dao.feed(book.id, "en")?.releaseIds)
            assertEquals(true, dao.progress(remote.id)?.completed)
        } finally {
            onMain { vm.viewModelScope.cancel() }
            dao.resetProgress(book.id)
            app.database.openHelper.writableDatabase.apply {
                for (table in listOf("shelf", "chapter_index", "chapters", "chapter_feeds", "chapter_preferences"))
                    execSQL("DELETE FROM $table WHERE mangaId = ?", arrayOf(book.id))
                execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun bulkTitleDownloadsRespectRestoredDisabledUnavailableAndStaleSelections() = runBlocking {
        withReaderFixture { f ->
            val before = f.dao.feed(f.book.id, "en")
            // A restored title and its chapter/progress records do not restore consent.
            for (denied in listOf(Settings(), f.approved.copy(preferencesUnavailable = true),
                f.approved.copy(enabledSources = ""))) {
                f.settings.value = denied
                f.download(f.book)
                assertEquals("Denied bulk title selection contacted the source", 0, f.feeds.get())
                assertEquals(before, f.dao.feed(f.book.id, "en"))
                assertNull(f.dao.chapter(f.fresh.id))
                assertTrue(f.dao.shelf(f.book.id)?.saved == true)
                assertTrue(f.dao.progress(f.cached.id)?.completed == true)
                assertTrue(f.dao.observeDownloads().first().isEmpty())
                assertTrue(f.vm.notice.value.orEmpty().contains("source is disabled"))
            }
            withTimeout(5000) { onMain { f.vm.batchTitles(listOf(f.book), "Like") }.join() }
            assertTrue(f.dao.shelf(f.book.id)?.liked == true)
            assertEquals(0, f.feeds.get())
            f.approve()
            val stale = f.vm.library.value.single { it.id == f.book.id }
            f.revoke()
            f.download(stale)
            assertEquals(0, f.feeds.get())
            assertEquals(before, f.dao.feed(f.book.id, "en"))
            f.approve()
            f.download(f.book)
            assertEquals(1, f.feeds.get())
            assertEquals(f.freshIds, f.dao.feed(f.book.id, "en")?.releaseIds)
            assertEquals(f.book, f.dao.manga(f.book.id))
        }
    }

    @Test fun bulkTitleDownloadsRevokedAtRoomKeepThePreviousFeed() = runBlocking {
        withReaderFixture { f ->
            val before = f.dao.feed(f.book.id, "en")
            f.approve()
            f.holdPublication(ReaderFixture.Stage.Feed) { f.vm.downloadTitles(listOf(f.book), unread = true) }
            f.awaitDownloads()
            assertEquals(1, f.feeds.get())
            assertEquals(before, f.dao.feed(f.book.id, "en"))
            assertNull(f.dao.chapter(f.fresh.id))
            assertTrue(f.dao.observeDownloads().first().isEmpty())
            f.approve()
            f.download(f.book)
            assertEquals(2, f.feeds.get())
            assertEquals(f.freshIds, f.dao.feed(f.book.id, "en")?.releaseIds)
        }
    }

    @Test fun openedTitleRevokedAtFeedPublicationKeepsTheCachedChapterList() = runBlocking {
        withReaderFixture { f ->
            val before = f.dao.feed(f.book.id, "en")
            f.approve()
            val open = f.holdPublication(ReaderFixture.Stage.Feed) { f.vm.open(f.book) }
            withTimeout(5000) { open.join() }
            assertEquals(1, f.feeds.get())
            assertEquals(0, f.details.get())
            assertEquals(before, f.dao.feed(f.book.id, "en"))
            assertNull(f.dao.chapter(f.fresh.id))
            assertEquals(listOf(f.cached.id), f.vm.chapters.value.map { it.id })
            f.approve()
            withTimeout(5000) { onMain { f.vm.open(f.book) }.join() }
            assertEquals(2, f.feeds.get())
            assertEquals(1, f.details.get())
            assertEquals(f.freshIds, f.dao.feed(f.book.id, "en")?.releaseIds)
            assertEquals(listOf(f.fresh.id), f.vm.chapters.value.map { it.id })
        }
    }

    @Test fun openedTitleRevokedAtDetailPublicationKeepsStoredMetadata() = runBlocking {
        withReaderFixture { f ->
            f.approve()
            val open = f.holdPublication(ReaderFixture.Stage.Details) { f.vm.open(f.book) }
            withTimeout(5000) { open.join() }
            assertEquals(1, f.details.get())
            assertEquals(f.freshIds, f.dao.feed(f.book.id, "en")?.releaseIds)
            assertEquals(f.book, f.dao.manga(f.book.id))
            assertEquals(f.book, f.vm.selected.value)
            f.approve()
            withTimeout(5000) { onMain { f.vm.open(f.book) }.join() }
            assertEquals(2, f.details.get())
            assertEquals("Remote metadata", f.dao.manga(f.book.id)?.title)
            assertEquals(f.dao.manga(f.book.id), f.vm.selected.value)
        }
    }

    @Test fun downloadedChapterRemainsReadableWithDisabledSourceWhileOnline() = runBlocking {
        val token = UUID.randomUUID().toString()
        val book = title.copy(id = sourceId("zap", "/gallery/$token/"))
        val id = sourceId("zap", "/reader/$token/")
        val row = Chapter(id, book.id, JSONObject().put("id", id).put("attributes", JSONObject()
            .put("chapter", "1").put("pages", 1).put("translatedLanguage", "en"))
            .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id))).toString())
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); error("Unexpected fixture request") }.build()
        val vm = onMain { ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client),
            discoverySettings = MutableStateFlow(Settings()), online = { true }) }
        try {
            app.dao.putManga(book)
            app.dao.putChapters(listOf(row))
            app.dao.putDownload(Download(id, book.id, "Chapter 1", 1, 1, "Complete"))
            val page = pageFile(app, id, 0)
            assertTrue(page.parentFile!!.mkdirs())
            page.writeBytes(pngBytes())
            onMain { vm.open(book, immediately = true) }
            withTimeout(5000) { combine(vm.reader, vm.readerReady) { release, ready -> ready && release?.id == id }.first { it } }
            assertEquals(0, calls.get())
            assertTrue(page.isFile)
            assertEquals("Downloaded chapters · Offline", vm.chapterStatus.value)
        } finally {
            onMain { vm.viewModelScope.cancel() }
            chapterStorageRoot(app, id).deleteRecursively()
            app.dao.removeDownload(id)
            app.dao.resetProgress(book.id)
            app.database.openHelper.writableDatabase.apply {
                execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(book.id))
                execSQL("DELETE FROM chapter_index WHERE releaseId = ?", arrayOf(id))
                execSQL("DELETE FROM chapters WHERE id = ?", arrayOf(id))
                execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
            }
        }
    }

    @Test fun deniedFreshCoverMakesNoHttpRequestAndDoesNotTryGalleryFallback() = runBlocking {
        val settings = MutableStateFlow(Settings())
        val detailCalls = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val recovery = CoverRecovery({
            detailCalls.incrementAndGet()
            entered.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        })
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(pngBytes())))
            val loader = ImageLoader.Builder(app).networkObserverEnabled(false).diskCache(null)
                .components { add(CoverFallbackInterceptor(recovery, DiscoveryAccess(settings))) }.build()
            try {
                val model = title.copy(cover = server.url("/cover.png").newBuilder().host("127.0.0.1").build().toString())
                val request = coverImageRequest(app, model).newBuilder().size(4, 4)
                    .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build()
                assertTrue(loader.execute(request) is ErrorResult)
                assertEquals(0, server.requestCount)
                assertEquals(0, detailCalls.get())
                settings.value = approved()
                val result = loader.execute(request)
                assertTrue("Approved cover failed: ${(result as? ErrorResult)?.throwable}", result is SuccessResult)
                assertEquals(1, server.requestCount)
                settings.value = approved().copy(enabledSources = "")
                assertTrue(loader.execute(request) is ErrorResult)
                assertEquals(1, server.requestCount)
                assertEquals(0, detailCalls.get())

                // A legitimately started thumbnail fallback must also stop on revocation.
                server.enqueue(MockResponse().setResponseCode(404))
                settings.value = approved()
                val inFlight = async { loader.execute(request) }
                withTimeout(5000) { entered.await() }
                settings.value = approved().copy(enabledSources = "")
                withTimeout(5000) { cancelled.await() }
                assertTrue(withTimeout(5000) { inFlight.await() } is ErrorResult)
                assertEquals(2, server.requestCount)
                assertEquals(1, detailCalls.get())
            } finally { loader.shutdown() }
        }
    }

    private suspend fun withReaderFixture(block: suspend (ReaderFixture) -> Unit) {
        val fixture = ReaderFixture(app)
        try {
            fixture.initialize()
            block(fixture)
        } finally {
            fixture.close()
        }
    }

    private class ReaderFixture(private val app: KomoriApp) {
        enum class Stage { Feed, Details }
        private class Gate(val stage: Stage) {
            val queued = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
        }
        val book = Manga(UUID.randomUUID().toString(), "Saved metadata", "", "")
        private fun chapter(number: String): Chapter {
            val id = UUID.randomUUID().toString()
            return Chapter(id, book.id, JSONObject().put("id", id)
                .put("attributes", JSONObject().put("chapter", number).put("pages", 1).put("translatedLanguage", "en"))
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id))).toString())
        }
        val cached = chapter("1")
        val fresh = chapter("2")
        val freshIds: String = JSONArray().put(fresh.id).toString()
        val approved = Settings(enabledSources = "mangadex")
        val settings = MutableStateFlow(Settings())
        val feeds = AtomicInteger()
        val details = AtomicInteger()
        private val executor = Executors.newSingleThreadExecutor()
        private val queries = Executors.newSingleThreadExecutor()
        private val gate = AtomicReference<Gate?>(null)
        private val submitted = AtomicReference<CompletableDeferred<Unit>?>(null)
        private val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java)
            .setQueryExecutor(queries)
            .setTransactionExecutor { task ->
                executor.execute(task)
                submitted.getAndSet(null)?.complete(Unit)
            }.build()
        val dao = db.dao()
        private val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (stage, body) = when (request.url.encodedPath) {
                "/manga/${book.id}/feed" -> {
                    feeds.incrementAndGet()
                    Stage.Feed to JSONObject().put("offset", 0).put("total", 1)
                        .put("data", JSONArray().put(JSONObject(fresh.json)))
                }
                "/manga/${book.id}" -> {
                    val detail = "includes[]" in request.url.queryParameterNames
                    if (detail) details.incrementAndGet()
                    (if (detail) Stage.Details else null) to JSONObject().put("data", JSONObject().put("id", book.id)
                        .put("relationships", JSONArray()).put("attributes", JSONObject()
                            .put("title", JSONObject().put("en", "Remote metadata"))
                            .put("availableTranslatedLanguages", JSONArray().put("en"))))
                }
                else -> throw AssertionError("Unexpected fixture request: ${request.url}")
            }
            gate.get()?.takeIf { it.stage == stage }?.let {
                // Hold the Room executor only once this provider response is ready to return.
                executor.execute { check(it.release.await(10, TimeUnit.SECONDS)) }
                submitted.set(it.queued)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toString().toResponseBody()).build()
        }.build()
        lateinit var vm: ReaderViewModel
            private set

        suspend fun initialize() {
            // Mark both releases read so the positive bulk controls publish a feed without
            // scheduling a real WorkManager transfer.
            BackupRepository(db).restore(
                MetadataBackup(1, "test", listOf(book), listOf(Shelf(book.id, saved = true)), listOf(cached),
                    listOf(cached, fresh).map { Progress(it.id, book.id, it.release().key, completed = true) },
                    emptyList(), listOf(TitlePreferences(book.id, language = "en"))), false,
            )
            dao.saveFeed(book.id, "en", listOf(cached))
            vm = withContext(Dispatchers.Main) {
                ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client),
                    discoverySettings = settings, database = db, online = { true })
            }
            withTimeout(5000) { vm.library.first { book in it } }
        }

        suspend fun approve() {
            settings.value = approved
            withTimeout(5000) { vm.discoverySources.first { "mangadex" in it.orEmpty() } }
        }

        fun revoke() { settings.value = approved.copy(enabledSources = "") }

        suspend fun download(title: Manga) {
            withContext(Dispatchers.Main) { vm.downloadTitles(listOf(title), unread = true) }
            awaitDownloads()
        }

        suspend fun awaitDownloads() {
            withTimeout(5000) { vm.bulkStatus.first { it == null } }
        }

        suspend fun <T> holdPublication(stage: Stage, start: () -> T): T {
            val held = Gate(stage)
            check(gate.compareAndSet(null, held))
            try {
                val result = withContext(Dispatchers.Main) { start() }
                withTimeout(5000) { held.queued.await() }
                revoke()
                withTimeout(5000) { vm.discoverySources.first { it == emptyList<String>() } }
                return result
            } finally {
                gate.set(null)
                held.release.countDown()
            }
        }

        suspend fun close() {
            if (::vm.isInitialized) vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            executor.shutdownNow()
            queries.shutdownNow()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun pngBytes(): ByteArray {
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun approved() = Settings(enabledSources = "zap", adultSourcesConfirmed = true)

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private inner class Requests : MigrationRequests {
        var browseCalls = 0
        var detailCalls = 0
        var chapterCalls = 0
        var holdDetails = false
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        override suspend fun browse(source: String, query: String, page: Int): BrowsePage {
            browseCalls++
            return BrowsePage(listOf(title), false)
        }
        override suspend fun details(candidate: Manga): Manga {
            detailCalls++
            if (holdDetails) {
                entered.complete(Unit)
                try { awaitCancellation() } catch (_: CancellationException) {
                    cancelled.complete(Unit)
                    withContext(NonCancellable) { release.await(); returned.complete(Unit) }
                }
            }
            return candidate
        }
        override suspend fun chapters(id: String, language: String): List<Chapter> {
            chapterCalls++
            return emptyList()
        }
    }
}
