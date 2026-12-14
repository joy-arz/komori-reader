package app.komori.ui

import app.komori.data.Download
import app.komori.domain.Release
import app.komori.domain.retainDownloadedChapters

internal val Download.completeReaderCopy: Boolean
    get() = state == "Complete" && total > 0 && done == total

/** Keep unmodified source rows separately so a deleted copy cannot leave a stale local overlay. */
internal data class ReaderCatalog(
    val titleId: String,
    val active: List<Release>,
    val retained: List<Release>,
    val offline: Boolean,
) {
    fun project(downloads: List<Download>): List<Release> = retainDownloadedChapters(
        if (offline) emptyList() else active,
        retained,
        downloads.asSequence().filter {
            it.mangaId == titleId && if (offline) it.done > 0 && it.total > 0 else it.completeReaderCopy
        }.associate { it.releaseId to it.total },
    )
}
