package app.komori.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SourceCookieEpochsTest {
    @Test fun lateNativeCookieWritesCannotRestoreResetOriginButOtherOriginsSurvive() = runBlocking {
        val epochs = SourceCookieEpochs()
        val hosts = sourceSessionHosts("atsuadult")
        val shared = Request.Builder().url(sourceOrigins.getValue("atsu")).build().url.toString()
        val unrelated = Request.Builder().url(sourceOrigins.getValue("hive")).build().url.toString()
        val started = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val old = async(Dispatchers.IO) {
            epochs.forCall {
                started.complete(Unit)
                check(resume.await(5, TimeUnit.SECONDS))
                epochs.current(shared) { "old token" } to epochs.current(unrelated) { "other token" }
            }
        }
        try {
            withTimeout(5_000) { started.await() }
            epochs.beginReset(hosts)
            assertNull(epochs.forCall { epochs.current(shared) { "during reset" } })
            epochs.finishReset(hosts)
            resume.countDown()
            assertEquals(null to "other token", old.await())
            assertEquals("fresh token", epochs.forCall { epochs.current(shared) { "fresh token" } })
        } finally { resume.countDown() }
    }
}
