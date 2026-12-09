package app.komori

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.LibraryDatabase
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MigrationTest {
    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            LibraryDatabase::class.java,
        )

    @Test
    fun pageProgressSurvivesScrollUpgrade() {
        helper.createDatabase("migration-test", 1).apply {
            execSQL(
                "INSERT INTO progress (releaseId, mangaId, chapterKey, page, completed) VALUES ('release', 'manga', 'key', 12, 1)"
            )
            close()
        }
        helper
            .runMigrationsAndValidate("migration-test", 2, true, app.komori.data.SCROLL_MIGRATION)
            .use { db ->
                db.query("SELECT page, completed, scroll FROM progress WHERE releaseId = 'release'")
                    .use {
                        assertTrue(it.moveToFirst())
                        assertEquals(12, it.getInt(0))
                        assertEquals(1, it.getInt(1))
                        assertEquals(0f, it.getFloat(2), 0f)
                    }
            }
    }

    @Test
    fun scanlationAndScrollSurviveReaderModeUpgrade() {
        helper.createDatabase("reader-mode-test", 2).apply {
            execSQL(
                "INSERT INTO chapter_preferences (mangaId, groupId, strict) VALUES ('manga', 'chosen-group', 1)"
            )
            execSQL(
                "INSERT INTO progress (releaseId, mangaId, chapterKey, page, completed, scroll) VALUES ('release', 'manga', 'key', 8, 0, 0.625)"
            )
            close()
        }
        helper
            .runMigrationsAndValidate(
                "reader-mode-test",
                3,
                true,
                app.komori.data.READER_MODE_MIGRATION,
            )
            .use { db ->
                db.query(
                        "SELECT groupId, strict, readerMode FROM chapter_preferences WHERE mangaId = 'manga'"
                    )
                    .use {
                        assertTrue(it.moveToFirst())
                        assertEquals("chosen-group", it.getString(0))
                        assertEquals(1, it.getInt(1))
                        assertEquals("", it.getString(2))
                    }
                db.query("SELECT page, scroll FROM progress WHERE releaseId = 'release'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(8, it.getInt(0))
                    assertEquals(0.625f, it.getFloat(1), 0f)
                }
                db.execSQL(
                    "UPDATE chapter_preferences SET readerMode = 'rtl' WHERE mangaId = 'manga'"
                )
            }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db =
            androidx.room.Room.databaseBuilder(
                    context,
                    LibraryDatabase::class.java,
                    "reader-mode-test",
                )
                .addMigrations(app.komori.data.FEED_MIGRATION, app.komori.data.METADATA_MIGRATION, app.komori.data.ORGANIZATION_MIGRATION, app.komori.data.LIBRARY_ORDER_MIGRATION, app.komori.data.SAVED_IMAGES_MIGRATION)
                .build()
        try {
            val pref = kotlinx.coroutines.runBlocking { db.dao().titlePreferences("manga") }
            assertEquals("rtl", pref?.readerMode)
            assertEquals("chosen-group", pref?.groupId)
            assertEquals(true, pref?.strict)
        } finally {
            db.close()
        }
    }

    @Test
    fun originalAlphaCanUpgradeDirectlyToLatestSchema() {
        helper.createDatabase("full-upgrade-test", 1).close()
        helper
            .runMigrationsAndValidate(
                "full-upgrade-test",
                8,
                true,
                app.komori.data.SCROLL_MIGRATION,
                app.komori.data.READER_MODE_MIGRATION,
                app.komori.data.FEED_MIGRATION,
                app.komori.data.METADATA_MIGRATION,
                app.komori.data.ORGANIZATION_MIGRATION,
                app.komori.data.LIBRARY_ORDER_MIGRATION,
                app.komori.data.SAVED_IMAGES_MIGRATION,
            )
            .close()
    }

    @Test
    fun chapterSnapshotUpgradePreservesPreferencesAndDownloads() {
        helper.createDatabase("snapshot-test", 3).apply {
            execSQL(
                "INSERT INTO downloads (releaseId, mangaId, label, total, done, state, error, dataSaver) VALUES ('download', 'manga', 'Ch 1', 48, 48, 'Complete', '', 1)"
            )
            execSQL(
                "INSERT INTO chapter_preferences (mangaId, groupId, strict, readerMode) VALUES ('manga', 'group', 1, 'rtl')"
            )
            close()
        }
        helper
            .runMigrationsAndValidate("snapshot-test", 4, true, app.komori.data.FEED_MIGRATION)
            .use { db ->
                db.query("SELECT readerMode FROM chapter_preferences WHERE mangaId = 'manga'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("rtl", it.getString(0))
                }
                db.query("SELECT done FROM downloads WHERE releaseId = 'download'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(48, it.getInt(0))
                }
                db.execSQL(
                    "INSERT INTO chapter_feeds (mangaId, language, releaseIds, fetchedAt) VALUES ('manga', 'en', '[]', 123)"
                )
            }
    }
    @Test
    fun metadataUpgradePreservesLibraryFollowsAndProgress() {
        helper.createDatabase("metadata-test", 4).apply {
            execSQL("INSERT INTO manga (id, title, description, cover, creatorsJson, status) VALUES ('manga', 'Saved title', 'Details', 'cover', '[]', '')")
            execSQL("INSERT INTO creators (id, name, role) VALUES ('creator', 'Followed artist', 'artist')")
            execSQL("INSERT INTO progress (releaseId, mangaId, chapterKey, page, completed, scroll) VALUES ('release', 'manga', 'key', 7, 0, 0.5)")
            close()
        }
        helper.runMigrationsAndValidate("metadata-test", 5, true, app.komori.data.METADATA_MIGRATION, app.komori.data.ORGANIZATION_MIGRATION).use { db ->
            db.query("SELECT title, tagsJson FROM manga WHERE id = 'manga'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Saved title", it.getString(0))
                assertEquals("[]", it.getString(1))
            }
            db.query("SELECT name FROM creators WHERE id = 'creator'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Followed artist", it.getString(0))
            }
            db.query("SELECT page, scroll FROM progress WHERE releaseId = 'release'").use {
                assertTrue(it.moveToFirst())
                assertEquals(7, it.getInt(0))
                assertEquals(0.5f, it.getFloat(1), 0f)
            }
        }
    }

    @Test fun organizationUpgradeKeepsProgressAndIndexesCachedChapters() {
        helper.createDatabase("organization-test", 5).apply {
            execSQL("INSERT INTO chapter_preferences(mangaId,groupId,strict,readerMode) VALUES('book','group',1,'rtl')")
            execSQL("INSERT INTO progress(releaseId,mangaId,chapterKey,page,completed,scroll) VALUES('release','book','book|en|?|1',3,1,0.5)")
            val json = """{"id":"release","attributes":{"chapter":"1","translatedLanguage":"en","pages":10},"relationships":[{"id":"book","type":"manga"}]}"""
             execSQL("INSERT INTO chapters(id,mangaId,json) VALUES(?,?,?)", arrayOf("release","book",json))
             execSQL("INSERT INTO chapters(id,mangaId,json) VALUES(?,?,?)",
                 arrayOf("retired", "book", json.replace("\"release\"", "\"retired\"").replace("\"1\"", "\"2\"")))
             execSQL("INSERT INTO chapter_feeds(mangaId,language,releaseIds,fetchedAt) VALUES(?,?,?,?)",
                 arrayOf<Any>("book", "en", """["release"]""", 1L))
             execSQL("INSERT INTO chapters(id,mangaId,json) VALUES(?,?,?)",
                 arrayOf("legacy", "other", json.replace("\"release\"", "\"legacy\"").replace("\"book\"", "\"other\"")))
            execSQL("INSERT INTO chapters(id,mangaId,json) VALUES('broken','book','not-json')")
            close()
        }
        helper.runMigrationsAndValidate("organization-test", 6, true, app.komori.data.ORGANIZATION_MIGRATION).use { db ->
            db.query("SELECT groupId,readerMode,language FROM chapter_preferences WHERE mangaId='book'").use {
                assertTrue(it.moveToFirst()); assertEquals("group",it.getString(0)); assertEquals("rtl",it.getString(1)); assertEquals("",it.getString(2))
            }
             db.query("SELECT chapterKey,active FROM chapter_index WHERE releaseId='release'").use {
                assertTrue(it.moveToFirst()); assertEquals("book|en|?|1",it.getString(0)); assertEquals(1,it.getInt(1))
             }
             db.query("SELECT active FROM chapter_index WHERE releaseId='retired'").use {
                 assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
             }
             db.query("SELECT active FROM chapter_index WHERE releaseId='legacy'").use {
                 assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0))
             }
             db.query("SELECT id FROM chapters WHERE id='retired'").use { assertTrue(it.moveToFirst()) }
            db.query("SELECT page,completed,scroll FROM progress WHERE releaseId='release'").use {
                assertTrue(it.moveToFirst()); assertEquals(3,it.getInt(0)); assertEquals(1,it.getInt(1)); assertEquals(0.5f,it.getFloat(2),0f)
            }
        }
    }

    @Test fun libraryOrderUpgradePreservesNamesMembershipsAndProgress() {
        helper.createDatabase("library-order-test", 6).apply {
            execSQL("INSERT INTO library_categories(id,name) VALUES('z','Zebra'),('a','Alpha')")
            execSQL("INSERT INTO category_memberships(mangaId,categoryId) VALUES('book','z')")
            execSQL("INSERT INTO progress(releaseId,mangaId,chapterKey,page,completed,scroll) VALUES('release','book','key',4,0,0.25)")
            close()
        }
        helper.runMigrationsAndValidate("library-order-test", 7, true, app.komori.data.LIBRARY_ORDER_MIGRATION).use { db ->
            db.query("SELECT id,position FROM library_categories ORDER BY position").use {
                assertTrue(it.moveToFirst()); assertEquals("a", it.getString(0)); assertEquals(0, it.getInt(1))
                assertTrue(it.moveToNext()); assertEquals("z", it.getString(0)); assertEquals(1, it.getInt(1))
            }
            db.query("SELECT categoryId FROM category_memberships WHERE mangaId='book'").use { assertTrue(it.moveToFirst()); assertEquals("z", it.getString(0)) }
            db.query("SELECT page,scroll FROM progress WHERE releaseId='release'").use { assertTrue(it.moveToFirst()); assertEquals(4, it.getInt(0)); assertEquals(0.25f, it.getFloat(1), 0f) }
        }
    }

    @Test fun savedImagesUpgradeKeepsDownloadsAndAddsIndependentMetadata() {
        helper.createDatabase("saved-images-test", 7).apply {
            execSQL(
                "INSERT INTO downloads (releaseId, mangaId, label, total, done, state, error, dataSaver, queuePosition) VALUES ('chapter', 'book', 'Chapter 1', 4, 4, 'Complete', '', 1, 0)"
            )
            execSQL("INSERT INTO progress (releaseId, mangaId, chapterKey, page, completed, scroll) VALUES ('chapter', 'book', 'key', 3, 1, 0.5)")
            close()
        }
        helper.runMigrationsAndValidate(
            "saved-images-test",
            8,
            true,
            app.komori.data.SAVED_IMAGES_MIGRATION,
        ).use { db ->
            db.query("SELECT done, state FROM downloads WHERE releaseId = 'chapter'").use {
                assertTrue(it.moveToFirst()); assertEquals(4, it.getInt(0)); assertEquals("Complete", it.getString(1))
            }
            db.query("SELECT page, completed FROM progress WHERE releaseId = 'chapter'").use {
                assertTrue(it.moveToFirst()); assertEquals(3, it.getInt(0)); assertEquals(1, it.getInt(1))
            }
            db.execSQL(
                "INSERT INTO saved_images (id, uri, mangaId, releaseId, mangaTitle, chapterLabel, page, fileName, mimeType, width, height, savedAt) VALUES ('image', 'content://media/1', 'book', 'chapter', 'Title', 'Chapter 1', 2, 'page.jpg', 'image/jpeg', 800, 1200, 123)"
            )
            db.query("SELECT page, fileName FROM saved_images WHERE id = 'image'").use {
                assertTrue(it.moveToFirst()); assertEquals(2, it.getInt(0)); assertEquals("page.jpg", it.getString(1))
            }
            db.execSQL("DELETE FROM saved_images WHERE id = 'image'")
            db.query("SELECT done FROM downloads WHERE releaseId = 'chapter'").use {
                assertTrue(it.moveToFirst()); assertEquals(4, it.getInt(0))
            }
        }
    }

}
