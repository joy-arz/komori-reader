package app.komori.domain

enum class DownloadChoice(
    val label: String,
    val limit: Int = Int.MAX_VALUE,
    val unreadOnly: Boolean = true,
) {
    NEXT_1("Next unread chapter", 1),
    NEXT_5("Next 5 unread", 5),
    NEXT_10("Next 10 unread", 10),
    NEXT_25("Next 25 unread", 25),
    UNREAD("All unread chapters"),
    ALL("All readable chapters", unreadOnly = false),
    RANGE("Chapter range", unreadOnly = false),
}

enum class DownloadDeleteIntent { ExplicitSelection, StoppedOnly, Unfinished }

object DownloadPolicy {
    val activeStates = setOf("Queued", "Downloading", "Retrying", "Waiting for storage")
    private val existingStates = activeStates + "Complete"
    val stoppedStates = setOf("Paused", "Failed", "Verification required", "Needs repair", "Cancelled")

    fun canDelete(state: String, intent: DownloadDeleteIntent): Boolean = when (intent) {
        DownloadDeleteIntent.ExplicitSelection -> true
        DownloadDeleteIntent.StoppedOnly -> state in stoppedStates
        DownloadDeleteIntent.Unfinished -> state != "Complete"
    }

    fun range(releases: List<Release>, existing: Map<String, String>, first: Int, last: Int): List<Release> {
        val ordered = ChapterPolicy.readingOrder(releases).filter { it.readable }.distinctBy { it.id }
        if (first < 1 || last < first || last > ordered.size) return emptyList()
        return ordered.subList(first - 1, last).filter { existing[it.id] !in existingStates }
    }

    fun select(
        releases: List<Release>,
        readKeys: Set<String>,
        existing: Map<String, String>,
        choice: DownloadChoice,
    ): List<Release> =
        ChapterPolicy.readingOrder(releases)
            .distinctBy { it.id }
            .filter {
                it.readable &&
                    existing[it.id] !in existingStates &&
                    (!choice.unreadOnly || it.key !in readKeys)
            }
            .take(choice.limit)
}
