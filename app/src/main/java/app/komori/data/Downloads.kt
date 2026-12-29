package app.komori.data

import android.content.Context
import android.net.ConnectivityManager
import androidx.work.*
import androidx.room.withTransaction
import app.komori.domain.DownloadPolicy
import app.komori.KomoriApp
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Tags every chapter transfer so a bulk queue clear can cancel them in one call. */
internal const val DOWNLOAD_QUEUE_TAG = "komori-download-queue"

data class DownloadTransfer(
    val page: Int = 0,
    val bytes: Long = 0,
    val totalBytes: Long = -1,
    val resolving: Boolean = false,
    val completedPages: Int = 0,
)

/** Transient byte progress; completed pages remain persisted in Room. */
object DownloadTransfers {
    private val current = MutableStateFlow<Map<String, DownloadTransfer>>(emptyMap())
    val progress = current.asStateFlow()

    fun report(id: String, value: DownloadTransfer) {
        current.update { it + (id to value) }
    }

    fun clear(id: String) {
        current.update { it - id }
    }
}

suspend fun enqueueDownload(
    context: Context,
    chapter: app.komori.domain.Release,
    settings: Settings,
    checkAccess: (suspend () -> Unit)? = null,
) {
    val app = context.applicationContext as KomoriApp
    checkAccess?.invoke()
    if (settings.preferencesUnavailable || app.settings.flow.first().preferencesUnavailable)
        throw ContentFailure("Downloads cannot start while settings are unavailable. Try again after settings recover.")
    if (app.dao.download(chapter.id)?.state in DownloadPolicy.activeStates) return
    withContext(kotlinx.coroutines.NonCancellable) {
        withDownloadQueueMutation {
            val before = app.dao.download(chapter.id)
            if (before?.state in (DownloadPolicy.activeStates + "Complete")) return@withDownloadQueueMutation
            checkAccess?.invoke()
            // An explicit retry supersedes a failed/backed-off worker, including its finishing window.
            if (before != null) withContext(Dispatchers.IO) {
                WorkManager.getInstance(app).cancelUniqueWork("download-${chapter.id}").result.get()
            }
            ChapterFiles.locked(chapter.id) {
                val existing = app.dao.download(chapter.id)
                if (existing?.state in (DownloadPolicy.activeStates + "Complete")) return@locked
                app.database.withTransaction {
                    // Bulk title discovery can lose permission while waiting on this queue write.
                    checkAccess?.invoke()
                    val position = app.dao.lastQueuePosition().let { if (it == Long.MAX_VALUE) throw IllegalStateException("Download queue position limit reached.") else it + 1 }
                    app.dao.putDownload(existing?.copy(state = "Queued", error = "", queuePosition = position)
                        ?: Download(chapter.id, chapter.mangaId, chapter.label,
                            chapter.pages.takeIf { it in 1..MAX_CHAPTER_PAGES } ?: 0,
                            dataSaver = settings.saver, queuePosition = position))
                    checkAccess?.invoke()
                }
            }
        }
        kickDownloadQueue(app)
    }
}

// WorkManager input is limited to 10 KiB, including serialization overhead.
// Keep the original format for ordinary routes and already enqueued workers.
private const val INLINE_CHAPTER_LIMIT = 3000

internal fun chapterWorkInput(id: String, attemptBase: Int): Data =
    if (id.length <= INLINE_CHAPTER_LIMIT) workDataOf("chapter" to id, "attemptBase" to attemptBase)
    else workDataOf("chapterDigest" to storageDigest(id), "attemptBase" to attemptBase)

private suspend fun Data.resolveChapter(dao: LibraryDao): String? {
    getString("chapter")?.let { return it }
    val digest = getString("chapterDigest") ?: return null
    // Resolve against durable active rows, never against a title label or queue rank.
    return dao.dispatchOrder().singleOrNull {
        it.releaseId.length > INLINE_CHAPTER_LIMIT && storageDigest(it.releaseId) == digest
    }?.releaseId
}

/** A delayed continuation shares the original unique chain so pause/delete cancels both. */
internal fun downloadRequest(
    id: String,
    settings: Settings,
    attemptBase: Int = 0,
    delayMillis: Long = 0,
    workId: UUID? = null,
    deadlineMillis: Long? = null,
    providerDeferred: Boolean = false,
    constraintsOverride: Constraints? = null,
): OneTimeWorkRequest {
    val now = System.currentTimeMillis()
    val delay = delayMillis.coerceIn(0, Long.MAX_VALUE - now - TimeUnit.DAYS.toMillis(1))
    return OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
        .setInputData(chapterWorkInput(id, attemptBase))
        .addTag(DOWNLOAD_QUEUE_TAG)
        .addTag("$ATTEMPT_BASE_TAG$attemptBase")
        .apply {
            workId?.let { setId(it) }
            (deadlineMillis ?: (now + delay).takeIf { delay > 0 })?.let { addTag("$RETRY_DEADLINE_TAG$it") }
            if (providerDeferred) {
                addTag(PROVIDER_DEFERRED_TAG)
                addTag("$PROVIDER_SCOPE_TAG${downloadProvider(id)}")
            }
        }
        .setInitialDelay(delay, TimeUnit.MILLISECONDS)
        .setConstraints(
            constraintsOverride ?: Constraints.Builder()
                .setRequiredNetworkType(
                    if (settings.wifi) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .setRequiresStorageNotLow(true)
                .build()
        )
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        // Chapter transfers promote themselves to foreground; expedited jobs have a short shared quota.
        .build()
}

private class WifiConstraintChanged : Exception()
private class DownloadPreferencesUnavailable : Exception()

class ChapterDownloadWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    internal var elapsedMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    internal var continuation: suspend (KomoriApp, String, Long, Long) -> Unit = { app, id, failures, delay ->
        scheduleContinuation(app, id, failures, delay, providerDeferred = delay > 0)
    }
    private val priorAttempts get() = inputData.getInt("attemptBase", 0).coerceAtLeast(0).toLong() + runAttemptCount

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val dao = (applicationContext as KomoriApp).dao
        val record = inputData.resolveChapter(dao)?.let { dao.download(it) }
        return downloadForegroundInfo(applicationContext, record?.label ?: "Komori download")
    }
    override suspend fun doWork(): Result {
        val power = applicationContext.getSystemService(android.os.PowerManager::class.java)
        val wakeLock = power.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Komori:ChapterDownload")
        val app = applicationContext as KomoriApp
        var finished = false
        try {
            setForeground(getForegroundInfo())
            wakeLock.acquire(TimeUnit.MINUTES.toMillis(9))
            val id = inputData.resolveChapter(app.dao) ?: return Result.failure()
            val result = download(app.downloadRuntime?.source(id) ?: app.source, enforceQueue = true)
            app.downloadRuntime?.beforeFinish(id)
            finished = result == Result.success()
            return result
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
            if (!isStopped) withContext(kotlinx.coroutines.NonCancellable) {
                kickAfterChapter(app, id.takeIf { finished }, priorAttempts.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
        }
    }

    internal suspend fun download(source: Sources, enforceQueue: Boolean = false): Result =
        gate.withLock {
            withContext(if (enforceQueue) Dispatchers.IO + AtsumaruBulkDownload else Dispatchers.IO) {
                val app = applicationContext as KomoriApp
                val id = inputData.resolveChapter(app.dao) ?: return@withContext Result.failure()
                val attempt = priorAttempts
                if (enforceQueue) {
                    if (sourceKey(id) in atsumaruSources && app.dao.hasAtsumaruDownloadWaitingForVerification())
                        return@withContext Result.success()
                    val manager = WorkManager.getInstance(app)
                    val pending = manager.pendingChapter(id)
                    val worker = this@ChapterDownloadWorker.id
                    if (pending?.state == WorkInfo.State.BLOCKED) return@withContext Result.success()
                    if (app.settings.flow.first().preferencesUnavailable) {
                        val deadline = pending?.tagNumber(RETRY_DEADLINE_TAG) ?: 0L
                        scheduleContinuation(app, id, attempt, maxOf(deadline - System.currentTimeMillis(), PREFERENCES_RETRY_MILLIS),
                            providerDeferred = pending != null && PROVIDER_DEFERRED_TAG in pending.tags && deadline > System.currentTimeMillis())
                        return@withContext Result.success()
                    }
                    val providerDeadlines = manager.downloadProviderDeadlines()
                    if (eligibleDownload(app, worker, providerDeadlines)?.releaseId != id) {
                        val row = app.dao.download(id)
                        val remainingDelay = maxOf(pending?.tagNumber(RETRY_DEADLINE_TAG) ?: 0L,
                            providerDeadlines[downloadProvider(id)] ?: 0L) - System.currentTimeMillis()
                        if (pending?.id == worker &&
                            (attempt > 0 || pending.tagNumber(RETRY_DEADLINE_TAG) != null ||
                                row?.state in setOf("Retrying", "Waiting for storage"))) {
                            // A ready retry may lose a rank race against newly eligible work.
                            // Yield without throwing away its attempt budget or spinning.
                            scheduleContinuation(app, id, attempt, remainingDelay.coerceAtLeast(1_000L),
                                providerDeferred = PROVIDER_DEFERRED_TAG in pending.tags &&
                                    (pending.tagNumber(RETRY_DEADLINE_TAG) ?: 0L) > System.currentTimeMillis())
                        }
                        return@withContext Result.success()
                    }
                }
                ChapterFiles.locked(id) chapter@{
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    var record = app.dao.download(id) ?: return@chapter Result.failure()
                    if (record.state !in DownloadPolicy.activeStates)
                        return@chapter Result.failure()
                    fun space(directory: File) = app.downloadRuntime?.availableBytes(id, directory) ?: directory.usableSpace
                    fun elapsed() = app.downloadRuntime?.elapsedMillis(id) ?: elapsedMillis()
                    suspend fun persist(state: String = record.state, error: String = record.error) =
                        app.dao.updateDownloadTransfer(id, state, record.total, record.done, error)
                    suspend fun requireNetworkAllowed() {
                        if (!enforceQueue) return
                        val settings = app.settings.flow.first()
                        if (settings.preferencesUnavailable) throw DownloadPreferencesUnavailable()
                        if (settings.wifi && app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)
                            throw WifiConstraintChanged()
                    }
                    try {
                        val root = chapterStorageRoot(app, id)
                        ChapterCompression.recover(root, id)
                        val publication = PublishedChapter(root)
                        val previous = publication.current()
                        val checkpoint = publication.pendingCheckpoint(previous)
                        if (checkpoint != null) {
                            val owner = kotlinx.coroutines.currentCoroutineContext()
                            publication.verifyCheckpointPages(previous, checkpoint) { owner.ensureActive() }
                            publication.syncResumedWorkerReplacement(previous)
                            // Publication is already durable. Process death between the
                            // pointer switch and the Room write does not require the source.
                            record = record.copy(total = checkpoint, done = checkpoint)
                            persist("Complete", "")
                            publication.discardSuperseded(id, previous)
                            return@chapter Result.success()
                        }
                        if (space(app.filesDir) < 64L * 1024 * 1024) {
                            publication.pruneSupersededStages(id, previous, selectNewest = true)
                            if (space(app.filesDir) < 64L * 1024 * 1024)
                                throw StorageFailure("Free at least 64 MB to continue downloading.")
                        }
                        requireNetworkAllowed()
                        record = record.copy(state = "Downloading", error = "")
                        persist()
                        DownloadTransfers.report(id, DownloadTransfer(resolving = true))
                        try {
                            app.dao.manga(record.mangaId)?.takeUnless { validImage(OfflineTitleAssets.cover(app, it.id)) }?.let { stored ->
                                requireNetworkAllowed()
                                 val metadata = try { source.details(stored).also { app.dao.putManga(it) } } catch (e: IOException) {
                                     if (sourceKey(id) in atsumaruSources && AtsumaruBulkDownload.shouldDefer(e)) throw e
                                     stored
                                 }
                                requireNetworkAllowed()
                                OfflineTitleAssets.retain(app, metadata, source)
                            }
                         } catch (e: IOException) {
                             if (sourceKey(id) in atsumaruSources && AtsumaruBulkDownload.shouldDefer(e)) throw e
                             // A missing cover must not prevent saving readable pages.
                         }
                        requireNetworkAllowed()
                        val urls = source.pages(id, record.dataSaver)
                        if (urls.isEmpty())
                            throw ContentFailure("This release has no downloadable pages.")
                        if (urls.size > MAX_CHAPTER_PAGES)
                            throw ContentFailure("This release has too many pages to download safely.")
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        // The manifest tracks image identity, not expiring delivery-host URLs.
                        val identity = PageContentIdentity.manifest(sourceKey(id), urls)
                        publication.requireWritableManifest(identity, urls.size)
                        val oldManifest = File(previous, "manifest").takeIf { it.exists() }?.let { storageOperation { it.readText() } }
                        val compatible = oldManifest == identity ||
                            oldManifest != null && PageContentIdentity.legacyCompatible(sourceKey(id), oldManifest, urls)
                        // Do not replace any published generation in place if it could contain saved pages.
                        val replacing = !compatible && previous.exists() &&
                            (previous.listFiles()?.any { it.extension == "img" || it.extension == "repair" }
                                ?: throw StorageFailure("Could not inspect saved chapter pages."))
                        val directory = if (replacing) publication.replacement(identity) else previous
                        if (replacing) publication.requireUsableReplacement(directory, urls.size)
                        publication.pruneSupersededStages(id, previous, keep = directory)
                        if (!directory.isDirectory && !directory.mkdirs()) throw StorageFailure("Could not prepare chapter storage.")
                        publication.removeTransferTemporaries(directory)
                        val manifest = File(directory, "manifest")
                        if (!manifest.exists() || storageOperation { manifest.readText() } != identity) {
                            writeChapterControlFile(manifest, identity)
                        }
                        val reusable = urls.indices.filterTo(mutableSetOf()) { reusablePage(directory, it, requireDigest = replacing) }
                        var completed = reusable.size
                        if (!replacing) {
                            record = record.copy(total = urls.size, done = completed)
                            persist()
                        }
                        val started = elapsed()
                        urls.forEachIndexed { index, url ->
                            if (isStopped) throw CancellationException()
                            if (elapsed() - started > 8 * 60 * 1000) {
                                continuation(app, id, attempt, 0)
                                persist("Queued")
                                return@chapter Result.success()
                            }
                            val file = File(directory, "$index.img")
                            if (index !in reusable) {
                                if (space(directory) < 64L * 1024 * 1024)
                                    throw StorageFailure(
                                        "Free at least 64 MB to continue downloading."
                                    )
                                val temporary = storageOperation {
                                    File.createTempFile("page-$index-", ".part", directory)
                                }
                                try {
                                    DownloadTransfers.report(
                                        id,
                                        DownloadTransfer(
                                            page = index + 1,
                                            completedPages = completed,
                                        ),
                                    )
                                    var lastProgress = 0L
                                    val transferContext = kotlinx.coroutines.currentCoroutineContext()
                                    requireNetworkAllowed()
                                    source.transferPage(id, url, temporary) { bytes, total ->
                                        if (isStopped || !transferContext.isActive) return@transferPage
                                        val now = System.nanoTime()
                                        if (now - lastProgress >= 250_000_000L || bytes == total) {
                                            lastProgress = now
                                            DownloadTransfers.report(
                                                id,
                                                DownloadTransfer(
                                                    index + 1,
                                                    bytes,
                                                    total,
                                                    completedPages = completed,
                                                ),
                                            )
                                        }
                                    }
                                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                    if (!temporary.renameTo(file))
                                        throw StorageFailure("Could not save page ${index + 1}")
                                    storageOperation { writePageDigest(file) }
                                    val marker = File(directory, "$index.img.repair")
                                    if (marker.exists() && !marker.delete()) throw StorageFailure("Could not clear the saved page repair marker.")
                                    completed++
                                    if (!replacing) {
                                        record = record.copy(done = completed)
                                        persist()
                                    }
                                } finally {
                                    temporary.delete()
                                }
                            }
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            if (enforceQueue) setForeground(downloadForegroundInfo(app, record.label, completed, urls.size))
                        }
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (replacing) {
                            ChapterCompression.syncGeneration(directory)
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            ChapterFiles.publishReplacement(id) { publication.publish(directory, urls.size) }
                            ChapterCompression.syncDirectory(root)
                        }
                        record = record.copy(total = urls.size, done = completed)
                        persist("Complete")
                        publication.discardSuperseded(id, directory)
                        Result.success()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: DownloadPreferencesUnavailable) {
                        scheduleContinuation(app, id, attempt, PREFERENCES_RETRY_MILLIS)
                        Result.success()
                    } catch (_: WifiConstraintChanged) {
                        continuation(app, id, attempt, 0)
                        Result.success()
                    } catch (e: Exception) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val needsAction = requiresSourceAction(e)
                        val storageWait = failureKind(e) == FailureKind.STORAGE
                        val retry = (automaticRetryAllowed(e) && attempt < 3) || storageWait
                        val delayMillis = if (retry) (retryAtMillis(e) - System.currentTimeMillis()).coerceAtLeast(0) else 0
                        // The durable successor must exist before exposing a waiting row.
                        if (delayMillis > 0) continuation(app, id, attempt + 1, delayMillis)
                        persist(
                                state =
                                    if (needsAction) "Verification required"
                                    else if (storageWait) "Waiting for storage"
                                    else if (retry) "Retrying" else "Failed",
                                error = connectionMessage(e),
                        )
                        if (!retry) Result.failure()
                        else if (delayMillis > 0) Result.success()
                        else Result.retry()
                    } finally {
                        DownloadTransfers.clear(id)
                    }
                }
            }
        }

    private suspend fun scheduleContinuation(app: KomoriApp, id: String, failures: Long, delayMillis: Long, providerDeferred: Boolean = false) {
        val manager = WorkManager.getInstance(app)
        val settings = app.settings.flow.first()
        // Recovery settings aren't a user's network policy. Retain the request's
        // constraints and carried attempts while waiting for a readable settings file.
        val constraints = if (settings.preferencesUnavailable) manager.pendingChapter(id)?.constraints ?: return else null
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        manager.enqueueUniqueWork(
            "download-$id", ExistingWorkPolicy.APPEND_OR_REPLACE,
            downloadRequest(id, settings, failures.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), delayMillis,
                providerDeferred = providerDeferred, constraintsOverride = constraints),
        ).result.get()
    }

    companion object {
        private val gate = Mutex()
        private const val PREFERENCES_RETRY_MILLIS = 60_000L
    }
}

internal fun reusablePage(directory: File, index: Int, requireDigest: Boolean): Boolean {
    val file = File(directory, "$index.img")
    val signature = File(directory, "${file.name}.sha256")
    if (File(directory, "$index.img.repair").exists() || !validImage(file)) return false
    if (!signature.exists()) return !requireDigest
    return storageOperation { signature.length() == 64L && signature.readText() == imageDigest(file) }
}
