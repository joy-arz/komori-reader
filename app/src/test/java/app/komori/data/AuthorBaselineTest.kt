package app.komori.data

import org.junit.Assert.*
import org.junit.Test

class AuthorBaselineTest {
    private fun title(id: String) = Manga(id, id, "", "")

    @Test fun changedOrderingSeedsASilentNewBaseline() {
        val old = AuthorBaseline.decode("""["known"]""")
        assertEquals(0, old.revision)
        val first = advanceAuthorBaseline(old, 1, BrowsePage(listOf(title("old-other-order")), false))
        assertTrue(first.added.isEmpty())
        assertEquals(listOf("old-other-order", "known"), first.baseline.known.toList())
        val recovered = AuthorBaseline.decode(first.baseline.encode())
        assertEquals(first.baseline, recovered)
        val next = advanceAuthorBaseline(recovered, 1, BrowsePage(listOf(title("new"), title("known")), false))
        assertEquals(listOf("new"), next.added.map { it.id })
    }

    @Test fun laterUnresolvedCandidatesStillAnnounceOnceVerified() {
        val old = AuthorBaseline(0, setOf("known"))
        val stub = title("fresh")
        val partial = advanceAuthorBaseline(old, 0, BrowsePage(emptyList(), false, incompleteMetadata = listOf(stub)))
        assertTrue(partial.partial)
        assertEquals(old, partial.baseline)
        val next = advanceAuthorBaseline(partial.baseline, 0, BrowsePage(listOf(stub), false))
        assertEquals(listOf(stub), next.added)
    }
}
