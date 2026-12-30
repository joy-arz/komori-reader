package app.komori

import app.komori.data.DownloadMaintenance

import android.graphics.Bitmap
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import androidx.work.testing.TestListenableWorkerBuilder
import app.komori.data.*
import app.komori.domain.DownloadDeleteIntent
import app.komori.domain.Release
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

/** Actual OS-backed WorkManager, foreground execution and sockets; no TestWorkerBuilder. */
class WorkManagerLifecycleTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
    private var originalWifi = true
    @org.junit.Before fun allowMeteredLoopbackFixtures() = runBlocking<Unit> {
        originalWifi = app.settings.flow.first().wifi
        app.settings.set("wifi", false)
    }
    @org.junit.After fun restoreNetworkPreference() = runBlocking<Unit> {
        app.settings.set("wifi", originalWifi)
    }
    private class Fixture : AutoCloseable {
        val server = MockWebServer()
        val blocked = CountDownLatch(1); val release = CountDownLatch(1)
        val calls = ConcurrentHashMap<String, Int>()
        val manifests = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Volatile var holdSecond = false
        @Volatile var failSecond = false
        @Volatile var resetSecond = false
        @Volatile var deferManifest = false
        @Volatile var revision = ""
        val bytes: ByteArray = ByteArrayOutputStream().also { out ->
            val bitmap = Bitmap.createBitmap(48, 64, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.GREEN); bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); bitmap.recycle()
        }.toByteArray()
        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    calls.merge(path, 1, Int::plus)
                    if (path.startsWith("/at-home/")) {
                        val id = path.substringAfterLast('/'); manifests += id
                        if (deferManifest) return MockResponse().setResponseCode(429).addHeader("Retry-After", "120")
                        return MockResponse().setBody("""{"baseUrl":"https://fixture.invalid","chapter":{"hash":"$id$revision","data":["0.png","1.png","2.png"],"dataSaver":["0.png","1.png","2.png"]}}""")
                    }
                    if (path.endsWith("/images")) return MockResponse()
                        .setBody("""<section x-data="scroll"><img src="https://fixture.invalid/data/other/0.png"></section>""")
                    if (path.endsWith("/1.png")) {
                        blocked.countDown()
                        if (holdSecond) check(release.await(20, TimeUnit.SECONDS))
                        if (failSecond) return MockResponse().setResponseCode(404)
                        if (resetSecond) return MockResponse().setBody(Buffer().write(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                    }
                    return MockResponse().setBody(Buffer().write(bytes)).setHeader("Content-Type", "image/png")
                }
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
        }
        fun count(id: String, page: Int) = (calls["/data/$id/$page.png"] ?: 0) + (calls["/data-saver/$id/$page.png"] ?: 0)
        override fun close() { release.countDown(); server.close() }
    }
    private fun command(id: String, method: String, extra: Bundle? = null) = app.contentResolver.call(
        android.net.Uri.parse("content://${app.packageName}.download-fixtures"), method, id, extra)
    private suspend fun waitFor(message: String, predicate: suspend () -> Boolean) {
        check(kotlinx.coroutines.withTimeoutOrNull(15000) { while (!predicate()) delay(20); true } == true) {
            "Timed out waiting for $message"
        }
    }
    private suspend fun configure(fixture: Fixture, id: String) {
        app.startupRecovery?.join()
        command(id, "configure", Bundle().apply { putString("endpoint", fixture.server.url("/").newBuilder().host("127.0.0.1").build().toString()) })
    }
    private suspend fun complete(id: String) = waitFor("complete") { app.dao.download(id)?.state == "Complete" }
    private fun id() = "work-fixture-${UUID.randomUUID()}"

    @Test fun pauseAndDeleteDuringSlowTransferKeepCommittedPagesAndContinueTheQueue() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val first = id(); val next = id(); val old = app.settings.flow.first()
            try {
                app.settings.set("wifi", false); configure(fixture, first); configure(fixture, next)
                fixture.holdSecond = true; command(first, "queue")
                assertTrue(withContext(Dispatchers.IO) { fixture.blocked.await(10, TimeUnit.SECONDS) })
                assertEquals(1, app.dao.download(first)!!.done); assertTrue(validImage(pageFile(app, first, 0)))
                command(first, "pause")
                assertEquals("Paused", app.dao.download(first)!!.state)
                fixture.holdSecond = false; fixture.release.countDown()
                command(next, "queue"); complete(next)
                assertEquals("Paused", app.dao.download(first)!!.state)
                command(first, "queue"); complete(first)
                assertEquals(1, fixture.count(first, 0))
                assertEquals(3, app.dao.download(first)!!.done)
                assertEquals(3, (0..2).count { validImage(pageFile(app, first, it)) })
                command(first, "delete")
                waitFor("canceled/finished writer") { WorkManager.getInstance(app).getWorkInfosForUniqueWork("download-$first").get().all { it.state.isFinished } }
                assertNull(app.dao.download(first)); assertFalse(chapterDirectory(app, first).exists())
            } finally { fixture.release.countDown(); command(first, "cleanup"); command(next, "cleanup"); app.settings.set("wifi", old.wifi) }
        }
    }

    @Test fun deleteWhileSocketIsBlockedCannotRecreateDownloadOrStopFollowingTitle() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val first = id(); val next = id()
            try {
                configure(fixture, first); configure(fixture, next); fixture.holdSecond = true
                command(first, "queue")
                assertTrue(withContext(Dispatchers.IO) { fixture.blocked.await(10, TimeUnit.SECONDS) })
                command(first, "delete"); fixture.holdSecond = false; fixture.release.countDown()
                command(next, "queue"); complete(next)
                assertNull(app.dao.download(first)); assertFalse(chapterDirectory(app, first).exists())
                assertFalse(DownloadTransfers.progress.value.containsKey(first))
            } finally { fixture.release.countDown(); command(first, "cleanup"); command(next, "cleanup") }
        }
    }

    @Test fun clearUnfinishedCancelsAnEligibleWorkerBeforeWaitingForItsChapterLock() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val first = id()
            val next = id()
            try {
                configure(fixture, first); configure(fixture, next)
                fixture.holdSecond = true
                command(first, "queue")
                assertTrue(withContext(Dispatchers.IO) { fixture.blocked.await(10, TimeUnit.SECONDS) })
                assertTrue(validImage(pageFile(app, first, 0)))
                assertEquals(DownloadCoordinator.BulkDeleteResult(1, 0, 0), withTimeout(10_000) {
                    DownloadCoordinator(app).deleteMany(listOf(first), DownloadDeleteIntent.Unfinished)
                })
                fixture.holdSecond = false
                fixture.release.countDown()
                command(next, "queue")
                complete(next)
                assertNull(app.dao.download(first))
                assertFalse(chapterStorageRoot(app, first).exists())
                assertFalse(DownloadTransfers.progress.value.containsKey(first))
            } finally {
                fixture.release.countDown()
                command(first, "cleanup")
                command(next, "cleanup")
            }
        }
    }

    @Test fun persistentFailureManualRetryCorruptionRepairAndReaderOwnershipUseOneWriter() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val first = id(); val reader = Any()
            try {
                configure(fixture, first); fixture.failSecond = true; command(first, "queue")
                waitFor("404 failure") { app.dao.download(first)?.state == "Failed" }
                assertEquals(1, app.dao.download(first)!!.done)
                fixture.failSecond = false; command(first, "queue"); command(first, "recover"); complete(first)
                assertEquals(1, fixture.count(first, 0))
                ChapterFiles.reading(reader, listOf(first))
                try { command(first, "delete"); fail("Displayed pages must be retained") } catch (expected: Exception) { assertTrue(expected.message.orEmpty().contains("Close this chapter")) }
                assertTrue(pageFile(app, first, 0).exists()); assertEquals("Complete", app.dao.download(first)!!.state)
                ChapterFiles.releaseReader(reader)
                pageFile(app, first, 1).writeText("corrupted")
                val report = DownloadMaintenance(app).scan(setOf(first)) {}
                assertEquals(1, report.damaged)
                command(first, "queue"); complete(first)
                assertEquals(1, fixture.count(first, 0)); assertEquals(1, fixture.count(first, 2))
                assertTrue(validImage(pageFile(app, first, 1)))
                // A valid image with changed bytes must also fail the stored integrity identity.
                val changed = Bitmap.createBitmap(48, 64, Bitmap.Config.ARGB_8888)
                changed.eraseColor(android.graphics.Color.RED)
                pageFile(app, first, 1).outputStream().use { changed.compress(Bitmap.CompressFormat.PNG, 100, it) }
                changed.recycle()
                assertTrue(validImage(pageFile(app, first, 1)))
                app.dao.putDownload(app.dao.download(first)!!.copy(state = "Failed"))
                command(first, "queue"); complete(first)
                assertArrayEquals(fixture.bytes, pageFile(app, first, 1).readBytes())
                assertEquals(1, fixture.count(first, 0)); assertEquals(1, fixture.count(first, 2))
            } finally { ChapterFiles.releaseReader(reader); command(first, "cleanup") }
        }
    }

    @Test fun explicitRetrySupersedesAWorkerStillFinishingItsFailure() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val first = id(); val finishing = CompletableDeferred<Unit>()
            val previous = app.downloadRuntime!!
            app.downloadRuntime = object : DownloadRuntime by previous {
                override suspend fun beforeFinish(id: String) {
                    if (id == first && app.dao.download(id)?.state == "Failed") {
                        finishing.complete(Unit); awaitCancellation()
                    }
                }
            }
            try {
                configure(fixture, first); fixture.failSecond = true; command(first, "queue")
                withTimeout(15000) { finishing.await() }
                assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork("download-$first").get().any { it.state == WorkInfo.State.RUNNING })
                fixture.failSecond = false; command(first, "queue"); complete(first)
                assertEquals(1, fixture.count(first, 0))
            } finally { command(first, "cleanup"); app.downloadRuntime = previous }
        }
    }

    @Test fun movingQueuedTitlesChangesTheNextWorkerWithoutInterruptingTheCurrentWriter() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val first = id(); val second = id(); val third = id()
            try {
                for (id in listOf(first, second, third)) configure(fixture, id)
                fixture.holdSecond = true; command(first, "queue")
                assertTrue(withContext(Dispatchers.IO) { fixture.blocked.await(10, TimeUnit.SECONDS) })
                command(second, "queue"); command(third, "queue")
                DownloadCoordinator(app).move(app.dao.download(third)!!, null)
                val runningRank = app.dao.download(first)!!.queuePosition
                assertEquals(listOf(first), fixture.manifests.toList())
                fixture.holdSecond = false; fixture.release.countDown()
                complete(first); complete(third); complete(second)
                assertEquals(listOf(first, third, second), fixture.manifests.toList())
                assertEquals(runningRank, app.dao.download(first)!!.queuePosition)
            } finally { fixture.release.countDown(); for (id in listOf(first, second, third)) command(id, "cleanup") }
        }
    }

    @Test fun lowStorageWaitAndInterruptedNetworkPreserveBackoffUntilExplicitRetry() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val first = id()
            try {
                configure(fixture, first)
                command(first, "low", Bundle().apply { putBoolean("value", true) }); command(first, "queue")
                waitFor("storage wait") { app.dao.download(first)?.state == "Waiting for storage" }
                assertEquals(0, fixture.server.requestCount)
                command(first, "pause"); command(first, "low", Bundle().apply { putBoolean("value", false) })
                fixture.resetSecond = true; command(first, "queue")
                waitFor("network retry") { app.dao.download(first)?.state == "Retrying" }
                val manager = WorkManager.getInstance(app)
                waitFor("backoff persisted") { manager.getWorkInfosForUniqueWork("download-$first").get().any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } }
                val before = manager.getWorkInfosForUniqueWork("download-$first").get().last().id
                command(first, "recover")
                assertEquals(before, manager.getWorkInfosForUniqueWork("download-$first").get().last().id)
                command(first, "pause"); fixture.resetSecond = false; command(first, "queue"); complete(first)
                assertEquals(1, fixture.count(first, 0))
            } finally { command(first, "cleanup") }
        }
    }

    @Test fun delayedHeadKeepsItsWakeupWhileEligibleWorkFromAnotherOriginOvertakesIt() = runBlocking<Unit> {
        Fixture().use { deferred ->
            Fixture().use { eligible ->
                val first = id(); val sameProvider = id(); val next = sourceId("weeb", "/reader/${id()}")
                val manager = WorkManager.getInstance(app)
                val previousRuntime = app.downloadRuntime!!
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    val url = chain.request().url
                    val target = eligible.server.url("/").newBuilder().host("127.0.0.1")
                        .encodedPath(url.encodedPath).encodedQuery(url.encodedQuery).build()
                    chain.proceed(chain.request().newBuilder().url(target).build())
                }.build()
                val secondSource = Sources(client, client)
                app.downloadRuntime = object : DownloadRuntime by previousRuntime {
                    override fun source(id: String): Sources? = if (id == next) secondSource else previousRuntime.source(id)
                }
                suspend fun wakeup() = manager.pendingChapter(first)?.takeIf {
                    it.state == WorkInfo.State.ENQUEUED && it.tagNumber(RETRY_DEADLINE_TAG) != null
                }
                suspend fun waitForDownload(label: String, id: String, ready: suspend (Download?) -> Boolean) {
                    try {
                        waitFor(label) { ready(app.dao.download(id)) }
                    } catch (error: IllegalStateException) {
                        throw AssertionError("${error.message}: ${app.dao.download(id)}; " +
                            "work=${manager.pendingChapter(id)}; first requests=${deferred.calls}; second requests=${eligible.calls}", error)
                    }
                }
                try {
                    deferred.deferManifest = true
                    configure(deferred, first); configure(deferred, sameProvider)
                    command(first, "queue")
                    waitForDownload("durable delayed continuation", first) { it?.state == "Retrying" && wakeup() != null }
                    val original = requireNotNull(wakeup())
                    val rank = app.dao.download(first)!!.queuePosition
                    command(sameProvider, "queue")
                    enqueueDownload(app, Release(next, next, "1", null, "", "en", emptyList(), "Other provider", 1), app.settings.flow.first())
                    waitForDownload("second provider completion", next) { it?.state == "Complete" }
                    command(first, "recover")
                    assertEquals(original.id, wakeup()!!.id)
                    assertEquals(listOf(first), deferred.manifests.toList())
                    assertEquals("Queued", app.dao.download(sameProvider)!!.state)

                    val coordinator = DownloadCoordinator(app)
                    coordinator.setWifiOnly(true)
                    val tightened = requireNotNull(wakeup())
                    assertEquals(original.id, tightened.id)
                    assertEquals(NetworkType.UNMETERED, tightened.constraints.requiredNetworkType)
                    assertEquals(original.tagNumber(ATTEMPT_BASE_TAG), tightened.tagNumber(ATTEMPT_BASE_TAG))
                    assertEquals(original.nextScheduleTimeMillis, tightened.nextScheduleTimeMillis)
                    assertEquals(rank, app.dao.download(first)!!.queuePosition)
                    coordinator.setWifiOnly(false)
                    assertEquals(NetworkType.CONNECTED, wakeup()!!.constraints.requiredNetworkType)
                    assertEquals("Retrying", app.dao.download(first)!!.state)
                } finally {
                    app.dao.download(next)?.let { DownloadCoordinator(app).delete(it) }
                    command(sameProvider, "cleanup")
                    command(first, "cleanup")
                    app.downloadRuntime = previousRuntime
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        }
    }

    @Test fun incompatibleManifestFailureKeepsPreviouslyPublishedPagesUntilReplacementCompletes() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val first = id()
            try {
                configure(fixture, first)
                fixture.failSecond = true
                command(first, "queue")
                waitFor("first revision fails after one image") { app.dao.download(first)?.state == "Failed" }
                val oldDirectory = chapterDirectory(app, first)
                val oldManifest = java.io.File(oldDirectory, "manifest").readText()
                val oldBytes = pageFile(app, first, 0).readBytes()
                fixture.revision = "revision2"
                command(first, "queue")
                waitFor("replacement revision also fails after one image") { app.dao.download(first)?.state == "Failed" }
                assertEquals(oldDirectory, chapterDirectory(app, first))
                assertEquals(oldManifest, java.io.File(oldDirectory, "manifest").readText())
                assertArrayEquals(oldBytes, pageFile(app, first, 0).readBytes())
                assertEquals(1, app.dao.download(first)!!.done)
                fixture.failSecond = false
                command(first, "queue")
                complete(first)
                // Room publishes Complete before the worker durably retires the old files.
                // Wait for that separate boundary before exercising fixture deletion.
                val publication = PublishedChapter(chapterStorageRoot(app, first))
                waitFor("replacement checkpoint retirement") { !publication.hasPendingCheckpoint() }
                assertNotEquals(oldDirectory, chapterDirectory(app, first))
                assertNotEquals(oldManifest, java.io.File(chapterDirectory(app, first), "manifest").readText())
                assertFalse("Previous manifest should be retired", java.io.File(oldDirectory, "manifest").exists())
                assertEquals(1, fixture.count("${first}revision2", 0))
            } finally { command(first, "cleanup") }
        }
    }

    @Test fun fiveFailedReplacementRevisionsKeepOnlyTheCurrentCandidate() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val id = id()
            var revision = 0
            var fail = true
            val calls = ConcurrentHashMap<String, Int>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val path = request.url.encodedPath
                calls.merge(path, 1, Int::plus)
                val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
                when {
                    path.startsWith("/at-home/") -> response.code(200)
                        .body("""{"baseUrl":"https://revision.invalid","chapter":{"hash":"rev$revision","data":["0.png","1.png"],"dataSaver":["0.png","1.png"]}}""".toResponseBody())
                    fail && path.endsWith("/1.png") -> response.code(404).body("".toResponseBody())
                    else -> response.code(200).body(fixture.bytes.toResponseBody())
                }.build()
            }.build()
            val source = Sources(client, client)
            val runtime = app.downloadRuntime
            suspend fun attempt(): ListenableWorker.Result {
                val old = app.dao.download(id) ?: Download(id, id, "Revision fixture", 0)
                app.dao.putDownload(old.copy(state = "Queued"))
                val worker = TestListenableWorkerBuilder<ChapterDownloadWorker>(app)
                    .setInputData(workDataOf("chapter" to id)).build()
                return worker.download(source)
            }
            fun firstPageRequests() = (calls["/data/rev$revision/0.png"] ?: 0) + (calls["/data-saver/rev$revision/0.png"] ?: 0)
            val root = chapterStorageRoot(app, id)
            try {
                app.startupRecovery?.join()
                assertEquals(ListenableWorker.Result.failure(), attempt())
                assertEquals("Failed", app.dao.download(id)?.state)
                val original = pageFile(app, id, 0)
                val originalDigest = original.readBytes()
                val unknown = java.io.File(root, "unknown-fixture").apply { writeText("unowned") }
                repeat(5) { n ->
                    revision = n + 1
                    assertEquals(ListenableWorker.Result.failure(), attempt())
                    assertEquals("Failed", app.dao.download(id)?.state)
                    assertEquals(root, chapterDirectory(app, id))
                    assertArrayEquals(originalDigest, original.readBytes())
                    assertEquals("unowned", unknown.readText())
                }
                val stages = root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("generation-") }
                assertEquals("Five failed replacements must not retain five partial generations", 1, stages.size)
                assertEquals(1, firstPageRequests())
                val unfinishedDigest = java.io.File(stages.single(), "0.img.sha256.part").apply { writeText("interrupted") }
                val manifestRequests = calls.filterKeys { it.startsWith("/at-home/") }.values.sum()
                app.downloadRuntime = object : DownloadRuntime {
                    override fun availableBytes(id: String, directory: java.io.File): Long? = 0L
                }
                assertEquals(ListenableWorker.Result.retry(), attempt())
                assertEquals("Waiting for storage", app.dao.download(id)?.state)
                assertEquals(manifestRequests, calls.filterKeys { it.startsWith("/at-home/") }.values.sum())
                assertEquals(stages, root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("generation-") })
                assertArrayEquals(originalDigest, original.readBytes())
                app.downloadRuntime = runtime
                fail = false
                assertEquals(ListenableWorker.Result.success(), attempt())
                assertEquals("Complete", app.dao.download(id)?.state)
                assertEquals("Retry of the same identity must reuse its staged page", 1, firstPageRequests())
                assertEquals(stages.single(), chapterDirectory(app, id))
                assertFalse("The worker reclaims its own interrupted digest temporary", unfinishedDigest.exists())
                assertEquals("unowned", unknown.readText())
            } finally {
                app.downloadRuntime = runtime
                app.dao.removeDownload(id)
                root.deleteRecursively()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    @Test fun startupPrunesOnlyKnownLongIdStagesAndSkipsPinnedOrPendingStorage() = runBlocking<Unit> {
        val id = id() + "x".repeat(280)
        val root = chapterStorageRoot(app, id)
        assertEquals("chapters-v2", root.parentFile?.name)
        val publication = PublishedChapter(root)
        fun stage(identity: String) = publication.replacement(identity).apply {
            assertTrue(mkdirs())
            java.io.File(this, "manifest").writeText(identity)
            java.io.File(this, "0.img").writeText(identity)
        }
        val owner = Any()
        try {
            app.startupRecovery?.join()
            val first = stage("old")
            val last = stage("newer")
            assertTrue(first.setLastModified(2_000))
            assertTrue(last.setLastModified(4_000))
            val pending = stage("pending")
            java.io.File(pending, "pending-room-checkpoint").writeText("1")
            val ambiguous = stage("unknown")
            java.io.File(ambiguous, "unowned").writeText("keep")
            app.dao.putDownload(Download(id, id, "Long fixture", 1, 0, "Paused"))
            ChapterFiles.reading(owner, listOf(id))
            LocalFiles.recoverInterrupted(app)
            assertTrue("Reader pins protect the chapter during recovery", first.exists())
            ChapterFiles.releaseReader(owner)
            LocalFiles.recoverInterrupted(app)
            assertFalse(first.exists())
            assertTrue(last.isDirectory)
            assertTrue(pending.isDirectory)
            assertTrue(ambiguous.isDirectory)
            assertEquals("Paused", app.dao.download(id)?.state)
            val retry = stage("most recent")
            ChapterFiles.locked(id) { publication.publish(pending, 1) }
            LocalFiles.recoverInterrupted(app)
            assertEquals(pending, publication.current())
            assertTrue("Do not prune before resolving the published Room checkpoint", last.exists())
            assertTrue(retry.exists())
        } finally {
            ChapterFiles.releaseReader(owner)
            app.dao.removeDownload(id)
            root.deleteRecursively()
        }
    }

    @Test fun oversizedRouteResolvesItsOwnCheckpointWithoutBlockingOrdinaryWork() = runBlocking<Unit> {
        app.startupRecovery?.join()
        val long = sourceId("hive", "/series/${id()}/chapter-${"x".repeat(9000)}")
        val ordinary = id()
        val client = OkHttpClient.Builder().addInterceptor { error("Recovery must not call the source") }.build()
        val rows = listOf(long, "$long-other", ordinary)
        Fixture().use { fixture ->
            try {
                for (key in rows) {
                    val publication = PublishedChapter(chapterStorageRoot(app, key))
                    val stage = publication.replacement("fixture")
                    check(stage.mkdirs())
                    java.io.File(stage, "manifest").writeText("fixture")
                    writePageDigest(java.io.File(stage, "0.img").apply { writeBytes(fixture.bytes) })
                    publication.publish(stage, 1)
                    app.dao.putDownload(Download(key, key, "Same name", 0))
                }
                for (key in listOf(long, ordinary)) {
                    downloadRequest(key, Settings(), attemptBase = 3)
                    val input = chapterWorkInput(key, 3)
                    assertEquals(3, input.getInt("attemptBase", 0))
                    assertEquals(key.takeIf { it == ordinary }, input.getString("chapter"))
                    val worker = TestListenableWorkerBuilder<ChapterDownloadWorker>(app).setInputData(input).build()
                    assertEquals(ListenableWorker.Result.success(), worker.download(Sources(client, client)))
                    assertEquals("Complete", app.dao.download(key)?.state)
                    assertEquals("Queued", app.dao.download("$long-other")?.state)
                }
            } finally {
                rows.forEach { app.dao.removeDownload(it); chapterStorageRoot(app, it).deleteRecursively() }
                client.dispatcher.executorService.shutdown()
            }
        }
    }

    @Test fun interruptedRoomCheckpointRecoversPublishedReplacementWithoutSourceIo() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val id = id()
            val root = chapterStorageRoot(app, id)
            val published = PublishedChapter(root)
            val old = java.io.File(root, "0.img")
            val identity = "revision-2/page-0\nrevision-2/page-1"
            val candidate = published.replacement(identity)
            val client = OkHttpClient.Builder().addInterceptor { error("Recovery must not call the source") }.build()
            try {
                assertTrue(candidate.mkdirs())
                java.io.File(candidate, "manifest").writeText(identity)
                old.writeText("old, still visible before publication")
                repeat(2) {
                    val page = java.io.File(candidate, "$it.img").apply { writeBytes(fixture.bytes) }
                    writePageDigest(page)
                }
                assertEquals(old, pageFile(app, id, 0))
                app.dao.putDownload(Download(id, id, "Interrupted", 3, 1, "Downloading"))
                ChapterFiles.locked(id) { published.publish(candidate, 2) }
                assertEquals(1, app.dao.download(id)!!.done)
                // Simulate restart after the pointer was written but before Room committed.
                suspend fun recover() = TestListenableWorkerBuilder<ChapterDownloadWorker>(app)
                    .setInputData(workDataOf("chapter" to id)).build().download(Sources(client, client))
                val pending = java.io.File(candidate, "pending-room-checkpoint")
                pending.writeText("1")
                assertEquals(ListenableWorker.Result.retry(), recover())
                assertEquals("Waiting for storage", app.dao.download(id)!!.state)
                assertEquals(1, app.dao.download(id)!!.done)
                assertTrue(old.isFile)
                assertEquals("1", pending.readText())
                pending.writeText("2")
                app.dao.putDownload(app.dao.download(id)!!.copy(state = "Queued"))
                assertEquals(ListenableWorker.Result.success(), recover())
                assertEquals("Complete", app.dao.download(id)!!.state)
                assertEquals(2, app.dao.download(id)!!.done)
                assertEquals(2, app.dao.download(id)!!.total)
                assertEquals(candidate, chapterDirectory(app, id))
                assertFalse(old.exists())
            } finally {
                root.deleteRecursively()
                app.dao.removeDownload(id)
                client.dispatcher.executorService.shutdown()
            }
        }
    }

    @Test fun startupFinishesVerifiedReplacementAfterRoomAlreadyCommitted() = runBlocking<Unit> {
        Fixture().use { fixture ->
            app.startupRecovery?.join()
            val id = id()
            val root = chapterStorageRoot(app, id)
            val published = PublishedChapter(root)
            val identity = "committed-replacement/page-0"
            val candidate = published.replacement(identity)
            val reader = Any()
            try {
                assertTrue(candidate.mkdirs())
                val predecessor = java.io.File(root, "0.img").apply { writeBytes(fixture.bytes) }
                val page = java.io.File(candidate, "0.img").apply { writeBytes(fixture.bytes) }
                java.io.File(candidate, "manifest").writeText(identity)
                val row = Download(id, id, "Committed fixture", 1, 1, "Complete")
                app.dao.putDownload(row)
                ChapterFiles.locked(id) { published.publish(candidate, 1) }
                // Complete in Room does not authorize removal when a page lacks proof.
                LocalFiles.recoverInterrupted(app)
                assertTrue(published.hasPendingCheckpoint())
                assertTrue(predecessor.isFile)
                writePageDigest(page)
                ChapterFiles.reading(reader, listOf(id))
                LocalFiles.recoverInterrupted(app)
                assertTrue("Deferred retirement must retain its checkpoint", published.hasPendingCheckpoint())
                assertTrue(predecessor.isFile)
                ChapterFiles.releaseReader(reader)
                assertEquals(1, DownloadMaintenance(app).scan(setOf(id)) {}.checked)
                assertFalse(published.hasPendingCheckpoint())
                assertFalse(predecessor.exists())
                assertEquals(page, pageFile(app, id, 0))
                assertArrayEquals(fixture.bytes, page.readBytes())
                assertEquals(row, app.dao.download(id))
            } finally {
                ChapterFiles.releaseReader(reader)
                app.dao.removeDownload(id)
                root.deleteRecursively()
            }
        }
    }
}
