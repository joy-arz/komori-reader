package app.komori.ui

import android.os.SystemClock
import androidx.room.withTransaction
import app.komori.data.*
import app.komori.domain.Release
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

internal enum class ContinueUpdate { None, Chapter, Visit }

internal class ReaderProgressStore(
    private val database: LibraryDatabase,
    private val mutation: Mutex,
    private val dao: LibraryDao = database.dao(),
    private val elapsedTime: () -> Long = SystemClock::elapsedRealtime,
    private val wallTime: () -> Long = System::currentTimeMillis,
) {
    private var lastWrite = 0L

    suspend fun completeWithoutMovingCheckpoint(chapter: Release) = mutation.withLock {
        database.withTransaction {
            val previous = dao.progress(chapter.id)
            if (previous?.completed != true) dao.putProgress(
                previous?.copy(completed = true)
                    ?: Progress(chapter.id, chapter.mangaId, chapter.key, chapter.pages - 1, completed = true)
            )
        }
    }

    suspend fun save(
        chapter: Release,
        page: Int,
        completed: Boolean,
        scroll: Float,
        preserveCompleted: Boolean,
        flush: Boolean,
        continueUpdate: ContinueUpdate = ContinueUpdate.None,
    ) = mutation.withLock {
        val now = elapsedTime()
        val wroteProgress = database.withTransaction {
            val old = dao.progress(chapter.id)
            val finished = completed || preserveCompleted && old?.completed == true
            val unchanged = old != null && old.page == page && old.completed == finished &&
                (old.scroll == scroll || !flush && now - lastWrite < 500 && abs(old.scroll - scroll) < 0.1f)
            if (!unchanged) dao.putProgress(Progress(chapter.id, chapter.mangaId, chapter.key, page, finished, scroll))
            if (continueUpdate != ContinueUpdate.None) {
                val shelf = dao.shelf(chapter.mangaId) ?: Shelf(chapter.mangaId)
                val touched = if (continueUpdate == ContinueUpdate.Visit) {
                    // Distinguish visits even if the wall clock has not advanced.
                    val latest = dao.latestReadingTouch() ?: 0L
                    maxOf(wallTime(), latest.coerceAtMost(Long.MAX_VALUE - 1) + 1)
                } else shelf.touched
                if (shelf.lastRelease != chapter.id || shelf.touched != touched)
                    dao.putShelf(shelf.copy(lastRelease = chapter.id, touched = touched))
            }
            !unchanged
        }
        if (wroteProgress) lastWrite = now
    }
}
