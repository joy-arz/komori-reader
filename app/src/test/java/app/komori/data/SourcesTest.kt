package app.komori.data

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class SourcesTest {
    @Test
    fun idsAreSeparatedAndSafeForDownloadedFiles() {
        val path = "/chaptered.php?manga=7&chapter=1.5"
        val first = sourceId("demonic", path)
        assertNotEquals(first, sourceId("weeb", path))
        assertFalse(first.contains('/'))
        assertEquals(path, sourcePath(first))
        assertEquals("mangadex", sourceKey("a-legacy-uuid"))
        assertEquals(
            listOf("asura", "hive", "weeb", "atsu", "atsuadult", "demonic", "mangadex", "zap", "imhentai", "nhentai", "manhwa18", "manhwa18cc", "manhwadesu", "mangapoi", "komikdewasa"),
            sourceOrder("weeb,weeb,unknown"),
        )
    }

    @Test
    fun warnsOnlyAboutSavedMatchingTitles() {
        val a = Manga("one", "One-Punch Man", "", "")
        val b = Manga("two", "ONE PUNCH MAN", "", "")
        val c = Manga("three", "One Punch Man 2", "", "")
        assertEquals(
            listOf(b),
            duplicateTitles(
                a,
                listOf(a, b, c),
                listOf(Shelf("two", saved = true), Shelf("three", saved = true)),
            ),
        )
        assertTrue(duplicateTitles(a, listOf(b), listOf(Shelf("two", liked = true))).isEmpty())
    }

    @Test
    fun parserExcludesAdsAndPreservesImageOrder() {
        val source = WebSource("demonic", "https://example.com", MangaDex.client())
        val doc =
            Jsoup.parse(
                """<img class="imgholder" src="/ad.jpg"><img class="imgholder" alt="chapter 1 page 1" src="https://cdn.example.com/1.webp"><img class="imgholder" alt="chapter 1 page 2" src="https://cdn.example.com/2.webp"><img src="/avatar.png">""",
                "https://example.com",
            )
        assertEquals(
            listOf("https://cdn.example.com/1.webp", "https://cdn.example.com/2.webp"),
            source.parsePages(doc),
        )
    }

    @Test
    fun numberedDemonicPagesUseOneBasedIndicesWithoutDroppingRepeatedImages() {
        val source = WebSource("demonic", "https://example.com", MangaDex.client())
        fun img(index: Int, src: String) = """<img class="imgholder" alt="Chapter 3.5 Page $index" src="$src">"""
        val same = "https://cdn.example/same.webp"
        val middle = "https://cdn.example/middle.webp"
        assertEquals(
            listOf(same, middle, same),
            source.parsePages(Jsoup.parse(img(3, same) + img(1, same) + img(2, "") + img(2, middle), "https://example.com/reader")),
        )
        for (html in listOf(img(1, same) + img(3, same), img(1, same) + img(2, "") + img(3, same))) {
            assertThrows(ContentFailure::class.java) { source.parsePages(Jsoup.parse(html, "https://example.com/reader")) }
        }
        // Some readers use a generic alt instead of a page number.
        val unnumbered = """<img class="imgholder" alt="page" src="$same">""".repeat(2)
        assertEquals(listOf(same), source.parsePages(Jsoup.parse(unnumbered)))
    }

    @Test
    fun mixedDemonicLabelsCannotHideMissingOrAmbiguousSlots() {
        val source = WebSource("demonic", "https://example.com", MangaDex.client())
        val prefix = """<img class="imgholder" alt="Chapter 3 Page 1" src="https://cdn.example/first.webp">"""
        val suffix = """<img class="imgholder" alt="Chapter 3 Page 3" src="https://cdn.example/last.webp">
            <img class="imgholder" alt="page" src="https://cdn.example/first.webp">"""
        val missing = """<img class="imgholder" alt="Chapter 3 Page 2" src="">"""
        val middle = """<img class="imgholder" alt="Chapter 3 Page 2" src="https://cdn.example/middle.webp">"""
        val unassigned = """<img class="imgholder" alt="page" src="https://cdn.example/unassigned.webp">"""
        fun parse(html: String) = source.parsePages(Jsoup.parse(html, "https://example.com/reader"))

        assertThrows(ContentFailure::class.java) { parse(prefix + missing + suffix) }
        assertThrows(ContentFailure::class.java) { parse(prefix + suffix) }
        assertThrows(ContentFailure::class.java) { parse(prefix + middle + suffix + unassigned) }
        assertEquals(
            listOf("https://cdn.example/first.webp", "https://cdn.example/middle.webp", "https://cdn.example/last.webp"),
            parse(prefix + middle + suffix),
        )
    }

    @Test
    fun demonicBrowseSendsSortAndTagsOnEveryPage() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setBody(
                        """<div class="advanced-element"><a href="/manga/Test" title="Test"><img src="/cover.jpg"></a></div><a href="/advanced.php?list=3">Next</a>"""
                    )
            )
            val source =
                WebSource("demonic", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val page = source.browse("", 2, BrowseFilter("Views", setOf("1", "2")))
            assertTrue(page.hasMore)
            assertEquals("Test", page.titles.single().title)
            val request = server.takeRequest()
            assertEquals("/advanced.php?list=2", request.path)
            assertEquals("POST", request.method)
            assertTrue(request.body.readUtf8().contains("genres%5B%5D=1"))
        }
    }

    @Test
    fun allChaptersRetainedUntilNativeReaderResolvesPageCount() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setBody(
                        """<a class="chplinks" href="/chaptered.php?manga=7&amp;chapter=2">Chapter 2</a><a class="chplinks" href="/chaptered.php?manga=7&amp;chapter=1">Chapter 1</a>"""
                    )
            )
            val source =
                WebSource("demonic", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val chapters = source.chapters(sourceId("demonic", "/manga/Test")).map { it.release() }
            assertEquals(2, chapters.size)
            assertTrue(chapters.all { it.readable && it.pages == -1 })
            assertEquals(
                "1",
                app.komori.domain.ChapterPolicy.start(chapters, null, emptySet(), false)?.number,
            )
        }
    }

    @Test
    fun tagsUseSourceIdentifiers() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody("""<li><input name="genres[]" value="1">Action</li>""")
            )
            val source =
                WebSource("demonic", server.url("/").toString().trimEnd('/'), MangaDex.client())
            assertEquals(listOf(SourceTag("1", "Action")), source.tags())
        }
    }

    @Test
    fun weebUsesFullChapterEndpointAndImageEndpoint() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setBody(
                        """<div x-data="{}"><a href="/chapters/ABC"><span class="flex"><span>Chapter 3</span></span></a></div>"""
                    )
            )
            server.enqueue(
                MockResponse()
                    .setBody(
                        """<section x-data="scroll"><img src="https://cdn.example.com/1.webp"></section>"""
                    )
            )
            val source =
                WebSource("weeb", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val chapters = source.chapters(sourceId("weeb", "/series/ID/Title"))
            assertEquals("/series/ID/full-chapter-list", server.takeRequest().path)
            assertEquals("3", chapters.single().release().number)
            assertEquals(1, source.pages(chapters.single().id).size)
            assertEquals(
                "/chapters/ABC/images?is_prev=False&reading_style=long_strip",
                server.takeRequest().path,
            )
        }
    }

    @Test
    fun weebFileChaptersUseNumericReadingOrder() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setBody(
                        """<div x-data="{}"><a href="/chapters/A"><span class="flex"><span>File 10</span></span></a></div>
                           <div x-data="{}"><a href="/chapters/B"><span class="flex"><span>File 2.5</span></span></a></div>
                           <div x-data="{}"><a href="/chapters/C"><span class="flex"><span>File 2</span></span></a></div>"""
                    )
            )
            val source =
                WebSource("weeb", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val chapters = source.chapters(sourceId("weeb", "/series/ID/Title")).map { it.release() }
            assertEquals(listOf("10", "2.5", "2"), chapters.map { it.number })
            assertEquals(
                listOf("2", "2.5", "10"),
                app.komori.domain.ChapterPolicy.select(chapters, app.komori.domain.ChapterPreferences())
                    .map { it.number },
            )
        }
    }

    @Test
    fun blockedResponseDoesNotReplaceCachedChaptersWithEmptyList() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("<title>Just a moment...</title>"))
            val source =
                WebSource("weeb", server.url("/").toString().trimEnd('/'), MangaDex.client())
            try {
                source.chapters(sourceId("weeb", "/series/ID/Title"))
                fail("Expected access error")
            } catch (_: IOException) {}
        }
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/sources/$name.html")).readText()

    @Test fun zapEnglishPopularityFollowsNumberedPagesWithoutLosingFilters() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = WebSource("zap", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val card = fixture("zap-browse").substringBefore("<a rel=\"next\"")
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/search-results/"))
            server.enqueue(MockResponse().setBody(card + """<nav class="pagination">
                <a href="?page=2">2</a>
            </nav>"""))
            server.enqueue(MockResponse().setBody(card.replace("/gallery/7/", "/gallery/8/") +
                """<nav class="pagination"><a href="http://other.invalid/search/?page=3">3</a>
                    <a href="/tag/other/?page=3">3</a><a href="?page=1">Previous</a></nav>"""))
            val filter = BrowseFilter(sort = "Popular", language = "en")
            val first = source.browse("", 1, filter)
            assertEquals("/gallery/7/", sourcePath(first.titles.single().id))
            assertTrue("Numbered next page must remain loadable", first.hasMore)
            val second = source.browse("", 2, filter)
            assertEquals("/gallery/8/", sourcePath(second.titles.single().id))
            assertFalse("Unrelated links are not pagination", second.hasMore)
            for (page in listOf("1", "2")) {
                val url = server.takeRequest().requestUrl!!
                assertEquals("/search/", url.encodedPath)
                assertEquals(page, url.queryParameter("page"))
                assertEquals("yes", url.queryParameter("filter"))
                assertEquals("1", url.queryParameter("en"))
                assertEquals("1", url.queryParameter("pp"))
                assertNull(url.queryParameter("jp"))
                assertNull(url.queryParameter("lt"))
                if (page == "1") assertEquals("/search-results/", server.takeRequest().requestUrl!!.encodedPath)
            }
        }
    }

    @Test fun zapCatalogSkipsInvalidLinksAndNormalizesSlashVariants() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = WebSource("zap", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val card = fixture("zap-browse").substringAfter("<section class=\"hz-gallery-results\">")
                .substringBefore("</section>")
            server.enqueue(MockResponse().setBody("<section class='hz-gallery-results'>" +
                card.replace("/gallery/7/", "https://foreign.invalid/gallery/4/") +
                card.replace("/gallery/7/", "mailto:bad") +
                card.replace("/gallery/7/", "/gallery/8") +
                card.replace("/gallery/7/", "/gallery/8/") +
                card.replaceFirst("/gallery/7/", "/gallery/9/") + "</section>"))
            val rows = source.browse("", 1, BrowseFilter()).titles
            assertEquals(listOf("/gallery/8/", "/gallery/7/"), rows.map { sourcePath(it.id) })
            assertTrue(rows.first().cover.isNotBlank())
            assertEquals("A mismatched cover must not display another title", "", rows.last().cover)
        }
    }

    @Test
    fun zapUsesGalleryReaderAndCompletePageManifest() = runBlocking {
        MockWebServer().use { server ->
            val source = WebSource("zap", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setBody(fixture("zap-browse")))
            val page = source.browse("", 1, BrowseFilter())
            assertEquals("/?page=1", server.takeRequest().path)
            assertTrue(page.hasMore)
            val title = page.titles.single()
            assertEquals("/gallery/7/", sourcePath(title.id))
            assertEquals("https://cdn.example.com/zap/thumb.jpg", title.cover)
            server.enqueue(MockResponse().setBody(fixture("zap-gallery")))
            val details = source.details(title)
            assertEquals("/gallery/7/", server.takeRequest().path)
            assertEquals("Sample gallery description", details.description)
            assertEquals("https://cdn.example.com/zap/cover.jpg", details.cover)
            server.enqueue(MockResponse().setBody(fixture("zap-gallery")))
            val chapter = source.chapters(title.id).single()
            assertEquals("/gallery/7/", server.takeRequest().path)
            assertNull(chapter.release().number)
            assertEquals("Full gallery", chapter.release().label)
            assertTrue(chapter.release().readable)
            server.enqueue(MockResponse().setBody(fixture("zap-reader")))
            assertEquals(listOf("https://cdn.example.com/zap/1.webp", "https://cdn.example.com/zap/2.webp"), source.pages(chapter.id))
            val request = server.takeRequest()
            assertEquals("/g/7/1/", request.path)
            assertEquals(server.url("/").toString(), request.getHeader("Referer"))
        }
    }

    @Test
    fun imhentaiUsesGalleryReaderAndEveryHtmlPage() = runBlocking {
        MockWebServer().use { server ->
            val source = WebSource("imhentai", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setBody(fixture("imhentai-browse")))
            val page = source.browse("", 1, BrowseFilter())
            assertEquals("/?page=1", server.takeRequest().path)
            assertTrue(page.hasMore)
            val title = page.titles.single()
            assertEquals("https://cdn.example.com/im/thumb.jpg", title.cover)
            server.enqueue(MockResponse().setBody(fixture("imhentai-gallery")))
            val details = source.details(title)
            assertEquals("/gallery/8/", server.takeRequest().path)
            assertEquals("https://cdn.example.com/im/cover.jpg", details.cover)
            assertEquals("Sample gallery description", details.description)
            server.enqueue(MockResponse().setBody(fixture("imhentai-gallery")))
            val chapter = source.chapters(title.id).single()
            assertEquals("/gallery/8/", server.takeRequest().path)
            assertNull(chapter.release().number)
            assertEquals("Full gallery", chapter.release().label)
            assertTrue(chapter.release().readable)
            server.enqueue(MockResponse().setBody(fixture("imhentai-reader")))
            server.enqueue(MockResponse().setBody(fixture("imhentai-reader").replace("image_1", "image_2").replace("/1.webp", "/2.png")))
            assertEquals(listOf("https://cdn.example.com/im/1.webp", "https://cdn.example.com/im/2.png"), source.pages(chapter.id))
            assertEquals("/view/8/1/", server.takeRequest().path)
            assertEquals("/view/8/2/", server.takeRequest().path)
        }
    }

    @Test
    fun gallerySearchKeepsSortAndCategoriesOnLaterPages() = runBlocking {
        for (key in listOf("zap", "imhentai")) {
            MockWebServer().use { server ->
                val source = WebSource(key, server.url("/").toString().trimEnd('/'), MangaDex.client())
                server.enqueue(MockResponse().setBody(fixture("$key-browse")))
                source.browse("sample & title", 2, BrowseFilter("Popular", setOf("m")))
                val request = server.takeRequest()
                val url = checkNotNull(request.requestUrl)
                assertEquals("GET", request.method)
                assertEquals("/search/", url.encodedPath)
                assertEquals("sample & title", url.queryParameter("key"))
                assertEquals("2", url.queryParameter("page"))
                assertEquals("1", url.queryParameter("pp"))
                assertEquals(if (key == "zap") null else "0", url.queryParameter("lt"))
                assertEquals("1", url.queryParameter("m"))
                assertEquals(if (key == "zap") null else "0", url.queryParameter("d"))
                assertEquals("1", url.queryParameter("en"))
                if (key == "zap") assertEquals("yes", url.queryParameter("filter"))
            }
        }
    }

    @Test
    fun incompleteGalleryReadersFailInsteadOfSavingPartialPages() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            server.enqueue(MockResponse().setBody(fixture("zap-reader").replace("data-reader-total=\"2\"", "data-reader-total=\"3\"")))
            try {
                WebSource("zap", base, MangaDex.client()).pages(sourceId("zap", "/g/7/1/"))
                fail("Expected incomplete manifest error")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("Incomplete"))
            }
            server.enqueue(MockResponse().setBody(fixture("imhentai-reader")))
            server.enqueue(MockResponse().setBody(fixture("imhentai-reader")))
            try {
                WebSource("imhentai", base, MangaDex.client()).pages(sourceId("imhentai", "/view/8/1/"))
                fail("Expected repeated reader page error")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("page 2"))
            }
        }
    }

    @Test
    fun imhentaiKeepsTheSameImageAtTwoVerifiedReaderPages() = runBlocking {
        MockWebServer().use { server ->
            val first = fixture("imhentai-reader")
            server.enqueue(MockResponse().setBody(first))
            server.enqueue(MockResponse().setBody(first.replace("image_1", "image_2")))
            val source = WebSource("imhentai", server.url("/").toString().trimEnd('/'), MangaDex.client())
            assertEquals(
                List(2) { "https://cdn.example.com/im/1.webp" },
                source.pages(sourceId("imhentai", "/view/8/1/")),
            )
        }
    }

    @Test
    fun imhentaiRequiresTheUrlToBelongToTheRequestedSlotAndKeepsTheDeclaredCount() = runBlocking {
        val first = fixture("imhentai-reader")
        val second = first.replace("image_1", "image_2")
        val cases = listOf(
            second.replace("value=\"2\"", "value=\"3\""),
            second.replace("src=\"https://cdn.example.com/im/1.webp\"", "src=\"\"") +
                """<img id="gimg" class="image_1" src="https://cdn.example.com/other.webp">""",
        )
        for (invalid in cases) MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(first))
            server.enqueue(MockResponse().setBody(invalid))
            val source = WebSource("imhentai", server.url("/").toString().trimEnd('/'), MangaDex.client())
            try {
                source.pages(sourceId("imhentai", "/view/8/1/"))
                fail("Expected inconsistent ImHentai manifest to fail")
            } catch (_: IOException) {}
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun wellFormedGalleryReaderLinksMustBelongToTheRequestedTitle() = runBlocking {
        val fixtures = listOf(
            Triple("zap", "/gallery/9/", "zap-gallery"),
            Triple("imhentai", "/gallery/9/", "imhentai-gallery"),
            Triple("nhentai", "/g/10/", "nhentai-gallery"),
        )
        for ((key, path, html) in fixtures) MockWebServer().use { server ->
            val source = WebSource(key, server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setBody(fixture(html)))
            try {
                source.chapters(sourceId(key, path))
                fail("Expected a gallery identity failure")
            } catch (e: ContentFailure) {
                assertTrue(e.message.orEmpty().contains("different gallery"))
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun galleryManifestUsesRequestedIdentityAcrossRedirectsAndBackLinks() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val zap = WebSource("zap", base, MangaDex.client())
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/g/7/1/"))
            server.enqueue(MockResponse().setBody(fixture("zap-reader")))
            try {
                zap.pages(sourceId("zap", "/g/8/1/"))
                fail("Expected the final reader URL to be checked")
            } catch (e: ContentFailure) {
                assertTrue(e.message.orEmpty().contains("different gallery"))
            }
            server.enqueue(MockResponse().setBody(
                """<link rel="canonical" href="/gallery/7/">""" + fixture("zap-reader")
            ))
            try {
                zap.pages(sourceId("zap", "/g/8/1/"))
                fail("Expected a declared gallery identity to agree with the reader URL")
            } catch (e: ContentFailure) {
                assertTrue(e.message.orEmpty().contains("different gallery"))
            }
            val nhentai = WebSource("nhentai", base, MangaDex.client())
            server.enqueue(MockResponse().setBody(fixture("nhentai-reader")))
            try {
                nhentai.pages(sourceId("nhentai", "/g/8/1/"))
                fail("Expected a manifest paired with the requested gallery")
            } catch (e: ContentFailure) {
                assertTrue(e.message.orEmpty().contains("requested gallery"))
            }
        }
    }

    @Test
    fun weebOnlyContinuesForTheNextSearchFragment() = runBlocking {
        MockWebServer().use { server ->
            val source = WebSource("weeb", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setBody(fixture("weeb-search-continuation")))
            server.enqueue(MockResponse().setBody(fixture("weeb-search-continuation")))
            server.enqueue(MockResponse().setBody("<button>Search options</button>"))
            assertTrue(source.browse("fixture", 1, BrowseFilter()).hasMore)
            assertFalse(source.browse("fixture", 2, BrowseFilter()).hasMore)
            assertFalse(source.browse("fixture", 3, BrowseFilter()).hasMore)
        }
    }

    @Test
    fun zapStopsQueryingAnExhaustedSupplementalStream() = runBlocking {
        MockWebServer().use { server ->
            val source = WebSource("zap", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setBody(fixture("zap-browse")))
            server.enqueue(MockResponse().setBody("<section class='hz-gallery-results'></section>"))
            server.enqueue(MockResponse().setBody(fixture("zap-browse").replace("/gallery/7/", "/gallery/17/")
                .replace("rel=\"next\"", "").replace("class=\"next\"", "").replace("page=2", "page=1")))
            val owner = Creator(sourceId("zap", "/artist/fixture/"), "Fixture", "artist")
            val one = source.browse("", 1, BrowseFilter(), owner)
            assertTrue(one.hasMore)
            val two = source.browse("", 2, BrowseFilter(), owner, continuation = checkNotNull(one.continuation))
            assertEquals("/gallery/17/", sourcePath(two.titles.single().id))
            assertFalse(two.hasMore)
            assertEquals(3, server.requestCount)
            assertEquals(listOf("/artist/fixture/", "/search/", "/artist/fixture/"),
                List(3) { server.takeRequest().requestUrl!!.encodedPath })
        }
    }

    @Test
    fun galleryKeysPreserveLegacyOrderAndImageReferers() {
        val keys = listOf("zap", "imhentai", "nhentai")
        assertTrue(keys.all { Regex("[a-z0-9]+").matches(it) })
        assertEquals(15, sourceNames.size)
        assertEquals(listOf("asura", "hive", "demonic", "weeb", "atsu", "atsuadult", "mangadex") + keys + listOf("manhwa18", "manhwa18cc", "manhwadesu", "mangapoi", "komikdewasa"),
            sourceOrder("demonic,weeb,comix,mangadex"))
        val sources = Sources(MangaDex.client())
        for ((key, base) in listOf("zap" to "https://hentaizap.com", "imhentai" to "https://imhentai.xxx")) {
            val id = sourceId(key, "/gallery/7/")
            assertEquals("$base/gallery/7/", sourcePageUrl(id))
            assertEquals("$base/", sources.imageRequest("https://cdn.example.com/1.webp", id).header("Referer"))
        }
    }

    @Test
    fun hentaiZapRetriesOnlyTheObservedJpegSiblingForPngManifests() {
        assertEquals(
            "https://m3.hentaizap.com/011/g6w1jvqank/1.jpg?token=keep",
            hentaiZapImageAlternate("https://m3.hentaizap.com/011/g6w1jvqank/1.png?token=keep", "zap"),
        )
        assertNull(hentaiZapImageAlternate("https://m3.hentaizap.com/011/g6w1jvqank/1.jpg", "zap"))
        assertNull(hentaiZapImageAlternate("https://m3.hentaizap.com/011/g6w1jvqank/1t.png", "zap"))
        assertNull(hentaiZapImageAlternate("https://m3.hentaizap.com/011/g6w1jvqank/1.png", "weeb"))
        assertNull(hentaiZapImageAlternate("http://m3.hentaizap.com/011/g6w1jvqank/1.png", "zap"))
        assertNull(hentaiZapImageAlternate("https://m3.hentaizap.com.evil.example/011/g6w1jvqank/1.png", "zap"))
    }

    @Test
    fun nhentaiUsesGalleryReaderAndEmbeddedApiManifest() = runBlocking {
        MockWebServer().use { server ->
            val source = WebSource("nhentai", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setBody(fixture("nhentai-browse")))
            val page = source.browse("", 1, BrowseFilter())
            assertEquals("/?page=1", server.takeRequest().path)
            assertTrue(page.hasMore)
            val title = page.titles.single()
            assertEquals("/g/9/", sourcePath(title.id))
            assertEquals("Sample gallery", title.title)
            assertEquals("https://thumbs.example.com/galleries/90/thumb.webp", title.cover)
            server.enqueue(MockResponse().setBody(fixture("nhentai-gallery")))
            val details = source.details(title)
            assertEquals("/g/9/", server.takeRequest().path)
            assertEquals("[Artist] Sample gallery", details.title)
            assertEquals("Sample gallery description\n\nTags: colour", details.description)
            assertEquals("https://thumbs.example.com/galleries/90/cover.webp.webp", details.cover)
            server.enqueue(MockResponse().setBody(fixture("nhentai-gallery")))
            val chapter = source.chapters(title.id).single()
            assertEquals("/g/9/", server.takeRequest().path)
            assertNull(chapter.release().number)
            assertEquals("Full gallery", chapter.release().label)
            assertTrue(chapter.release().readable)
            server.enqueue(MockResponse().setBody(fixture("nhentai-reader")))
            assertEquals(listOf("https://images.example.com/galleries/90/1.webp", "https://images.example.com/galleries/90/2.webp.webp"), source.pages(chapter.id))
            val request = server.takeRequest()
            assertEquals("/g/9/1/", request.path)
            assertEquals(server.url("/").toString(), request.getHeader("Referer"))
            assertEquals(4, server.requestCount)
            assertEquals("https://nhentai.net/g/9/", sourcePageUrl(title.id))
            assertEquals("https://nhentai.net/", Sources(MangaDex.client())
                .imageRequest("https://images.example.com/galleries/90/1.webp", chapter.id).header("Referer"))
        }
    }

    @Test
    fun nhentaiSearchUsesVerifiedQueryField() = runBlocking {
        MockWebServer().use { server ->
            val source = WebSource("nhentai", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setBody(fixture("nhentai-browse")))
            source.browse("sample & title", 2, BrowseFilter("Latest"))
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/search/", request.requestUrl!!.encodedPath)
            assertEquals("sample & title", request.requestUrl!!.queryParameter("q"))
            assertEquals("2", request.requestUrl!!.queryParameter("page"))
            assertTrue(Sources(MangaDex.client()).sorts("nhentai").contains("Popular all time"))
        }
    }

    @Test fun nhentaiSeparatesVerificationFromCatalogParsingAndSkipsMalformedCards() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = WebSource("nhentai", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge"))
            assertTrue(runCatching { source.browse("", 1, BrowseFilter()) }.exceptionOrNull() is SourceVerificationRequired)
            server.enqueue(MockResponse().setBody("""
                <div class="gallery"><a class="cover" href="mailto:broken"><div class="caption">Invalid</div></a></div>
                <div class="gallery"><a class="cover" href="https://foreign.example/g/7/"><div class="caption">Foreign</div></a></div>
                <div class="gallery"><a class="cover" href="/g/9"><img src="data:image/png;base64,a" data-src="https://images.example/thumb.webp"><div class="caption">Sample</div></a></div>
                <div class="gallery"><a class="cover" href="/g/9/"><div class="caption">Duplicate</div></a></div>
                <div class="gallery"><a class="cover" href="/g/10/"><div class="caption">No cover yet</div></a></div>
                <div class="pagination"><a class="next" href="https://foreign.example/?page=2">Next</a></div>
            """.trimIndent()))
            val page = source.browse("", 1, BrowseFilter())
            assertEquals(listOf("/g/9/", "/g/10/"), page.titles.map { sourcePath(it.id) })
            assertEquals("https://images.example/thumb.webp", page.titles.first().cover)
            assertFalse(page.hasMore)
        }
    }

    @Test fun nhentaiFacetsRequireTheSameNextPageAndDetailsKeepUsableCovers() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = WebSource("nhentai", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val filter = BrowseFilter(facetPath = "/artist/example/")
            val gallery = """<div class="gallery"><a class="cover" href="/g/9/"><img src="https://images.example/thumb.jpg"><div class="caption">Sample</div></a></div>"""
            server.enqueue(MockResponse().setBody(gallery + """
                <a rel="next" href="https://foreign.example/artist/example/?page=2">Foreign</a>
                <a rel="next" href="/artist/example/?page=3">Wrong number</a>
                <a rel="next" href="/artist/other/?page=2">Wrong listing</a>
                <a rel="next" aria-disabled="true" href="/artist/example/?page=2">Disabled</a>
            """))
            val page = source.browse("", 1, filter)
            assertFalse(page.hasMore)
            server.enqueue(MockResponse().setBody(gallery + """<a rel="next" href="/artist/example/?page=2">Next</a>"""))
            assertTrue(source.browse("", 1, filter).hasMore)
            val book = page.titles.single()
            fun details(extra: String) = source.parseDetails(book, Jsoup.parse(
                """<div id="cover"><img src="data:image/png;base64,AA==" $extra></div>""", "https://nhentai.net/g/9/"))
            assertEquals(book.cover, details("").cover)
            assertEquals("https://images.example/full.jpg", details("""data-lazy-src="https://images.example/full.jpg"""").cover)
        }
    }

    @Test
    fun nhentaiRejectsIncompleteAndMismatchedManifests() {
        val source = WebSource("nhentai", "https://example.com", MangaDex.client())
        val valid = fixture("nhentai-reader")
        val escaped = JSONObject(checkNotNull(Jsoup.parse(valid)
            .selectFirst("script[data-url=/api/v2/galleries/9]")).data())
        val payload = JSONObject(escaped.getString("body"))
        val invalid = listOf(
            "Incomplete" to JSONObject(escaped.toString()).put("body", JSONObject(payload.toString()).put("num_pages", 3).toString()),
            "identity does not match" to JSONObject(escaped.toString()).put("body", JSONObject(payload.toString()).put("id", 10).toString()),
            "Invalid Nhentai page path" to JSONObject(escaped.toString()).put("body", JSONObject(payload.toString()).put("media_id", "91").toString()),
            "unavailable" to JSONObject(escaped.toString()).put("status", 403),
        )
        for ((message, manifest) in invalid) {
            val d = Jsoup.parse(valid, "https://example.com/g/9/1/")
            d.selectFirst("script[data-url=/api/v2/galleries/9]")!!.html(manifest.toString())
            try {
                source.parsePages(d)
                fail("Expected invalid manifest error")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains(message))
            }
        }
        val missing = Jsoup.parse(valid, "https://example.com/g/9/1/")
        missing.select("script[data-url=/api/v2/galleries/9]").remove()
        try {
            source.parsePages(missing)
            fail("Expected missing manifest error")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("No page manifest"))
        }
    }
}
