package app.komori

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.komori.data.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class IndexedDownloadManifestTest {
    @Test fun incompleteManifestCannotCreateOrReplaceAnOfflineCopy() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        app.startupRecovery?.join()
        fun fixtureId() = sourceId("asura", "/comics/manifest-${UUID.randomUUID()}/chapter/1")
        val saved = fixtureId()
        val fresh = fixtureId()
        fun png(color: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            return try {
                bitmap.eraseColor(color)
                ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally { bitmap.recycle() }
        }
        val oldBytes = png(android.graphics.Color.GREEN)
        val newBytes = png(android.graphics.Color.BLUE)
        val revision = AtomicInteger(0)
        val imageRequests = AtomicInteger(0)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val version = revision.get()
            val body = when (path) {
                sourcePath(saved), sourcePath(fresh) -> (0..2).joinToString("") { index ->
                    val url = when {
                        version == 1 && index == 1 -> "data:image/gif;base64,placeholder"
                        version == 2 -> "https://fixture.invalid/new.png"
                        else -> "https://fixture.invalid/$version-$index.png"
                    }
                    if (version == 2 && index == 1) "<img data-page-index='$index' srcset='$url 1x'>"
                    else "<img data-page-index='$index' src='$url'>"
                }.toResponseBody()
                else -> {
                    check(request.url.host == "fixture.invalid" && path.endsWith(".png"))
                    imageRequests.incrementAndGet()
                    (if (version == 0) oldBytes else newBytes).toResponseBody()
                }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body).build()
        }.build()
        val source = Sources(client, client)
        suspend fun download(id: String) = TestListenableWorkerBuilder<ChapterDownloadWorker>(app)
            .setInputData(workDataOf("chapter" to id)).build().download(source)
        try {
            app.dao.putDownload(Download(saved, saved, "Saved", 3, 0, "Queued"))
            app.dao.putDownload(Download(fresh, fresh, "Fresh", 3, 0, "Queued"))
            assertEquals(ListenableWorker.Result.success(), download(saved))
            val oldDirectory = chapterDirectory(app, saved)
            val manifest = oldDirectory.resolve("manifest").readText()
            val savedRow = requireNotNull(app.dao.download(saved))
            assertEquals("Complete", savedRow.state)
            assertEquals(3, savedRow.done)

            revision.set(1)
            imageRequests.set(0)
            app.dao.putDownload(savedRow.copy(state = "Queued"))
            assertEquals(ListenableWorker.Result.failure(), download(saved))
            assertEquals(ListenableWorker.Result.failure(), download(fresh))
            assertEquals(0, imageRequests.get())
            assertEquals("Failed", app.dao.download(saved)?.state)
            assertEquals(3, app.dao.download(saved)?.done)
            assertEquals(3, app.dao.download(saved)?.total)
            assertEquals("Failed", app.dao.download(fresh)?.state)
            assertEquals(0, app.dao.download(fresh)?.done)
            assertFalse(chapterDirectory(app, fresh).resolve("manifest").exists())
            assertEquals(oldDirectory, chapterDirectory(app, saved))
            assertEquals(manifest, oldDirectory.resolve("manifest").readText())
            repeat(3) { assertArrayEquals(oldBytes, pageFile(app, saved, it).readBytes()) }

            revision.set(2)
            app.dao.putDownload(requireNotNull(app.dao.download(saved)).copy(state = "Queued"))
            assertEquals(ListenableWorker.Result.success(), download(saved))
            assertEquals("Complete", app.dao.download(saved)?.state)
            assertEquals(3, app.dao.download(saved)?.done)
            assertEquals(3, app.dao.download(saved)?.total)
            assertNotEquals(oldDirectory, chapterDirectory(app, saved))
            repeat(3) { assertArrayEquals(newBytes, pageFile(app, saved, it).readBytes()) }
        } finally {
            for (id in listOf(saved, fresh)) {
                chapterStorageRoot(app, id).deleteRecursively()
                app.dao.removeDownload(id)
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
