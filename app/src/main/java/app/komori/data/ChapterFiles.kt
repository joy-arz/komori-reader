package app.komori.data

import app.komori.KomoriApp
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

    internal fun requireNoPendingPublication(directory: File) {
        if (PublishedChapter(directory).hasPendingCheckpoint())
            throw ContentFailure("A download update is still pending for this chapter. Let it finish before deleting.")
    }

    /** Caller holds the chapter lock on IO. A reader cannot pin the files between check and removal. */
    internal fun deleteDownloadFiles(id: String, directory: File) {
        // Publication is stable under the chapter lock; keep this disk check off the reader monitor.
        requireNoPendingPublication(directory)
        synchronized(this) {
            requireNotReading(id)
            invalidate(id)
            if (directory.exists() && !directory.deleteRecursively())
                throw IOException("Could not delete the downloaded chapter. Please retry.")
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
suspend fun markPageForRepair(app: KomoriApp, id: String, page: Int) {
    val record = app.dao.download(id) ?: return
    if (page !in 0 until record.total) return
    app.dao.updateDownloadTransfer(
        id, "Needs repair", record.total, (record.done - 1).coerceAtLeast(0), "Page ${page + 1} needs repair.",
    )
    val file = pageFile(app, id, page)
    val marker = repairMarker(app, id, page)
    marker.parentFile!!.mkdirs()
    if (file.exists()) {
        if (!file.renameTo(marker)) throw IOException("Could not prepare this page for repair.")
    } else if (!marker.exists()) marker.writeText("")
    reconcileDownload(app, id)
}

/** Must be called under the chapter lock, after a repair or integrity scan. */
suspend fun reconcileDownload(app: KomoriApp, id: String) {
    val record = app.dao.download(id) ?: return
    val valid =
        (0 until record.total).count {
            !repairMarker(app, id, it).exists() && validImage(pageFile(app, id, it))
        }
    val complete = record.total > 0 && valid == record.total
    app.dao.updateDownloadTransfer(
        id, if (complete) "Complete" else "Needs repair", record.total, valid,
        if (complete) "" else "${record.total - valid} pages need repair. Other saved pages are retained.",
    )
}
