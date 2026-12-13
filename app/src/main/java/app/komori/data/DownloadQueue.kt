package app.komori.data

import android.content.Context
import androidx.work.*
import app.komori.KomoriApp
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val queueScheduling = Mutex()

internal suspend fun <T> withDownloadQueueMutation(block: suspend () -> T): T = queueScheduling.withLock { block() }

internal const val ATTEMPT_BASE_TAG = "komori-download-attempt:"
internal const val RETRY_DEADLINE_TAG = "komori-download-deadline:"
internal const val PROVIDER_DEFERRED_TAG = "komori-download-provider-wait"
internal const val PROVIDER_SCOPE_TAG = "komori-download-provider:"

internal fun downloadProvider(id: String): String = sourceKey(id).let { sourceOrigins[it] ?: it }

internal fun WorkInfo.tagNumber(prefix: String) = tags.firstNotNullOfOrNull {
    it.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.toLongOrNull()
}

internal suspend fun WorkManager.pendingChapter(id: String): WorkInfo? = withContext(Dispatchers.IO) {
    val work = getWorkInfosForUniqueWork("download-$id").get().filterNot { it.state.isFinished }
    // A running predecessor may be in its finishing window, with the durable
    // Retry-After continuation already appended but not yet unblocked.
    work.firstOrNull { it.state == WorkInfo.State.BLOCKED } ?: work.firstOrNull()
}

/** Prevent other jobs for a known deferred provider from bypassing Retry-After after process restart. */
internal suspend fun WorkManager.downloadProviderDeadlines(): Map<String, Long> = withContext(Dispatchers.IO) {
    val now = System.currentTimeMillis()
    val deadlines = mutableMapOf<String, Long>()
    for (work in getWorkInfosByTag(PROVIDER_DEFERRED_TAG).get()) {
        if (work.state.isFinished) continue
        val deadline = work.tagNumber(RETRY_DEADLINE_TAG)?.takeIf { it > now } ?: continue
        val provider = work.tags.firstOrNull { it.startsWith(PROVIDER_SCOPE_TAG) }?.removePrefix(PROVIDER_SCOPE_TAG) ?: continue
        deadlines[provider] = maxOf(deadlines[provider] ?: 0L, deadline)
    }
    deadlines
}

private fun WorkInfo?.isDeferred(row: Download, now: Long, worker: UUID?): Boolean = when {
    this == null -> false
    (tagNumber(RETRY_DEADLINE_TAG) ?: 0L) > now -> true
    state == WorkInfo.State.ENQUEUED && nextScheduleTimeMillis > now -> true
    state == WorkInfo.State.RUNNING && id != worker &&
        row.state in setOf("Retrying", "Waiting for storage") -> true
    else -> false
}

/** The original chapter requests, including their persisted delays, are the queue's wake-ups. */
internal suspend fun eligibleDownload(app: KomoriApp, worker: UUID, providerDeadlines: Map<String, Long>): Download? {
    val manager = WorkManager.getInstance(app)
    val atsumaruNeedsVerification = app.dao.hasAtsumaruDownloadWaitingForVerification()
    return app.dao.dispatchOrder().firstOrNull { row ->
        val now = System.currentTimeMillis()
        !(atsumaruNeedsVerification && sourceKey(row.releaseId) in atsumaruSources) &&
            (providerDeadlines[downloadProvider(row.releaseId)] ?: 0L) <= now &&
            !manager.pendingChapter(row.releaseId).isDeferred(row, now, worker)
    }
}

/** Used under queueScheduling; never changes rank or the saved transfer checkpoint. */
private suspend fun WorkManager.reconcileConstraint(row: Download, work: WorkInfo, settings: Settings): Boolean {
    val network = if (settings.wifi) NetworkType.UNMETERED else NetworkType.CONNECTED
    if (work.constraints.requiredNetworkType == network) return false
    val taggedBase = work.tagNumber(ATTEMPT_BASE_TAG)
    // Existing app versions didn't expose their carried retry budget through WorkInfo.
    // Leave those continuations alone; the live worker gate enforces a tighter policy.
    if (taggedBase == null && (work.runAttemptCount > (if (work.state == WorkInfo.State.RUNNING) 1 else 0) || work.state == WorkInfo.State.BLOCKED ||
            row.state in setOf("Retrying", "Waiting for storage"))) return false
    val taggedDeadline = work.tagNumber(RETRY_DEADLINE_TAG)
    val providerDeferred = PROVIDER_DEFERRED_TAG in work.tags
    // In-place updates preserve the WorkRequest ID, dependency, initial enqueue
    // time, and WorkManager's own transient backoff/attempt count.
    if (!settings.wifi || work.state != WorkInfo.State.RUNNING) {
        val updated = withContext(Dispatchers.IO) {
            updateWork(downloadRequest(row.releaseId, settings, (taggedBase ?: 0L).toInt(), work.initialDelayMillis,
                workId = work.id, deadlineMillis = taggedDeadline, providerDeferred = providerDeferred)).get()
        }
        if (updated != WorkManager.UpdateResult.APPLIED_FOR_NEXT_RUN || !settings.wifi) return true
        // The request started while updating its constraints. Stop the old
        // run on tightening; its replacement carries the same retry budget.
    }
    val now = System.currentTimeMillis()
    val deadline = maxOf(taggedDeadline ?: 0L,
        work.nextScheduleTimeMillis.takeUnless { it == Long.MAX_VALUE } ?: 0L)
    val attempts = ((taggedBase ?: 0L) + work.runAttemptCount -
        if (work.state == WorkInfo.State.RUNNING) 1L else 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    withContext(Dispatchers.IO) {
        enqueueUniqueWork("download-${row.releaseId}", ExistingWorkPolicy.REPLACE,
            downloadRequest(row.releaseId, settings, attempts, (deadline - now).coerceAtLeast(0L),
                deadlineMillis = deadline.takeIf { it > 0L }, providerDeferred = providerDeferred)).result.get()
    }
    return true
}

suspend fun kickDownloadQueue(context: Context, recoverInterrupted: Boolean = false) = queueScheduling.withLock {
    scheduleDownloadQueue(context.applicationContext as KomoriApp, recoverInterrupted)
}

internal suspend fun kickAfterChapter(app: KomoriApp, finished: UUID?, attempt: Int) = queueScheduling.withLock {
    scheduleDownloadQueue(app, finished = finished, attempt = attempt)
}

internal suspend fun resumeVerifiedAtsumaruDownloads(app: KomoriApp) = queueScheduling.withLock {
    app.dao.requeueVerifiedAtsumaruDownloads()
    scheduleDownloadQueue(app)
}

internal suspend fun scheduleDownloadQueue(
    app: KomoriApp,
    recoverInterrupted: Boolean = false,
    reconcileAll: Boolean = false,
    finished: UUID? = null,
    attempt: Int = 0,
) {
    val settings = app.settings.flow.first()
    if (settings.preferencesUnavailable) return
    val manager = WorkManager.getInstance(app)
    val rows = app.dao.dispatchOrder()
    if (rows.isEmpty()) {
        manager.cancelUniqueWork("download-queue-recovery")
        return
    }
    val providerDeadlines = manager.downloadProviderDeadlines()
    val atsumaruNeedsVerification = app.dao.hasAtsumaruDownloadWaitingForVerification()
    var dispatched = false
    for (row in rows) {
        val work = manager.pendingChapter(row.releaseId)
        val replaced = work != null && manager.reconcileConstraint(row, work, settings)
        val now = System.currentTimeMillis()
        if (dispatched || work.isDeferred(row, now, null) || (providerDeadlines[downloadProvider(row.releaseId)] ?: 0L) > now ||
            atsumaruNeedsVerification && sourceKey(row.releaseId) in atsumaruSources) continue
        // Foreground recovery may restart interrupted ordinary work, but not a
        // backoff or a continuation carrying the previous request's attempts.
        val interrupted = recoverInterrupted && row.state in setOf("Queued", "Downloading") &&
            work?.state == WorkInfo.State.ENQUEUED && work.runAttemptCount == 0 &&
            (work.tagNumber(ATTEMPT_BASE_TAG) ?: 0L) == 0L &&
            work.tagNumber(RETRY_DEADLINE_TAG) == null
        if (!replaced && (work == null || interrupted || work.id == finished)) withContext(Dispatchers.IO) {
            manager.enqueueUniqueWork("download-${row.releaseId}",
                when {
                    interrupted -> ExistingWorkPolicy.REPLACE
                    work != null && work.id == finished -> ExistingWorkPolicy.APPEND_OR_REPLACE
                    else -> ExistingWorkPolicy.KEEP
                },
                downloadRequest(row.releaseId, settings, if (work != null && work.id == finished) attempt else 0)).result.get()
        }
        dispatched = true
        if (!reconcileAll) break
    }
    // This worker only dispatches; transfer constraints belong to chapter requests.
    val recovery = PeriodicWorkRequestBuilder<DownloadQueueRecoveryWorker>(15, TimeUnit.MINUTES)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true).build()).build()
    manager.enqueueUniquePeriodicWork("download-queue-recovery", ExistingPeriodicWorkPolicy.UPDATE, recovery)
}

class DownloadQueueRecoveryWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as KomoriApp
        if (app.settings.flow.first().preferencesUnavailable) return Result.retry()
        withDownloadQueueMutation { scheduleDownloadQueue(app, reconcileAll = true) }
        return Result.success()
    }
}
