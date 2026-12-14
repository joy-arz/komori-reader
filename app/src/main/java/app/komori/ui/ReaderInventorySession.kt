package app.komori.ui

/** Resolved windows keep their inventory and image quality for the life of this reader session. */
internal class ReaderInventorySession(
    val saver: Boolean,
    val restart: Boolean,
    val requestedPage: Int?,
) {
    data class Chapter(val count: Int, val authoritative: Boolean, val urls: List<String>? = null)

    // The Webtoon window has at most four chapters. Keep a small amount of nearby history too.
    private val chapters = LinkedHashMap<String, Chapter>(8, .75f, true)

    @Synchronized operator fun get(id: String): Chapter? = chapters[id]

    @Synchronized fun put(id: String, chapter: Chapter) {
        chapters[id] = chapter
        if (chapters.size > 8) chapters.remove(chapters.keys.first())
    }
}
