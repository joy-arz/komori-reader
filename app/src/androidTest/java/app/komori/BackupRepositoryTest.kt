package app.komori

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import okhttp3.OkHttpClient

internal fun parsedFacetBackupManga(key: String, suffix: String): Manga {
    val path = if (key == "demonic") "/manga/$suffix" else "/series/$suffix"
    val book = Manga(sourceId(key, path), "Backup $key fixture", "", "")
    val html = when (key) {
        "demonic" -> """<ul class="genres-list"><li>Action</li><li>Martial Arts</li><li>日常</li></ul>"""
        "weeb" -> """<ul><li><strong>Tags(s):</strong>
            <a href="/search?included_tag=Slice+of+Life">Slice of Life</a>
            <a href="/search?included_tag=%E6%97%A5%E5%B8%B8%20%2B%20%26%20Comics">Unicode genre</a></li>
            <li><strong>Type:</strong><a href="/search?included_type=Manga">Manga</a></li></ul>"""
        else -> error("Unexpected fixture source")
    }
    val base = sourceOrigins.getValue(key)
    val client = OkHttpClient.Builder().addInterceptor { error("Backup test must not contact a source") }.build()
    return WebSource(key, base, client).parseDetails(book, Jsoup.parse(html, base))
}

class BackupRepositoryTest {
    private fun database() =
        Room.inMemoryDatabaseBuilder(
                InstrumentationRegistry.getInstrumentation().targetContext,
                LibraryDatabase::class.java,
            )
            .build()

    private suspend fun seed(db: LibraryDatabase) {
        val chapter =
            Chapter(
                "backup-chapter",
                "backup-title",
                JSONObject()
                    .put("id", "backup-chapter")
                    .put(
                        "attributes",
                        JSONObject()
                            .put("chapter", "1")
                            .put("pages", 8)
                            .put("translatedLanguage", "en"),
                    )
                    .put(
                        "relationships",
                        JSONArray().put(JSONObject().put("id", "backup-title").put("type", "manga")),
                    )
                    .toString(),
            )
        db.dao().apply {
            putManga(Manga("backup-title", "Backup fixture", "Metadata only", ""))
            putShelf(Shelf("backup-title", true, true, "Reading", chapter.id, 1234))
            putChapters(listOf(chapter))
            putProgress(Progress(chapter.id, "backup-title", chapter.release().key, 3, false, .5f))
            putCreator(Creator("backup-author", "Backup author", "author"))
            putTitlePreferences(TitlePreferences("backup-title", "group-1", true, "webtoon"))
            putDownload(Download(chapter.id, "backup-title", "Ch. 1", 8, 8, "Complete"))
        }
    }

    @Test
    fun firstFeedFailureStillAllowsIndependentStatusAndLanguageEdits() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val db = database()
        val target = database()
        val title = Manga("first-open", "Shared name", "", "")
        val second = title.copy(id = "second-open")
        val client = OkHttpClient.Builder().addInterceptor { throw java.io.IOException("Offline fixture") }.build()
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client),
                discoverySettings = MutableStateFlow(Settings(enabledSources = "mangadex")), database = db, online = { true })
        }
        try {
            withContext(Dispatchers.Main) { vm.open(title) }.join()
            assertNotNull(vm.error.value)
            assertNull(db.dao().manga(title.id))
            withContext(Dispatchers.Main) { vm.status(title, "On hold") }.join()
            assertEquals(title, db.dao().manga(title.id))
            val richer = title.copy(description = "Refreshed metadata")
            db.dao().putManga(richer)
            withContext(Dispatchers.Main) { vm.status(title, "Reading") }.join()
            withContext(Dispatchers.Main) { vm.open(second) }.join()
            withContext(Dispatchers.Main) { vm.titleLanguage("fr") }.join()
            val snapshot = BackupCodec.decode(BackupRepository(db).export("test"))
            BackupRepository(target).restore(snapshot, false)
            assertEquals(richer, target.dao().manga(title.id))
            assertTrue(target.dao().shelf(title.id)!!.saved)
            assertEquals(second, target.dao().manga(second.id))
            assertNull(target.dao().shelf(second.id))
            assertEquals("fr", target.dao().titlePreferences(second.id)?.language)
        } finally {
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            target.close()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun linkOnlyTitlesSurviveRestoreAndRepeatedExportWithoutIncludingUnrelatedCache() = runBlocking {
        val original = Manga("original", "Same title", "Original", "")
        val other = Manga("edition", original.title, "Other edition", "")
        val link = MigrationLink(original.id, other.id, 123)
        val snapshot = MetadataBackup(1, "test", listOf(original, other), emptyList(), emptyList(),
            emptyList(), emptyList(), emptyList(), links = listOf(link))
        val db = database()
        try {
            val backups = BackupRepository(db)
            db.dao().putManga(original.copy(id = "cached"))
            backups.restore(snapshot, false)
            val exported = BackupCodec.decode(backups.export("test"))
            assertEquals(setOf(original, other), exported.manga.toSet())
            assertEquals(snapshot.links, exported.links)
            assertTrue(exported.shelf.isEmpty())
            backups.restore(exported, true)
            assertEquals(exported.manga, BackupCodec.decode(backups.export("test")).manga)
        } finally { db.close() }
    }

    @Test
    fun parsedFacetsSurviveMixedLibraryExportPreviewAndRestore() = runBlocking {
        val source = database()
        val target = database()
        try {
            seed(source)
            val demonic = parsedFacetBackupManga("demonic", "backup-fixture")
            val weeb = parsedFacetBackupManga("weeb", "backup-fixture")
            assertEquals(listOf("Action", "Martial Arts", "日常"), demonic.metadata().filter { it.type == "tag" }.map { it.id })
            assertEquals(listOf("Slice of Life", "日常 + & Comics"), weeb.metadata().filter { it.type == "tag" }.map { it.id })
            source.dao().apply {
                putManga(demonic)
                putManga(weeb)
                putShelf(Shelf(demonic.id, saved = true))
                putShelf(Shelf(weeb.id, liked = true))
                putCategory(LibraryCategory("genre-favorites", "Genre favorites", 0))
                putMembership(CategoryMembership(demonic.id, "genre-favorites"))
                putMembership(CategoryMembership(weeb.id, "genre-favorites"))
                putLink(MigrationLink(demonic.id, weeb.id, 1234))
            }
            val bytes = BackupRepository(source).export("test")
            val destination = BackupRepository(target)
            val preview = destination.preview(BackupCodec.read(bytes.inputStream()))
            assertEquals(0, preview.matchingTitles)
            assertEquals(3, preview.backup.manga.size)
            assertEquals(2, preview.saved)
            assertEquals(2, preview.liked)
            destination.restore(preview.backup, useBackupValues = false)
            assertEquals(demonic.metadata(), target.dao().manga(demonic.id)?.metadata())
            assertEquals(weeb.metadata(), target.dao().manga(weeb.id)?.metadata())
            assertEquals(source.dao().backupShelf(), target.dao().backupShelf())
            assertEquals(source.dao().backupProgress(), target.dao().backupProgress())
            assertEquals(source.dao().backupPreferences(), target.dao().backupPreferences())
            assertEquals(source.dao().backupCategories(), target.dao().backupCategories())
            assertEquals(source.dao().backupMemberships(), target.dao().backupMemberships())
            assertEquals(source.dao().backupLinks(), target.dao().backupLinks())
            assertNull(target.dao().download("backup-chapter"))
        } finally {
            source.close()
            target.close()
        }
    }

    @Test
    fun exportRestoreRoundTripExcludesFilesAndDownloadState() = runBlocking {
        val source = database()
        val target = database()
        try {
            seed(source)
            val bytes = BackupRepository(source).export("0.7.4")
            val snapshot = BackupCodec.decode(bytes)
            val preview = BackupRepository(target).preview(snapshot)
            assertEquals(0, preview.matchingTitles)
            assertEquals(1, preview.saved)
            BackupRepository(target).restore(snapshot, false)
            assertEquals(source.dao().backupManga(), target.dao().backupManga())
            assertEquals(source.dao().backupShelf(), target.dao().backupShelf())
            assertEquals(source.dao().backupProgress(), target.dao().backupProgress())
            assertEquals(source.dao().backupPreferences(), target.dao().backupPreferences())
            assertEquals(source.dao().backupCreators(), target.dao().backupCreators())
            assertEquals(
                source.dao().backupChapters().single().release(),
                target.dao().backupChapters().single().release(),
            )
            assertNull(target.dao().download("backup-chapter"))
        } finally {
            source.close()
            target.close()
        }
    }

    @Test
    fun feedCannotReassignAnExistingReleaseOrRetireTheLastGoodSnapshot() = runBlocking<Unit> {
        val db = database()
        try {
            seed(db)
            val dao = db.dao()
            val original = requireNotNull(dao.chapter("backup-chapter"))
            val target = "other-title"
            dao.putManga(Manga(target, "Other title", "", ""))
            val good = original.copy(id = "other-release", mangaId = target,
                json = original.json.replace("backup-title", target).replace("backup-chapter", "other-release"))
            dao.saveFeed(target, "en", listOf(good))
            val snapshot = dao.feed(target, "en")
            val active = dao.observeActiveChapterKeys().first()
            val conflicting = original.copy(mangaId = target, json = original.json.replace("backup-title", target))
            val wrongPayload = good.copy(json = good.json.replace("other-release", "wrong-release"))
            for (row in listOf(conflicting, wrongPayload)) {
                assertTrue(runCatching { dao.saveFeed(target, "en", listOf(row)) }.exceptionOrNull() is ContentFailure)
                assertEquals(snapshot, dao.feed(target, "en"))
                assertEquals(active, dao.observeActiveChapterKeys().first())
                assertEquals(original, dao.chapter(original.id))
                assertEquals("backup-title", dao.progress(original.id)?.mangaId)
                assertEquals("backup-title", dao.download(original.id)?.mangaId)
            }
            BackupCodec.decode(BackupRepository(db).export("test"))
        } finally { db.close() }
    }

    @Test
    fun restoringRetiredMetadataDoesNotReactivateItInUnreadCounts() = runBlocking {
        val db = database()
        try {
            seed(db)
            val snapshot = BackupCodec.decode(BackupRepository(db).export("0.8.28"))
            val dao = db.dao()
            dao.saveFeed("backup-title", "*", snapshot.chapters)
            dao.saveFeed("backup-title", "en", emptyList())
            BackupRepository(db).restore(snapshot, useBackupValues = true)
            assertTrue(dao.observeActiveChapterKeys().first().isEmpty())
            assertNotNull(dao.chapter("backup-chapter"))
            assertEquals("Complete", dao.download("backup-chapter")!!.state)
            assertEquals(3, dao.progress("backup-chapter")!!.page)
        } finally { db.close() }
    }

    @Test
    fun mergeDefaultsKeepExistingAndOverwriteIsExplicit() = runBlocking {
        val source = database()
        val target = database()
        try {
            seed(source)
            seed(target)
            target
                .dao()
                .putShelf(Shelf("backup-title", true, false, "Completed", "backup-chapter", 9999))
            val existing =
                target.dao().progress("backup-chapter")!!.copy(page = 7, completed = true)
            target.dao().putProgress(existing)
            target
                .dao()
                .putTitlePreferences(TitlePreferences("backup-title", "group-2", false, "rtl"))
            target.dao().putCreator(Creator("backup-author", "Current name", "artist"))
            target.dao().putManga(Manga("unrelated", "Retained", "", ""))
            val repository = BackupRepository(target)
            val snapshot = BackupCodec.decode(BackupRepository(source).export("0.7.4"))
            assertEquals(1, repository.preview(snapshot).matchingProgress)
            repository.restore(snapshot, false)
            assertEquals(existing, target.dao().progress("backup-chapter"))
            assertEquals("Completed", target.dao().shelf("backup-title")!!.status)
            assertEquals("rtl", target.dao().titlePreferences("backup-title")!!.readerMode)
            assertEquals("Current name", target.dao().backupCreators().single().name)
            repository.restore(snapshot, true)
            assertEquals(3, target.dao().progress("backup-chapter")!!.page)
            assertEquals("Reading", target.dao().shelf("backup-title")!!.status)
            assertEquals("webtoon", target.dao().titlePreferences("backup-title")!!.readerMode)
            assertNotNull(target.dao().manga("unrelated"))
            assertEquals("Complete", target.dao().download("backup-chapter")!!.state)
        } finally {
            source.close()
            target.close()
        }
    }

    @Test
    fun databaseWriteFailureRollsBackTheWholeRestore() = runBlocking {
        val source = database()
        val target = database()
        try {
            seed(source)
            target.dao().putManga(Manga("canary", "Untouched", "", ""))
            target.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_restore BEFORE INSERT ON progress BEGIN SELECT RAISE(ABORT, 'forced write failure'); END"
            )
            val snapshot = BackupCodec.decode(BackupRepository(source).export("0.7.4"))
            var failed = false
            try {
                BackupRepository(target).restore(snapshot, true)
            } catch (e: Exception) {
                failed = true
            }
            assertTrue(failed)
            assertNull(target.dao().manga("backup-title"))
            assertNull(target.dao().shelf("backup-title"))
            assertNull(target.dao().chapter("backup-chapter"))
            assertNull(target.dao().progress("backup-chapter"))
            assertEquals("Untouched", target.dao().manga("canary")!!.title)
        } finally {
            source.close()
            target.close()
        }
    }

    @Test
    fun conflictingChapterOwnersCannotBeMerged() = runBlocking {
        val source = database()
        val target = database()
        try {
            seed(source)
            target.dao().putChapterRows(listOf(Chapter("backup-chapter", "another-title", "{}")))
            val snapshot = BackupCodec.decode(BackupRepository(source).export("0.7.4"))
            var failed = false
            try {
                BackupRepository(target).restore(snapshot, true)
            } catch (e: InvalidBackup) {
                failed = true
            }
            assertTrue(failed)
            assertNull(target.dao().manga("backup-title"))
            assertEquals("another-title", target.dao().chapter("backup-chapter")!!.mangaId)
        } finally {
            source.close()
            target.close()
        }
    }

    @Test
    fun existingOfflineOwnershipBlocksAConflictingRestore() = runBlocking {
        val source = database()
        val target = database()
        try {
            seed(source)
            target
                .dao()
                .putDownload(
                    Download(
                        "backup-chapter",
                        "another-title",
                        "Retained offline",
                        1,
                        1,
                        "Complete",
                    )
                )
            val snapshot = BackupCodec.decode(BackupRepository(source).export("0.7.4"))
            var failed = false
            try {
                BackupRepository(target).restore(snapshot, true)
            } catch (e: InvalidBackup) {
                failed = true
            }
            assertTrue(failed)
            assertNull(target.dao().manga("backup-title"))
            assertEquals("another-title", target.dao().download("backup-chapter")!!.mangaId)
        } finally {
            source.close()
            target.close()
        }
    }
}
