package app.komori.ui

import app.komori.data.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleDownloadProgressTest {
    private fun chapter(id: String, total: Int, done: Int, state: String) =
        Download(id, "manga", id, total, done, state)

    @Test fun weightsPartialChaptersByPageCount() {
        val progress = titleDownloadProgress(listOf(
            chapter("complete", 8, 8, "Complete"),
            chapter("paused", 12, 2, "Paused"),
        ))
        assertEquals(1, progress.complete)
        assertEquals(2, progress.chapters)
        assertEquals(10L, progress.savedPages)
        assertEquals(20L, progress.totalPages)
        assertEquals(.5f, progress.fraction, 0f)
    }

    @Test fun usesChapterProgressWhenAnyPageCountIsUnknown() {
        val progress = titleDownloadProgress(listOf(
            chapter("complete", 8, 8, "Complete"),
            chapter("queued", 0, 0, "Queued"),
            chapter("paused", 10, 9, "Paused"),
        ))
        assertNull(progress.totalPages)
        assertEquals(1f / 3f, progress.fraction, 0f)
        assertEquals(0f, titleDownloadProgress(emptyList()).fraction, 0f)
        assertEquals(1f, titleDownloadProgress(listOf(chapter("complete", 0, 0, "Complete"))).fraction, 0f)
    }
}
