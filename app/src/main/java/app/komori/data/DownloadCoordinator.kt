package app.komori.data

import androidx.room.withTransaction
import androidx.work.WorkManager
import app.komori.KomoriApp
import app.komori.domain.DownloadDeleteIntent
import app.komori.domain.DownloadPolicy
import java.io.IOException
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Owns user queue mutations, separately from reader and discovery state. */
internal class DownloadCoordinator(
    private val app: KomoriApp,
    private val beforeFileDelete: (String) -> Unit = {},
) {
    data class BulkDeleteResult(val removed: Int, val skipped: Int, val failed: Int)

    suspend fun setWifiOnly(value: Boolean) = withContext(NonCancellable) {
        withDownloadQueueMutation {
            if (app.settings.flow.first().preferencesUnavailable)
                throw ContentFailure("Settings are unavailable. Wi-Fi preferences were not changed.")
            app.settings.set("wifi", value)
            scheduleDownloadQueue(app, reconcileAll = true)
        }
    }

    suspend fun stop(download: Download, state: String) {
        withDownloadQueueMutation {
            withContext(Dispatchers.IO) { WorkManager.getInstance(app).cancelUniqueWork("download-${download.releaseId}").result.get() }
            ChapterFiles.locked(download.releaseId) {
                ChapterFiles.invalidate(download.releaseId)
                app.dao.download(download.releaseId)?.let { if (it.state != "Complete")
                    app.dao.updateDownloadTransfer(it.releaseId, state, it.total, it.done, it.error) }
            }
        }
        kickDownloadQueue(app)
    }

    suspend fun move(download: Download, step: Int?) {
        withDownloadQueueMutation {
            app.database.withTransaction {
                val rows = app.dao.orderedQueue().toMutableList()
                val index = rows.indexOfFirst { it.releaseId == download.releaseId }
                if (index >= 0) {
                    val target = if (step == null) 0 else (index + step).coerceIn(0, rows.lastIndex)
                    rows.add(target, rows.removeAt(index))
                    rows.forEachIndexed { rank, row -> app.dao.queuePosition(row.releaseId, rank.toLong()) }
                }
            }
        }
        kickDownloadQueue(app)
    }

    suspend fun delete(download: Download) {
        val id = download.releaseId
        var settle = false
        try {
            withDownloadQueueMutation {
                withContext(Dispatchers.IO) {
                    if (app.dao.download(id) == null) return@withContext
                    val directory = chapterStorageRoot(app, id)
                    ChapterFiles.requireNotReading(id)
                    try {
                        ChapterFiles.requireNoPendingPublication(directory)
                    } catch (pending: ContentFailure) {
                        // Don't wait behind a worker before cancelling it. Resume only
                        // cleanup for an already committed replacement whose lock is free.
                        ChapterFiles.tryLocked(id) {
                            val owner = currentCoroutineContext()
                            try {
                                PublishedChapter(directory).finishCommittedCheckpoint(id, app.dao.download(id)) {
                                    owner.ensureActive()
                                }
                            } catch (_: IOException) {
                                throw pending
                            }
                        }
                        ChapterFiles.requireNoPendingPublication(directory)
                    }
                    currentCoroutineContext().ensureActive()
                    settle = true
                    cancelDeletedWork(id)
                    // Do not wait for WorkManager cancellation while holding the chapter lock.
                    ChapterFiles.locked(id) {
                        val latest = app.dao.download(id) ?: return@locked
                        currentCoroutineContext().ensureActive()
                        // Once removal starts, cancellation must not leave a row pointing at deleted files.
                        withContext(NonCancellable) {
                            beforeFileDelete(id)
                            ChapterFiles.deleteDownloadFiles(id, directory)
                            app.dao.removeDownload(id)
                            OfflineTitleAssets.removeIfUnused(app, latest.mangaId)
                        }
                    }
                }
            }
        } finally {
            if (settle) withContext(NonCancellable) { kickDownloadQueue(app) }
        }
    }

    /**
     * Selection carries IDs and user intent, not authority to delete earlier row snapshots.
     * Cancellation never waits under chapter locks. Recheck under those locks before changing storage.
     */
    suspend fun deleteMany(
        ids: Collection<String>,
        intent: DownloadDeleteIntent,
        status: (String) -> Unit = {},
    ): BulkDeleteResult {
        val targets = ids.distinct()
        if (targets.isEmpty()) return BulkDeleteResult(0, 0, 0)
        var removed = 0
        var skipped = 0
        var failed = 0
        var settle = false
        val touchedTitles = mutableSetOf<String>()
        return try {
            withDownloadQueueMutation {
                withContext(Dispatchers.IO) {
                    var processed = 0
                    for (chunk in targets.chunked(BULK_DELETE_CHUNK)) {
                        val candidates = mutableListOf<String>()
                        for (id in chunk) {
                            currentCoroutineContext().ensureActive()
                            try {
                                if (currentDeleteTarget(id, intent) == null) {
                                    skipped++
                                    continue
                                }
                                // Never cancel the queue tag (or another chapter's continuation).
                                settle = true
                                cancelDeletedWork(id)
                                candidates += id
                            } catch (_: IOException) {
                                failed++
                            } catch (_: ExecutionException) {
                                failed++
                            }
                        }
                        if (candidates.isNotEmpty()) {
                            currentCoroutineContext().ensureActive()
                            withContext(NonCancellable) {
                                withChapterLocks(candidates.sorted()) {
                                    val rows = mutableListOf<Download>()
                                    for (id in candidates) {
                                        try {
                                            val latest = currentDeleteTarget(id, intent)
                                            if (latest == null) {
                                                skipped++
                                                continue
                                            }
                                            beforeFileDelete(id)
                                            ChapterFiles.deleteDownloadFiles(id, chapterStorageRoot(app, id))
                                            rows += latest
                                        } catch (_: ContentFailure) {
                                            skipped++
                                        } catch (_: IOException) {
                                            failed++
                                        }
                                    }
                                    if (rows.isNotEmpty()) {
                                        app.database.withTransaction {
                                            rows.map { it.releaseId }.chunked(SQLITE_ID_CHUNK).forEach { app.dao.removeDownloads(it) }
                                        }
                                        removed += rows.size
                                        touchedTitles += rows.map { it.mangaId }
                                    }
                                }
                            }
                        }
                        processed += chunk.size
                        status("Removing downloads… $processed of ${targets.size}")
                    }
                    if (touchedTitles.isNotEmpty()) {
                        status("Removing unused title art…")
                        touchedTitles.forEach { OfflineTitleAssets.removeIfUnused(app, it) }
                    }
                }
            }
            BulkDeleteResult(removed, skipped, failed)
        } finally {
            if (settle) withContext(NonCancellable) { kickDownloadQueue(app) }
        }
    }

    private suspend fun currentDeleteTarget(id: String, intent: DownloadDeleteIntent): Download? {
        val row = app.dao.download(id) ?: return null
        if (!DownloadPolicy.canDelete(row.state, intent)) return null
        if (PublishedChapter(chapterStorageRoot(app, id)).hasPendingCheckpoint()) return null
        return try {
            ChapterFiles.requireNotReading(id)
            row
        } catch (_: ContentFailure) {
            null
        }
    }

    private fun cancelDeletedWork(id: String) {
        WorkManager.getInstance(app).cancelUniqueWork("download-$id").result.get()
    }

    private suspend fun <T> withChapterLocks(ids: List<String>, block: suspend () -> T): T =
        if (ids.isEmpty()) block()
        else ChapterFiles.locked(ids.first()) { withChapterLocks(ids.subList(1, ids.size), block) }

    private companion object {
        const val BULK_DELETE_CHUNK = 100
        const val SQLITE_ID_CHUNK = 400
    }
}
