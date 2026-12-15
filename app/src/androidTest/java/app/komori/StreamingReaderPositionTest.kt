package app.komori

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import app.komori.data.*
import app.komori.domain.Release
import app.komori.ui.ReaderViewModel
import app.komori.ui.WebtoonReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StreamingReaderPositionTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun image(height: Int, color: Int = android.graphics.Color.GREEN): ByteArray {
        val bitmap = Bitmap.createBitmap(400, height, Bitmap.Config.RGB_565)
        bitmap.eraseColor(color)
        return try { ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        finally { bitmap.recycle() }
    }

    @Test fun delayedShortPageDoesNotSkipIntoFollowingPages() = delayedShortPage(1)

    @Test fun refreshedIdentityReplacesAnAlreadyRenderedStrip() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val token = UUID.randomUUID().toString()
        val chapter = Release(token, "$token-title", "1", null, "", "en", emptyList(), "", 2)
        val manifests = java.util.concurrent.atomic.AtomicInteger()
        val oldHost = "render-old-$token.invalid"
        val newHost = "render-new-$token.invalid"
        val oldImage = image(1600)
        val newImage = image(1600, android.graphics.Color.RED)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
            when (request.url.host) {
                "api.mangadex.org" -> {
                    val initial = manifests.incrementAndGet() == 1
                    val host = if (initial) oldHost else newHost
                    val hash = if (initial) "initial" else "changed"
                    response.code(200).body("""{"baseUrl":"https://$host","chapter":{"hash":"$hash","data":["1.png","2.png"],"dataSaver":["1.png","2.png"]}}""".toResponseBody())
                }
                oldHost -> if (request.url.pathSegments.last() == "2.png") response.code(404).body("".toResponseBody())
                    else response.code(200).body(oldImage.toResponseBody())
                newHost -> response.code(200).body(newImage.toResponseBody())
                else -> error("Unexpected fixture request ${request.url.host}")
            }.build()
        }.build()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, androidx.lifecycle.SavedStateHandle(), Sources(client, client), database = db, online = { true })
        }
        val description = "Ch. 1, page 1, part 1 of 2"
        fun awaitColor(red: Boolean) {
            compose.waitUntil(10_000) {
                if (compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isEmpty()) false
                else runCatching {
                    val pixels = compose.onNodeWithContentDescription(description).captureToImage().toPixelMap()
                    val color = pixels[pixels.width / 2, pixels.height / 2]
                    if (red) color.red > .8f && color.green < .2f else color.green > .8f && color.red < .2f
                }.getOrDefault(false)
            }
        }
        try {
            withContext(Dispatchers.Main) { vm.read(chapter) }
            withTimeout(5000) { vm.readerReady.first { it } }
            compose.runOnUiThread {
                compose.activity.setContent { MaterialTheme {
                    Box(Modifier.width(300.dp).height(400.dp)) { WebtoonReader(vm, chapter) }
                } }
            }
            awaitColor(red = false)
            assertNotNull(runCatching { vm.pageFileFor(chapter, 1) }.exceptionOrNull())
            vm.preparePageRetry(chapter, 1, manual = true)
            awaitColor(red = true)
            assertEquals(2, manifests.get())
            assertEquals(0, vm.readerPage.value)
        } finally {
            compose.runOnUiThread { vm.closeReader(); compose.activity.setContent {} }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            File(app.cacheDir, "reader").listFiles().orEmpty().filter { it.name.startsWith(token) }.forEach { it.delete() }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun scrollingPastSlowOpeningPageSavesTheLaterPosition() = openingAnchor(deliberateScroll = true)
    @Test fun passiveSlowOpeningPageStillRestoresItsFraction() = openingAnchor(deliberateScroll = false)

    private fun openingAnchor(deliberateScroll: Boolean) = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val book = Manga(UUID.randomUUID().toString(), "Opening anchor fixture", "", "")
        val chapter = Release("${book.id}-chapter", book.id, "1", null, "", "en", emptyList(), "", 4)
        val entered = CountDownLatch(1)
        val deliver = CountDownLatch(1)
        val tall = image(1600)
        val manifest = """{"baseUrl":"https://opening.invalid","chapter":{"hash":"${book.id}","data":["0.png","1.png","2.png","3.png"],"dataSaver":["0.png","1.png","2.png","3.png"]}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.host != "opening.invalid") manifest.toResponseBody() else {
                if (request.url.pathSegments.last() == "0.png") {
                    entered.countDown()
                    check(deliver.await(20, TimeUnit.SECONDS))
                }
                tall.toResponseBody()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build()
        }.build()
        val previous = app.settings.flow.first()
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(client, client)) }
        fun show(list: LazyListState) = compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    Box(Modifier.width(300.dp).height(550.dp).testTag("opening-viewport")) {
                        key(list) { WebtoonReader(vm, chapter, state = list) }
                    }
                }
            }
        }
        try {
            app.settings.set("resume", true)
            app.settings.number("preloadPages", 0)
            app.settings.set("continuousChapters", false)
            withTimeout(5000) { vm.settings.first { it.resume && it.preloadPages == 0 && !it.continuousChapters } }
            app.dao.putManga(book)
            app.dao.putProgress(Progress(chapter.id, book.id, chapter.key, page = 0, scroll = .35f))
            withContext(Dispatchers.Main) { vm.selected.value = book; vm.chapters.value = listOf(chapter); vm.read(chapter) }
            withTimeout(5000) { vm.readerReady.first { it } }
            val list = LazyListState(1)
            show(list)
            compose.waitUntil(10000) { entered.count == 0L }
            if (!deliberateScroll) {
                withContext(Dispatchers.Main) { list.scrollBy(32f) }
                assertEquals(.35f, vm.readerScroll.value, .002f)
                deliver.countDown()
                compose.waitUntil(10000) {
                    val first = list.layoutInfo.visibleItemsInfo.firstOrNull()
                    first?.key == "${chapter.id}|0|0" && first.size > 0 &&
                        kotlin.math.abs((-first.offset).toFloat() / first.size * (1024f / 1600f) - .35f) < .01f
                }
                assertEquals(.35f, vm.readerScroll.value, .01f)
            } else {
                val viewport = compose.onNodeWithTag("opening-viewport")
                compose.waitUntil(5000) {
                    compose.onAllNodesWithContentDescription("Ch. 1, page 2, part 1 of 2").fetchSemanticsNodes().isNotEmpty()
                }
                viewport.performTouchInput {
                    swipe(start = center, end = center.copy(y = center.y - height * .40f), durationMillis = 700)
                }
                val oldKey = "${chapter.id}|0|0"
                val laterKey = "${chapter.id}|1|0"
                compose.waitUntil(5000) {
                    !list.isScrollInProgress && list.layoutInfo.visibleItemsInfo.firstOrNull()?.key == oldKey &&
                        list.firstVisibleItemScrollOffset > 0
                }
                compose.waitUntil(5000) { vm.readerPage.value == 1 }
                val y = list.layoutInfo.visibleItemsInfo.single { it.key == laterKey }.offset
                val count = list.layoutInfo.totalItemsCount
                deliver.countDown()
                compose.waitUntil(10000) { list.layoutInfo.totalItemsCount == count + 1 }
                compose.waitUntil(5000) {
                    list.layoutInfo.visibleItemsInfo.any { it.key == laterKey && kotlin.math.abs(it.offset - y) <= 1 }
                }
                assertEquals("Late image publication must not restore page 1", 1, vm.readerPage.value)
                val visiblePage = list.layoutInfo.visibleItemsInfo.single { it.key == laterKey }
                val newPixels = visiblePage.size / 3
                val expected = newPixels.toFloat() / visiblePage.size * (1024f / 1600f)
                withTimeout(5000) {
                    while (app.dao.progress(chapter.id)?.let { it.page == 1 && it.scroll < .01f } != true) delay(20)
                }
                withContext(Dispatchers.Main) {
                    list.scrollToItem(visiblePage.index, newPixels)
                    assertEquals("The debounced position has not run yet", 0f, vm.readerScroll.value, .01f)
                    vm.closeReader()
                }
                withTimeout(5000) {
                    while (app.dao.progress(chapter.id)?.let { it.page == 1 && kotlin.math.abs(it.scroll - expected) < .015f } != true)
                        delay(20)
                }
                withContext(Dispatchers.Main) { vm.read(chapter) }
                withTimeout(5000) { vm.readerReady.first { it } }
                assertEquals(1, vm.readerPage.value)
                assertEquals(expected, vm.readerScroll.value, .015f)
                val reopened = LazyListState(2)
                show(reopened)
                compose.waitUntil(10000) {
                    reopened.layoutInfo.visibleItemsInfo.firstOrNull()?.key.toString().startsWith("${chapter.id}|1|") &&
                        reopened.firstVisibleItemScrollOffset > 0
                }
            }
        } finally {
            deliver.countDown()
            compose.runOnUiThread { vm.closeReader(); compose.activity.setContent {} }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            app.settings.set("resume", previous.resume)
            app.settings.number("preloadPages", previous.preloadPages)
            app.settings.set("continuousChapters", previous.continuousChapters)
            File(app.cacheDir, "reader").listFiles().orEmpty().filter { it.name.startsWith(chapter.id) }.forEach { it.delete() }
            for (table in listOf("progress", "shelf", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(book.id))
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun webtoonIncludesTheThirdManifestPageDespiteAShorterFeed() = webtoonInventory(2, 3, 0)

    @Test fun webtoonDoesNotInventAThirdPageWhenPrefetchIsEnabled() = webtoonInventory(3, 2, 2)

    private fun webtoonInventory(feedCount: Int, actualCount: Int, preload: Int) = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val id = "webtoon-inventory-${UUID.randomUUID()}"
        val book = Manga("$id-title", "Manifest fixture", "", "")
        val chapter = Release(id, book.id, "1", null, "", "en", emptyList(), "", feedCount)
        val prior = app.settings.flow.first()
        val png = image(850)
        val requestedImages = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when {
                request.url.encodedPath == "/at-home/server/$id" -> {
                    val files = (0 until actualCount).joinToString(",") { "\"$it.png\"" }
                    """{"baseUrl":"https://fixture.invalid","chapter":{"hash":"$id","data":[$files],"dataSaver":[$files]}}""".toResponseBody()
                }
                request.url.host == "fixture.invalid" -> {
                    val page = request.url.pathSegments.last().substringBefore('.').toInt()
                    check(page in 0 until actualCount)
                    requestedImages.add(page)
                    png.toResponseBody()
                }
                else -> error("Unexpected fixture request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build()
        }.build()
        app.settings.number("preloadPages", preload)
        app.settings.set("resume", true)
        app.settings.set("continuousChapters", false)
        app.settings.set("saver", true)
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(client, client), online = { true }) }
        val cached = File(app.cacheDir, "reader/$id-1-true.img")
        fun awaitStage(stage: String, timeout: Long, details: () -> String = { "" }, condition: () -> Boolean) {
            try {
                compose.waitUntil(timeout, condition)
            } catch (failure: ComposeTimeoutException) {
                throw AssertionError(
                    "$stage ($feedCount→$actualCount, preload=$preload): " +
                        "ready=${vm.readerReady.value}, count=${vm.pageCount.value}, page=${vm.readerPage.value}, " +
                        "error=${vm.readerError.value}, image requests=${requestedImages.toList()}. ${details()}",
                    failure,
                )
            }
        }
        try {
            cached.parentFile!!.mkdirs()
            cached.writeBytes(png)
            app.dao.putManga(book)
            app.dao.putProgress(Progress(id, book.id, chapter.key, page = 1, scroll = .15f))
            awaitStage("Fixture settings did not settle", 5000, details = {
                vm.settings.value.let { "saver=${it.saver}, preload=${it.preloadPages}, resume=${it.resume}, continuous=${it.continuousChapters}" }
            }) {
                vm.settings.value.let { it.saver && it.preloadPages == preload && it.resume && !it.continuousChapters }
            }
            compose.runOnUiThread {
                vm.selected.value = book
                vm.chapters.value = listOf(chapter)
                vm.read(chapter, requestedPage = if (actualCount < feedCount) 2 else 1)
            }
            awaitStage("Reader inventory did not resolve", 5000) { vm.readerReady.value || vm.readerError.value != null }
            assertNull("Reader inventory failed", vm.readerError.value)
            assertEquals(actualCount, vm.pageCount.value)
            assertEquals(1, vm.readerPage.value)
            val list = LazyListState(firstVisibleItemIndex = vm.readerPage.value + 1)
            val resolved = requireNotNull(vm.reader.value)
            val activity = compose.activity
            val compositionCommitted = java.util.concurrent.atomic.AtomicBoolean()
            val viewportSize = java.util.concurrent.atomic.AtomicReference("not measured")
            fun startupDetails(): String {
                var window = ""
                compose.runOnUiThread {
                    val decor = activity.window.decorView
                    window = "activity=${activity.lifecycle.currentState}, " +
                        "attached=${decor.isAttachedToWindow}, focused=${decor.hasWindowFocus()}, " +
                        "shown=${decor.isShown}, decor=${decor.width}x${decor.height}"
                }
                return "compositionCommitted=${compositionCommitted.get()}, container=${viewportSize.get()}, $window"
            }
            fun layoutDetails(): String = list.layoutInfo.let { layout ->
                "items=${layout.totalItemsCount}, viewport=${layout.viewportStartOffset}..${layout.viewportEndOffset}, " +
                    "visible=${layout.visibleItemsInfo.joinToString { "${it.index}:${it.offset}+${it.size}" }}"
            }
            compose.runOnUiThread { activity.setContent { MaterialTheme {
                SideEffect { compositionCommitted.set(true) }
                Box(Modifier.width(300.dp).height(400.dp).onSizeChanged { viewportSize.set("${it.width}x${it.height}") }) {
                    WebtoonReader(vm, resolved, state = list)
                }
            } } }
            val anchorKey = "$id|1|0"
            awaitStage("Cached anchor did not restore in the resolved window", 10000, {
                "${layoutDetails()}, ${startupDetails()}"
            }) {
                list.layoutInfo.totalItemsCount == actualCount + 2 &&
                    list.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key == anchorKey && it.offset < 0 } == true
            }
            assertFalse(requireNotNull(app.dao.progress(id)).completed)
            assertFalse("The first visible page was cached", 1 in requestedImages)
            if (actualCount == 3) {
                compose.runOnIdle { list.requestScrollToItem(2, (250 * compose.activity.resources.displayMetrics.density).toInt()) }
                awaitStage("Penultimate page did not stay visible", 5000, ::layoutDetails) {
                    list.firstVisibleItemIndex == 2 && list.firstVisibleItemScrollOffset > 0
                }
                assertFalse("The provisional final page is not completion", requireNotNull(app.dao.progress(id)).completed)
            }
            val completed = async(Dispatchers.IO) {
                app.dao.observeProgressForManga(book.id).first { rows -> rows.any { it.releaseId == id && it.completed } }
            }
            try {
                val finalStrip = compose.onAllNodesWithContentDescription("${resolved.label}, page $actualCount, part 1 of 1")
                val layoutDeadline = android.os.SystemClock.elapsedRealtime() + 10000
                fun remainingLayoutTime() = (layoutDeadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1)
                // Open the final page first. Scrolling to the footer while a short placeholder
                // is still measured can leave the bottom of the decoded image below the viewport.
                compose.runOnIdle { list.requestScrollToItem(actualCount) }
                awaitStage("Final strip did not decode", remainingLayoutTime(), ::layoutDetails) {
                    finalStrip.fetchSemanticsNodes().isNotEmpty()
                }
                compose.runOnIdle { list.requestScrollToItem(actualCount + 1) }
                awaitStage("Decoded final strip did not reach the viewport end", remainingLayoutTime(), ::layoutDetails) {
                    val layout = list.layoutInfo
                    layout.visibleItemsInfo.any {
                        val end = it.offset + it.size
                        it.key == "$id|${actualCount - 1}|0" && end > layout.viewportStartOffset && end <= layout.viewportEndOffset
                    } && finalStrip.fetchSemanticsNodes().isNotEmpty()
                }
                awaitStage("Final strip did not persist completion", 5000, ::layoutDetails) { completed.isCompleted }
                completed.await()
            } finally {
                completed.cancelAndJoin()
            }
            assertEquals(actualCount + 2, list.layoutInfo.totalItemsCount)
        } finally {
            compose.runOnUiThread { compose.activity.setContent {}; vm.closeReader() }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            app.settings.number("preloadPages", prior.preloadPages)
            app.settings.set("resume", prior.resume)
            app.settings.set("continuousChapters", prior.continuousChapters)
            app.settings.set("saver", prior.saver)
            for (page in 0..2) for (saver in listOf(false, true)) File(app.cacheDir, "reader/$id-$page-$saver.img").delete()
            for (table in listOf("progress", "shelf", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(book.id))
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun tallAnimationRestoresWithinItsSingleOfflineItem() = runBlocking<Unit> {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val app = compose.activity.application as KomoriApp
        val id = "animated-position-${UUID.randomUUID()}"
        val chapter = Release(id, "$id-title", "1", null, "", "en", emptyList(), "", 2, local = true)
        val previous = app.settings.flow.first()
        val client = OkHttpClient.Builder().addInterceptor { throw AssertionError("Offline restore must not use the network") }.build()
        var fixtureVm: ReaderViewModel? = null
        val list = LazyListState()
        try {
            app.settings.set("resume", true)
            app.settings.set("continuousChapters", false)
            // Configure the fixture before collecting settings in the reader.
            val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(client, client)) }
            fixtureVm = vm
            val animation = instrumentation.context.assets.open("images/animated.gif").use { it.readBytes() }
            // GIF frames can be smaller than the logical canvas. Enlarge that canvas
            // to exercise an animated item extending beyond several nominal strips.
            animation[6] = 400.toByte()
            animation[7] = (400 shr 8).toByte()
            animation[8] = 3200.toByte()
            animation[9] = (3200 shr 8).toByte()
            chapterDirectory(app, id).mkdirs()
            val file = pageFile(app, id, 0).apply { writeBytes(animation) }
            val info = checkNotNull(ImageFormats.info(file))
            assertTrue(info.canAnimate)
            assertEquals(3200, info.height)
            pageFile(app, id, 1).writeBytes(image(800))
            app.dao.putDownload(Download(id, chapter.mangaId, chapter.label, 2, 2, "Complete"))
            app.dao.putProgress(Progress(id, chapter.mangaId, chapter.key, 0, false, .6f))
            compose.waitUntil(5000) { vm.settings.value.let { it.resume && !it.continuousChapters } }
            compose.runOnUiThread { vm.read(chapter) }
            compose.waitUntil(5000) { vm.readerReady.value }
            compose.runOnUiThread {
                compose.activity.setContent { MaterialTheme {
                    Box(Modifier.width(300.dp).height(400.dp)) { WebtoonReader(vm, chapter, state = list) }
                } }
            }
            compose.waitUntil(5000) {
                list.layoutInfo.visibleItemsInfo.firstOrNull()?.let {
                    it.key == "$id|0|0" && it.offset < 0 &&
                        kotlin.math.abs((-it.offset).toFloat() / it.size - .6f) <= .002f
                } == true
            }
            assertEquals("Previous row, animated item, one static page and end row", 4, list.layoutInfo.totalItemsCount)
        } finally {
            compose.runOnUiThread {
                compose.activity.setContent {}
                fixtureVm?.let { it.closeReader(); it.viewModelScope.cancel() }
            }
            fixtureVm?.viewModelScope?.coroutineContext?.get(Job)?.join()
            app.settings.set("resume", previous.resume)
            app.settings.set("continuousChapters", previous.continuousChapters)
            chapterDirectory(app, id).deleteRecursively()
            app.dao.removeDownload(id)
            for (table in listOf("progress", "shelf")) app.database.openHelper.writableDatabase.execSQL(
                "DELETE FROM $table WHERE mangaId = ?", arrayOf(chapter.mangaId),
            )
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun delayedShortLastPageDoesNotSkipIntoNextChapter() = delayedShortPage(3)

    @Test fun delayedTallPageKeepsExistingPixelOffset() = delayedShortPage(1, 1800)

    @Test fun shortFinalPageCanSettleAtTheEndOfTheTitle() = delayedShortPage(3, withNext = false)

    @Test fun downloadedChapterAppendKeepsLastPageVisible() = downloadedChapterBoundary(5)

    @Test fun downloadedChapterAppendKeepsPenultimatePageVisible() = downloadedChapterBoundary(4)

    @Test fun continuingToNextChapterIgnoresItsOldUnfinishedPosition() = downloadedChapterBoundary(5, continueButton = true)

    @Test fun scrollingIntoNextChapterIgnoresItsOldUnfinishedPosition() = downloadedChapterBoundary(5, enterByScrolling = true)

    @Test fun chapterWindowDoesNotReindexDuringActiveScroll() = downloadedChapterBoundary(5, holdScroll = true)

    private fun downloadedChapterBoundary(initialPage: Int, continueButton: Boolean = false, enterByScrolling: Boolean = false, holdScroll: Boolean = false) = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val token = "offline-position-${UUID.randomUUID()}"
        val book = Manga(token, "Offline position fixture", "", "")
        val chapters = (1..5).map { number -> Release("$token-$number", book.id, "$number", null, "", "en", emptyList(), "", 6, local = true) }
        val previous = app.settings.flow.first()
        app.settings.number("preloadPages", 0)
        app.settings.set("continuousChapters", true)
        app.settings.set("resume", true)
        val client = OkHttpClient.Builder().addInterceptor { throw AssertionError("Downloaded reader must not use the network") }.build()
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(client, client)) }
        val list = LazyListState(initialPage + 1)
        try {
            app.dao.putManga(book)
            for (chapter in chapters) {
                chapterDirectory(app, chapter.id).mkdirs()
                for (page in 0 until chapter.pages) pageFile(app, chapter.id, page).writeBytes(image(if (page == 5) 800 else 1800))
                app.dao.putDownload(Download(chapter.id, book.id, chapter.label, 6, 6, "Complete"))
            }
            if (continueButton || enterByScrolling) app.dao.putProgress(Progress(chapters[1].id, book.id, chapters[1].key, 5, false, .95f))
            compose.waitUntil(5000) { vm.settings.value.let { it.preloadPages == 0 && it.continuousChapters && it.resume } }
            compose.runOnUiThread {
                vm.selected.value = book
                vm.chapters.value = listOf(chapters.first())
                vm.read(chapters.first(), requestedPage = initialPage)
            }
            compose.waitUntil(5000) { vm.readerReady.value }
            if (continueButton) {
                compose.runOnIdle {
                    vm.chapters.value = chapters.take(2)
                    vm.read(chapters[1])
                }
                compose.waitUntil(5000) { vm.readerReady.value && vm.reader.value?.id == chapters[1].id }
                assertEquals("Opening a chapter directly must still resume its saved position", 5, vm.readerPage.value)
                assertEquals(.95f, vm.readerScroll.value, 0f)
                compose.runOnIdle { vm.read(chapters[0], requestedPage = initialPage) }
                compose.waitUntil(5000) { vm.readerReady.value && vm.reader.value?.id == chapters[0].id }
                withContext(Dispatchers.Main) { vm.finishChapter() }.join()
                compose.waitUntil(5000) { vm.readerReady.value && vm.reader.value?.id == chapters[1].id }
                assertEquals("Forward continuation must begin at the first image, not resume old destination progress", 0, vm.readerPage.value)
                assertEquals(0f, vm.readerScroll.value, 0f)
                return@runBlocking
            }
            compose.runOnUiThread { compose.activity.setContent { MaterialTheme {
                Box(Modifier.width(300.dp).height(400.dp).testTag("offline-viewport")) {
                    WebtoonReader(vm, chapters.first(), state = list)
                }
            } } }
            val key = "${chapters.first().id}|$initialPage|0"
            compose.waitUntil(10000) {
                list.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key == key && it.size != (420 * compose.activity.resources.displayMetrics.density).toInt() } == true
            }
            compose.waitForIdle()
            assertEquals("Completed downloads must publish all page geometry before reading", 13, list.layoutInfo.totalItemsCount)
            if (initialPage == 4) {
                val offset = (100 * compose.activity.resources.displayMetrics.density).toInt()
                compose.runOnIdle { list.requestScrollToItem(list.firstVisibleItemIndex, offset) }
                compose.waitUntil(5000) {
                    list.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key == key && it.offset == -offset } == true
                }
            }
            val before = list.layoutInfo.visibleItemsInfo.first { it.key == key }.offset
            compose.runOnIdle { vm.chapters.value = chapters.take(2) }
            compose.waitUntil(5000) { list.layoutInfo.totalItemsCount >= 15 }
            compose.waitForIdle()
            assertEquals("The next download must enter with its final strip count", 25, list.layoutInfo.totalItemsCount)
            assertEquals("Appending a downloaded chapter must keep the current page", key, list.layoutInfo.visibleItemsInfo.firstOrNull()?.key)
            assertEquals("Appending must keep the current image pixel position", before, list.layoutInfo.visibleItemsInfo.first { it.key == key }.offset)
            if (enterByScrolling) {
                repeat(6) {
                    if (vm.reader.value?.id != chapters[1].id) {
                        compose.onNodeWithTag("offline-viewport").performTouchInput {
                            swipe(start = center.copy(y = height * .75f), end = center.copy(y = height * .4f), durationMillis = 600)
                        }
                        compose.waitForIdle()
                    }
                }
                compose.waitUntil(5000) { vm.reader.value?.id == chapters[1].id }
                assertEquals("Continuous handoff must enter page one even with old destination progress near the end", 0, vm.readerPage.value)
                assertEquals("The viewport must remain on the first image of the next chapter", "${chapters[1].id}|0|0", list.layoutInfo.visibleItemsInfo.firstOrNull { it.key.toString().split('|').size == 3 }?.key)
                return@runBlocking
            }
            for (number in 2..5) {
                val chapter = chapters[number - 1]
                val lastKey = "${chapter.id}|5|0"
                if (holdScroll && number == 3) {
                    val releaseScroll = CompletableDeferred<Unit>()
                    val scroll = withContext(Dispatchers.Main) {
                        vm.viewModelScope.launch {
                            list.scroll(androidx.compose.foundation.MutatePriority.UserInput) {
                                val last = list.layoutInfo.visibleItemsInfo.first { it.key == "${chapters[number - 2].id}|5|0" }
                                scrollBy((last.size + last.offset).toFloat())
                                val separator = list.layoutInfo.visibleItemsInfo.first { it.key == "chapter-${chapter.id}" }
                                scrollBy((separator.size + separator.offset).toFloat())
                                releaseScroll.await()
                            }
                        }
                    }
                    try {
                        compose.waitUntil(5000) { vm.reader.value?.id == chapter.id && vm.readerPage.value == 0 }
                        compose.waitForIdle()
                        assertEquals("The chapter-counter transition must enter the first image", "${chapter.id}|0|0",
                            list.layoutInfo.visibleItemsInfo.first { it.key.toString().split('|').size == 3 }.key)
                        assertTrue("The synthetic gesture must still own scrolling", list.isScrollInProgress)
                        assertEquals("Do not remove chapter rows while a gesture or fling is active", 37, list.layoutInfo.totalItemsCount)
                        val anchor = list.layoutInfo.visibleItemsInfo.first { it.key.toString().split('|').size == 3 }
                        releaseScroll.complete(Unit)
                        scroll.join()
                        compose.waitUntil(5000) { list.layoutInfo.totalItemsCount == 25 }
                        compose.waitForIdle()
                        val retained = list.layoutInfo.visibleItemsInfo.first { it.key.toString().split('|').size == 3 }
                        assertEquals("Settled trimming retains the exact page and strip", anchor.key, retained.key)
                        assertEquals("Settled trimming retains its pixel position", anchor.offset, retained.offset)
                        return@runBlocking
                    } finally { releaseScroll.complete(Unit); scroll.cancelAndJoin() }
                }
                compose.runOnIdle { list.requestScrollToItem(list.layoutInfo.totalItemsCount - 2) }
                compose.waitUntil(10000) {
                    list.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key == lastKey && kotlin.math.abs(it.size - (600 * compose.activity.resources.displayMetrics.density).toInt()) <= 1 } == true
                }
                compose.waitUntil(5000) { vm.reader.value?.id == chapter.id && vm.readerPage.value == 5 }
                compose.waitForIdle()
                assertEquals("Trimming older downloaded chapters must not skip the visible page", lastKey, list.layoutInfo.visibleItemsInfo.firstOrNull()?.key)
                if (number < 5) {
                    val oldCount = list.layoutInfo.totalItemsCount
                    val oldOffset = list.layoutInfo.visibleItemsInfo.first().offset
                    compose.runOnIdle { vm.chapters.value = chapters.take(number + 1) }
                    compose.waitUntil(5000) { list.layoutInfo.totalItemsCount >= oldCount + 7 }
                    compose.waitForIdle()
                    assertEquals("Downloaded boundary $number must retain the last page", lastKey, list.layoutInfo.visibleItemsInfo.firstOrNull()?.key)
                    assertEquals(oldOffset, list.layoutInfo.visibleItemsInfo.first().offset)
                }
            }
        } catch (error: Throwable) {
            android.util.Log.e("KomoriOffline", "storedPreload=${app.settings.flow.first().preloadPages} scopeActive=${vm.viewModelScope.isActive} sources=${vm.settings.value.enabledSources}")
            android.util.Log.e("KomoriOffline", "first=${list.firstVisibleItemIndex}:${list.firstVisibleItemScrollOffset} total=${list.layoutInfo.totalItemsCount} settings=${vm.settings.value.preloadPages}/${vm.settings.value.continuousChapters}/${vm.settings.value.resume} visible=${list.layoutInfo.visibleItemsInfo.map { Triple(it.key, it.offset, it.size) }}", error)
            throw error
        } finally {
            withContext(Dispatchers.Main) { vm.closeReader(); vm.viewModelScope.cancel() }
            vm.viewModelScope.coroutineContext[Job]?.join()
            compose.runOnUiThread { compose.activity.setContent {} }
            compose.waitForIdle()
            app.settings.number("preloadPages", previous.preloadPages)
            app.settings.set("continuousChapters", previous.continuousChapters)
            app.settings.set("resume", previous.resume)
            chapters.forEach { chapterDirectory(app, it.id).deleteRecursively() }
            for (table in listOf("progress", "downloads", "shelf", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(book.id))
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun cachedReadingDoesNotWaitForChapterWriter() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val token = "offline-writer-${UUID.randomUUID()}"
        val book = Manga(token, "Offline writer fixture", "", "")
        val chapter = Release("$token-1", book.id, "1", null, "", "en", emptyList(), "", 1, local = true)
        val previous = app.settings.flow.first()
        val client = OkHttpClient.Builder().addInterceptor { throw AssertionError("Cached reader must not use the network") }.build()
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(client, client)) }
        val locked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var writer: Job? = null
        try {
            app.settings.number("preloadPages", 0)
            app.dao.putManga(book)
            chapterDirectory(app, chapter.id).mkdirs()
            pageFile(app, chapter.id, 0).writeBytes(image(1800))
            app.dao.putDownload(Download(chapter.id, book.id, chapter.label, 1, 1, "Complete"))
            writer = launch(Dispatchers.IO) { ChapterFiles.locked(chapter.id) { locked.complete(Unit); release.await() } }
            locked.await()
            compose.runOnUiThread {
                vm.selected.value = book
                vm.chapters.value = listOf(chapter)
                vm.read(chapter, requestedPage = 0)
            }
            compose.waitUntil(5000) { vm.readerReady.value }
            compose.runOnUiThread { compose.activity.setContent { MaterialTheme {
                Box(Modifier.width(300.dp).height(400.dp)) { WebtoonReader(vm, chapter) }
            } } }
            compose.waitUntil(5000) {
                compose.onAllNodesWithContentDescription("Ch. 1, page 1, part 1 of 2").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue("Reading must complete while the chapter writer still holds the lock", writer.isActive)
        } finally {
            release.complete(Unit)
            writer?.cancelAndJoin()
            withContext(Dispatchers.Main) { vm.closeReader(); vm.viewModelScope.cancel() }
            vm.viewModelScope.coroutineContext[Job]?.join()
            compose.runOnUiThread { compose.activity.setContent {} }
            compose.waitForIdle()
            app.settings.number("preloadPages", previous.preloadPages)
            chapterDirectory(app, chapter.id).deleteRecursively()
            for (table in listOf("progress", "downloads", "shelf", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(book.id))
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun delayedShortPage(shrinkingPage: Int, deliveredHeight: Int = 80, withNext: Boolean = true) = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val token = UUID.randomUUID().toString()
        val book = Manga(sourceId("demonic", "/manga/$token"), "Stream position fixture", "", "")
        val chapter = Release(sourceId("demonic", "/reader/$token"), book.id, "1", null, "", "en", emptyList(), "", 4)
        val next = chapter.copy(id = sourceId("demonic", "/reader/$token/next"), number = "2", pages = 3)
        val previous = app.settings.flow.first()
        app.settings.number("preloadPages", 0)
        app.settings.set("continuousChapters", true)
        app.dao.putManga(book)
        val arrived = CountDownLatch(1)
        val deliver = CountDownLatch(1)
        val tall = image(1800)
        val deliveredImage = image(deliveredHeight)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.host == "demonicscans.org")
                (0 until if (request.url.encodedPath.endsWith("/next")) 3 else 4).joinToString("") { "<img class='imgholder' alt='page' src='https://images.example/$token/$it.png'>" }.toResponseBody()
            else {
                val page = request.url.pathSegments.last().substringBefore('.').toInt()
                if (page == shrinkingPage) { arrived.countDown(); check(deliver.await(30, TimeUnit.SECONDS)) }
                (if (page == shrinkingPage) deliveredImage else tall).toResponseBody()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build()
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(client, client)) }
        val list = LazyListState()
        try {
            withTimeout(5000) { vm.settings.first { it.preloadPages == 0 && it.continuousChapters } }
            compose.runOnUiThread {
                vm.selected.value = book
                vm.chapters.value = if (withNext) listOf(chapter, next) else listOf(chapter)
                vm.read(chapter, requestedPage = 0)
                compose.activity.setContent { MaterialTheme {
                    Box(Modifier.width(300.dp).height(400.dp).testTag("streaming-viewport")) { WebtoonReader(vm, chapter, state = list) }
                } }
            }
            compose.waitUntil(10000) { compose.onAllNodesWithContentDescription("Ch. 1, page 1, part 1 of 2").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(5000) {
                !list.isScrollInProgress && list.firstVisibleItemIndex == 1 && list.firstVisibleItemScrollOffset == 0
            }
            compose.waitForIdle()
            val offset = ((if (withNext) 300 else 100) * compose.activity.resources.displayMetrics.density).toInt()
            val key = "${chapter.id}|$shrinkingPage|0"
            val initialCount = list.layoutInfo.totalItemsCount
            compose.runOnIdle { list.requestScrollToItem(if (shrinkingPage == 3) initialCount - 2 else 3, offset) }
            compose.waitUntil(5000) { list.layoutInfo.visibleItemsInfo.firstOrNull()?.key == key }
            assertTrue("The delayed page must really use the HTTP transport", arrived.await(5, TimeUnit.SECONDS))
            if (shrinkingPage == 3 && withNext) {
                compose.waitUntil(5000) { list.layoutInfo.totalItemsCount > initialCount }
                val releaseGesture = CompletableDeferred<Unit>()
                val gesture = withContext(Dispatchers.Main) {
                    vm.viewModelScope.launch {
                        list.scroll(androidx.compose.foundation.MutatePriority.UserInput) {
                            scrollBy((offset - list.firstVisibleItemScrollOffset).toFloat())
                            releaseGesture.await()
                        }
                    }
                }
                try {
                    compose.waitUntil(5000) { list.isScrollInProgress && list.firstVisibleItemScrollOffset == offset }
                    compose.waitForIdle()
                } finally { releaseGesture.complete(Unit); gesture.join() }
            }
            compose.waitUntil(5000) {
                list.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key == key && it.offset == -offset } == true
            }
            assertEquals(offset, list.firstVisibleItemScrollOffset)
            val placeholderHeight = list.layoutInfo.visibleItemsInfo.first().size
            deliver.countDown()
            compose.waitUntil(10000) {
                list.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key != key || it.size != placeholderHeight } == true
            }
            compose.waitForIdle()
            if (withNext) {
                assertEquals("A shrinking network placeholder must not advance to unread pages", key,
                    list.layoutInfo.visibleItemsInfo.firstOrNull()?.key)
                assertEquals("Short pages must start at the beginning; tall pages retain their offset",
                    if (deliveredHeight == 80) 0 else offset, list.firstVisibleItemScrollOffset)
                compose.waitUntil(5000) { vm.reader.value?.id == chapter.id && vm.readerPage.value == shrinkingPage }
                if (shrinkingPage == 1 && deliveredHeight == 80) {
                    compose.onNodeWithTag("streaming-viewport").performTouchInput { swipeUp(durationMillis = 600) }
                    compose.waitUntil(5000) { vm.reader.value?.id != chapter.id || vm.readerPage.value > shrinkingPage }
                }
            } else {
                val finalHeight = (300 * compose.activity.resources.displayMetrics.density * deliveredHeight / 400f).toInt()
                compose.waitUntil(5000) {
                    val items = list.layoutInfo.visibleItemsInfo
                    val final = items.singleOrNull { it.key == key }
                    final != null && kotlin.math.abs(final.size - finalHeight) <= 1 &&
                        final.offset >= 0 && final.offset + final.size <= list.layoutInfo.viewportEndOffset &&
                        items.any { it.key == "${chapter.id}|2|1" }
                }
                val visible = list.layoutInfo.visibleItemsInfo.single { it.key == key }
                assertTrue("The final short image must remain entirely visible", visible.offset >= 0 &&
                    visible.offset + visible.size <= list.layoutInfo.viewportEndOffset)
                withTimeout(5000) { while (app.dao.progress(chapter.id)?.completed != true) delay(30) }
            }
            assertNull("Streaming must not create a downloaded chapter", app.dao.download(chapter.id))
        } catch (error: Throwable) {
            android.util.Log.e("KomoriStream", "first=${list.firstVisibleItemIndex} offset=${list.firstVisibleItemScrollOffset} reader=${vm.reader.value?.id}:${vm.readerPage.value} visible=${list.layoutInfo.visibleItemsInfo.map { Triple(it.key, it.offset, it.size) }}", error)
            throw error
        } finally {
            deliver.countDown()
            withContext(Dispatchers.Main) { vm.closeReader(); vm.viewModelScope.cancel() }
            vm.viewModelScope.coroutineContext[Job]?.join()
            compose.runOnUiThread { compose.activity.setContent {} }
            compose.waitForIdle()
            app.settings.number("preloadPages", previous.preloadPages)
            app.settings.set("continuousChapters", previous.continuousChapters)
            File(app.cacheDir, "reader").listFiles().orEmpty().filter { it.name.startsWith(chapter.id) || it.name.startsWith(next.id) }.forEach { it.delete() }
            for (table in listOf("progress", "shelf", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(book.id))
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
