package app.komori.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AtsumaruDownloadPacingTest {
    @Test fun requestsAreSpacedAndIdleTimeDoesNotAccumulateBurstCredit() = runBlocking {
        var now = 0L
        val pacer = DownloadRequestPacer({ now }) { now += it }
        pacer.awaitTurn()
        assertEquals(0L, now)
        now += 200
        pacer.awaitTurn()
        assertEquals(1_000L, now)
        now = 10_000
        pacer.awaitTurn()
        assertEquals(10_000L, now)
        pacer.awaitTurn()
        assertEquals(11_000L, now)
    }
}
