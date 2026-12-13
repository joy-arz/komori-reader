package app.komori.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal class DiscoveryDenied : ContentFailure("Enable this source in Settings to discover new titles.")

/** Applies only to new discovery, not access to already saved chapters or follows. */
internal class DiscoveryAccess(private val settings: Flow<Settings>) {
    val sources = settings.map(SourceConsentPolicy::discoverySources).distinctUntilChanged()

    suspend fun allows(key: String): Boolean = SourceConsentPolicy.canDiscover(key, settings.first())

    suspend fun check(key: String) {
        currentCoroutineContext().ensureActive()
        if (!allows(key)) throw DiscoveryDenied()
    }

    suspend fun <T> request(key: String, block: suspend () -> T): T = coroutineScope {
        val work = async(start = CoroutineStart.LAZY) { check(key); block() }
        val revoked = CompletableDeferred<Unit>()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) {
            sources.first { key !in it }
            revoked.complete(Unit)
            work.cancel()
        }
        try {
            val result = work.await()
            check(key)
            if (revoked.isCompleted) throw DiscoveryDenied()
            result
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (revoked.isCompleted) throw DiscoveryDenied()
            throw e
        } finally {
            watch.cancel()
        }
    }
}
