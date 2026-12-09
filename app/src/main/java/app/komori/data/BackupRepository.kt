package app.komori.data

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class BackupPreview(
    val backup: MetadataBackup,
    val matchingTitles: Int,
    val matchingShelf: Int,
    val matchingProgress: Int,
    val matchingCreators: Int,
    val matchingPreferences: Int,
    val reviewToken: Long = System.nanoTime(),
) {
    val saved
        get() = backup.shelf.count { it.saved }

    val liked
        get() = backup.shelf.count { it.liked }

    val unavailableSources
        get() =
            (backup.manga.map { sourceKey(it.id) } + backup.creators.map { sourceKey(it.id) })
                .filter { it !in sourceNames && it != "local" }
                .distinct()
                .size
}

/**
 * Both export snapshots and metadata merges observe one Room transaction. Files/jobs are untouched.
 */
class BackupRepository(private val database: LibraryDatabase) {
    private val dao = database.dao()

    suspend fun export(appVersion: String): ByteArray =
        withContext(Dispatchers.IO) {
            val snapshot =
                database.withTransaction {
                    if (!dao.backupCountsWithinLimits() || !dao.backupOrganizationWithinLimits())
                        throw InvalidBackup(
                            "Library metadata exceeds the supported backup entry limits."
                        )
                    if (dao.backupSizeEstimate() > MAX_BACKUP_BYTES)
                        throw InvalidBackup("Library metadata exceeds the 16 MiB backup limit.")
                    MetadataBackup(
                        System.currentTimeMillis(),
                        appVersion,
                        dao.backupManga().map { if (sourceKey(it.id) == "local") it.copy(cover = "") else it },
                        dao.backupShelf(),
                        dao.backupChapters(),
                        dao.backupProgress(),
                        dao.backupCreators(),
                        dao.backupPreferences(),
                        dao.backupCategories(), dao.backupMemberships(), dao.backupLinks(),
                    )
                }
            BackupCodec.encode(snapshot)
        }

    suspend fun preview(backup: MetadataBackup): BackupPreview =
        database.withTransaction {
            checkOwners(backup)
            val titles = matching(backup.manga, Manga::id, dao::matchingMangaIds)
            val shelves = matching(backup.shelf, Shelf::mangaId, dao::matchingShelfIds)
            val progress = matching(backup.progress, Progress::releaseId, dao::matchingProgressIds)
            val creators = matching(backup.creators, Creator::id, dao::matchingCreatorIds)
            val preferences = matching(backup.preferences, TitlePreferences::mangaId, dao::matchingPreferenceIds)
            BackupPreview(
                backup,
                backup.manga.count { it.id in titles },
                backup.shelf.count { it.mangaId in shelves },
                backup.progress.count { it.releaseId in progress },
                backup.creators.count { it.id in creators },
                backup.preferences.count { it.mangaId in preferences },
            )
        }

    suspend fun restore(backup: MetadataBackup, useBackupValues: Boolean) =
        withContext(Dispatchers.IO) {
            // Do not rely on a prior preview or a URI that could have changed since it was opened.
            val checked = BackupCodec.normalize(backup)
            database.withTransaction {
                val chapters = checkOwners(checked)
                val titles = if (useBackupValues) emptySet() else matching(checked.manga, Manga::id, dao::matchingMangaIds)
                val shelves = if (useBackupValues) emptySet() else matching(checked.shelf, Shelf::mangaId, dao::matchingShelfIds)
                val positions = if (useBackupValues) emptySet() else matching(checked.progress, Progress::releaseId, dao::matchingProgressIds)
                val creators = if (useBackupValues) emptySet() else matching(checked.creators, Creator::id, dao::matchingCreatorIds)
                val preferences = if (useBackupValues) emptySet() else matching(checked.preferences, TitlePreferences::mangaId, dao::matchingPreferenceIds)
                checked.manga
                    .filter { useBackupValues || it.id !in titles }
                    .forEach { dao.putManga(it) }
                checked.shelf
                    .filter { useBackupValues || it.mangaId !in shelves }
                    .forEach { dao.putShelf(it) }
                dao.putChapters(checked.chapters.filter { useBackupValues || it.id !in chapters })
                checked.progress
                    .filter { useBackupValues || it.releaseId !in positions }
                    .forEach { dao.putProgress(it) }
                checked.creators
                    .filter { useBackupValues || it.id !in creators }
                    .forEach { dao.putCreator(it) }
                val categoryIds = if (useBackupValues) emptySet() else matching(checked.categories, LibraryCategory::id, dao::matchingCategoryIds)
                checked.categories.filter { useBackupValues || it.id !in categoryIds }.forEach { dao.putCategory(it) }
                checked.memberships.forEach { dao.putMembership(it) }
                val links = if (useBackupValues) emptySet() else checked.links.map { it.fromId }.distinct()
                    .chunked(400).flatMap { ids -> dao.matchingLinks(ids) }.map { it.fromId to it.toId }.toSet()
                checked.links.filter { useBackupValues || (it.fromId to it.toId) !in links }.forEach { dao.putLink(it) }
                checked.preferences
                    .filter { useBackupValues || it.mangaId !in preferences }
                    .forEach { dao.putTitlePreferences(it) }
            }
        }

    private suspend fun <T> matching(rows: List<T>, id: (T) -> String, query: suspend (List<String>) -> List<String>): Set<String> =
        rows.map(id).distinct().chunked(400).flatMap { query(it) }.toSet()

    private suspend fun checkOwners(backup: MetadataBackup): Set<String> {
        val expected = (backup.chapters.map { it.id to it.mangaId } +
            backup.progress.map { it.releaseId to it.mangaId } +
            backup.shelf.mapNotNull { row -> row.lastRelease?.let { it to row.mangaId } }).groupBy({ it.first }, { it.second })
        val chapters = mutableSetOf<String>()
        // Each ID is bound four times by the UNION query. Stay below SQLite's older 999 limit.
        for (ids in expected.keys.chunked(200)) {
            for (owner in dao.backupReleaseOwners(ids)) {
                if (expected.getValue(owner.id).any { it != owner.mangaId }) throw InvalidBackup(
                    "A chapter identifier already belongs to another title on this device. Nothing was restored."
                )
                if (owner.isChapter) chapters += owner.id
            }
        }
        return chapters
    }
}
