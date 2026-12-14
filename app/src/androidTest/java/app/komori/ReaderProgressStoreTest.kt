package app.komori

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.LibraryDatabase
import app.komori.domain.Release
import app.komori.ui.ReaderProgressStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test

class ReaderProgressStoreTest {
    @Test fun failedContinueWriteRollsBackCheckpoint() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val chapter = chapter(1)
            val store = ReaderProgressStore(database, Mutex())
            database.openHelper.writableDatabase.execSQL("""
                CREATE TRIGGER reject_continue BEFORE INSERT ON shelf
                BEGIN SELECT RAISE(ABORT, 'test failure'); END
            """.trimIndent())
            try {
                store.save(chapter, 2, false, .75f, true, true)
                fail("Expected Shelf insert to fail")
            } catch (_: SQLiteException) { }
            assertNull(database.dao().progress(chapter.id))
            assertNull(database.dao().shelf(chapter.mangaId))
        } finally { database.close() }
    }

    @Test fun savingOutgoingCheckpointDoesNotReplaceNewContinuePointer() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val outgoing = chapter(1)
            val current = chapter(2)
            val store = ReaderProgressStore(database, Mutex())
            store.save(current, 0, false, 0f, true, true)
            store.save(outgoing, 2, false, .75f, true, true, updateContinue = false)
            val oldProgress = checkNotNull(database.dao().progress(outgoing.id))
            assertEquals(2, oldProgress.page)
            assertEquals(.75f, oldProgress.scroll, 0f)
            assertEquals(current.id, database.dao().shelf(current.mangaId)?.lastRelease)
            store.completeWithoutMovingCheckpoint(outgoing)
            store.completeWithoutMovingCheckpoint(outgoing)
            assertEquals(oldProgress.copy(completed = true), database.dao().progress(outgoing.id))
            assertEquals(current.id, database.dao().shelf(current.mangaId)?.lastRelease)
        } finally { database.close() }
    }

    private fun chapter(number: Int) =
        Release("progress-chapter-$number", "progress-fixture", "$number", null, "", "en", emptyList(), "", 3)
}
