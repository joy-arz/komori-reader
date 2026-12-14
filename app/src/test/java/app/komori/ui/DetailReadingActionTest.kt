package app.komori.ui

import app.komori.domain.Release
import org.junit.Assert.*
import org.junit.Test

class DetailReadingActionTest {
    private fun chapter(number: Int) = Release("chapter$number", "title", "$number", null, "", "en", emptyList(), "", 12)

    @Test fun labelsFollowResolvedChapterAndNotHistoryPresence() {
        val first = chapter(1)
        val second = chapter(2)
        val chapters = listOf(first, second)
        assertEquals(DetailReadingAction("Start reading"), detailReadingAction(chapters, null, emptySet()))
        assertEquals(DetailReadingAction("Continue", first.label), detailReadingAction(chapters, first.id, emptySet()))
        assertEquals(DetailReadingAction("Read next unread"), detailReadingAction(chapters, first.id, setOf(first.key)))
        assertEquals(DetailReadingAction("Read again", fromBeginning = true), detailReadingAction(chapters, second.id, setOf(first.key, second.key)))
        assertNull(detailReadingAction(emptyList(), first.id, emptySet()))
    }

    @Test fun emptyScopesHaveDistinctMessagesEvenWithoutAnIndex() {
        assertTrue(detailChapterEmptyMessage("Downloaded", false, true, true).startsWith("No completed downloads"))
        assertTrue(detailChapterEmptyMessage("Unread", false, false, false).startsWith("No unread chapters"))
        assertTrue(detailChapterEmptyMessage("All", false, true, true).contains("this language"))
        assertEquals("Loading chapters…", detailChapterEmptyMessage("Downloaded", true, true, true))
    }
}
