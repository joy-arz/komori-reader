package app.komori.data

import androidx.room.*
import app.komori.domain.Release
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "manga")
data class Manga(
    @PrimaryKey val id: String,
    val title: String,
    val description: String,
    val cover: String,
    val creatorsJson: String = "[]",
    val status: String = "",
    @ColumnInfo(defaultValue = "'[]'") val tagsJson: String = "[]",
)

@Entity(tableName = "shelf")
data class Shelf(
    @PrimaryKey val mangaId: String,
    val saved: Boolean = false,
    val liked: Boolean = false,
    val status: String = "Reading",
    val lastRelease: String? = null,
    val touched: Long = 0,
)

@Entity(tableName = "chapters", indices = [Index("mangaId")])
data class Chapter(@PrimaryKey val id: String, val mangaId: String, val json: String) {
    fun release(): Release = releaseFromJson(JSONObject(json))
}

@Entity(tableName = "chapter_feeds", primaryKeys = ["mangaId", "language"])
data class ChapterFeed(
    val mangaId: String,
    val language: String,
    val releaseIds: String,
    val fetchedAt: Long,
)

@Entity(tableName = "progress", indices = [Index("mangaId"), Index("chapterKey")])
data class Progress(
    @PrimaryKey val releaseId: String,
    val mangaId: String,
    val chapterKey: String,
    val page: Int = 0,
    val completed: Boolean = false,
    @ColumnInfo(defaultValue = "0") val scroll: Float = 0f,
)

@Entity(
    tableName = "saved_images",
    indices = [Index("savedAt"), Index("mangaId"), Index("releaseId")],
)
data class SavedImage(
    @PrimaryKey val id: String,
    val uri: String,
    val mangaId: String,
    val releaseId: String,
    val mangaTitle: String,
    val chapterLabel: String,
    val page: Int,
    val fileName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val savedAt: Long,
)

@Entity(tableName = "downloads")
data class Download(
    @PrimaryKey val releaseId: String,
    val mangaId: String,
    val label: String,
    val total: Int,
    val done: Int = 0,
    val state: String = "Queued",
    val error: String = "",
    val dataSaver: Boolean = true,
    @ColumnInfo(defaultValue = "0") val queuePosition: Long = 0,
)

@Entity(tableName = "creators")
data class Creator(@PrimaryKey val id: String, val name: String, val role: String)

@Entity(tableName = "chapter_preferences")
data class TitlePreferences(
    @PrimaryKey val mangaId: String,
    val groupId: String = "",
    val strict: Boolean = false,
    @ColumnInfo(defaultValue = "''") val readerMode: String = "",
    @ColumnInfo(defaultValue = "''") val language: String = "",
)

data class BackupChapterOwner(val id: String, val mangaId: String, val isChapter: Boolean)

// Keep preflight and export in sync. A restored edition link can be the only
// remaining reference to either endpoint, even if neither edition is saved.
private const val BACKUP_TITLE_IDS = """SELECT mangaId FROM shelf
    UNION SELECT mangaId FROM progress
    UNION SELECT mangaId FROM chapter_preferences
    UNION SELECT mangaId FROM category_memberships
    UNION SELECT fromId FROM migration_links
    UNION SELECT toId FROM migration_links"""

@Dao
interface LibraryDao {
    @Query("""SELECT
        (SELECT COUNT(*) FROM manga WHERE id IN ($BACKUP_TITLE_IDS)) <= 10000 AND
        (SELECT COUNT(*) FROM shelf) <= 10000 AND
        (SELECT COUNT(*) FROM chapters WHERE id IN (SELECT releaseId FROM progress UNION SELECT lastRelease FROM shelf)) <= 50000 AND
        (SELECT COUNT(*) FROM progress) <= 50000 AND
        (SELECT COUNT(*) FROM creators) <= 10000 AND
        (SELECT COUNT(*) FROM chapter_preferences) <= 10000
    """)
    suspend fun backupCountsWithinLimits(): Boolean

    @Query("""SELECT
        COALESCE((SELECT SUM(length(CAST(id || title || description || cover || creatorsJson || status || tagsJson AS BLOB))) FROM manga WHERE id IN ($BACKUP_TITLE_IDS)), 0) +
        COALESCE((SELECT SUM(length(CAST(id || mangaId || json AS BLOB))) FROM chapters WHERE id IN (SELECT releaseId FROM progress UNION SELECT lastRelease FROM shelf)), 0) +
        COALESCE((SELECT SUM(length(CAST(releaseId || mangaId || chapterKey AS BLOB))) FROM progress), 0) +
        COALESCE((SELECT SUM(length(CAST(mangaId || status || COALESCE(lastRelease, '') AS BLOB))) FROM shelf), 0) +
        COALESCE((SELECT SUM(length(CAST(id || name || role AS BLOB))) FROM creators), 0) +
        COALESCE((SELECT SUM(length(CAST(mangaId || groupId || readerMode || language AS BLOB))) FROM chapter_preferences), 0) +
        COALESCE((SELECT SUM(length(CAST(id || name AS BLOB))) FROM library_categories), 0) +
        COALESCE((SELECT SUM(length(CAST(mangaId || categoryId AS BLOB))) FROM category_memberships), 0) +
        COALESCE((SELECT SUM(length(CAST(fromId || toId AS BLOB))) FROM migration_links), 0)
    """)
    suspend fun backupSizeEstimate(): Long

    @Query("SELECT * FROM manga WHERE id IN ($BACKUP_TITLE_IDS) ORDER BY id")
    suspend fun backupManga(): List<Manga>

    @Query("SELECT id FROM manga") suspend fun allMangaIds(): List<String>
    @Query("SELECT * FROM shelf ORDER BY mangaId") suspend fun backupShelf(): List<Shelf>
    @Query("SELECT * FROM creators ORDER BY id") suspend fun backupCreators(): List<Creator>
    @Query("SELECT * FROM progress ORDER BY releaseId") suspend fun backupProgress(): List<Progress>
    @Query("SELECT * FROM chapter_preferences ORDER BY mangaId") suspend fun backupPreferences(): List<TitlePreferences>
    @Query("SELECT * FROM chapters WHERE id IN (SELECT releaseId FROM progress UNION SELECT lastRelease FROM shelf) ORDER BY id")
    suspend fun backupChapters(): List<Chapter>
    @Query("""SELECT id, mangaId, 1 AS isChapter FROM chapters WHERE id IN (:ids)
        UNION ALL SELECT releaseId, mangaId, 0 FROM downloads WHERE releaseId IN (:ids)
        UNION ALL SELECT releaseId, mangaId, 0 FROM progress WHERE releaseId IN (:ids)
        UNION ALL SELECT lastRelease, mangaId, 0 FROM shelf WHERE lastRelease IN (:ids)""")
    suspend fun backupReleaseOwners(ids: List<String>): List<BackupChapterOwner>
    @Query("SELECT id FROM manga WHERE id IN (:ids)") suspend fun matchingMangaIds(ids: List<String>): List<String>
    @Query("SELECT mangaId FROM shelf WHERE mangaId IN (:ids)") suspend fun matchingShelfIds(ids: List<String>): List<String>
    @Query("SELECT releaseId FROM progress WHERE releaseId IN (:ids)") suspend fun matchingProgressIds(ids: List<String>): List<String>
    @Query("SELECT id FROM creators WHERE id IN (:ids)") suspend fun matchingCreatorIds(ids: List<String>): List<String>
    @Query("SELECT mangaId FROM chapter_preferences WHERE mangaId IN (:ids)") suspend fun matchingPreferenceIds(ids: List<String>): List<String>
    @Query("SELECT id FROM library_categories WHERE id IN (:ids)") suspend fun matchingCategoryIds(ids: List<String>): List<String>
    @Query("SELECT * FROM migration_links WHERE fromId IN (:ids)") suspend fun matchingLinks(ids: List<String>): List<MigrationLink>

    @Query("SELECT * FROM manga WHERE id IN (SELECT mangaId FROM shelf UNION SELECT mangaId FROM downloads UNION SELECT mangaId FROM progress UNION SELECT mangaId FROM category_memberships) ORDER BY title") fun observeManga(): Flow<List<Manga>>

    @Query("SELECT * FROM shelf ORDER BY touched DESC, mangaId ASC") fun observeShelf(): Flow<List<Shelf>>
    @Query("SELECT MAX(touched) FROM shelf WHERE lastRelease IS NOT NULL")
    suspend fun latestReadingTouch(): Long?

    @Query("SELECT * FROM creators ORDER BY name") fun observeCreators(): Flow<List<Creator>>

    @Query("SELECT EXISTS(SELECT 1 FROM downloads WHERE mangaId = :id)") suspend fun hasDownloads(id: String): Boolean

    @Query("SELECT * FROM downloads ORDER BY queuePosition, releaseId") fun observeDownloads(): Flow<List<Download>>
    @Query("SELECT * FROM saved_images ORDER BY savedAt DESC, id") fun observeSavedImages(): Flow<List<SavedImage>>
    @Query("SELECT * FROM saved_images WHERE id = :id") suspend fun savedImage(id: String): SavedImage?
    @Query("SELECT * FROM saved_images ORDER BY savedAt DESC, id") suspend fun savedImages(): List<SavedImage>
    @Upsert suspend fun putSavedImage(image: SavedImage)
    @Query("DELETE FROM saved_images WHERE id = :id") suspend fun removeSavedImage(id: String)
    @Query("SELECT * FROM downloads WHERE state IN ('Queued','Downloading','Retrying','Waiting for storage') ORDER BY queuePosition, releaseId")
    suspend fun orderedQueue(): List<Download>
    @Query("SELECT * FROM downloads WHERE state IN ('Queued','Downloading','Retrying','Waiting for storage') ORDER BY CASE WHEN state = 'Downloading' THEN 0 ELSE 1 END, queuePosition, releaseId LIMIT 1")
    suspend fun queueHead(): Download?
    @Query("SELECT * FROM downloads WHERE state IN ('Queued','Downloading','Retrying','Waiting for storage') ORDER BY CASE WHEN state = 'Downloading' THEN 0 ELSE 1 END, queuePosition, releaseId")
    suspend fun dispatchOrder(): List<Download>
    @Query("""SELECT EXISTS(SELECT 1 FROM downloads WHERE state = 'Verification required'
        AND (releaseId GLOB 'atsu:*' OR releaseId GLOB 'atsuadult:*'))""")
    suspend fun hasAtsumaruDownloadWaitingForVerification(): Boolean
    @Query("""UPDATE downloads SET state = 'Queued', error = '' WHERE state = 'Verification required'
        AND (releaseId GLOB 'atsu:*' OR releaseId GLOB 'atsuadult:*')""")
    suspend fun requeueVerifiedAtsumaruDownloads()
    @Query("SELECT COALESCE(MAX(queuePosition), -1) FROM downloads WHERE state IN ('Queued','Downloading','Retrying','Waiting for storage')")
    suspend fun lastQueuePosition(): Long
    @Query("UPDATE downloads SET queuePosition = :position WHERE releaseId = :id") suspend fun queuePosition(id: String, position: Long)
    @Query("""UPDATE downloads SET state = :state, total = :total, done = :done, error = :error
        WHERE releaseId = :id AND (state != :state OR total != :total OR done != :done OR error != :error)""")
    suspend fun updateDownloadTransfer(id: String, state: String, total: Int, done: Int, error: String)

    @Query("""UPDATE downloads SET state = :state, done = :done, error = :error
        WHERE releaseId = :id AND state = :previousState AND total = :previousTotal
        AND done = :previousDone AND error = :previousError""")
    suspend fun updateInspectedDownload(
        id: String, previousState: String, previousTotal: Int, previousDone: Int, previousError: String,
        state: String, done: Int, error: String,
    )

    @Query("SELECT * FROM progress") fun observeProgress(): Flow<List<Progress>>
    @Query("SELECT * FROM progress WHERE mangaId = :id") fun observeProgressForManga(id: String): Flow<List<Progress>>
    @Query("SELECT * FROM progress WHERE chapterKey IN (:keys)") suspend fun progressForKeys(keys: List<String>): List<Progress>

    @Query("SELECT * FROM chapter_preferences")
    fun observeTitlePreferences(): Flow<List<TitlePreferences>>

    @Query("SELECT * FROM manga WHERE id = :id") suspend fun manga(id: String): Manga?

    @Query("SELECT * FROM shelf WHERE mangaId = :id") suspend fun shelf(id: String): Shelf?

    @Query("SELECT * FROM chapters WHERE mangaId = :id")
    suspend fun chapters(id: String): List<Chapter>

    @Query("SELECT * FROM chapters WHERE id = :id") suspend fun chapter(id: String): Chapter?

    @Query("SELECT * FROM progress WHERE releaseId = :id")
    suspend fun progress(id: String): Progress?

    @Query("SELECT * FROM downloads WHERE releaseId = :id")
    suspend fun download(id: String): Download?

    @Query("SELECT * FROM chapter_preferences WHERE mangaId = :id")
    suspend fun titlePreferences(id: String): TitlePreferences?

    @Query("""SELECT (SELECT COUNT(*) FROM library_categories) <= 1000 AND
        (SELECT COUNT(*) FROM category_memberships) <= 50000 AND (SELECT COUNT(*) FROM migration_links) <= 10000""")
    suspend fun backupOrganizationWithinLimits(): Boolean
    @Query("SELECT * FROM library_categories ORDER BY position, name COLLATE NOCASE, id") fun observeCategories(): Flow<List<LibraryCategory>>
    @Query("SELECT * FROM category_memberships") fun observeMemberships(): Flow<List<CategoryMembership>>
    @Upsert suspend fun putCategory(category: LibraryCategory)
    @Upsert suspend fun putMembership(membership: CategoryMembership)
    @Query("DELETE FROM category_memberships WHERE mangaId = :id AND categoryId = :category") suspend fun removeMembership(id: String, category: String)
    @Query("DELETE FROM category_memberships WHERE categoryId = :id") suspend fun removeCategoryMemberships(id: String)
    @Query("DELETE FROM library_categories WHERE id = :id") suspend fun removeCategoryRow(id: String)
    @Transaction suspend fun deleteCategory(id: String) { removeCategoryMemberships(id); removeCategoryRow(id) }
    @Query("SELECT * FROM library_categories ORDER BY position, name COLLATE NOCASE, id") suspend fun backupCategories(): List<LibraryCategory>
    @Query("SELECT * FROM category_memberships ORDER BY mangaId, categoryId") suspend fun backupMemberships(): List<CategoryMembership>
    @Query("SELECT * FROM migration_links ORDER BY fromId, toId") suspend fun backupLinks(): List<MigrationLink>
    @Query("SELECT * FROM migration_links") fun observeMigrationLinks(): Flow<List<MigrationLink>>
    @Upsert suspend fun putLink(link: MigrationLink)
    @Query("SELECT DISTINCT mangaId, language, chapterKey FROM chapter_index WHERE active = 1 ORDER BY mangaId, language, chapterKey")
    fun observeActiveChapterKeys(): Flow<List<LibraryChapterKey>>

    @Query("SELECT DISTINCT chapterKey FROM progress WHERE completed = 1 ORDER BY chapterKey")
    fun observeCompletedChapterKeys(): Flow<List<String>>

    fun observeLibraryLanguageCounts(): Flow<List<LibraryLanguageCount>> = libraryLanguageCounts(
        observeActiveChapterKeys(), observeCompletedChapterKeys(),
    )

    fun observeLibraryCounts(language: String): Flow<List<LibraryCount>> =
        combine(observeLibraryLanguageCounts(), observeTitlePreferences()) { rows, preferences ->
            val overrides = preferences.associate { it.mangaId to it.language }
            rows.filter {
                val effective = sourceReadingLanguage(it.mangaId, language, overrides[it.mangaId].orEmpty())
                effective == "*" || effective == it.language
            }.groupBy { it.mangaId }.map { (id, counts) -> LibraryCount(id, counts.sumOf { it.total }, counts.sumOf { it.unread }) }
        }
    @Query("SELECT * FROM library_updates ORDER BY detectedAt DESC, mangaId, releaseId") fun observeLibraryUpdates(): Flow<List<LibraryUpdate>>
    @Query("""
        SELECT library_updates.*, manga.title AS mangaTitle
        FROM library_updates LEFT JOIN manga ON manga.id = library_updates.mangaId
        ORDER BY library_updates.detectedAt DESC, library_updates.mangaId, library_updates.releaseId
    """)
    fun observeNamedLibraryUpdates(): Flow<List<NamedLibraryUpdate>>
    @Upsert suspend fun putLibraryUpdates(rows: List<LibraryUpdate>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertNewAuthorUpdates(rows: List<LibraryUpdate>)
    @Query("UPDATE library_updates SET seen = 1 WHERE mangaId = :id") suspend fun markUpdatesSeen(id: String)
    @Query("UPDATE library_updates SET seen = 1") suspend fun markAllUpdatesSeen()
    @Query("DELETE FROM library_updates WHERE detectedAt < :before OR rowid NOT IN (SELECT rowid FROM library_updates ORDER BY detectedAt DESC LIMIT 10000)") suspend fun trimUpdates(before: Long)
    @Query("SELECT * FROM creator_snapshots WHERE id = :id") suspend fun creatorSnapshot(id: String): CreatorSnapshot?
    @Upsert suspend fun putCreatorSnapshot(snapshot: CreatorSnapshot)

    @Upsert suspend fun putManga(manga: Manga)

    @Upsert suspend fun putShelf(shelf: Shelf)

    @Upsert suspend fun putChapterRows(chapters: List<Chapter>)
    @Upsert suspend fun putChapterIndex(rows: List<ChapterIndex>)
    /** Historical metadata is not evidence that a previously fetched feed still lists a chapter. */
    @Transaction suspend fun putChapters(chapters: List<Chapter>) {
        putChapterRows(chapters)
        putChapterIndex(chapters.groupBy { it.mangaId }.flatMap { (id, rows) ->
            val snapshots = feedSnapshots(feeds(id))
            rows.map { row -> row.release().let { release ->
                ChapterIndex(row.id, row.mangaId, release.key, release.language, snapshots.active(row.id, release))
            } }
        })
    }
    @Query("UPDATE chapter_index SET active = 0 WHERE mangaId = :id AND (:language = '*' OR language = :language)")
    suspend fun retireChapterIndex(id: String, language: String)

    @Query("SELECT * FROM chapter_feeds WHERE mangaId = :id AND language = :language")
    suspend fun feed(id: String, language: String): ChapterFeed?
    @Query("SELECT * FROM chapter_feeds WHERE mangaId = :id ORDER BY fetchedAt DESC, language DESC")
    suspend fun feeds(id: String): List<ChapterFeed>
    @Query("SELECT MAX(fetchedAt) FROM chapter_feeds WHERE mangaId = :id")
    suspend fun latestFeedTime(id: String): Long?

    @Upsert suspend fun putFeed(feed: ChapterFeed)

    @Transaction
    suspend fun saveFeed(id: String, language: String, chapters: List<Chapter>) {
        val index = chapters.map { row ->
            val release = row.release()
            if (row.mangaId != id || release.mangaId != id || release.id != row.id)
                throw ContentFailure("A chapter does not belong to this title. The saved chapter list was kept.")
            ChapterIndex(row.id, id, release.key, release.language, release.readable)
        }
        for (ids in chapters.map { it.id }.distinct().chunked(200)) {
            if (backupReleaseOwners(ids).any { it.mangaId != id })
                throw ContentFailure("A chapter belongs to another saved title. The saved chapter list was kept.")
        }
        retireChapterIndex(id, language)
        putChapterRows(chapters)
        putChapterIndex(index)
        putFeed(
            ChapterFeed(
                id,
                language,
                JSONArray(chapters.map { it.id }).toString(),
                maxOf(System.currentTimeMillis(), (latestFeedTime(id) ?: 0).coerceAtMost(Long.MAX_VALUE - 1) + 1),
            )
        )
    }

    @Upsert suspend fun putProgress(progress: Progress)

    @Upsert suspend fun putDownload(download: Download)

    @Upsert suspend fun putCreator(creator: Creator)
    @Query("SELECT * FROM creators WHERE id = :id") suspend fun followedCreator(id: String): Creator?

    @Upsert suspend fun putTitlePreferences(preferences: TitlePreferences)

    @Query("DELETE FROM creators WHERE id = :id") suspend fun removeCreator(id: String)

    @Query("DELETE FROM downloads WHERE releaseId = :id") suspend fun removeDownload(id: String)

    @Query("DELETE FROM downloads WHERE releaseId IN (:ids)") suspend fun removeDownloads(ids: List<String>)

    @Query("DELETE FROM progress WHERE mangaId = :id") suspend fun resetProgress(id: String)
}

private data class FeedSnapshot(val language: String, val ids: Set<String>)

private fun feedSnapshots(feeds: List<ChapterFeed>) = feeds.map { feed ->
    val ids = try {
        val json = JSONArray(feed.releaseIds)
        (0 until json.length()).mapTo(HashSet()) { json.getString(it) }
    } catch (_: org.json.JSONException) { emptySet() }
    FeedSnapshot(feed.language, ids)
}

private fun List<FeedSnapshot>.includes(id: String, language: String): Boolean =
    firstOrNull { it.language == "*" || it.language == language }?.let { id in it.ids } ?: true

private fun List<FeedSnapshot>.active(id: String, release: Release): Boolean =
    release.readable && includes(id, release.language)

internal fun activeFeedReleases(rows: List<Release>, feeds: List<ChapterFeed>): List<Release> =
    feedSnapshots(feeds).let { snapshots -> rows.filter { snapshots.includes(it.id, it.language) } }

@Database(
    entities =
        [
            Manga::class,
            Shelf::class,
            Chapter::class,
            ChapterFeed::class,
            Progress::class,
            Download::class,
            SavedImage::class,
            Creator::class,
            TitlePreferences::class,
            LibraryCategory::class,
            CategoryMembership::class,
            ChapterIndex::class,
            LibraryUpdate::class,
            CreatorSnapshot::class,
            MigrationLink::class,
        ],
    version = 8,
    exportSchema = true,
)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun dao(): LibraryDao
}

fun JSONObject.nullable(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

fun releaseFromJson(o: JSONObject): Release {
    val a = o.getJSONObject("attributes")
    val groups =
        o.getJSONArray("relationships").objects().filter {
            it.optString("type") == "scanlation_group"
        }
    return Release(
        o.getString("id"),
        o.getJSONArray("relationships")
            .objects()
            .first { it.optString("type") == "manga" }
            .getString("id"),
        a.nullable("chapter"),
        a.nullable("volume"),
        a.optString("title"),
        a.optString("translatedLanguage"),
        groups.map { it.getString("id") },
        groups
            .joinToString { it.optJSONObject("attributes")?.optString("name") ?: "Unknown group" }
            .ifEmpty { "Independent release" },
        a.optInt("pages"),
        a.nullable("externalUrl"),
        a.optBoolean("isUnavailable", false),
    )
}

val SCROLL_MIGRATION =
    object : androidx.room.migration.Migration(1, 2) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE progress ADD COLUMN scroll REAL NOT NULL DEFAULT 0")
        }
    }

val READER_MODE_MIGRATION =
    object : androidx.room.migration.Migration(2, 3) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE chapter_preferences ADD COLUMN readerMode TEXT NOT NULL DEFAULT ''"
            )
        }
    }

val FEED_MIGRATION =
    object : androidx.room.migration.Migration(3, 4) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS chapter_feeds (mangaId TEXT NOT NULL, language TEXT NOT NULL, releaseIds TEXT NOT NULL, fetchedAt INTEGER NOT NULL, PRIMARY KEY(mangaId, language))"
            )
        }
    }

val METADATA_MIGRATION =
    object : androidx.room.migration.Migration(4, 5) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE manga ADD COLUMN tagsJson TEXT NOT NULL DEFAULT '[]'")
        }
    }


val ORGANIZATION_MIGRATION = object : androidx.room.migration.Migration(5, 6) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE chapter_preferences ADD COLUMN language TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE downloads ADD COLUMN queuePosition INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE downloads SET queuePosition = rowid")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_progress_mangaId ON progress(mangaId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_progress_chapterKey ON progress(chapterKey)")
        db.execSQL("CREATE TABLE IF NOT EXISTS library_categories (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS category_memberships (mangaId TEXT NOT NULL, categoryId TEXT NOT NULL, PRIMARY KEY(mangaId, categoryId))")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_category_memberships_categoryId ON category_memberships(categoryId)")
        db.execSQL("CREATE TABLE IF NOT EXISTS chapter_index (releaseId TEXT NOT NULL PRIMARY KEY, mangaId TEXT NOT NULL, chapterKey TEXT NOT NULL, language TEXT NOT NULL, active INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_chapter_index_mangaId ON chapter_index(mangaId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_chapter_index_chapterKey ON chapter_index(chapterKey)")
        db.execSQL("CREATE TABLE IF NOT EXISTS library_updates (mangaId TEXT NOT NULL, releaseId TEXT NOT NULL, label TEXT NOT NULL, detectedAt INTEGER NOT NULL, kind TEXT NOT NULL, seen INTEGER NOT NULL, PRIMARY KEY(mangaId, releaseId))")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_library_updates_detectedAt ON library_updates(detectedAt)")
        db.execSQL("CREATE TABLE IF NOT EXISTS creator_snapshots (id TEXT NOT NULL PRIMARY KEY, titleIds TEXT NOT NULL, checkedAt INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS migration_links (fromId TEXT NOT NULL, toId TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(fromId, toId))")
        db.query("SELECT id, mangaId, json FROM chapters ORDER BY mangaId").use { rows ->
            var mangaId: String? = null
            var snapshots: List<FeedSnapshot> = emptyList()
            while (rows.moveToNext()) {
                val owner = rows.getString(1)
                if (owner != mangaId) {
                    mangaId = owner
                    snapshots = db.query("SELECT language, releaseIds, fetchedAt FROM chapter_feeds WHERE mangaId = ? ORDER BY fetchedAt DESC, language DESC",
                        arrayOf(owner)).use { feeds ->
                        feedSnapshots(buildList {
                            while (feeds.moveToNext()) add(ChapterFeed(owner, feeds.getString(0), feeds.getString(1), feeds.getLong(2)))
                        })
                    }
                }
                val release = try { releaseFromJson(JSONObject(rows.getString(2))) }
                    catch (_: org.json.JSONException) { continue }
                    catch (_: NoSuchElementException) { continue }
                db.execSQL("INSERT OR REPLACE INTO chapter_index(releaseId,mangaId,chapterKey,language,active) VALUES(?,?,?,?,?)",
                    arrayOf(rows.getString(0), owner, release.key, release.language, if (snapshots.active(rows.getString(0), release)) 1 else 0))
            }
        }
    }
}

val LIBRARY_ORDER_MIGRATION = object : androidx.room.migration.Migration(6, 7) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE library_categories ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE library_categories SET position = (SELECT COUNT(*) FROM library_categories AS preceding WHERE preceding.name COLLATE NOCASE < library_categories.name COLLATE NOCASE OR (preceding.name COLLATE NOCASE = library_categories.name COLLATE NOCASE AND preceding.id < library_categories.id))")
    }
}

val SAVED_IMAGES_MIGRATION = object : androidx.room.migration.Migration(7, 8) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS saved_images (id TEXT NOT NULL PRIMARY KEY, uri TEXT NOT NULL, mangaId TEXT NOT NULL, releaseId TEXT NOT NULL, mangaTitle TEXT NOT NULL, chapterLabel TEXT NOT NULL, page INTEGER NOT NULL, fileName TEXT NOT NULL, mimeType TEXT NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL, savedAt INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_saved_images_savedAt ON saved_images(savedAt)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_saved_images_mangaId ON saved_images(mangaId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_saved_images_releaseId ON saved_images(releaseId)")
    }
}
