package app.komori

import android.graphics.Rect
import android.graphics.drawable.Animatable
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import app.komori.ui.WebtoonStripCache
import app.komori.ui.CompatibleBitmapDecoder
import app.komori.ui.CompatibleRegionDecoder
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class ImageFormatsTest {
    @Test fun rasterFormatsDecodeFromExtensionlessFilesAndGifRemainsAnimated() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext.applicationContext as KomoriApp
        for ((name, mime) in listOf("animated.gif" to "image/gif", "sample.bmp" to "image/bmp",
            "sample.webp" to "image/webp", "sample.png" to "image/png", "sample.jpg" to "image/jpeg")) {
            val file = File.createTempFile("format-", ".img", app.cacheDir)
            try {
                instrument.context.assets.open("images/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
                val info = requireNotNull(ImageFormats.info(file))
                assertEquals(32, info.width); assertEquals(64, info.height)
                assertEquals(mime, info.mime)
                assertTrue(validImage(file)); assertTrue(decodableImage(file))
                assertNotNull(ImageFormats.exportExtension(mime))
                val region = ImageFormats.region(file, Rect(0, 16, 32, 48), 1)
                assertEquals(32, region.width); assertEquals(32, region.height); region.recycle()
                val paged = CompatibleRegionDecoder()
                try {
                    assertEquals(android.graphics.Point(32, 64), paged.init(app, android.net.Uri.fromFile(file)))
                    assertTrue(paged.isReady())
                    for (top in listOf(0, 32)) {
                        val tile = paged.decodeRegion(Rect(0, top, 32, top + 32), 1)
                        assertEquals(32, tile.width); assertEquals(32, tile.height); tile.recycle()
                    }
                } finally { paged.recycle() }
                assertFalse(paged.isReady())
                val strip = WebtoonStripCache.load(file, 0, 32, 32, 32)
                assertEquals(32, strip.height)
                if (name.endsWith("gif")) {
                    assertTrue(info.animated)
                    val result = app.imageLoader.execute(ImageRequest.Builder(app).data(file).size(32, 64).build())
                    assertTrue(result is SuccessResult)
                    assertTrue((result as SuccessResult).drawable is Animatable)
                }
            } finally { file.delete() }
        }
    }

    @Test fun avifOnlyAtsumaruPageTransfersAndRendersInBothReaders() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext
        // Synthetic: avifenc -y 444 -d 8 --cicp 1/13/6 sample.png sample-444.avif
        val bytes = instrument.context.assets.open("images/sample-444.avif").use { it.readBytes() }
        val calls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val avif = request.url.encodedPath.endsWith(".avif")
            synchronized(calls) { calls.add(request.url.encodedPath) }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (avif) 200 else 404).message("Fixture")
                .body(if (avif) bytes.toResponseBody() else ByteArray(0).toResponseBody()).build()
        }.build()
        val file = File.createTempFile("atsu-avif-", ".img", app.cacheDir)
        try {
            Sources(client).transferPage(
                sourceId("atsuadult", "/read/fixture/chapter1"),
                "https://cdn.atsu.moe/static/pages/fixture/page.avif",
                file,
            )
            assertEquals(listOf("/static/pages/fixture/page.avif"), calls)
            val info = requireNotNull(ImageFormats.info(file))
            assertEquals(32, info.width)
            assertEquals(64, info.height)
            assertEquals("image/avif", info.mime)
            assertTrue(decodableImage(file))
            val uri = android.net.Uri.fromFile(file)
            val full = CompatibleBitmapDecoder().decode(app, uri)
            try {
                assertEquals(32, full.width)
                assertEquals(64, full.height)
                assertTrue(android.graphics.Color.red(full.getPixel(8, 16)) > 200)
            } finally { full.recycle() }
            val paged = CompatibleRegionDecoder()
            try {
                assertEquals(android.graphics.Point(32, 64), paged.init(app, uri))
                val tile = paged.decodeRegion(Rect(0, 16, 32, 48), 2)
                try {
                    assertEquals(16, tile.width)
                    assertEquals(16, tile.height)
                    assertTrue(android.graphics.Color.red(tile.getPixel(8, 8)) > 200)
                } finally { tile.recycle() }
            } finally { paged.recycle() }
            val strip = WebtoonStripCache.load(file, 16, 48, 32, 32)
            assertEquals(32, strip.width)
            assertEquals(32, strip.height)
            assertTrue(android.graphics.Color.red(strip.getPixel(8, 8)) > 200)
        } finally {
            file.delete()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun demonicUsesOneAdvertisedAlternateForInvalidContentButNeverForVerification() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bytes = instrument.context.assets.open("images/sample.png").use { it.readBytes() }
        for ((source, host, status, expectedCalls) in listOf(
            listOf("demonic", "cdn.demoniclibs.com", "200", "2"),
            listOf("demonic", "cdn.demoniclibs.com", "403", "1"),
            listOf("demonic", "other.example", "200", "1"),
            listOf("weeb", "cdn.demoniclibs.com", "200", "1"),
            listOf("demonic", "cdn.demoniclibs.com", "challenge", "1"),
        )) {
            val calls = mutableListOf<Request>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                synchronized(calls) { calls.add(chain.request()) }
                val alternate = chain.request().url.host == "cdn.librarydm.com"
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(if (alternate || status == "challenge") 200 else status.toInt()).message("Fixture")
                    .body(if (alternate) bytes.toResponseBody() else if (status == "challenge") "<html><script src=\"/cdn-cgi/challenge-platform/check\"></script></html>".toResponseBody() else ByteArray(0).toResponseBody()).build()
            }.build()
            val file = File.createTempFile("cdn-fallback-", ".img", instrument.targetContext.cacheDir)
            try {
                try { Sources(client).transferPage(sourceId(source, "/fixture"), "https://$host/series/202/17.jpeg", file)
                    if (expectedCalls != "2") fail("Invalid primary response must fail without an alternate")
                }
                catch (failure: SourceRequestFailure) {
                    assertEquals(1, expectedCalls.toInt()); assertFalse(file.exists())
                    if (status == "403" || status == "challenge") assertTrue(requiresSourceAction(failure))
                }
                assertEquals(expectedCalls.toInt(), calls.size)
                if (expectedCalls == "2") {
                    assertTrue(validImage(file))
                    assertEquals("cdn.librarydm.com", calls.last().url.host)
                    assertEquals(calls.first().url.encodedPath, calls.last().url.encodedPath)
                    assertEquals("https://demonicscans.org/", calls.last().header("Referer"))
                }
            } finally { file.delete(); client.dispatcher.executorService.shutdown() }
        }
    }

    @Test fun manhwa18FallbackUsesFinalRedirectedHostAndSavesOneValidPage() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bytes = instrument.context.assets.open("images/sample.png").use { it.readBytes() }
        val calls = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            synchronized(calls) { calls.add(request) }
            when (request.url.host) {
                "www.manhwa18.com" -> {
                    // OkHttp exposes a followed redirect as response.request; model that final URL.
                    val finalRequest =
                        request.newBuilder()
                            .url("https://cdn.manhwa18.com/series/202/17.jpeg?token=fixture")
                            .build()
                    synchronized(calls) { calls.add(finalRequest) }
                    Response.Builder().request(finalRequest).protocol(Protocol.HTTP_1_1).code(526)
                        .message("Origin certificate").body(ByteArray(0).toResponseBody()).build()
                }
                "min.manhwa18.net" ->
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(bytes.toResponseBody()).build()
                else -> throw AssertionError("Unexpected image host ${request.url.host}")
            }
        }.build()
        val file = File.createTempFile("manhwa-fallback-", ".img", instrument.targetContext.cacheDir)
        try {
            Sources(client).transferPage(
                sourceId("manhwa18", "/manga/fixture/chap-1"),
                "https://www.manhwa18.com/series/202/17.jpeg?token=fixture",
                file,
            )
            assertTrue(validImage(file))
            assertEquals(
                listOf("www.manhwa18.com", "cdn.manhwa18.com", "min.manhwa18.net"),
                calls.map { it.url.host },
            )
            assertEquals("/series/202/17.jpeg", calls.last().url.encodedPath)
            assertEquals("token=fixture", calls.last().url.query)
            assertEquals("https://manhwa18.com/", calls.last().header("Referer"))
        } finally {
            file.delete()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun atsumaruKeepsPublishedAvifAndRetriesWebpOnlyWhenThePageFails() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bytes = instrument.context.assets.open("images/sample.png").use { it.readBytes() }
        for ((primary, expectedCalls) in listOf("valid" to 1, "unreadable" to 2, "missing" to 2)) {
            val calls = mutableListOf<Request>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                synchronized(calls) { calls.add(request) }
                val extension = request.url.encodedPath.substringAfterLast('.')
                when {
                    extension == "avif" && primary == "missing" ->
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(404).message("Missing")
                            .body(ByteArray(0).toResponseBody()).build()
                    extension == "avif" && primary == "unreadable" ->
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Invalid")
                            .body("not an image".toResponseBody()).build()
                    extension == "avif" || extension == "webp" ->
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(bytes.toResponseBody()).build()
                    else -> throw AssertionError("Unexpected image format $extension")
                }
            }.build()
            val file = File.createTempFile("atsu-format-", ".img", instrument.targetContext.cacheDir)
            try {
                Sources(client).transferPage(
                    sourceId("atsu", "/read/book1/chapter1"),
                    "https://cdn.atsu.moe/static/pages/book1/8f6056dc8add0a00.avif",
                    file,
                )
                assertTrue(validImage(file))
                assertEquals(expectedCalls, calls.size)
                assertEquals("avif", calls.first().url.encodedPath.substringAfterLast('.'))
                if (expectedCalls == 2) {
                    assertEquals("webp", calls.last().url.encodedPath.substringAfterLast('.'))
                    assertEquals(calls.first().url.encodedPath.substringBeforeLast('.'), calls.last().url.encodedPath.substringBeforeLast('.'))
                }
                assertEquals("https://atsu.moe/", calls.last().header("Referer"))
            } finally {
                file.delete()
                client.dispatcher.executorService.shutdown()
            }
        }
    }

    @Test fun hentaiZapPublishedPngUsesTheActualJpegOnlyWhenMissingOrUnreadable() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bytes = instrument.context.assets.open("images/sample.png").use { it.readBytes() }
        for ((primary, expectedCalls) in listOf("valid" to 1, "unreadable" to 2, "missing" to 2)) {
            val calls = mutableListOf<Request>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                synchronized(calls) { calls.add(request) }
                val extension = request.url.encodedPath.substringAfterLast('.')
                when {
                    extension == "png" && primary == "missing" ->
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(404).message("Missing")
                            .body(ByteArray(0).toResponseBody()).build()
                    extension == "png" && primary == "unreadable" ->
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Invalid")
                            .body("not an image".toResponseBody()).build()
                    extension == "png" || extension == "jpg" ->
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(bytes.toResponseBody()).build()
                    else -> throw AssertionError("Unexpected image format $extension")
                }
            }.build()
            val file = File.createTempFile("zap-format-", ".img", instrument.targetContext.cacheDir)
            try {
                Sources(client).transferPage(
                    sourceId("zap", "/g/432955/1/"),
                    "https://m3.hentaizap.com/011/g6w1jvqank/1.png",
                    file,
                )
                assertTrue(validImage(file))
                assertEquals(expectedCalls, calls.size)
                assertEquals("png", calls.first().url.encodedPath.substringAfterLast('.'))
                if (expectedCalls == 2) {
                    assertEquals("jpg", calls.last().url.encodedPath.substringAfterLast('.'))
                    assertEquals(calls.first().url.encodedPath.substringBeforeLast('.'), calls.last().url.encodedPath.substringBeforeLast('.'))
                }
                assertEquals("https://hentaizap.com/", calls.last().header("Referer"))
            } finally {
                file.delete()
                client.dispatcher.executorService.shutdown()
            }
        }
    }

    @Test fun manhwa18ccRetriesA505ImageOverTheCompatibilityClient() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bytes = instrument.context.assets.open("images/sample.png").use { it.readBytes() }
        val calls = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val number = synchronized(calls) { calls.add(request); calls.size }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (number == 1) 505 else 200).message("Fixture")
                .body(if (number == 1) ByteArray(0).toResponseBody() else bytes.toResponseBody()).build()
        }.build()
        val file = File.createTempFile("manhwa-505-", ".img", instrument.targetContext.cacheDir)
        try {
            Sources(client).transferPage(
                sourceId("manhwa18cc", "/webtoon/fixture/chapter-1"),
                "https://img02.manhwa18.cc/uploads/4411/19/1-c8fcf.jpg",
                file,
            )
            assertTrue(validImage(file))
            assertEquals(2, calls.size)
            assertEquals(calls.first().url, calls.last().url)
            assertEquals("https://manhwa18.cc/", calls.last().header("Referer"))
        } finally {
            file.delete()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun alternateCdnPreservesVerificationCooldownTlsAndStorageActions() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val until = System.currentTimeMillis() + 60000
        for (failure in listOf(SourceVerificationRequired("source"), SourceHttpException(429, "source", until),
            javax.net.ssl.SSLHandshakeException("Fixture TLS failure"), StorageFailure("Fixture storage failure"))) {
            val calls = java.util.concurrent.atomic.AtomicInteger()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                calls.incrementAndGet()
                if (chain.request().url.host == "cdn.librarydm.com") throw failure
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Empty primary")
                    .body(ByteArray(0).toResponseBody()).build()
            }.build()
            val file = File.createTempFile("alternate-policy-", ".img", app.cacheDir)
            try {
                try { Sources(client).transferPage(sourceId("demonic", "/fixture"), "https://cdn.demoniclibs.com/page.jpeg", file); fail("Must surface alternate failure") }
                catch (wrapped: SourceRequestFailure) {
                    assertSame(failure, wrapped.failure)
                    assertEquals(failureKind(failure), failureKind(wrapped))
                    assertEquals(requiresSourceAction(failure), requiresSourceAction(wrapped))
                    assertEquals(retryAtMillis(failure), retryAtMillis(wrapped))
                }
                assertEquals(2, calls.get()); assertFalse(file.exists())
            } finally { file.delete(); client.dispatcher.executorService.shutdown() }
        }
    }

    @Test fun emptySuccessAndHtmlAreRejectedWithoutKeepingBadPage() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        for ((body, message) in listOf("" to "empty image", "<html>not an image</html>" to "unsupported or damaged")) {
            val file = File.createTempFile("bad-format-", ".img", app.cacheDir)
            val client = OkHttpClient.Builder().addInterceptor { chain -> Response.Builder().request(chain.request())
                .protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build() }.build()
            try {
                try { transferImage(client, Request.Builder().url("https://fixture.example/page.jpeg").build(), file); fail("Must reject invalid page") }
                catch (error: ContentFailure) { assertTrue(error.message.orEmpty().contains(message)) }
                assertFalse(file.exists())
            } finally { file.delete(); client.dispatcher.executorService.shutdown() }
        }
    }
}
