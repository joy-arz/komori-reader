package app.komori

import android.provider.DocumentsContract
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import app.komori.data.*
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ScheduledBackupTest {
    @Test fun documentProviderWorkerVerifiesRotatesAndRestoresMetadata() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as KomoriApp
        val tree = DocumentsContract.buildTreeDocumentUri("${app.packageName}.backup-fixtures", "root")
        app.grantUriPermission(app.packageName, tree,
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or android.content.Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        val folder = DocumentBackupFolder(app, tree)
        val old = app.settings.flow.first()
        val token = "scheduled-${UUID.randomUUID()}"
        val parsed = listOf(parsedFacetBackupManga("demonic", token), parsedFacetBackupManga("weeb", token))
        val target = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val listing = File(app.cacheDir, "backup-provider-listing-fixture")
        try {
            folder.list().forEach { folder.delete(it.id) }
            folder.create("manual.json", byteArrayOf(1, 2, 3))
            val legacy = "komori-auto-1700000000000-00000000-0000-0000-0000-000000000000.json"
            folder.create(legacy, fixtureBytes())
            val writer = requireNotNull(BackupWriterIdentity(app.noBackupFilesDir).loadOrCreate())
            val prefix = "komori-auto-v2-$writer-"
            val directory = "${prefix}0000001700000000000-00000000-0000-0000-0000-000000000000.json"
            assertTrue(File(app.cacheDir, "backup-provider-fixture/$directory").mkdir())
            parsed.forEach { book ->
                app.dao.putManga(book)
                app.dao.putShelf(Shelf(book.id, saved = true, liked = true))
            }
            app.settings.configureBackup(tree.toString(), 1, 3)
            val known = app.dao.backupManga().map { it.id }.toSet()
            val orphaned = (app.dao.backupShelf().map { it.mangaId } + app.dao.backupProgress().map { it.mangaId } + app.dao.backupPreferences().map { it.mangaId }).filter { it !in known }.distinct()
            assertTrue("Earlier fixtures left orphan metadata: $orphaned", orphaned.isEmpty())
            repeat(4) {
                val worker = TestListenableWorkerBuilder<MetadataBackupWorker>(app).build()
                val result = worker.doWork()
                assertEquals(app.settings.flow.first().backupStatus, ListenableWorker.Result.success(), result)
            }
            val documents = folder.list()
            assertEquals(6, documents.size)
            assertTrue(documents.any { it.name == "manual.json" })
            assertTrue(documents.any { it.name == legacy })
            assertTrue(documents.any { it.name == directory && !it.regularFile })
            val automatic = documents.filter { it.name.startsWith(prefix) && it.regularFile }
            assertEquals(3, automatic.size)
            val bytes = folder.read(automatic.first().id)
            assertFalse(bytes.decodeToString().contains(writer.toString()))
            val repository = BackupRepository(target)
            val preview = repository.preview(BackupCodec.decode(bytes))
            repository.restore(preview.backup, false)
            parsed.forEach { book ->
                assertTrue(target.dao().shelf(book.id)!!.liked)
                assertTrue(target.dao().shelf(book.id)!!.saved)
                assertEquals(book.metadata(), target.dao().manga(book.id)?.metadata())
            }
            assertTrue(app.settings.flow.first().backupStatus.contains("verified"))
            assertTrue(app.settings.flow.first().backupLastSuccess > 0)
            app.settings.configureBackup(tree.toString(), 0, 3)
            val before = folder.list().map { it.id }.toSet()
            assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<MetadataBackupWorker>(app).build().doWork())
            assertEquals(before, folder.list().map { it.id }.toSet())
            assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<MetadataBackupWorker>(app)
                .setInputData(Data.Builder().putBoolean("manual", true).build()).build().doWork())
            assertNotEquals(before, folder.list().map { it.id }.toSet())

            // The provider returns rows (including the just-written backup), but marks them incomplete.
            for (mode in listOf("loading", "error")) {
                val previous = folder.list().map { it.id }.toSet()
                listing.writeText(mode)
                assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<MetadataBackupWorker>(app)
                    .setInputData(Data.Builder().putBoolean("manual", true).build()).build().doWork())
                assertTrue(app.settings.flow.first().backupStatus.contains("could not be verified or pruned"))
                assertTrue(listing.delete())
                val after = folder.list().map { it.id }.toSet()
                assertTrue(after.containsAll(previous))
                assertEquals(1, (after - previous).size)
                BackupCodec.decode(folder.read((after - previous).single()))
            }
        } finally {
            target.close()
            listing.delete()
            folder.list().forEach { folder.delete(it.id) }
            app.revokeUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            app.settings.configureBackup(old.backupFolder, old.backupDays, old.backupRetention)
            app.settings.backupResult(old.backupStatus, old.backupLastSuccess)
            parsed.forEach { book ->
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(book.id))
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
            }
        }
    }

    @Test fun writerSurvivesReopeningButNotReinstallAndCorruptIdentityIsNotTrusted() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "writer-identity").toFile()
        try {
            val installed = File(root, "installed").apply { check(mkdir()) }
            val first = requireNotNull(BackupWriterIdentity(installed).loadOrCreate())
            assertEquals(first, BackupWriterIdentity(installed).loadOrCreate())
            val reinstalled = File(root, "reinstalled").apply { check(mkdir()) }
            assertNotEquals(first, requireNotNull(BackupWriterIdentity(reinstalled).loadOrCreate()))
            val state = installed.listFiles()!!.single()
            state.writeText("corrupt")
            assertNull(BackupWriterIdentity(installed).loadOrCreate())
            assertEquals("corrupt", state.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun fixtureBytes() = BackupCodec.encode(
        MetadataBackup(1, "test", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
    )
}
