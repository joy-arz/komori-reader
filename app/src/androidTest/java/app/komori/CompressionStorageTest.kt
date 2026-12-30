package app.komori

import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.ChapterCompression
import app.komori.data.CompressionBatch
import app.komori.data.ChapterFiles
import app.komori.data.ContentFailure
import app.komori.data.Download
import app.komori.data.DownloadCoordinator
import app.komori.data.DownloadMaintenance
import app.komori.data.ImageFormats
import app.komori.data.IntegrityReport
import app.komori.data.LocalFiles
import app.komori.data.Manga
import app.komori.data.Progress
import app.komori.data.PublishedChapter
import app.komori.data.Shelf
import app.komori.data.StorageFailure
import app.komori.data.chapterDirectory
import app.komori.data.chapterStorageRoot
import app.komori.data.imageDigest
import app.komori.data.markPageForRepair
import app.komori.data.pageFile
import app.komori.data.reconcileDownload
import app.komori.data.repairMarker
import app.komori.data.sourceId
import app.komori.data.validImage
import app.komori.data.writePageDigest
import app.komori.ui.coverImageRequest
import app.komori.ui.ReaderViewModel
import app.komori.domain.Release
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile
import java.nio.file.Files
import kotlin.random.Random
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CompressionStorageTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
    private val width = 768
    private val height = 1024

    @Test fun mixedChapterPublishesSmallerFilesAndExportsTheNewGeneration() = runBlocking {
        val gif = Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", Base64.DEFAULT)
        // An 8×8, 16-bit grayscale PNG: decoding via ARGB_8888 would lose sample precision.
        val png = Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAIEAAAAACx9D0UAAAAi0lEQVR4nAXBEXQCABQAwA9BEARBEARBMAgGwSAIgiAIgmAw" +
                "GASDIOi9GwRBEARBEARBEARBMBgEwWAwGASDQRAEQdBdhISklLSMrJzIKyh6UPKo7ElUVNXUNTS1tMWzF6863nT19MW7gaGRs" +
                "YmpmZhbWFpZ29jaiQ+f9g6+fPvxK47+/Ds5u7i6uQP5qz9BqzfTRgAAAABJRU5ErkJggg==",
            Base64.DEFAULT,
        )
        val jpg = detailedJpeg(17)
        withChapter(listOf(jpg, gif, png)) { fixture ->
            val cover = Manga(fixture.row.mangaId, "Imported fixture", "", Uri.fromFile(fixture.pages.first()).toString())
            val outcome = ChapterCompression.compress(app, fixture.id)

            assertTrue("Expected the JPEG to compress", outcome.savedBytes > 0)
            val current = fixture.pages.indices.map { pageFile(app, fixture.id, it) }
            assertNotEquals(fixture.directory, chapterDirectory(app, fixture.id))
            fixture.pages.forEach { assertFalse("Superseded page still exists: $it", it.exists()) }
            assertTrue(current.first().length() < jpg.size.toLong())
            val info = requireNotNull(ImageFormats.info(current.first()))
            assertEquals(width, info.width)
            assertEquals(height, info.height)
            assertArrayEquals(gif, current[1].readBytes())
            assertArrayEquals(png, current[2].readBytes())
            assertTrue(outcome.savedBytes <= jpg.size.toLong() - current.first().length())
            current.forEach { page ->
                assertTrue("Published page is unreadable: $page", validImage(page))
                assertEquals(imageDigest(page), signature(page).readText())
            }
            assertRows(fixture)

            // An imported title still stores its old file:// cover URI in Room.
            val coverData = coverImageRequest(app, cover).data
            val resolvedCover = if (coverData is File) coverData else File(requireNotNull(Uri.parse(coverData.toString()).path))
            assertEquals(current.first(), resolvedCover)

            val destination = File(app.cacheDir, "${UUID.randomUUID()}.cbz")
            try {
                LocalFiles.export(app, fixture.row, Uri.fromFile(destination), null) {}
                val extension = requireNotNull(ImageFormats.exportExtension(info.mime))
                val names = listOf("00001.$extension", "00002.gif", "00003.png")
                ZipFile(destination).use { zip ->
                    assertEquals(names, zip.entries().asSequence().map { it.name }.toList())
                    names.zip(current).forEach { (name, page) ->
                        assertArrayEquals(page.readBytes(), zip.getInputStream(zip.getEntry(name)).use { it.readBytes() })
                    }
                }
            } finally {
                destination.delete()
            }
        }
    }

    @Test fun interruptedRetirementResumesWithoutChangingThePublishedChapter() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(173), detailedJpeg(174))) { fixture ->
            val root = chapterStorageRoot(app, fixture.id)
            val interruption = java.io.IOException("Fixture interruption after the pointer switch")
            val failure = runCatching {
                ChapterCompression.compress(app, fixture.id, afterPublication = { throw interruption })
            }.exceptionOrNull()
            assertSame(interruption, failure)
            assertTrue(ChapterCompression.hasJournal(root))
            val active = chapterDirectory(app, fixture.id)
            assertNotEquals(root, active)
            val installed = fixture.pages.indices.map { imageDigest(pageFile(app, fixture.id, it)) }
            fixture.pages.forEach { assertTrue("Predecessor must still exist before retirement", it.isFile) }
            assertTrue(fixture.pages.first().delete()) // Simulate an interrupted unlink loop.
            val unknown = File(root, "unknown-fixture").apply { writeText("keep") }
            ChapterFiles.locked(fixture.id) { ChapterCompression.recover(root, fixture.id) }
            assertFalse(ChapterCompression.hasJournal(root))
            assertEquals(active, chapterDirectory(app, fixture.id))
            assertEquals(installed, fixture.pages.indices.map { imageDigest(pageFile(app, fixture.id, it)) })
            fixture.pages.forEach { assertFalse(it.exists()); assertFalse(signature(it).exists()) }
            assertEquals("keep", unknown.readText())
            assertRows(fixture)
        }
    }

    @Test fun inspectionCannotQuarantineOrReclassifyAnUnsettledGeneration() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(185))) { fixture ->
            val id = fixture.id
            val root = chapterStorageRoot(app, id)
            val interrupted = java.io.IOException("Interrupted retirement")
            assertSame(interrupted, runCatching {
                ChapterCompression.compress(app, id, afterPublication = { throw interrupted })
            }.exceptionOrNull())
            pageFile(app, id, 0).writeText("damaged replacement")
            assertEquals(IntegrityReport(0, 0, 0, 1), DownloadMaintenance(app).scan(setOf(id)) {})
            ChapterFiles.locked(id) {
                markPageForRepair(app, id, 0)
                reconcileDownload(app, id)
                assertFalse(repairMarker(app, id, 0).exists())
                ChapterCompression.recover(root, id)
            }
            assertUnchanged(fixture)
            assertTrue(ChapterCompression.compress(app, id).savedBytes > 0)
            assertFalse(ChapterCompression.hasJournal(root))
            assertRows(fixture)
        }
    }

    @Test fun invalidReplacementRestoresOnlyTheStillCompleteOriginal() = runBlocking<Unit> {
        for (missing in listOf(false, true)) {
            withChapter(listOf(detailedJpeg(183), detailedJpeg(184))) { fixture ->
                val root = chapterStorageRoot(app, fixture.id)
                val interruption = java.io.IOException("Fixture interruption after the pointer switch")
                val failure = runCatching {
                    ChapterCompression.compress(app, fixture.id, afterPublication = { throw interruption })
                }.exceptionOrNull()
                assertSame(interruption, failure)
                if (missing) assertTrue(chapterDirectory(app, fixture.id).deleteRecursively())
                else pageFile(app, fixture.id, 0).writeText("damaged replacement")
                ChapterFiles.locked(fixture.id) { ChapterCompression.recover(root, fixture.id) }
                assertUnchanged(fixture)
            }
        }
    }

    @Test fun batchResumesPendingCleanupBeforeStagingAnotherChapter() = runBlocking<Unit> {
        val original = detailedJpeg(186)
        withChapter(listOf(original), queuePosition = 99) { pending ->
            withChapter(listOf(detailedJpeg(187))) { fresh ->
                val root = chapterStorageRoot(app, pending.id)
                val interruption = java.io.IOException("Interrupted retirement")
                assertSame(interruption, runCatching {
                    ChapterCompression.compress(app, pending.id, afterPublication = { throw interruption })
                }.exceptionOrNull())
                // The active replacement is intact, but recovery must not unlink a changed predecessor.
                pending.pages.single().writeText("unexpected predecessor bytes")
                val vm = withContext(Dispatchers.Main) {
                    ReaderViewModel(app, null, SavedStateHandle(), online = { false })
                }
                try {
                    withContext(Dispatchers.Main) { vm.startCompression() }
                    val paused = withTimeout(15_000) {
                        vm.compression.first { !it.running && it.message?.contains("still needs cleanup") == true }
                    }
                    assertEquals(0, paused.completed)
                    assertTrue(ChapterCompression.hasJournal(root))
                    assertUnchanged(fresh)

                    pending.pages.single().writeBytes(original)
                    withContext(Dispatchers.Main) { vm.startCompression() }
                    withTimeout(15_000) {
                        vm.compression.first { !it.running && it.message?.startsWith("1 compressed") == true }
                    }
                    assertFalse(ChapterCompression.hasJournal(root))
                    assertFalse(pending.pages.single().exists())
                    assertTrue(ChapterCompression.isCompressed(app, fresh.id))
                    assertRows(pending)
                    assertRows(fresh)
                } finally {
                    vm.viewModelScope.coroutineContext.job.cancelAndJoin()
                }
            }
        }
    }

    @Test fun readerPausesBatchAndNewProcessStateResumesAtTheSavedChapter() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(188)), queuePosition = 1) { first ->
            withChapter(listOf(detailedJpeg(189)), queuePosition = 2) { second ->
                val storage = File(app.cacheDir, "compression-resume-${UUID.randomUUID()}").apply { mkdir() }
                val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val nextScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val owner = Any()
                try {
                    val batch = CompressionBatch(app, firstScope, storage) { id, batchId, progress ->
                        ChapterCompression.compress(app, id, batchId = batchId, progress = progress).also {
                            if (id == first.id) ChapterFiles.beginReaderSession(owner)
                        }
                    }
                    batch.start()
                    val paused = withTimeout(15_000) {
                        batch.status.first { it.resumable && !it.running && it.message?.contains("reader is open") == true }
                    }
                    assertEquals(1, paused.completed)
                    assertEquals(2, paused.total)
                    assertTrue(ChapterCompression.isCompressed(app, first.id))
                    assertUnchanged(second)
                    firstScope.coroutineContext.job.cancelAndJoin()
                    ChapterFiles.endReaderSession(owner)

                    val resumed = CompressionBatch(app, nextScope, storage) { id, batchId, progress ->
                        assertEquals("Do not process a finished chapter again", second.id, id)
                        ChapterCompression.compress(app, id, batchId = batchId, progress = progress)
                    }
                    assertEquals(1, withTimeout(15_000) {
                        resumed.status.first { it.resumable && !it.running }
                    }.completed)
                    resumed.start()
                    val completed = withTimeout(15_000) {
                        resumed.status.first { it.completed == 2 && !it.running && !it.resumable }
                    }
                    assertTrue(completed.message.orEmpty().startsWith("2 compressed"))
                    assertTrue(ChapterCompression.isCompressed(app, second.id))
                    assertRows(first)
                    assertRows(second)
                } finally {
                    ChapterFiles.endReaderSession(owner)
                    firstScope.coroutineContext.job.cancelAndJoin()
                    nextScope.coroutineContext.job.cancelAndJoin()
                    storage.deleteRecursively()
                }
            }
        }
    }

    @Test fun batchRecoversSavingsIfInterruptedBetweenPublicationAndCheckpoint() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(190))) { fixture ->
            val storage = File(app.cacheDir, "compression-receipt-${UUID.randomUUID()}").apply { mkdir() }
            val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val nextScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val batch = CompressionBatch(app, firstScope, storage) { id, batchId, progress ->
                    ChapterCompression.compress(app, id, batchId = batchId, progress = progress)
                    throw kotlinx.coroutines.CancellationException("Interrupted before checkpoint write")
                }
                batch.start()
                withTimeout(15_000) { batch.status.first { it.resumable && !it.running } }
                assertEquals(0, batch.status.value.completed)
                assertTrue(ChapterCompression.isCompressed(app, fixture.id))
                val installed = chapterDirectory(app, fixture.id)
                firstScope.coroutineContext.job.cancelAndJoin()
                val resumed = CompressionBatch(app, nextScope, storage)
                resumed.start()
                withTimeout(15_000) { resumed.status.first { it.completed == 1 && !it.running } }
                assertTrue(resumed.status.value.message.orEmpty().startsWith("1 compressed · 0 kept as-is"))
                assertEquals(installed, chapterDirectory(app, fixture.id))
                assertRows(fixture)
            } finally {
                firstScope.coroutineContext.job.cancelAndJoin()
                nextScope.coroutineContext.job.cancelAndJoin()
                storage.deleteRecursively()
            }
        }
    }

    @Test fun readerOpeningDuringStagingStopsBeforeTheNextPage() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(192), detailedJpeg(193))) { fixture ->
            val reader = Any()
            var staged = 0
            try {
                val failure = runCatching {
                    ChapterCompression.compress(app, fixture.id, progress = {
                        staged++
                        ChapterFiles.beginReaderSession(reader)
                    })
                }.exceptionOrNull()
                assertTrue(failure is app.komori.data.CompressionReaderBusy)
                assertEquals(1, staged)
                assertUnchanged(fixture)
            } finally { ChapterFiles.endReaderSession(reader) }
        }
    }

    @Test fun durableDownloadReplacementCanRetireACompressedGeneration() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(191))) { fixture ->
            assertTrue(ChapterCompression.compress(app, fixture.id).savedBytes > 0)
            val root = chapterStorageRoot(app, fixture.id)
            val publication = PublishedChapter(root)
            val compressed = publication.current()
            val scratch = File(compressed, "repair-123.part").apply { writeText("interrupted reader scratch") }
            val manifest = "fixture-page-v2"
            val staged = publication.replacement(manifest)
            val page = detailedJpeg(192)
            ChapterFiles.locked(fixture.id) {
                assertTrue(staged.mkdir())
                File(staged, "manifest").writeText(manifest)
                File(staged, "0.img").apply { writeBytes(page); writePageDigest(this) }
                ChapterCompression.syncGeneration(staged)
                ChapterFiles.publishReplacement(fixture.id) { publication.publish(staged, 1) }
                assertEquals(1, publication.pendingCheckpoint(staged))
                assertTrue(compressed.isDirectory)
                publication.syncResumedWorkerReplacement(staged)
                publication.discardSuperseded(fixture.id, staged)
                assertTrue("Unknown scratch is not permission to reclaim a predecessor", compressed.isDirectory)
                assertTrue(scratch.delete())
                publication.pruneSupersededStages(fixture.id, staged)
            }
            assertFalse(compressed.exists())
            assertFalse(ChapterCompression.isCompressed(app, fixture.id))
            assertArrayEquals(page, pageFile(app, fixture.id, 0).readBytes())
            assertRows(fixture)
        }
    }

    @Test fun damagedReplacementWithPartiallyRetiredOriginalDoesNotBlockOtherChapters() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(194), detailedJpeg(195))) { damaged ->
            withChapter(listOf(detailedJpeg(196))) { fresh ->
                val interruption = java.io.IOException("Interrupted retirement")
                assertSame(interruption, runCatching {
                    ChapterCompression.compress(app, damaged.id, afterPublication = { throw interruption })
                }.exceptionOrNull())
                assertTrue(damaged.pages.first().delete())
                assertTrue(chapterDirectory(app, damaged.id).deleteRecursively())
                val root = chapterStorageRoot(app, damaged.id)
                val before = snapshot(root)
                val vm = withContext(Dispatchers.Main) {
                    ReaderViewModel(app, null, SavedStateHandle(), online = { false })
                }
                try {
                    withContext(Dispatchers.Main) { vm.startCompression() }
                    withTimeout(15_000) {
                        vm.compression.first { !it.running && it.message?.contains("Remaining files were kept") == true }
                    }
                    assertTrue(ChapterCompression.isCompressed(app, fresh.id))
                    val after = snapshot(root)
                    assertEquals(before.keys, after.keys)
                    before.forEach { (path, bytes) -> assertArrayEquals(path, bytes, after.getValue(path)) }
                    assertRows(damaged)
                    DownloadCoordinator(app).delete(damaged.row)
                    assertNull(app.dao.download(damaged.id))
                    assertFalse(root.exists())
                } finally {
                    vm.viewModelScope.coroutineContext.job.cancelAndJoin()
                }
            }
        }
    }

    @Test fun explicitDeleteDoesNotFollowStagingDirectoryLinks() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(193))) { fixture ->
            val root = chapterStorageRoot(app, fixture.id)
            val unrelated = File(app.cacheDir, "compress-unrelated-${UUID.randomUUID()}").apply { mkdirs() }
            val original = File(unrelated, "keep").apply { writeText("original") }
            try {
                Files.createSymbolicLink(File(root, "UnknownCompressionStage").toPath(), unrelated.toPath())
                ChapterFiles.locked(fixture.id) { ChapterFiles.deleteDownloadFiles(fixture.id, root) }
                assertFalse(root.exists())
                assertEquals("original", original.readText())
            } finally {
                unrelated.deleteRecursively()
            }
        }
    }

    @Test fun cancellationFromProgressLeavesOriginalFilesAndRowsUntouched() = runBlocking {
        withChapter(listOf(detailedJpeg(23), detailedJpeg(29))) { fixture ->
            val staged = AtomicInteger()
            val job = launch {
                val owner = currentCoroutineContext().job
                ChapterCompression.compress(app, fixture.id, progress = {
                    if (staged.incrementAndGet() == fixture.row.total) owner.cancel()
                })
            }
            job.join()
            assertEquals("Compression did not reach the last staged page", fixture.row.total, staged.get())
            assertTrue(job.isCancelled)
            assertUnchanged(fixture)
        }
    }

    @Test fun insufficientSpaceDoesNotPublishOrLeaveStaging() = runBlocking {
        withChapter(listOf(detailedJpeg(31))) { fixture ->
            val failure = runCatching {
                ChapterCompression.compress(app, fixture.id, availableBytes = { 0L })
            }.exceptionOrNull()
            assertTrue("Expected StorageFailure, got $failure", failure is StorageFailure)
            assertUnchanged(fixture)
        }
    }

    @Test fun readerPinPreventsReplacementButReleasingItAllowsRetry() = runBlocking {
        withChapter(listOf(detailedJpeg(37))) { fixture ->
            val owner = Any()
            ChapterFiles.reading(owner, listOf(fixture.id))
            try {
                val attempt = runCatching { ChapterCompression.compress(app, fixture.id) }
                val failure = attempt.exceptionOrNull()
                if (failure == null) assertEquals(0L, attempt.getOrThrow().savedBytes)
                else assertTrue("Expected ContentFailure, got $failure", failure is ContentFailure)
                assertUnchanged(fixture)
            } finally {
                ChapterFiles.releaseReader(owner)
            }
            ChapterFiles.beginReaderSession(owner)
            try {
                assertTrue(runCatching { ChapterCompression.compress(app, fixture.id) }.exceptionOrNull() is ContentFailure)
                assertUnchanged(fixture)
            } finally {
                ChapterFiles.endReaderSession(owner)
            }
            assertTrue(ChapterCompression.compress(app, fixture.id).savedBytes > 0)
            assertFalse(fixture.pages.single().exists())
            assertTrue(validImage(pageFile(app, fixture.id, 0)))
            assertRows(fixture)
        }
    }

    @Test fun offlineReaderUsesTheCompressedPageUnderTheSameReleaseId() = runBlocking<Unit> {
        withChapter(listOf(detailedJpeg(196)), source = "weeb") { fixture ->
            val title = Manga(fixture.row.mangaId, "Compression identity fixture", "Saved description", "")
            val shelf = Shelf(title.id, saved = true, liked = true, lastRelease = fixture.id)
            try {
                app.dao.putManga(title)
                app.dao.putShelf(shelf)
                val mangaIds = app.dao.allMangaIds().toSet()
                val libraryEntries = app.dao.backupShelf()
                assertTrue(ChapterCompression.compress(app, fixture.id).savedBytes > 0)
                assertEquals("Compression must not create another title", mangaIds, app.dao.allMangaIds().toSet())
                assertEquals("Compression must preserve the saved title", title, app.dao.manga(title.id))
                assertEquals("Compression must not change Library entries", libraryEntries, app.dao.backupShelf())
                val release = Release(fixture.id, title.id, "1", null, "", "en", emptyList(), "", 1)
                val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, null, SavedStateHandle(), online = { false }) }
                try {
                    val page = vm.pageFileFor(release, 0)
                    assertEquals(pageFile(app, fixture.id, 0), page)
                    assertNotEquals(fixture.pages.single(), page)
                    assertTrue(validImage(page))
                    assertRows(fixture)
                } finally {
                    withContext(Dispatchers.Main) { vm.closeReader() }
                    vm.viewModelScope.coroutineContext.job.cancelAndJoin()
                }
            } finally {
                val db = app.database.openHelper.writableDatabase
                db.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(title.id))
                db.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(title.id))
            }
        }
    }

    @Test fun unsignedLegacyLocalPagesCanBeCompressedButRemotePagesAreKept() = runBlocking {
        val jpg = detailedJpeg(41)
        withChapter(listOf(jpg), signed = false) { local ->
            assertTrue(ChapterCompression.compress(app, local.id).savedBytes > 0)
            assertFalse(local.pages.single().exists())
            val current = pageFile(app, local.id, 0)
            assertEquals(imageDigest(current), signature(current).readText())
            assertRows(local)
        }
        withChapter(listOf(jpg), source = "weeb", signed = false) { remote ->
            assertEquals(0L, ChapterCompression.compress(app, remote.id).savedBytes)
            assertUnchanged(remote)
        }
    }

    private data class Fixture(
        val row: Download,
        val progress: Progress,
        val directory: File,
        val pages: List<File>,
        val original: Map<String, ByteArray>,
    ) {
        val id get() = row.releaseId
    }

    private suspend fun withChapter(
        bytes: List<ByteArray>,
        source: String = "local",
        signed: Boolean = true,
        queuePosition: Long = 42L,
        block: suspend (Fixture) -> Unit,
    ) {
        app.startupRecovery?.join()
        val token = UUID.randomUUID().toString()
        val id = sourceId(source, "/chapter/$token/")
        val manga = sourceId(source, "/book/$token/")
        val root = chapterStorageRoot(app, id)
        val row = Download(id, manga, "Compression fixture", bytes.size, bytes.size, "Complete",
            dataSaver = false, queuePosition = queuePosition)
        val progress = Progress(id, manga, "$manga-1", page = bytes.lastIndex, completed = true, scroll = 0.375f)
        try {
            assertTrue(root.mkdirs())
            val pages = bytes.mapIndexed { index, contents ->
                pageFile(app, id, index).apply {
                    writeBytes(contents)
                    if (signed) writePageDigest(this)
                }
            }
            app.dao.putDownload(row)
            app.dao.putProgress(progress)
            block(Fixture(row, progress, chapterDirectory(app, id), pages, snapshot(root)))
        } finally {
            app.dao.removeDownload(id)
            app.dao.resetProgress(manga)
            root.deleteRecursively()
        }
    }

    private suspend fun assertRows(fixture: Fixture) {
        assertEquals(fixture.row, app.dao.download(fixture.id))
        assertEquals(fixture.progress, app.dao.progress(fixture.id))
    }

    private suspend fun assertUnchanged(fixture: Fixture) {
        assertEquals(fixture.directory, chapterDirectory(app, fixture.id))
        val after = snapshot(chapterStorageRoot(app, fixture.id))
        assertEquals("Chapter artifacts changed", fixture.original.keys, after.keys)
        fixture.original.forEach { (path, bytes) -> assertArrayEquals(path, bytes, after.getValue(path)) }
        assertRows(fixture)
    }

    private fun snapshot(root: File) = root.walkTopDown().drop(1).associate { file ->
        // Keep directory entries too, so an empty leaked staging directory fails the test.
        file.relativeTo(root).invariantSeparatorsPath to if (file.isDirectory) byteArrayOf() else file.readBytes()
    }

    private fun signature(page: File) = File(page.parentFile, "${page.name}.sha256")

    private fun detailedJpeg(seed: Int): ByteArray {
        val random = Random(seed)
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val red = (x + y / 2 + random.nextInt(32)) and 255
            val green = (y + x / 2 + random.nextInt(32)) and 255
            val blue = ((x xor y) + random.nextInt(32)) and 255
            (0xff shl 24) or (red shl 16) or (green shl 8) or blue
        }
        return encode(Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888), Bitmap.CompressFormat.JPEG)
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat): ByteArray = try {
        ByteArrayOutputStream().use { output ->
            assertTrue(bitmap.compress(format, 100, output))
            output.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}
