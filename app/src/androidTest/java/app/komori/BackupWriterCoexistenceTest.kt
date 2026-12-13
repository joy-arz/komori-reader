package app.komori

import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.komori.data.BackupCodec
import app.komori.data.BackupRepository
import app.komori.data.DocumentBackupFolder
import app.komori.data.Manga
import app.komori.data.MetadataBackupWorker
import app.komori.data.Shelf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in: compile the same probe against each APK and alternate turns on a disposable emulator. */
class BackupWriterCoexistenceTest {
    @Test fun rotateSharedParent() = runBlocking {
        val turn = InstrumentationRegistry.getArguments().getString("backupCoexistenceTurn")
        assumeTrue(turn in setOf("seed-new", "rotate-old", "rotate-new", "rotate-old-again"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val candidate = "app.komori.reader.debug"
        val legacy = "$candidate.legacy"
        val oldWriter = turn in setOf("rotate-old", "rotate-old-again")
        assertTrue(BuildConfig.DEBUG)
        assertEquals(if (oldWriter) legacy else candidate, app.packageName)
        app.startupRecovery?.join()

        val tree = DocumentsContract.buildTreeDocumentUri("$candidate.backup-coexistence-fixture", "root")
        val folder = DocumentBackupFolder(app, tree)
        val book = Manga("phase-a-shared-writer-title", "Candidate fixture", "", "")
        val newName = Regex("komori-auto-v2-[a-f0-9-]{36}-[0-9]{19}-[a-f0-9-]{36}\\.json")
        val oldName = Regex("komori-auto-[0-9]{13}-[a-f0-9-]{36}\\.json")
        val owned = if (oldWriter) oldName else newName
        val manual = "coexistence-manual.json"
        if (turn == "seed-new") {
            assertFalse(app.legacySourceInstall)
            assertTrue(app.dao.allMangaIds().isEmpty())
            assertTrue(folder.list().isEmpty())
            app.dao.putManga(book)
            app.dao.putShelf(Shelf(book.id, saved = true))
            folder.create(manual, BackupRepository(app.database).export(BuildConfig.VERSION_NAME))
        }
        assertEquals(if (oldWriter) emptySet<String>() else setOf(book.id), app.dao.allMangaIds().toSet())
        val before = folder.list()
        assertEquals(when (turn) { "seed-new" -> 1; "rotate-old" -> 4; else -> 7 }, before.size)
        assertTrue(before.all { it.name == manual || oldName.matches(it.name) || newName.matches(it.name) })
        val protected = before.filterNot { owned.matches(it.name) }.associate { it.name to folder.read(it.id) }

        app.settings.configureBackup(tree.toString(), 0, 3)
        repeat(if (turn == "seed-new") 3 else 4) {
            val worker = TestListenableWorkerBuilder<MetadataBackupWorker>(app)
                .setInputData(workDataOf("manual" to true)).build()
            val result = worker.doWork()
            val settings = app.settings.flow.first()
            assertEquals(settings.backupStatus, ListenableWorker.Result.success(), result)
            assertEquals("Backup saved and verified.", settings.backupStatus)
        }
        val after = folder.list()
        val retained = after.filter { owned.matches(it.name) }
        assertEquals(3, retained.size)
        assertTrue("A complete rotation must replace its own earlier snapshots",
            retained.none { current -> before.any { it.name == current.name } })
        val untouched = after.filterNot { owned.matches(it.name) }.associateBy { it.name }
        assertEquals(protected.keys, untouched.keys)
        protected.forEach { (name, bytes) -> assertArrayEquals(name, bytes, folder.read(untouched.getValue(name).id)) }
        retained.forEach { row ->
            val backup = BackupCodec.decode(folder.read(row.id))
            assertEquals(if (oldWriter) emptyList() else listOf(book), backup.manga)
        }
    }
}
