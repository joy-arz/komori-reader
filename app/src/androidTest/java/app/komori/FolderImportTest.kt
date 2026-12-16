package app.komori

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.ContentFailure
import app.komori.data.Download
import app.komori.data.LocalFiles
import app.komori.data.Manga
import app.komori.data.chapterDirectory
import app.komori.data.imageDigest
import app.komori.data.pageFile
import java.io.File
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class FolderImportTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp

    private data class Publication(
        val manga: Set<String>, val downloads: List<Download>, val files: List<Set<String>>,
    )

    private suspend fun publication() = Publication(
        app.dao.allMangaIds().toSet(),
        app.dao.observeDownloads().first(),
        listOf("chapters", "chapters-v2", "local-staging").map { File(app.filesDir, it).list().orEmpty().toSet() },
    )

    private class Fixture(val directory: File, val tree: Uri) {
        fun png(path: String, color: Int): File {
            val target = File(directory, path)
            target.parentFile!!.mkdirs()
            val bitmap = Bitmap.createBitmap(20, 30, Bitmap.Config.RGB_565).apply { eraseColor(color) }
            try {
                target.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            return target
        }

        fun mode(mode: String, relativeDirectory: String = "") {
            File(File(directory, relativeDirectory), ".listing-mode").writeText(mode)
        }
    }

    private suspend fun fixture(block: suspend Fixture.() -> Unit) {
        app.startupRecovery?.join()
        val id = UUID.randomUUID().toString()
        val dir = File(app.cacheDir, "folder-import-fixtures/$id").apply { assertTrue(mkdirs()) }
        val tree = DocumentsContract.buildTreeDocumentUri("${app.packageName}.folder-import-fixtures", id)
        try {
            Fixture(dir, tree).block()
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun remove(title: Manga) {
        app.dao.chapters(title.id).forEach { chapter ->
            chapterDirectory(app, chapter.id).deleteRecursively()
            app.dao.removeDownload(chapter.id)
        }
        app.database.openHelper.writableDatabase.apply {
            listOf("chapter_index", "chapters", "chapter_feeds", "shelf").forEach {
                execSQL("DELETE FROM $it WHERE mangaId = ?", arrayOf(title.id))
            }
            execSQL("DELETE FROM manga WHERE id = ?", arrayOf(title.id))
        }
    }

    @Test fun loadingToFullUsesOnlyAuthoritativeRowsAndNaturalOrder() = runBlocking<Unit> {
        fixture {
            val ten = png("10.png", Color.BLUE)
            val two = png("2.png", Color.RED)
            val originals = listOf(two, ten).associateWith(::imageDigest)
            mode("loading-full")
            val before = publication()
            var imported: Manga? = null
            try {
                val book = LocalFiles.importFolder(app, tree) {}.also { imported = it }
                val chapter = app.dao.chapters(book.id).single()
                val download = requireNotNull(app.dao.download(chapter.id))
                assertEquals("Complete", download.state)
                assertEquals("The cached first row must not be committed or duplicated", 2, download.total)
                assertEquals(2, download.done)
                assertEquals(originals.getValue(two), imageDigest(pageFile(app, chapter.id, 0)))
                assertEquals(originals.getValue(ten), imageDigest(pageFile(app, chapter.id, 1)))
                originals.forEach { (file, digest) -> assertEquals(digest, imageDigest(file)) }
                assertEquals(before.files.last(), publication().files.last())
            } finally {
                imported?.let { remove(it) }
            }
        }
    }

    @Test fun nestedLoadingNeverPublishesTheRootAndCachedSubset() = runBlocking<Unit> {
        fixture {
            png("1.png", Color.RED)
            png("nested/2.png", Color.GREEN)
            png("nested/10.png", Color.BLUE)
            mode("loading", "nested")
            assertRejected(tree, "still loading")
        }
    }

    @Test fun loadingErrorAndPermissionLossLeaveNoPublication() = runBlocking<Unit> {
        for ((transition, message) in listOf("loading-error" to "list", "loading-denied" to "permission")) {
            fixture {
                png("2.png", Color.RED)
                png("10.png", Color.BLUE)
                mode(transition)
                assertRejected(tree, message)
            }
        }
    }

    @Test fun cursorThatEndsBeforeItsAdvertisedCountLeavesNoPublication() = runBlocking<Unit> {
        fixture {
            png("2.png", Color.RED)
            png("10.png", Color.BLUE)
            mode("short-cursor")
            assertRejected(tree, "listing ended")
        }
    }

    @Test fun cancellationDuringListingRetryLeavesNoPublication() = runBlocking<Unit> {
        fixture {
            val page = png("1.png", Color.RED)
            val digest = imageDigest(page)
            mode("loading")
            val before = publication()
            var unexpected: Manga? = null
            try {
                val job = launch {
                    val owner = currentCoroutineContext().job
                    unexpected = LocalFiles.importFolder(app, tree) { status ->
                        if (status.startsWith("Waiting for")) owner.cancel()
                    }
                }
                withTimeout(5_000) { job.join() }
                assertTrue("Cancellation should stop a loading-listing retry", job.isCancelled)
                assertEquals(before, publication())
                assertEquals(digest, imageDigest(page))
            } finally {
                unexpected?.let { remove(it) }
            }
        }
    }

    private suspend fun Fixture.assertRejected(uri: Uri, message: String) {
        val before = publication()
        val originals = directory.walkTopDown().filter { it.extension == "png" }.associateWith(::imageDigest)
        val failure = try {
            val wrong = LocalFiles.importFolder(app, uri) {}
            remove(wrong)
            fail("A partial folder listing was published as Complete: expected $message")
            return
        } catch (e: ContentFailure) {
            e
        }
        assertTrue("Expected a user-visible '$message' failure, got '${failure.message}'",
            failure.message.orEmpty().contains(message, ignoreCase = true))
        assertEquals(before, publication())
        originals.forEach { (file, digest) -> assertEquals(digest, imageDigest(file)) }
    }
}
