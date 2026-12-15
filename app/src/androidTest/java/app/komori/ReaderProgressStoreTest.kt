package app.komori

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.sourceId
import app.komori.data.LibraryDatabase
import app.komori.data.Shelf
import app.komori.domain.Release
import app.komori.ui.ContinueUpdate
import app.komori.ui.ReaderProgressStore
import app.komori.ui.ReaderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ReaderProgressStoreTest {
    @Test fun reopeningTheSameReleaseMakesTheTitleMostRecent() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            var wall = 1_000_000L
            val store = ReaderProgressStore(db, Mutex(), elapsedTime = { 1L }, wallTime = { wall })
            val a = chapter(1).copy(mangaId = "a")
            val b = chapter(2).copy(mangaId = "b")
            store.save(a, 0, false, 0f, true, true, ContinueUpdate.Visit)
            wall += 10_000
            store.save(b, 0, false, 0f, true, true, ContinueUpdate.Visit)
            wall += 10_000
            store.save(a, 0, false, 0f, true, true, ContinueUpdate.Visit)
            assertEquals("The Continue banner must see the newest reading visit first",
                listOf(a.mangaId, b.mangaId), db.dao().observeShelf().first().map { it.mangaId })
            val touched = db.dao().shelf(a.mangaId)!!.touched
            val nextA = chapter(3).copy(mangaId = a.mangaId)
            store.save(nextA, 0, false, 0f, true, true, ContinueUpdate.Chapter)
            repeat(100) { store.save(nextA, 0, false, it / 1000f, true, false) }
            wall += 60_000
            store.save(b, 2, false, .5f, true, true)
            store.save(nextA, 0, false, .099f, true, true)
            assertEquals(touched, db.dao().shelf(a.mangaId)?.touched)
            assertEquals(nextA.id, db.dao().shelf(a.mangaId)?.lastRelease)
            assertEquals(.5f, db.dao().progress(b.id)!!.scroll, 0f)
            assertEquals(.099f, db.dao().progress(nextA.id)!!.scroll, 0f)
            assertEquals(a.mangaId, db.dao().observeShelf().first().first().mangaId)
        } finally { db.close() }
    }

    @Test fun equalWallTimesAndExistingTiesHaveDeterministicOrder() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val a = chapter(1).copy(mangaId = "a")
            val b = chapter(2).copy(mangaId = "b")
            val store = ReaderProgressStore(db, Mutex(), wallTime = { 42 })
            db.dao().putShelf(Shelf(b.mangaId, lastRelease = b.id, touched = 42))
            db.dao().putShelf(Shelf(a.mangaId, lastRelease = a.id, touched = 42))
            assertEquals(listOf("a", "b"), db.dao().observeShelf().first().map { it.mangaId })
            store.save(b, 0, false, 0f, true, true, ContinueUpdate.Visit)
            assertEquals(listOf("b", "a"), db.dao().observeShelf().first().map { it.mangaId })
            store.save(a, 0, false, 0f, true, true, ContinueUpdate.Visit)
            assertEquals(listOf("a", "b"), db.dao().observeShelf().first().map { it.mangaId })
        } finally { db.close() }
    }

    @Test fun foregroundReaderReentryMovesContinueButSpeculationAndPageChangesDoNot() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        val a = chapter(1).copy(mangaId = sourceId("local", "/recency-a"))
        val b = chapter(2).copy(mangaId = sourceId("local", "/recency-b"))
        val unseen = chapter(3).copy(mangaId = sourceId("local", "/recency-unseen"))
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(context.applicationContext as KomoriApp, null, SavedStateHandle(), database = db)
        }
        try {
            suspend fun open(chapter: Release) {
                withContext(Dispatchers.Main) { vm.closeReader(); vm.read(chapter) }
                withTimeout(5000) { vm.readerReady.first { it } }
            }
            open(a)
            open(b)
            open(a)
            val current = db.dao().shelf(a.mangaId)!!
            withContext(Dispatchers.Main) {
                vm.resolveChapter(unseen, speculative = true)
                vm.scrollChapterPosition(a, 1, .4f, vm.readerSession.value, flush = true)
            }
            withTimeout(5000) { while (db.dao().progress(a.id)?.page != 1) kotlinx.coroutines.delay(10) }
            assertEquals(current, db.dao().shelf(a.mangaId))
            assertEquals(a.mangaId, db.dao().observeShelf().first().first().mangaId)
            assertNull(db.dao().shelf(unseen.mangaId))

            val next = chapter(4).copy(mangaId = a.mangaId)
            withContext(Dispatchers.Main) {
                launch(Dispatchers.Main.immediate) {
                    val session = vm.readerSession.value
                    var nestedRan = false
                    launch(Dispatchers.Main.immediate) { nestedRan = true }
                    vm.setWebtoonCheckpoint(session) { vm.scrollChapterPosition(next, 2, .42f, session, flush = true) }
                    vm.scrollChapterPosition(next, 2, .3f, session)
                    vm.closeReader()
                    assertFalse("Nested Main.immediate writes must be queued until after close", nestedRan)
                }.join()
            }
            withTimeout(5000) {
                while (db.dao().progress(next.id)?.scroll != .42f) kotlinx.coroutines.delay(10)
            }
            assertEquals(2, db.dao().progress(next.id)?.page)
            assertEquals(current.copy(lastRelease = next.id), db.dao().shelf(a.mangaId))
        } finally {
            withContext(Dispatchers.Main) { vm.closeReader() }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
        }
    }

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
                store.save(chapter, 2, false, .75f, true, true, ContinueUpdate.Visit)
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
            store.save(current, 0, false, 0f, true, true, ContinueUpdate.Visit)
            store.save(outgoing, 2, false, .75f, true, true)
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
