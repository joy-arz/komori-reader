package app.komori

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.system.Os
import androidx.room.Room
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.Download
import app.komori.data.LibraryDatabase
import app.komori.data.Progress
import app.komori.data.SavedImage
import app.komori.data.SavedImagePruneResult
import app.komori.data.SavedImages
import app.komori.data.Shelf
import app.komori.data.StorageFailure
import app.komori.data.pageFile
import app.komori.data.pruneMissingSavedImageReferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q) // ContentResolver.wrap
class SavedImagesTest {
    @Test
    fun nullCursorThenRecoveryDoesNotDeleteGalleryCopyOrReference() = withFixture { fixture ->
        fixture.provider.replies.add(Reply.Null)
        val first = fixture.prune()
        val recovered = fixture.prune()

        assertEquals("Inspection must not call the provider's delete", 0, fixture.provider.deleteCalls)
        assertEquals(2, fixture.provider.queryCalls)
        assertEquals(SavedImagePruneResult(0, setOf(fixture.image.id)), first)
        assertEquals(SavedImagePruneResult(0, emptySet()), recovered)
        fixture.assertPreserved()
    }

    @Test
    fun deniedAndFailedQueriesKeepTheReference() = withFixture { fixture ->
        for (failure in listOf(Reply.Denied, Reply.Error)) {
            fixture.provider.replies.add(failure)
            assertEquals(SavedImagePruneResult(0, setOf(fixture.image.id)), fixture.prune())
            assertEquals(0, fixture.provider.deleteCalls)
            fixture.assertPreserved()
        }
    }

    @Test
    fun unavailableMediaVolumeIsUnknownEvenIfProviderWouldReturnEmpty() = withFixture { fixture ->
        fixture.dao.putSavedImage(fixture.image.copy(uri = "content://media/unmounted-test-volume/images/media/1"))
        fixture.provider.replies.add(Reply.Empty)
        assertEquals(SavedImagePruneResult(0, setOf(fixture.image.id)), fixture.prune())
        assertEquals(0, fixture.provider.queryCalls)
        assertEquals(0, fixture.provider.deleteCalls)
        assertTrue(fixture.dao.savedImage(fixture.image.id) != null)
        assertArrayEquals(fixture.bytes, fixture.gallery.readBytes())
    }

    @Test
    fun emptyThenPresentRecheckKeepsTheReference() = withFixture { fixture ->
        fixture.provider.replies.add(Reply.Empty)
        assertEquals(SavedImagePruneResult(0, emptySet()), fixture.prune())
        assertEquals(2, fixture.provider.queryCalls)
        assertEquals(0, fixture.provider.deleteCalls)
        fixture.assertPreserved()
    }

    @Test
    fun confirmedEmptyRemovesOnlyTheReference() = withFixture { fixture ->
        // Even if the old URI is stale, inspection may not touch the independent gallery bytes.
        fixture.provider.replies.addAll(listOf(Reply.Empty, Reply.Empty))
        assertEquals(SavedImagePruneResult(1, emptySet()), fixture.prune())
        assertEquals(0, fixture.provider.deleteCalls)
        assertNull(fixture.dao.savedImage(fixture.image.id))
        assertArrayEquals(fixture.bytes, fixture.gallery.readBytes())
    }

    @Test
    fun explicitZeroRowsWithPresentOrUnknownImageFailsWithoutRemovingReference() = withFixture { fixture ->
        fixture.provider.deleteReply = DeleteReply.Zero
        fixture.assertDeleteFails() // Present on the follow-up lookup.
        fixture.provider.replies.add(Reply.Null)
        fixture.assertDeleteFails()
        assertEquals(2, fixture.provider.deleteCalls)
        fixture.assertPreserved()
    }

    @Test
    fun explicitDeniedDeleteKeepsReferenceAndBytes() = withFixture { fixture ->
        fixture.provider.deleteReply = DeleteReply.Denied
        fixture.assertDeleteFails()
        assertEquals(1, fixture.provider.deleteCalls)
        fixture.assertPreserved()
    }

    @Test
    fun explicitZeroRowsWithConfirmedAbsenceRemovesReference() = withFixture { fixture ->
        assertTrue(fixture.gallery.delete()) // A copy already gone before explicit deletion.
        assertTrue(fixture.remove())
        assertEquals(1, fixture.provider.deleteCalls)
        assertEquals(1, fixture.provider.queryCalls)
        assertNull(fixture.dao.savedImage(fixture.image.id))
    }

    @Test
    fun explicitSuccessfulProviderDeleteRemovesGalleryCopyAndReference() = withFixture { fixture ->
        assertTrue(fixture.remove())
        assertEquals(1, fixture.provider.deleteCalls)
        assertNull(fixture.dao.savedImage(fixture.image.id))
        assertFalse(fixture.gallery.exists())
    }

    @Test
    fun legacyProviderZeroDoesNotFallBackToDeletingOnDisk() = withFixture { fixture ->
        fixture.provider.deleteReply = DeleteReply.Zero
        fixture.provider.replies.addAll(listOf(Reply.Actual, Reply.Empty))
        fixture.assertDeleteFails(legacy = true)
        assertEquals(1, fixture.provider.deleteCalls)
        fixture.assertPreserved()
    }

    @Test
    fun legacyProviderPositiveIndexOnlyDeleteStillUnlinksTheSavedCopy() = withFixture { fixture ->
        fixture.provider.deleteReply = DeleteReply.IndexOnly
        assertTrue(fixture.remove(legacy = true))
        assertEquals(1, fixture.provider.deleteCalls)
        assertFalse(fixture.gallery.exists())
        assertNull(fixture.dao.savedImage(fixture.image.id))
    }

    @Test
    fun failedLegacyUnlinkKeepsReferenceThroughRefreshAndRetry() = withFixture { fixture ->
        val directory = requireNotNull(fixture.gallery.parentFile)
        fixture.provider.deleteReply = DeleteReply.IndexOnly
        Os.chmod(directory.path, 0b101000000) // owner can read and traverse, but cannot unlink
        try {
            fixture.assertDeleteFails(legacy = true)
            assertFalse(fixture.provider.indexed)
            assertArrayEquals(fixture.bytes, fixture.gallery.readBytes())
            assertEquals(SavedImagePruneResult(0, setOf(fixture.image.id)), fixture.prune())
            fixture.assertDeleteFails(legacy = true)
            assertEquals(1, fixture.provider.deleteCalls)

            // A later Android version must not forget the tracked file even if it removes a new index row.
            fixture.provider.indexed = true
            fixture.assertDeleteFails()
            assertFalse(fixture.provider.indexed)
            assertArrayEquals(fixture.bytes, fixture.gallery.readBytes())
        } finally {
            Os.chmod(directory.path, 0b111000000)
        }
        assertEquals(2, fixture.provider.deleteCalls)
        assertTrue(fixture.remove(legacy = true))
        assertNull(fixture.dao.savedImage(fixture.image.id))
        assertFalse(fixture.gallery.exists())
    }

    @Test
    fun legacyRetryDoesNotDeleteAReplacementAtTheSamePath() = withFixture { fixture ->
        val directory = requireNotNull(fixture.gallery.parentFile)
        fixture.provider.deleteReply = DeleteReply.IndexOnly
        Os.chmod(directory.path, 0b101000000)
        try { fixture.assertDeleteFails(legacy = true) } finally { Os.chmod(directory.path, 0b111000000) }
        assertFalse(fixture.provider.indexed)
        val moved = File(directory, "moved.png")
        assertTrue(fixture.gallery.renameTo(moved))
        val replacement = byteArrayOf(8, 9)
        fixture.gallery.writeBytes(replacement)

        fixture.assertDeleteFails(legacy = true)
        assertEquals(SavedImagePruneResult(0, setOf(fixture.image.id)), fixture.prune())
        assertEquals(1, fixture.provider.deleteCalls)
        assertArrayEquals(replacement, fixture.gallery.readBytes())
        assertArrayEquals(fixture.bytes, moved.readBytes())
    }

    @Test
    fun modernRetryDoesNotDeleteAReassignedProviderEntry() = withFixture { fixture ->
        val directory = requireNotNull(fixture.gallery.parentFile)
        fixture.provider.deleteReply = DeleteReply.IndexOnly
        Os.chmod(directory.path, 0b101000000)
        try { fixture.assertDeleteFails(legacy = true) } finally { Os.chmod(directory.path, 0b111000000) }
        assertFalse(fixture.provider.indexed)
        val moved = File(directory, "moved.png")
        assertTrue(fixture.gallery.renameTo(moved))
        val replacement = byteArrayOf(8, 9)
        fixture.gallery.writeBytes(replacement)
        fixture.provider.indexed = true
        fixture.provider.deleteReply = DeleteReply.Actual

        val failure = runCatching { fixture.remove() }.exceptionOrNull()
        assertEquals("Retry must not call delete on the replacement's entry", 1, fixture.provider.deleteCalls)
        assertTrue("Expected a storage error for the reassigned entry, got $failure", failure is StorageFailure)
        assertArrayEquals(replacement, fixture.gallery.readBytes())
        assertArrayEquals(fixture.bytes, moved.readBytes())
        assertEquals(fixture.image, fixture.dao.savedImage(fixture.image.id))
    }

    @Test
    fun explicitLegacyFileUriDeleteDoesNotCallProvider() = withFixture { fixture ->
        fixture.dao.putSavedImage(fixture.image.copy(uri = Uri.fromFile(fixture.gallery).toString()))
        assertEquals(SavedImagePruneResult(0, emptySet()), fixture.prune())
        assertTrue(fixture.remove())
        assertEquals(0, fixture.provider.deleteCalls)
        assertFalse(fixture.gallery.exists())
        assertNull(fixture.dao.savedImage(fixture.image.id))
    }

    private fun withFixture(test: suspend (Fixture) -> Unit) = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(), "saved-image-test").toFile()
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        try {
            val fixture = Fixture(app, dir, db)
            fixture.dao.putSavedImage(fixture.image)
            fixture.dao.putDownload(fixture.download)
            fixture.dao.putProgress(fixture.progress)
            fixture.dao.putShelf(fixture.shelf)
            test(fixture)
            fixture.assertChapterUnchanged()
        } finally {
            db.close()
            dir.deleteRecursively()
        }
    }

    private class Fixture(app: Context, dir: File, db: LibraryDatabase) {
        val dao = db.dao()
        val bytes = byteArrayOf(3, 1, 4, 1, 5)
        val gallery = File(File(dir, "gallery").apply { check(mkdir()) }, "saved.png").apply { writeBytes(bytes) }
        val provider = GalleryProvider(gallery)
        private val resolver = ContentResolver.wrap(provider)
        private val context = object : ContextWrapper(app) {
            override fun getContentResolver() = resolver
            override fun getFilesDir() = dir
            override fun getNoBackupFilesDir() = dir
        }
        val image = SavedImage(
            "saved-image-test", "content://app.komori.test.gallery/images/1", "title", "release",
            "Title", "Chapter 1", 0, gallery.name, "image/png", 1, 1, 1L,
        )
        val download = Download(image.releaseId, image.mangaId, "Chapter 1", 1, 1, "Complete")
        val progress = Progress(image.releaseId, image.mangaId, "chapter-1", completed = true)
        val shelf = Shelf(image.mangaId, saved = true, lastRelease = image.releaseId)
        private val chapterBytes = byteArrayOf(2, 7, 1, 8)
        private val chapterPage = pageFile(context, image.releaseId, 0).apply {
            check(parentFile?.mkdirs() == true)
            writeBytes(chapterBytes)
        }

        suspend fun prune() = pruneMissingSavedImageReferences(dao) { SavedImages.presence(context, it) }

        suspend fun remove(legacy: Boolean = false) = SavedImages.remove(context, dao, image.id, legacy)

        suspend fun assertDeleteFails(legacy: Boolean = false) {
            val failure = runCatching { remove(legacy) }.exceptionOrNull()
            assertTrue("Expected StorageFailure but got $failure", failure is StorageFailure)
            assertEquals(image, dao.savedImage(image.id))
        }

        suspend fun assertPreserved() {
            assertEquals(image, dao.savedImage(image.id))
            assertArrayEquals(bytes, gallery.readBytes())
        }

        suspend fun assertChapterUnchanged() {
            assertEquals(download, dao.download(image.releaseId))
            assertEquals(progress, dao.progress(image.releaseId))
            assertEquals(shelf, dao.shelf(image.mangaId))
            assertArrayEquals(chapterBytes, chapterPage.readBytes())
        }
    }

    private enum class Reply { Actual, Null, Empty, Denied, Error }
    private enum class DeleteReply { Actual, Zero, Denied, IndexOnly }

    private class GalleryProvider(private val gallery: File) : ContentProvider() {
        val replies = ArrayDeque<Reply>()
        var deleteReply = DeleteReply.Actual
        var indexed = true
        var queryCalls = 0
        var deleteCalls = 0

        override fun onCreate() = true
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor? {
            queryCalls++
            val reply = replies.removeFirstOrNull() ?: Reply.Actual
            return when (reply) {
                Reply.Null -> null
                Reply.Denied -> throw SecurityException("Fixture access denied")
                Reply.Error -> throw IllegalStateException("Fixture provider unavailable")
                Reply.Empty, Reply.Actual -> MatrixCursor(requireNotNull(projection)).apply {
                    if (reply == Reply.Actual && indexed && gallery.isFile) {
                        val column = projection.single()
                        addRow(arrayOf(if (column == MediaStore.Images.Media.DATA) gallery.path else 1L))
                    }
                }
            }
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deleteCalls++
            return when (deleteReply) {
                DeleteReply.Actual -> if (gallery.delete()) 1 else 0
                DeleteReply.Zero -> 0
                DeleteReply.Denied -> throw SecurityException("Fixture delete denied")
                DeleteReply.IndexOnly -> if (indexed) { indexed = false; 1 } else 0
            }
        }
        override fun getType(uri: Uri) = "image/png"
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("Unexpected insert")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("Unexpected update")
    }
}
