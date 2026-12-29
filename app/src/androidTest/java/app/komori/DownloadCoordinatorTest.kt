package app.komori

import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.komori.data.*
import app.komori.domain.DownloadDeleteIntent
import app.komori.ui.ReaderViewModel
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DownloadCoordinatorTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
    private val manager get() = WorkManager.getInstance(app)
    private val coordinator get() = DownloadCoordinator(app)
    private val bytes = byteArrayOf(3, 1, 4, 1, 5)

    @Test fun clearUnfinishedKeepsAChapterThatCompletesWhileWaitingForQueueLock() = runBlocking {
        assertStaleClearKeepsDownload("Queued", "Complete", DownloadDeleteIntent.Unfinished)
    }

    @Test fun clearStoppedKeepsAChapterThatResumesWhileWaitingForQueueLock() = runBlocking {
        assertStaleClearKeepsDownload("Paused", "Queued", DownloadDeleteIntent.StoppedOnly)
    }

    private suspend fun assertStaleClearKeepsDownload(before: String, after: String, intent: DownloadDeleteIntent) = withFixtures { fixture ->
        val selected = fixture.seed(before)
        val unrelated = fixture.seed("Queued")
        val unrelatedWork = fixture.delayedWork(unrelated)
        val latest = selected.copy(state = after)
        val (result, selectedWork) = coroutineScope {
            val (clear, work) = withDownloadQueueMutation {
                val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                    coordinator.deleteMany(listOf(selected.releaseId), intent)
                }
                ChapterFiles.locked(selected.releaseId) { app.dao.putDownload(latest) }
                waiting to fixture.delayedWork(latest)
            }
            withTimeout(10_000) { clear.await() } to work
        }
        assertEquals("The selected $before chapter changed to $after and must not be removed", 0, result.removed)
        assertEquals(DownloadCoordinator.BulkDeleteResult(0, 1, 0), result)
        assertPreserved(latest)
        assertPreserved(unrelated)
        assertEquals(WorkInfo.State.ENQUEUED, manager.getWorkInfoById(selectedWork).get()?.state)
        assertEquals(WorkInfo.State.ENQUEUED, manager.getWorkInfoById(unrelatedWork).get()?.state)
    }

    @Test fun rechecksCompletionReaderAndPublicationAfterCancellationUnderChapterLock() = runBlocking {
        withFixtures { fixture ->
            val owner = Any()
            for (change in listOf("completion", "reader", "publication")) {
                val row = fixture.seed(if (change == "completion") "Queued" else "Paused")
                val id = row.releaseId
                val work = fixture.delayedWork(row)
                var expected = row
                try {
                    val result = coroutineScope {
                        val clear = ChapterFiles.locked(id) {
                            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                                coordinator.deleteMany(listOf(id), DownloadDeleteIntent.Unfinished)
                            }
                            // WorkManager's committed cancellation is the barrier, not a timing sleep.
                            withTimeout(10_000) {
                                manager.getWorkInfoByIdFlow(work).first { it?.state == WorkInfo.State.CANCELLED }
                            }
                            when (change) {
                                "completion" -> {
                                    expected = row.copy(state = "Complete")
                                    app.dao.putDownload(expected)
                                }
                                "reader" -> ChapterFiles.reading(owner, listOf(id))
                                else -> fixture.publish(id)
                            }
                            waiting
                        }
                        withTimeout(10_000) { clear.await() }
                    }
                    assertEquals(change, DownloadCoordinator.BulkDeleteResult(0, 1, 0), result)
                    assertPreserved(expected)
                    if (change == "publication")
                        assertTrue(PublishedChapter(chapterStorageRoot(app, id)).hasPendingCheckpoint())
                } finally { ChapterFiles.releaseReader(owner) }
            }
        }
    }

    @Test fun readerPinAfterFinalEligibilityCheckSkipsFileAndRowDeletion() = runBlocking {
        withFixtures { fixture ->
            val row = fixture.seed("Paused")
            val id = row.releaseId
            val owner = Any()
            var reachedDeleteBoundary = false
            val clear = DownloadCoordinator(app, beforeFileDelete = { target ->
                assertEquals(id, target)
                reachedDeleteBoundary = true
                ChapterFiles.reading(owner, listOf(id))
            })
            try {
                val report = clear.deleteMany(listOf(id), DownloadDeleteIntent.StoppedOnly)
                assertTrue("Must reach the boundary after the chapter-lock eligibility check", reachedDeleteBoundary)
                assertEquals(DownloadCoordinator.BulkDeleteResult(0, 1, 0), report)
                assertPreserved(row)
            } finally {
                ChapterFiles.releaseReader(owner)
            }

            assertEquals(DownloadCoordinator.BulkDeleteResult(1, 0, 0),
                coordinator.deleteMany(listOf(id), DownloadDeleteIntent.StoppedOnly))
            assertNull(app.dao.download(id))
            assertFalse(chapterStorageRoot(app, id).exists())
        }
    }

    @Test fun singleDeleteRejectsAReaderPinAtTheFileBoundaryAndCanBeRetried() = runBlocking {
        withFixtures { fixture ->
            val row = fixture.seed("Complete")
            val id = row.releaseId
            val owner = Any()
            val cover = OfflineTitleAssets.cover(app, row.mangaId).apply {
                parentFile!!.mkdirs()
                writeBytes(bytes)
            }
            val version = ChapterFiles.version(id)
            val deleting = DownloadCoordinator(app, beforeFileDelete = { target ->
                assertEquals(id, target)
                ChapterFiles.reading(owner, listOf(id))
            })
            try {
                val failure = runCatching { deleting.delete(row) }.exceptionOrNull()
                assertTrue("The final reader guard should reject deletion: $failure", failure is ContentFailure)
                assertPreserved(row)
                assertEquals(version, ChapterFiles.version(id))
                assertArrayEquals(bytes, cover.readBytes())

                ChapterFiles.releaseReader(owner)
                coordinator.delete(row)
                assertNull(app.dao.download(id))
                assertFalse(chapterStorageRoot(app, id).exists())
                assertFalse(cover.exists())
            } finally {
                ChapterFiles.releaseReader(owner)
                cover.delete()
            }
        }
    }

    @Test fun singleDeletePreservesPublicationThatAppearsAfterWorkCancellation() = runBlocking {
        withFixtures { fixture ->
            val row = fixture.seed("Complete")
            val id = row.releaseId
            val work = fixture.delayedWork(row)
            val failure = coroutineScope {
                val deleting = ChapterFiles.locked(id) {
                    val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                        runCatching { coordinator.delete(row) }.exceptionOrNull()
                    }
                    withTimeout(10_000) {
                        manager.getWorkInfoByIdFlow(work).first { it?.state == WorkInfo.State.CANCELLED }
                    }
                    fixture.publish(id)
                    waiting
                }
                withTimeout(10_000) { deleting.await() }
            }
            assertTrue("A pending publication should reject deletion: $failure", failure is ContentFailure)
            assertTrue(PublishedChapter(chapterStorageRoot(app, id)).hasPendingCheckpoint())
            assertPreserved(row)
            assertArrayEquals(bytes, File(chapterStorageRoot(app, id), "0.img").readBytes())

            val replacementWork = fixture.delayedWork(row)
            assertTrue(runCatching { coordinator.delete(row) }.exceptionOrNull() is ContentFailure)
            assertEquals(WorkInfo.State.ENQUEUED, manager.getWorkInfoById(replacementWork).get()?.state)
        }
    }

    @Test fun cancellingSingleDeleteAtFileBoundaryDoesNotInterruptRowAndCoverCleanup() = runBlocking {
        withFixtures { fixture ->
            val row = fixture.seed("Complete")
            val id = row.releaseId
            val cover = OfflineTitleAssets.cover(app, row.mangaId).apply {
                parentFile!!.mkdirs()
                writeBytes(bytes)
            }
            try {
                coroutineScope {
                    lateinit var deleting: Deferred<Unit>
                    val operation = DownloadCoordinator(app, beforeFileDelete = { deleting.cancel() })
                    deleting = async(start = CoroutineStart.LAZY) { operation.delete(row) }
                    deleting.start()
                    withTimeout(10_000) { deleting.join() }
                    assertTrue(deleting.isCancelled)
                }
                assertNull(app.dao.download(id))
                assertFalse(chapterStorageRoot(app, id).exists())
                assertFalse(cover.exists())
            } finally { cover.delete() }
        }
    }

    @Test fun mixedBatchAcrossChunksKeepsProtectedAndUnrelatedWorkAndReportsFailures() = runBlocking {
        withFixtures { fixture ->
            val reader = fixture.seed("Paused")
            val pending = fixture.seed("Paused")
            val corrupt = fixture.seed("Paused")
            val unrelated = fixture.seed("Paused")
            val removable = List(100) { fixture.seed("Paused") }
            val owner = Any()
            ChapterFiles.locked(pending.releaseId) { fixture.publish(pending.releaseId) }
            val corruptRoot = chapterStorageRoot(app, corrupt.releaseId)
            File(corruptRoot, "active-generation").writeText("invalid pointer")
            val protectedWork = listOf(reader, pending, corrupt, unrelated).map { fixture.delayedWork(it) }
            val removedWork = fixture.delayedWork(removable.last())
            ChapterFiles.reading(owner, listOf(reader.releaseId))
            try {
                val report = coordinator.deleteMany(
                    listOf(reader.releaseId) + removable.map { it.releaseId } +
                        listOf(pending.releaseId, corrupt.releaseId, "${corrupt.releaseId}-missing", reader.releaseId),
                    DownloadDeleteIntent.StoppedOnly,
                )
                assertEquals(DownloadCoordinator.BulkDeleteResult(100, 3, 1), report)
                removable.forEach {
                    assertNull(app.dao.download(it.releaseId))
                    assertFalse(chapterStorageRoot(app, it.releaseId).exists())
                }
                listOf(reader, pending, unrelated).forEach { assertPreserved(it) }
                assertEquals(corrupt, app.dao.download(corrupt.releaseId))
                val retained = File(corruptRoot, "0.img")
                assertArrayEquals(bytes, retained.readBytes())
                assertEquals(imageDigest(retained), File(corruptRoot, "0.img.sha256").readText())
                protectedWork.forEach { assertEquals(WorkInfo.State.ENQUEUED, manager.getWorkInfoById(it).get()?.state) }
                assertEquals(WorkInfo.State.CANCELLED, manager.getWorkInfoById(removedWork).get()?.state)
            } finally { ChapterFiles.releaseReader(owner) }
        }
    }

    @Test fun cancellationAfterFirstCommittedChunkCleansOnlyUnusedCovers() = runBlocking {
        withFixtures { fixture ->
            val first = fixture.seed("Paused")
            val next = fixture.seed("Paused")
            val firstCover = OfflineTitleAssets.cover(app, first.mangaId)
            val nextCover = OfflineTitleAssets.cover(app, next.mangaId)
            try {
                firstCover.parentFile!!.mkdirs()
                firstCover.writeBytes(bytes)
                nextCover.writeBytes(bytes)
                val ids = listOf(first.releaseId) + List(99) { "${first.releaseId}-missing-$it" } + next.releaseId
                val deleting = async {
                    coordinator.deleteMany(ids, DownloadDeleteIntent.ExplicitSelection) { cancel() }
                }
                withTimeout(10_000) { deleting.join() }
                assertTrue(deleting.isCancelled)
                assertNull(app.dao.download(first.releaseId))
                assertFalse(firstCover.exists())
                assertPreserved(next)
                assertArrayEquals(bytes, nextCover.readBytes())
            } finally {
                firstCover.delete()
                nextCover.delete()
            }
        }
    }

    @Test fun stopExplicitBulkDeletePreservesTheNextChunk() = runBlocking {
        withFixtures { fixture ->
            val first = fixture.seed("Paused")
            val next = fixture.seed("Paused")
            val firstWork = fixture.delayedWork(first)
            val nextWork = fixture.delayedWork(next)
            val vm = withContext(Dispatchers.Main) { ReaderViewModel(app) }
            try {
                val missing = List(99) { "${first.releaseId}-missing-$it" }
                val delete = ChapterFiles.locked(first.releaseId) {
                    val running = withContext(Dispatchers.Main) {
                        vm.batchDownloads(listOf(first.releaseId) + missing + next.releaseId, "Delete downloads")
                    }
                    // The first chunk has started, but cannot yet remove its files.
                    withTimeout(10_000) {
                        manager.getWorkInfoByIdFlow(firstWork).first { it?.state == WorkInfo.State.CANCELLED }
                    }
                    withContext(Dispatchers.Main) { vm.stopAddingDownloads() }
                    running
                }
                withTimeout(10_000) { delete.join() }
                assertPreserved(next)
                assertEquals(WorkInfo.State.ENQUEUED, manager.getWorkInfoById(nextWork).get()?.state)
                assertTrue(delete.isCancelled)
                assertNull(vm.bulkStatus.value)
                assertTrue(vm.notice.value.orEmpty().startsWith("Stopped deleting downloads."))
                if (app.dao.download(first.releaseId) == null) {
                    assertFalse(chapterStorageRoot(app, first.releaseId).exists())
                } else assertPreserved(first)

                withContext(Dispatchers.Main) { vm.batchDownloads(listOf(next.releaseId), "Delete downloads") }.join()
                assertNull(app.dao.download(next.releaseId))
                assertFalse(chapterStorageRoot(app, next.releaseId).exists())
                assertEquals(WorkInfo.State.CANCELLED, manager.getWorkInfoById(nextWork).get()?.state)
            } finally {
                withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            }
        }
    }

    @Test fun explicitSelectionStillDeletesCompletedCopyWithoutTouchingHistory() = runBlocking {
        withFixtures { fixture ->
            val row = fixture.seed("Complete")
            val id = row.releaseId
            val shelf = Shelf(id, saved = true, lastRelease = id)
            val progress = Progress(id, id, "chapter-1", completed = true)
            app.dao.putShelf(shelf)
            app.dao.putProgress(progress)
            try {
                assertEquals(DownloadCoordinator.BulkDeleteResult(1, 0, 0),
                    coordinator.deleteMany(listOf(id), DownloadDeleteIntent.ExplicitSelection))
                assertNull(app.dao.download(id))
                assertFalse(chapterStorageRoot(app, id).exists())
                assertEquals(shelf, app.dao.shelf(id))
                assertEquals(progress, app.dao.progress(id))
            } finally {
                app.dao.resetProgress(id)
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(id))
            }
        }
    }

    private suspend fun assertPreserved(row: Download) {
        assertEquals(row, app.dao.download(row.releaseId))
        val file = pageFile(app, row.releaseId, 0)
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(imageDigest(file), File(file.parentFile, "${file.name}.sha256").readText())
    }

    private suspend fun withFixtures(test: suspend (Fixtures) -> Unit) {
        app.startupRecovery?.join()
        val fixtures = Fixtures()
        try { test(fixtures) } finally { fixtures.clean() }
    }

    private inner class Fixtures {
        private val prefix = "clear-fixture-${UUID.randomUUID()}"
        private val ids = mutableListOf<String>()

        suspend fun seed(state: String): Download {
            val id = "$prefix-${ids.size}"
            ids += id
            val row = Download(id, id, "Clear fixture", 1, done = 1, state = state)
            val page = pageFile(app, id, 0)
            check(page.parentFile?.mkdirs() == true)
            page.writeBytes(bytes)
            writePageDigest(page)
            app.dao.putDownload(row)
            return row
        }

        suspend fun delayedWork(row: Download): UUID {
            val request = downloadRequest(row.releaseId, app.settings.flow.first(), delayMillis = TimeUnit.MINUTES.toMillis(30))
            manager.enqueueUniqueWork("download-${row.releaseId}", ExistingWorkPolicy.KEEP, request).result.get()
            return request.id
        }

        fun publish(id: String) {
            val publisher = PublishedChapter(chapterStorageRoot(app, id))
            val directory = publisher.replacement("published-at-clear")
            check(directory.mkdirs())
            val page = File(directory, "0.img").apply { writeBytes(bytes) }
            writePageDigest(page)
            publisher.publish(directory, 1)
        }

        suspend fun clean() = withDownloadQueueMutation {
            for (id in ids) {
                manager.cancelUniqueWork("download-$id").result.get()
                app.dao.removeDownload(id)
                chapterStorageRoot(app, id).deleteRecursively()
            }
        }
    }
}
