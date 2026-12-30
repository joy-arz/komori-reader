package app.komori.data

import app.komori.KomoriApp
import app.komori.domain.DownloadPolicy
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Worker writes and destructive actions share a chapter lock. Epochs reject stale reader repairs.
 */
object ChapterFiles {
    private class Entry {
        val mutex = Mutex()
        val epoch = AtomicLong()
    }

    private data class Reading(val chapters: Set<String>, val group: Any?)
    private val readers = mutableMapOf<Any, Reading>()
    private val readerSessions = mutableSetOf<Any>()
    @Synchronized internal fun beginReaderSession(owner: Any) { readerSessions += owner }
    @Synchronized internal fun endReaderSession(owner: Any) { readerSessions -= owner }
    @Synchronized internal fun requireCompressionIdle() {
        if (readerSessions.isNotEmpty() || readers.isNotEmpty())
            throw CompressionReaderBusy()
    }

    // Continuous reading can retain paths outside the visible page pins.
    @Synchronized internal fun publishCompression(id: String, publish: () -> Unit) {
        requireCompressionIdle()
        publish()
        invalidate(id)
    }
    @Synchronized fun reading(owner: Any, ids: Collection<String>, group: Any? = null) { readers[owner] = Reading(ids.toSet(), group) }
    @Synchronized fun releaseReader(owner: Any) { readers.remove(owner) }
    @Synchronized fun releaseReaders(group: Any) { readers.entries.removeAll { it.value.group === group } }
    @Synchronized fun requireNotReading(id: String) {
        if (readers.values.any { id in it.chapters }) throw ContentFailure("Close this chapter in the reader before deleting or replacing its downloaded pages.")
    }

    /** Caller holds the chapter lock; reader registration cannot race the pointer switch. */
    @Synchronized internal fun publishReplacement(id: String, publish: () -> Unit) {
        requireNotReading(id)
        publish()
        invalidate(id)
    }

    @Synchronized internal fun withoutReaderPins(id: String, cleanup: () -> Unit) {
        requireNotReading(id)
        cleanup()
    }

    internal fun requireNoPendingPublication(directory: File) {
        val publication = PublishedChapter(directory)
        val selected = publication.selectedDirectory()
        // A missing compressed generation cannot hold a Room checkpoint. Explicit
        // removal may clear the remaining files; automatic recovery still retains them.
        if (selected != directory && !selected.exists() && !Files.isSymbolicLink(selected.toPath()) &&
            ChapterCompression.hasJournal(directory)) return
        if (publication.hasPendingCheckpoint())
            throw ContentFailure("A download update is still pending for this chapter. Let it finish before deleting.")
    }

    /** Caller holds the chapter lock on IO. A reader cannot pin the files between check and removal. */
    internal fun deleteDownloadFiles(id: String, directory: File) {
        // Publication is stable under the chapter lock; keep this disk check off the reader monitor.
        requireNoPendingPublication(directory)
        synchronized(this) {
            requireNotReading(id)
            invalidate(id)
            if (directory.exists() || Files.isSymbolicLink(directory.toPath())) {
                Files.walkFileTree(directory.toPath(), object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        if (exc != null) throw exc
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                })
            }
        }
    }

    private val entries = ConcurrentHashMap<String, Entry>()

    private fun entry(id: String) = entries.getOrPut(id) { Entry() }

    fun version(id: String): Long = entry(id).epoch.get()

    fun invalidate(id: String) {
        entry(id).epoch.incrementAndGet()
    }

    internal suspend fun <T> tryLocked(id: String, block: suspend () -> T): T? {
        val mutex = entry(id).mutex
        if (!mutex.tryLock()) return null
        try { return block() } finally { mutex.unlock() }
    }

    suspend fun <T> locked(id: String, block: suspend () -> T): T =
        entry(id).mutex.withLock { block() }
}

fun repairMarker(app: KomoriApp, id: String, page: Int) =
    File(chapterDirectory(app, id), "$page.img.repair")

/** Must be called under the chapter lock. File names persist the affected page indices. */
internal suspend fun markPageForRepair(app: KomoriApp, id: String, page: Int, afterQuarantine: () -> Unit = {}) {
    val record = app.dao.download(id) ?: return
    val root = chapterStorageRoot(app, id)
    if (record.total !in 1..MAX_CHAPTER_PAGES || page !in 0 until record.total ||
        record.state in DownloadPolicy.activeStates || ChapterCompression.hasJournal(root) ||
        PublishedChapter(root).hasPendingCheckpoint()) return
    val file = pageFile(app, id, page)
    val marker = repairMarker(app, id, page)
    currentCoroutineContext().ensureActive()
    // A reader may close mid-repair. Finish the Room checkpoint once files start changing.
    withContext(NonCancellable) {
        marker.parentFile!!.mkdirs()
        if (file.exists()) {
            if (!file.renameTo(marker)) throw IOException("Could not prepare this page for repair.")
        } else if (!marker.exists()) marker.writeText("")
        afterQuarantine()
        reconcileDownload(app, id)
    }
}

/** Must be called under the chapter lock, after a repair or integrity scan. */
suspend fun reconcileDownload(app: KomoriApp, id: String) {
    val record = app.dao.download(id) ?: return
    val root = chapterStorageRoot(app, id)
    if (record.state in DownloadPolicy.activeStates || record.total !in 1..MAX_CHAPTER_PAGES ||
        ChapterCompression.hasJournal(root) || PublishedChapter(root).hasPendingCheckpoint()) return
    val directory = chapterDirectory(app, id)
    val valid =
        (0 until record.total).count {
            currentCoroutineContext().ensureActive()
            !File(directory, "$it.img.repair").exists() && validImage(File(directory, "$it.img"))
        }
    app.dao.applyDownloadInspection(record, valid)
}

/** Inspection checks file health; only an explicit action may change stopped transfer intent. */
internal suspend fun LibraryDao.applyDownloadInspection(record: Download, valid: Int) {
    if (record.state in DownloadPolicy.activeStates || record.total <= 0) return
    val state = when (record.state) {
        "Complete", "Needs repair" -> if (valid == record.total) "Complete" else "Needs repair"
        else -> record.state
    }
    val error = when {
        state == "Needs repair" -> "${record.total - valid} pages need repair. Other saved pages are retained."
        state != record.state && state == "Complete" -> ""
        else -> record.error
    }
    if (state == record.state && valid == record.done && error == record.error) return
    // Successful source verification can requeue in Room without taking the chapter lock.
    // A scan that started earlier must not overwrite that explicit action.
    updateInspectedDownload(
        record.releaseId, record.state, record.total, record.done, record.error, state, valid, error,
    )
}
