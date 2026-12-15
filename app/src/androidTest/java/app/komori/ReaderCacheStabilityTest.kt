package app.komori

import android.graphics.Bitmap
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.LibraryDatabase
import app.komori.data.Download
import app.komori.data.Sources
import app.komori.data.pageFile
import app.komori.data.chapterStorageRoot
import app.komori.data.retryAtMillis
import app.komori.data.automaticRetryAllowed
import app.komori.data.sourceId
import app.komori.domain.Release
import app.komori.ui.ReaderCacheAccess
import app.komori.ui.ReaderCacheFiles
import app.komori.ui.ReaderViewModel
import app.komori.ui.WebtoonStripCache
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ReaderCacheStabilityTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp

    private fun writeImage(file: File, color: Int) {
        file.parentFile!!.mkdirs()
        val bitmap = Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
    }

    @Test fun explicitRetryReplacesAnExpiredDeliveryLink() = retryDelivery("rotate")
    @Test fun unchangedDeliveryLinkDoesNotLoop() = retryDelivery("same")
    @Test fun concurrentPageRetriesShareOneRefreshAndRejectOldContent() = retryDelivery("concurrent")
    @Test fun verificationDoesNotRefreshTheManifest() = retryDelivery("verify")
    @Test fun throttlingDoesNotRefreshTheManifest() = retryDelivery("rate")
    @Test fun disconnectedRetryDoesNotRefreshTheManifest() = retryDelivery("offline")
    @Test fun oldSessionCannotPublishItsDeliveryRefresh() = retryDelivery("switch")
    @Test fun replacementManifestCanRetryAfterItsCooldown() = retryDelivery("manifest-rate")
    @Test fun lateOldTransferDoesNotPoisonTheNewManifest() = retryDelivery("late")
    @Test fun disconnectedOpeningRetryAndRefreshDoNotFetchAgain() = retryDelivery("opening-offline")
    @Test fun headerRefreshReconcilesTheOtherCachedPages() = retryDelivery("header")
    @Test fun disconnectedRefreshCannotStreamADamagedSavedCopy() = retryDelivery("lost-saved")
    @Test fun retryRechecksConnectivityBeforeAnImageRequest() = retryDelivery("late-offline")

    private fun retryDelivery(scenario: String) = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val chapter = Release(id, "$id-title", "1", null, "", "en", emptyList(), "", 2)
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val image = File(app.cacheDir, "$id-fixture.png")
        writeImage(image, android.graphics.Color.BLUE)
        val bytes = image.readBytes()
        val manifests = AtomicInteger()
        val stale = AtomicInteger()
        val fresh = AtomicInteger()
        val started = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        val online = java.util.concurrent.atomic.AtomicBoolean(true)
        val remainingChecks = AtomicInteger(Int.MAX_VALUE)
        val oldHost = "old-$id.invalid"
        val newHost = "new-$id.invalid"
        val delayedRefresh = scenario == "concurrent" || scenario == "switch"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
            when (request.url.host) {
                "api.mangadex.org" -> {
                    val call = manifests.incrementAndGet()
                    if (scenario == "opening-offline")
                        return@addInterceptor response.code(404).body("".toResponseBody()).build()
                    if (scenario == "manifest-rate" && call == 2)
                        return@addInterceptor response.code(429).header("Retry-After", "1").body("".toResponseBody()).build()
                    if (delayedRefresh && call == 2) {
                        started.countDown()
                        check(finish.await(15, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    val host = if (call == 1 || scenario == "same") oldHost else newHost
                    val hash = if (call > 1 && scenario in setOf("concurrent", "header")) "replacement" else "fixture"
                    response.code(200).body("""{"baseUrl":"https://$host","chapter":{"hash":"$hash","data":["1.png","2.png"],"dataSaver":["1.png","2.png"]}}""".toResponseBody())
                }
                oldHost -> {
                    stale.incrementAndGet()
                    if (scenario == "late" && request.url.pathSegments.last() == "2.png") {
                        started.countDown()
                        check(finish.await(15, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    if (scenario == "late-offline") return@addInterceptor response.code(200).body(bytes.toResponseBody()).build()
                    when (scenario) {
                        "verify" -> response.code(403).header("cf-mitigated", "challenge")
                        "rate" -> response.code(429).header("Retry-After", "120")
                        else -> response.code(404)
                    }.body("".toResponseBody())
                }
                newHost -> {
                    fresh.incrementAndGet()
                    response.code(200).body(bytes.toResponseBody())
                }
                else -> error("Unexpected request ${request.url.host}")
            }.build()
        }.build()
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), database = db,
                online = { online.get() && remainingChecks.getAndDecrement() > 0 })
        }
        try {
            if (scenario == "lost-saved") {
                db.dao().putDownload(Download(id, chapter.mangaId, chapter.label, 2, 2, "Complete"))
                writeImage(pageFile(app, id, 0), android.graphics.Color.BLUE)
            }
            withContext(Dispatchers.Main) { vm.read(chapter) }
            if (scenario == "opening-offline") {
                withTimeout(5000) { vm.readerError.first { it.orEmpty().contains("404") } }
                online.set(false)
                withContext(Dispatchers.Main) { vm.retryPage() }
                withTimeout(5000) { vm.readerError.first { it.orEmpty().contains("Reconnect before retrying") } }
                withContext(Dispatchers.Main) { vm.refreshReader() }
                withTimeout(5000) { vm.readerError.first { it.orEmpty().contains("Reconnect before refreshing") } }
                assertEquals(1, manifests.get())
                return@runBlocking
            }
            withTimeout(5000) { vm.readerReady.first { it } }
            if (scenario == "late-offline") {
                remainingChecks.set(1)
                val error = runCatching { vm.pageFileFor(chapter, 0, requireConnection = true) }.exceptionOrNull()
                assertTrue(error?.message.orEmpty().contains("Reconnect before loading"))
                assertEquals(1, manifests.get())
                assertEquals(0, stale.get() + fresh.get())
                remainingChecks.set(Int.MAX_VALUE)
                assertTrue("A preflight refusal must not poison the ordinary page load", vm.pageFileFor(chapter, 0).isFile)
                assertEquals(1, manifests.get())
                assertEquals(1, stale.get())
                return@runBlocking
            }
            if (scenario == "lost-saved") {
                assertTrue(pageFile(app, id, 0).delete())
                online.set(false)
                val session = vm.readerSession.value
                withContext(Dispatchers.Main) { vm.refreshReader() }
                withTimeout(5000) {
                    vm.readerSession.first { it > session }
                    vm.readerReady.first { it }
                }
                withContext(Dispatchers.Main) { vm.page(0) }
                withTimeout(5000) { vm.readerError.first { it.orEmpty().contains("Reconnect before loading") } }
                assertEquals(0, manifests.get())
                assertEquals(0, stale.get() + fresh.get())
                return@runBlocking
            }
            if (scenario == "header") {
                val savedPage = File(app.cacheDir, "reader/$id-1-${vm.settings.value.saver}.img")
                writeImage(savedPage, android.graphics.Color.RED)
                val session = vm.readerSession.value
                withContext(Dispatchers.Main) { vm.refreshReader() }
                withTimeout(5000) {
                    vm.readerSession.first { it > session }
                    vm.readerReady.first { it }
                }
                assertEquals(2, manifests.get())
                assertFalse("Header Refresh must invalidate other pages whose identity changed", savedPage.exists())
                return@runBlocking
            }
            withContext(Dispatchers.Main) { vm.page(0) }
            withTimeout(5000) { vm.readerError.first { it != null } }
            assertEquals(1, manifests.get())
            assertEquals(1, stale.get())
            val saver = vm.settings.value.saver
            val otherQuality = File(app.cacheDir, "reader/$id-0-${!saver}.img")
            writeImage(otherQuality, android.graphics.Color.RED)
            if (scenario == "manifest-rate") {
                val error = runCatching { vm.preparePageRetry(chapter, 0, manual = true) }.exceptionOrNull() as Exception
                val deadline = retryAtMillis(error)
                assertTrue(deadline > System.currentTimeMillis())
                assertFalse(automaticRetryAllowed(error))
                assertTrue(runCatching { vm.preparePageRetry(chapter, 0, manual = true) }.isFailure)
                assertEquals(2, manifests.get())
                delay((deadline - System.currentTimeMillis()).coerceAtLeast(0) + 50)
                vm.preparePageRetry(chapter, 0, manual = true)
                assertTrue(vm.pageFileFor(chapter, 0).isFile)
                assertEquals(3, manifests.get())
                return@runBlocking
            }
            if (scenario == "late") {
                val staleTransfer = async { runCatching { vm.pageFileFor(chapter, 1) } }
                assertTrue(withContext(Dispatchers.IO) { started.await(5, java.util.concurrent.TimeUnit.SECONDS) })
                vm.preparePageRetry(chapter, 0, manual = true)
                finish.countDown()
                val obsolete = withTimeout(5000) { staleTransfer.await() }.exceptionOrNull()
                assertTrue(obsolete?.message.orEmpty().contains("Page links changed"))
                assertTrue("The obsolete 404 must not stop an ordinary load", vm.pageFileFor(chapter, 1).isFile)
                assertEquals(2, manifests.get())
                assertEquals(2, stale.get())
                assertEquals(1, fresh.get())
                return@runBlocking
            }
            if (scenario == "verify" || scenario == "rate" || scenario == "offline") {
                if (scenario == "offline") online.set(false)
                val preparation = runCatching { vm.preparePageRetry(chapter, 0, manual = true) }
                if (scenario == "offline") assertTrue(preparation.exceptionOrNull()?.message.orEmpty().contains("Reconnect"))
                else assertTrue(preparation.isSuccess)
                if (scenario == "rate") {
                    val retry = runCatching { vm.pageFileFor(chapter, 0) }.exceptionOrNull() as Exception
                    assertTrue(retryAtMillis(retry) > System.currentTimeMillis())
                    assertEquals(1, stale.get())
                }
                assertEquals(1, manifests.get())
                return@runBlocking
            }
            if (delayedRefresh) {
                if (scenario == "concurrent")
                    assertNotNull(runCatching { vm.pageFileFor(chapter, 1) }.exceptionOrNull())
                val first = async { runCatching { vm.preparePageRetry(chapter, 0, manual = true) } }
                assertTrue(withContext(Dispatchers.IO) { started.await(5, java.util.concurrent.TimeUnit.SECONDS) })
                if (scenario == "switch") {
                    val replacement = chapter.copy(id = "$id-other", mangaId = sourceId("local", "/$id"), local = true)
                    withContext(Dispatchers.Main) { vm.read(replacement) }
                    withTimeout(5000) { vm.readerReady.first { it } }
                    finish.countDown()
                    assertTrue(withTimeout(5000) { first.await() }.exceptionOrNull() is CancellationException)
                    assertEquals(replacement.id, vm.reader.value?.id)
                    assertEquals(0, fresh.get())
                    return@runBlocking
                }
                val cachedOld = File(app.cacheDir, "reader/$id-1-$saver.img")
                writeImage(cachedOld, android.graphics.Color.RED)
                val second = async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { vm.preparePageRetry(chapter, 1, manual = true) }
                }
                finish.countDown()
                assertTrue(withTimeout(5000) { first.await() }.isSuccess)
                assertTrue(withTimeout(5000) { second.await() }.isSuccess)
                assertEquals(2, manifests.get())
                assertFalse("A changed page identity must discard the old cached bytes", cachedOld.exists())
                assertTrue("Other quality is untouched", otherQuality.isFile)
                return@runBlocking
            }
            val sameIdentity = File(app.cacheDir, "reader/$id-1-$saver.img")
            writeImage(sameIdentity, android.graphics.Color.RED)
            withContext(Dispatchers.Main) { vm.retryPage() }
            if (scenario == "same") {
                withTimeout(5000) { vm.readerError.first { it.orEmpty().contains("same unavailable image link") } }
                assertNotNull(runCatching { vm.preparePageRetry(chapter, 0, manual = true) }.exceptionOrNull())
                assertEquals(2, manifests.get())
                assertEquals(1, stale.get())
                assertTrue(sameIdentity.isFile)
                return@runBlocking
            }
            val frame = withTimeoutOrNull(5000) { vm.readerFrame.first { it != null } }
            assertNotNull("Explicit Retry must request a fresh manifest rather than repeat the expired URL", frame)
            assertEquals(0, frame?.page)
            assertEquals(2, manifests.get())
            assertEquals(1, stale.get())
            assertTrue(fresh.get() >= 1)
            assertTrue("Same content on a different CDN keeps its cached bytes", sameIdentity.isFile)
            assertTrue(otherQuality.isFile)
        } finally {
            finish.countDown()
            withContext(Dispatchers.Main) { vm.closeReader() }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            if (scenario == "lost-saved") chapterStorageRoot(app, id).deleteRecursively()
            image.delete()
            File(app.cacheDir, "reader").listFiles().orEmpty().filter { it.name.startsWith(id) }.forEach { it.delete() }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun repeatedReaderCacheHitsRetainTheDecodedStrip() = runBlocking<Unit> {
        val chapter = Release("stable-${UUID.randomUUID()}", "book", "1", null, "", "en", emptyList(), "", 1)
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app) }
        val stored = app.settings.flow.first()
        withTimeout(5000) { vm.settings.first { it.saver == stored.saver } }
        val file = File(app.cacheDir, "reader/${chapter.id}-0-${stored.saver}.img")
        try {
            writeImage(file, android.graphics.Color.BLUE)
            assertTrue(file.setLastModified(System.currentTimeMillis() - 60000))
            val modified = file.lastModified()
            val key = WebtoonStripCache.key(file, 0, 64, 32)
            val decoded = WebtoonStripCache.load(file, 0, 64, 32, 32)
            repeat(10) {
                assertEquals(file, vm.pageFileFor(chapter, 0))
                assertEquals("A cache hit must not change image identity", key, WebtoonStripCache.key(file, 0, 64, 32))
                assertEquals(modified, file.lastModified())
                assertSame(decoded, WebtoonStripCache.load(file, 0, 64, 32, 32))
            }
            assertTrue(ReaderCacheAccess.lastAccess(file) > modified)
        } finally {
            val job = vm.viewModelScope.coroutineContext[Job]
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            job?.join()
            file.delete()
        }
    }

    @Test fun replacingAnImageStillInvalidatesItsDecodedStrip() = runBlocking<Unit> {
        val file = File(app.cacheDir, "reader/revision-${UUID.randomUUID()}.img")
        try {
            writeImage(file, android.graphics.Color.BLUE)
            assertTrue(file.setLastModified(System.currentTimeMillis() - 60000))
            val originalKey = WebtoonStripCache.key(file, 0, 64, 32)
            val original = WebtoonStripCache.load(file, 0, 64, 32, 32)
            writeImage(file, android.graphics.Color.RED)
            assertNotEquals(originalKey, WebtoonStripCache.key(file, 0, 64, 32))
            val replacement = WebtoonStripCache.load(file, 0, 64, 32, 32)
            assertNotSame(original, replacement)
            assertEquals(android.graphics.Color.RED, replacement.getPixel(0, 0))
        } finally { file.delete() }
    }

    @Test fun replacementRevisionDoesNotDependOnTimestampOrLength() = runBlocking<Unit> {
        val file = File(app.cacheDir, "reader/same-stats-${UUID.randomUUID()}.img")
        try {
            writeImage(file, android.graphics.Color.BLUE)
            val decoded = WebtoonStripCache.load(file, 0, 64, 32, 32)
            val key = WebtoonStripCache.key(file, 0, 64, 32)
            WebtoonStripCache.revision(file, replacement = 17L)
            assertNotEquals(key, WebtoonStripCache.key(file, 0, 64, 32))
            assertNotSame(decoded, WebtoonStripCache.load(file, 0, 64, 32, 32))
        } finally { file.delete() }
    }

    @Test fun budgetReductionAndLastLeaseReleaseConvergeWithoutNewWrites() = runBlocking<Unit> {
        val directory = File(app.cacheDir, "cache-trim-${UUID.randomUUID()}").apply { mkdirs() }
        val visible = File(directory, "visible.img").apply { writeBytes(ByteArray(100)) }
        val unpinned = File(directory, "unpinned.img").apply { writeBytes(ByteArray(100)) }
        val first = Any()
        val second = Any()
        try {
            ReaderCacheFiles.pin(first, listOf(visible))
            ReaderCacheFiles.pin(second, listOf(visible))
            ReaderCacheFiles.trim(directory, 64)
            assertFalse(unpinned.exists())
            assertTrue("A visible page can temporarily exceed the new budget", visible.exists())
            ReaderCacheFiles.release(first)
            assertTrue("Remaining lease protects the visible file", visible.exists())
            ReaderCacheFiles.release(second)
            withTimeout(5000) { while (visible.exists()) delay(20) }
        } finally {
            ReaderCacheFiles.release(first)
            ReaderCacheFiles.release(second)
            directory.deleteRecursively()
        }
    }
}
