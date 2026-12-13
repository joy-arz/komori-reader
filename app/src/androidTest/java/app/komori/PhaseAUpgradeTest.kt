package app.komori

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.komori.data.*
import java.io.File
import java.util.Base64
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Install the v0.8.33 debug app, seed, replace its APK in place, then verify. */
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
class PhaseAUpgradeTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
    private val phase get() = InstrumentationRegistry.getArguments().getString("phaseAUpgrade")
    private val book = Manga("phase-a-upgrade-title", "Upgrade fixture", "", "")
    private val complete = Download("phase-a-complete", book.id, "Chapter 1", 1, 1, "Complete")
    private val stopped = Download("phase-a-stopped", book.id, "Chapter 2", 2, 1, "Paused")
    private val shelf = Shelf(book.id, saved = true, lastRelease = complete.releaseId, touched = 42)
    private val progress = Progress(complete.releaseId, book.id, "${book.id}|en|?|1", scroll = .25f)
    private val bytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAMCAIAAADQ/GvKAAAAEklEQVR4nGOQi7LBihhGJdARAIU1Q4GWkBX+AAAAAElFTkSuQmCC",
    )
    private val tree get() = DocumentsContract.buildTreeDocumentUri("${app.packageName}.backup-fixtures", "root")
    private val folder get() = DocumentBackupFolder(app, tree)
    private val fixtureDirectory get() = File(app.cacheDir, "backup-provider-fixture")
    private val witness get() = File(app.filesDir, "phase-a-debug-upgrade-witness")

    @Test fun seedOldInstall() = runBlocking {
        assumeTrue(phase == "seed")
        assertFalse("The fixture must start from a clean installation", app.legacySourceInstall)
        app.startupRecovery?.join()
        assertTrue(app.dao.allMangaIds().isEmpty())
        assertFalse(witness.exists())
        app.dao.putManga(book)
        app.dao.putShelf(shelf)
        app.dao.putProgress(progress)
        for ((index, row) in listOf(complete, stopped).withIndex()) {
            val id = row.releaseId
            val chapter = Chapter(id, book.id, JSONObject().put("id", id)
                .put("attributes", JSONObject().put("chapter", "${index + 1}").put("pages", row.total).put("translatedLanguage", "en"))
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id))).toString())
            app.dao.putChapters(listOf(chapter))
            app.dao.putDownload(row)
            pageFile(app, id, 0).apply { check(parentFile!!.mkdirs()); writeBytes(bytes); writePageDigest(this) }
        }
        app.settings.enableSource("hive", false)
        assertFalse(app.settings.flow.first().adultSourcesConfirmed)

        val page = pageFile(app, complete.releaseId, 0)
        val image = SavedImages.save(app, page, requireNotNull(ImageFormats.info(page)),
            SavedImages.Draft(book.id, complete.releaseId, book.title, "Chapter 1", 0))
        app.dao.putSavedImage(image)
        assertArrayEquals(bytes, galleryBytes(image))

        grantFolder()
        app.settings.configureBackup(tree.toString(), 0, 3)
        writeAutomaticBackup()
        val legacy = fixtureDirectory.listFiles()!!.single()
        assertTrue(Regex("komori-auto-[0-9]{13}-[a-f0-9-]{36}\\.json").matches(legacy.name))
        val exported = BackupCodec.decode(folder.read(legacy.name))
        assertEquals(listOf(shelf), exported.shelf)
        assertEquals(listOf(progress), exported.progress)
        witness.writeText(JSONObject().put("legacyName", legacy.name).put("legacyDigest", imageDigest(legacy))
            .put("galleryId", image.id).put("galleryUri", image.uri).toString())
    }

    @Test fun verifyUpdatedInstall() = runBlocking {
        assumeTrue(phase == "verify")
        app.startupRecovery?.join()
        assertTrue(app.legacySourceInstall)
        val expected = JSONObject(witness.readText())
        val settings = app.settings.flow.first()
        assertEquals(setOf("asura", "demonic", "weeb", "atsu"), settings.enabledSources.split(',').toSet())
        assertFalse(settings.adultSourcesConfirmed)
        assertEquals(tree.toString(), settings.backupFolder)
        assertEquals(0, settings.backupDays)
        assertEquals(3, settings.backupRetention)
        assertEquals(book, app.dao.manga(book.id))
        assertEquals(shelf, app.dao.shelf(book.id))
        assertEquals(progress, app.dao.progress(complete.releaseId))
        for (row in listOf(complete, stopped)) {
            assertEquals(row, app.dao.download(row.releaseId))
            val page = pageFile(app, row.releaseId, 0)
            assertArrayEquals(bytes, page.readBytes())
            assertEquals(imageDigest(page), File(page.parentFile, "0.img.sha256").readText())
        }
        val image = app.dao.savedImages().single()
        assertEquals(expected.getString("galleryId"), image.id)
        assertEquals(expected.getString("galleryUri"), image.uri)
        assertEquals(SavedImagePruneResult(0, emptySet()),
            pruneMissingSavedImageReferences(app.dao) { SavedImages.presence(app, it) })
        assertEquals(image, app.dao.savedImage(image.id))
        assertArrayEquals(bytes, galleryBytes(image))

        grantFolder()
        val legacy = File(fixtureDirectory, expected.getString("legacyName"))
        val legacyDigest = expected.getString("legacyDigest")
        assertEquals(legacyDigest, imageDigest(legacy))
        repeat(4) { writeAutomaticBackup() }
        assertEquals(legacyDigest, imageDigest(legacy))
        val rows = folder.list()
        assertEquals(4, rows.size)
        assertEquals(3, rows.count { it.name.startsWith("komori-auto-v2-") })
        assertEquals(listOf(progress), BackupCodec.decode(folder.read(legacy.name)).progress)
    }

    private fun galleryBytes(image: SavedImage): ByteArray =
        requireNotNull(app.contentResolver.openInputStream(Uri.parse(image.uri))).use { it.readBytes() }

    private fun grantFolder() {
        app.grantUriPermission(app.packageName, tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    private suspend fun writeAutomaticBackup() {
        val worker = TestListenableWorkerBuilder<MetadataBackupWorker>(app)
            .setInputData(workDataOf("manual" to true)).build()
        assertEquals(app.settings.flow.first().backupStatus, ListenableWorker.Result.success(), worker.doWork())
    }
}
