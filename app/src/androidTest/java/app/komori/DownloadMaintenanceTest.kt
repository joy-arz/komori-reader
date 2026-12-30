package app.komori

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class DownloadMaintenanceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
    private fun image(id: String, page: Int, color: Int = 0) {
        chapterDirectory(app, id).mkdirs()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        pageFile(app, id, page).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun scanFindsMissingAndChangedPagesRetainsGoodPagesAndSkipsActiveChapters() = runBlocking {
        val id = "scan-${UUID.randomUUID()}"
        val active = "active-${UUID.randomUUID()}"
        try {
            image(id, 0); image(id, 1)
            writePageDigest(pageFile(app, id, 1))
            image(id, 1, -1) // Still a decodable image, but bytes differ from its saved checksum.
            val retained = pageFile(app, id, 0).readBytes()
            app.dao.putDownload(Download(id, id, "Scan fixture", 3, 3, "Complete"))
            app.dao.putDownload(Download(active, active, "Active fixture", 1, 0, "Downloading"))
            val result = DownloadMaintenance(app).scan(setOf(id, active)) { }
            assertEquals(1, result.checked)
            assertEquals(2, result.damaged)
            assertEquals(1, result.baselined)
            assertEquals(1, result.skipped)
            assertEquals("Needs repair", app.dao.download(id)!!.state)
            assertEquals(1, app.dao.download(id)!!.done)
            assertArrayEquals(retained, pageFile(app, id, 0).readBytes())
            assertTrue(repairMarker(app, id, 1).exists())
            assertTrue(repairMarker(app, id, 2).exists())
            assertEquals("Downloading", app.dao.download(active)!!.state)
            assertFalse(repairMarker(app, active, 0).exists())
            image(id, 1); writePageDigest(pageFile(app, id, 1)); repairMarker(app, id, 1).delete()
            image(id, 2); writePageDigest(pageFile(app, id, 2)); repairMarker(app, id, 2).delete()
            val second = DownloadMaintenance(app).scan(setOf(id)) { }
            assertEquals(0, second.damaged)
            assertEquals("Complete", app.dao.download(id)!!.state)
        } finally {
            listOf(id, active).forEach { chapterDirectory(app, it).deleteRecursively(); app.dao.removeDownload(it) }
        }
    }

    @Test fun verifiedResumeWinsAgainstDeleteReadWaitingForTheQueue() = runBlocking<Unit> {
        app.startupRecovery?.join()
        val id = sourceId("atsu", "/chapter/${UUID.randomUUID()}/")
        val row = Download(id, id, "Blocked", 2, 1, "Verification required")
        try {
            image(id, 0)
            app.dao.putDownload(row)
            app.dao.putProgress(Progress(id, id, "$id|en|?|1", completed = true))
            val preview = ReadDownloadPreview(listOf(row), 0, emptyMap())
            withContext(Dispatchers.IO) {
                val waiting = withDownloadQueueMutation {
                    val deletion = async(start = CoroutineStart.UNDISPATCHED) { DownloadMaintenance(app).deleteRead(preview) }
                    assertNull(withTimeoutOrNull(500) { deletion.await() })
                    app.dao.putDownload(row.copy(state = "Queued"))
                    deletion
                }
                assertEquals(0, withTimeout(5000) { waiting.await() })
            }
            assertEquals("Queued", app.dao.download(id)?.state)
            assertTrue(pageFile(app, id, 0).isFile)
        } finally {
            chapterStorageRoot(app, id).deleteRecursively()
            app.dao.removeDownload(id)
            app.dao.resetProgress(id)
        }
    }

    @Test fun deletePreviewRechecksProgressAndQueueStateAndKeepsLibraryHistory() = runBlocking {
        val ids = List(4) { "cleanup-${UUID.randomUUID()}" }
        try {
            for (id in ids) {
                app.dao.putManga(Manga(id, id, "", ""))
                app.dao.putShelf(Shelf(id, saved = true))
                app.dao.putProgress(Progress(id, id, "$id-1", completed = true))
                image(id, 0)
                app.dao.putDownload(Download(id, id, "Read fixture", 1, 1, "Complete"))
            }
            val repository = DownloadMaintenance(app)
            val full = repository.previewRead()
            val preview = full.copy(chapters = full.chapters.filter { it.releaseId in ids })
            assertEquals(4, preview.chapters.size)
            assertTrue(preview.bytes > 0)
            app.dao.putProgress(app.dao.progress(ids[1])!!.copy(completed = false))
            app.dao.putDownload(app.dao.download(ids[2])!!.copy(state = "Queued"))
            app.dao.putDownload(app.dao.download(ids[3])!!.copy(total = 2))
            assertEquals(1, repository.deleteRead(preview))
            assertNull(app.dao.download(ids[0]))
            assertFalse(chapterDirectory(app, ids[0]).exists())
            assertTrue(app.dao.shelf(ids[0])!!.saved)
            assertTrue(app.dao.progress(ids[0])!!.completed)
            ids.drop(1).forEach { assertNotNull(app.dao.download(it)); assertTrue(pageFile(app, it, 0).exists()) }
        } finally {
            ids.forEach { chapterDirectory(app, it).deleteRecursively(); app.dao.removeDownload(it); app.dao.resetProgress(it)
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(it))
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(it)) }
        }
    }

    @Test fun deleteReadSkipsNewReaderPinAndPendingPublicationAndContinues() = runBlocking {
        app.startupRecovery?.join()
        val ids = List(3) { "delete-read-${UUID.randomUUID()}" }
        val (reading, pending, removable) = ids
        val owner = Any()
        try {
            val rows = ids.map { id ->
                app.dao.putProgress(Progress(id, id, "$id-1", completed = true))
                image(id, 0)
                writePageDigest(pageFile(app, id, 0))
                Download(id, id, "Read fixture", 1, 1, "Complete").also { app.dao.putDownload(it) }
            }
            val repository = DownloadMaintenance(app)
            val preview = repository.previewRead()
            assertEquals(ids.toSet(), preview.chapters.filter { it.releaseId in ids }.map { it.releaseId }.toSet())
            val selection = preview.copy(chapters = rows)
            val legacy = pageFile(app, pending, 0)
            val published = PublishedChapter(chapterStorageRoot(app, pending))
            ChapterFiles.locked(pending) {
                val generation = published.replacement("pending-delete-read")
                check(generation.mkdirs())
                val page = legacy.copyTo(File(generation, "0.img"))
                writePageDigest(page)
                published.publish(generation, 1)
            }
            ChapterFiles.reading(owner, listOf(reading))
            val protected = rows.take(2).associateWith { pageFile(app, it.releaseId, 0).readBytes() }

            assertEquals(1, repository.deleteRead(selection))
            assertNull(app.dao.download(removable))
            assertFalse(chapterStorageRoot(app, removable).exists())
            assertTrue(published.hasPendingCheckpoint())
            assertTrue(legacy.exists())
            for ((row, bytes) in protected) {
                assertEquals(row, app.dao.download(row.releaseId))
                val page = pageFile(app, row.releaseId, 0)
                assertArrayEquals(bytes, page.readBytes())
                assertEquals(imageDigest(page), File(page.parentFile, "0.img.sha256").readText())
            }
            ids.forEach { assertTrue(app.dao.progress(it)!!.completed) }

            ChapterFiles.releaseReader(owner)
            assertEquals(1, repository.deleteRead(selection))
            assertNull(app.dao.download(reading))
            assertFalse(chapterStorageRoot(app, reading).exists())
            assertEquals(rows[1], app.dao.download(pending))
        } finally {
            ChapterFiles.releaseReader(owner)
            ids.forEach { id ->
                chapterStorageRoot(app, id).deleteRecursively()
                app.dao.removeDownload(id)
                app.dao.resetProgress(id)
            }
        }
    }

    @Test fun inspectionSkipsOutOfRangePreManifestTotalsAndStillChecksHealthyCopies() = runBlocking {
        val id = "estimate-${UUID.randomUUID()}"
        val healthy = "healthy-$id"
        val stopped = Download(id, id, "No manifest", MAX_CHAPTER_PAGES + 1, 0, "Paused")
        try {
            app.dao.putDownload(stopped)
            image(healthy, 0)
            app.dao.putDownload(Download(healthy, healthy, "Healthy", 1, 1, "Complete"))
            assertEquals(IntegrityReport(1, 0, 1, 1), DownloadMaintenance(app).scan(setOf(id, healthy)) {})
            ChapterFiles.locked(id) {
                markPageForRepair(app, id, 0)
                reconcileDownload(app, id)
            }
            assertEquals(stopped, app.dao.download(id))
            assertFalse(chapterStorageRoot(app, id).exists())
        } finally {
            listOf(id, healthy).forEach { chapterStorageRoot(app, it).deleteRecursively(); app.dao.removeDownload(it) }
        }
    }

    @Test fun scanContinuesAfterAnEntireChapterDirectoryIsMissing() = runBlocking {
        val token = UUID.randomUUID()
        val missing = "scan-a-$token"
        val healthy = "scan-b-$token"
        try {
            app.dao.putDownload(Download(missing, missing, "Missing", 2, 2, "Complete"))
            image(healthy, 0)
            app.dao.putDownload(Download(healthy, healthy, "Healthy", 1, 1, "Complete", queuePosition = 1))
            val result = DownloadMaintenance(app).scan(setOf(missing, healthy)) {}
            assertEquals(IntegrityReport(2, 2, 1, 0), result)
            assertEquals("Needs repair", app.dao.download(missing)!!.state)
            assertFalse(chapterDirectory(app, missing).exists())
            assertEquals("Complete", app.dao.download(healthy)!!.state)
        } finally {
            listOf(missing, healthy).forEach { chapterStorageRoot(app, it).deleteRecursively(); app.dao.removeDownload(it) }
        }
    }

    @Test fun exportRejectsDecodableDigestMismatchBeforeTouchingDestinationAndAllowsUnsignedLegacy() = runBlocking {
        val id = "export-${UUID.randomUUID()}"
        val destination = File(app.cacheDir, "$id.cbz").apply { writeText("do not truncate") }
        try {
            image(id, 0)
            writePageDigest(pageFile(app, id, 0))
            image(id, 0, -1)
            val row = Download(id, id, "Export fixture", 1, 1, "Complete")
            app.dao.putDownload(row)
            val uri = android.net.Uri.fromFile(destination)
            val failure = runCatching { LocalFiles.export(app, row, uri, null) {} }.exceptionOrNull()
            assertTrue(failure is ContentFailure)
            assertEquals("do not truncate", destination.readText())
            assertTrue(File(chapterDirectory(app, id), "0.img.sha256").delete())
            LocalFiles.export(app, row, uri, null) {}
            java.util.zip.ZipFile(destination).use { assertEquals(1, it.size()) }
            assertFalse(File(chapterDirectory(app, id), "0.img.sha256").exists())
        } finally {
            destination.delete()
            chapterStorageRoot(app, id).deleteRecursively()
            app.dao.removeDownload(id)
        }
    }

    @Test fun cancellingAfterTheLastStagedPageDoesNotTouchTheDestination() = runBlocking<Unit> {
        val id = "export-stop-${UUID.randomUUID()}"
        val destination = File(app.cacheDir, "$id.cbz").apply { writeText("keep this document") }
        val exports = File(app.cacheDir, "exports")
        val before = exports.list().orEmpty().toSet()
        try {
            image(id, 0)
            val row = Download(id, id, "Stopped export fixture", 1, 1, "Complete")
            app.dao.putDownload(row)
            val destinationAccessed = AtomicBoolean()
            val exported = launch {
                val owner = currentCoroutineContext().job
                LocalFiles.export(app, row, android.net.Uri.fromFile(destination), null,
                    onDestinationAccess = { destinationAccessed.set(true) }) {
                    owner.cancel()
                }
            }
            exported.join()
            assertTrue(exported.isCancelled)
            assertFalse("A cancelled export accessed the selected document", destinationAccessed.get())
            assertEquals("keep this document", destination.readText())
            assertEquals(before, exports.list().orEmpty().toSet())
        } finally {
            destination.delete()
            chapterStorageRoot(app, id).deleteRecursively()
            app.dao.removeDownload(id)
        }
    }

    @Test fun longSourceRoutesGetStableBoundedDirectoriesWithoutRenamingLegacyChapters() {
        val token = UUID.randomUUID()
        val long = sourceId("weebcentral", "/chapter/$token/${"long-title-".repeat(40)}")
        val short = sourceId("local", "/chapter/$token/")
        val legacy = File(app.filesDir, "chapters/$short")
        try {
            legacy.mkdirs()
            File(legacy, "0.img").writeText("legacy")
            assertEquals("legacy", pageFile(app, short, 0).readText())
            assertTrue(long.toByteArray().size > 255)
            val directory = chapterStorageRoot(app, long)
            assertTrue(directory.name.length <= 255)
            assertNotEquals(directory, chapterStorageRoot(app, "$long-x"))
            assertTrue(directory.mkdirs())
            pageFile(app, long, 0).writeText("new path")
            assertEquals("new path", pageFile(app, long, 0).readText())
        } finally {
            legacy.deleteRecursively()
            chapterStorageRoot(app, long).deleteRecursively()
        }
    }
}
