package app.komori

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.komori.data.Download
import app.komori.data.LibraryDatabase
import app.komori.data.applyDownloadInspection
import app.komori.data.sourceId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtsumaruDownloadVerificationTest {
    @Test fun verifiedProviderRequeuesOnlyItsBlockedRowsAndKeepsProgressAndRank() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java).build()
        try {
            val dao = db.dao()
            fun download(source: String, rank: Long, state: String): Download {
                val manga = sourceId(source, "/manga/book$rank")
                return Download(sourceId(source, "/read/book$rank/chapter"), manga, "Chapter", 10,
                    done = 5, state = state, error = "Previous message", queuePosition = rank)
            }
            val regular = download("atsu", 1, "Verification required")
            val adult = download("atsuadult", 2, "Verification required")
            val other = download("weeb", 3, "Verification required")
            val paused = download("atsuadult", 4, "Paused")
            dao.putDownload(other)
            assertFalse(dao.hasAtsumaruDownloadWaitingForVerification())

            listOf(regular, adult, paused).forEach { dao.putDownload(it) }
            assertTrue(dao.hasAtsumaruDownloadWaitingForVerification())
            dao.applyDownloadInspection(regular, valid = 4)
            val inspectingAdult = requireNotNull(dao.download(adult.releaseId))
            assertEquals(regular.copy(done = 4), dao.download(regular.releaseId))
            assertTrue(dao.hasAtsumaruDownloadWaitingForVerification())
            assertTrue(dao.orderedQueue().isEmpty())

            dao.requeueVerifiedAtsumaruDownloads()
            // The verifier can commit while an older file inspection is still running.
            dao.applyDownloadInspection(inspectingAdult, valid = 3)

            assertFalse(dao.hasAtsumaruDownloadWaitingForVerification())
            assertEquals(listOf(regular.copy(done = 4), adult).map { it.copy(state = "Queued", error = "") }, dao.orderedQueue())
            assertEquals(other, dao.download(other.releaseId))
            assertEquals(paused, dao.download(paused.releaseId))
        } finally {
            db.close()
        }
    }
}
