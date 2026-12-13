package app.komori.data

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shared between title preparation and both Atsumaru download queues; interactive reading is not paced. */
internal object AtsumaruBulkDownload : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<AtsumaruBulkDownload>

    private val pacer = DownloadRequestPacer()

    suspend fun pace(key: String) {
        if (key in atsumaruSources && currentCoroutineContext()[Key] != null) pacer.awaitTurn()
    }

    fun shouldDefer(error: Exception) =
        failureKind(error) in setOf(FailureKind.VERIFICATION, FailureKind.RATE_LIMIT)
}

internal class DownloadRequestPacer(
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private val lock = Mutex()
    private var nextRequestMillis: Long? = null

    suspend fun awaitTurn() = lock.withLock {
        nextRequestMillis?.minus(clockMillis())?.takeIf { it > 0 }?.let { wait(it) }
        nextRequestMillis = clockMillis() + 1_000
    }
}
