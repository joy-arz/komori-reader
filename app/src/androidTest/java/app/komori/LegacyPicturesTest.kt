package app.komori

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.ImageFormats
import app.komori.data.LibraryDatabase
import app.komori.data.SavedImages
import app.komori.data.pruneMissingSavedImageReferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real MediaStore/Pictures positive control on disposable pre-Q CI emulators. */
@SdkSuppress(minSdkVersion = 26, maxSdkVersion = 28)
class LegacyPicturesTest {
    @Test fun saveInspectAndExplicitlyDeleteLegacyPicturesCopy() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (app.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            instrumentation.uiAutomation.executeShellCommand("pm grant ${app.packageName} $permission")
                .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
        }
        assertFalse("Legacy Pictures permission", SavedImages.needsLegacyPermission(app))
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val page = File.createTempFile("phase-a-pictures-", ".png", app.cacheDir)
        var saved: app.komori.data.SavedImage? = null
        try {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try { page.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { bitmap.recycle() }
            val image = SavedImages.save(app, page, requireNotNull(ImageFormats.info(page)),
                SavedImages.Draft("phase-a-legacy", "phase-a-page", "Disposable CI fixture", "Chapter 1", 0))
            saved = image
            db.dao().putSavedImage(image)
            val uri = Uri.parse(image.uri)
            assertEquals("media", uri.authority)
            val gallery = requireNotNull(app.contentResolver.query(uri, arrayOf("_data"), null, null, null))
                .use { assertTrue(it.moveToFirst()); File(it.getString(0)) }
            assertArrayEquals(page.readBytes(), gallery.readBytes())
            assertEquals(0, pruneMissingSavedImageReferences(db.dao()) { SavedImages.presence(app, it) }.removed)
            assertEquals(image, db.dao().savedImage(image.id))
            assertTrue(SavedImages.remove(app, db.dao(), image.id))
            saved = null
            assertFalse(gallery.exists())
            assertNull(db.dao().savedImage(image.id))
        } finally {
            saved?.let { runCatching { SavedImages.delete(app, it) } }
            page.delete()
            db.close()
        }
    }
}
