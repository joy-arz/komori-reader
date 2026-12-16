package app.komori.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ManhwaSourceTest {
    @Test fun unindexedReaderDoesNotInferPageNumbersFromFilenames() {
        for ((key, attrs) in listOf("manhwa18" to "id='chapter-content'", "manhwa18cc" to "class='read-content'")) {
            val source = ManhwaSource(key, "https://source.example", MangaDex.client())
            val doc = Jsoup.parse("""
                <img src='https://ads.example/ad.jpg'>
                <div $attrs>
                    <img data-src='https://cdn.example/3.jpg'>
                    <img data-src='https://cdn.example/1.jpg'>
                    <img data-src='https://cdn.example/1.jpg'>
                </div>
            """)
            assertEquals(listOf("https://cdn.example/3.jpg", "https://cdn.example/1.jpg"), source.parsePages(doc))
        }
    }

    private fun comCard(slug: String = "fixture") = """<div class='thumb-item-flow'><div class='lazy-bg' data-bg='https://cdn.example/cover.jpg'></div><h4 class='series-title'><a href='/manga/$slug'>Fixture $slug</a></h4></div>"""
    private fun ccCard(slug: String = "fixture") = """<div class='page-item-detail'><h3><a href='/webtoon/$slug'>Fixture $slug</a></h3><img src='/placeholder.gif' data-src='https://cdn.example/cover.jpg'></div>"""

    @Test fun comFiltersChaptersAndLazyReaderImagesRoundTrip() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val source = ManhwaSource("manhwa18", base, MangaDex.client())
            server.enqueue(MockResponse().setBody(comCard() + "<div class='pagination_wrap'><a class='next'>Next</a></div>"))
            val page = source.browse("fixture", 3, BrowseFilter("Views", setOf("59"), language = "en", category = "26", status = "completed"))
            val url = server.takeRequest().requestUrl!!
            assertEquals("/tim-kiem", url.encodedPath)
            assertEquals("fixture", url.queryParameter("q"))
            assertEquals("top", url.queryParameter("sort"))
            assertEquals("3", url.queryParameter("page"))
            assertEquals(setOf("59", "26"), url.queryParameter("accept_genres")!!.split(',').toSet())
            assertEquals("3", url.queryParameter("status"))
            val book = page.titles.single()
            assertEquals("https://cdn.example/cover.jpg", book.cover)
            assertTrue(page.hasMore)
            server.enqueue(MockResponse().setBody("""<ul class='list-chapters'><a href='/manga/fixture/chapter-1' title='Chapter 1'>Read</a><a href='https://evil.example/manga/fixture/chapter-2'>Injected</a></ul>"""))
            val chapter = source.chapters(book.id).single().release()
            assertEquals("1", chapter.number)
            assertEquals("en", chapter.language)
            server.enqueue(MockResponse().setBody("""<img src='https://ad.example/ad.jpg'><div id='chapter-content'><img class='lazy' data-src='https://cdn.example/1.jpg'><img data-src='https://cdn.example/2.jpg'></div>"""))
            assertEquals(listOf("https://cdn.example/1.jpg", "https://cdn.example/2.jpg"), source.pages(chapter.id))
        }
    }

    @Test fun ccKeepsCanonicalPathsLazyImagesAndRawLanguageSeparate() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val source = ManhwaSource("manhwa18cc", base, MangaDex.client())
            server.enqueue(MockResponse().setBody(ccCard() + ccCard("fixture-raw")))
            val page = source.browse("", 2, BrowseFilter(language = "ko"))
            assertEquals("/raw/2", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals("/webtoon/fixture-raw", sourcePath(page.titles.single().id))
            assertEquals(2, page.paginationIds.size)
            server.enqueue(MockResponse().setBody("<ul class='row-content-chapter'><li><a href='/webtoon/fixture-raw/chapter-2'>Chapter 2</a></li></ul>"))
            assertEquals("ko", source.chapters(page.titles.single().id).single().release().language)
            assertEquals(listOf("https://cdn.example/page.webp"), source.parsePages(Jsoup.parse("""<div class='read-content'><img src='https://cdn.example/placeholder.gif' data-src='https://cdn.example/page.webp'></div><img src='https://ad.example/ad.png'>""", base)))
        }
    }

    @Test fun ccRetriesHttp505WithACompatibleProtocolAndKeepsTheManifestReadable() = runBlocking {
        MockWebServer().use { server ->
            val source = ManhwaSource("manhwa18cc", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setResponseCode(505))
            server.enqueue(MockResponse().setBody(ccCard()))
            val page = source.browse("", 1, BrowseFilter())
            assertEquals("Fixture fixture", page.titles.single().title)
            assertEquals(2, server.requestCount)
            assertEquals(server.url("/webtoons/1?orderby=").encodedPath, server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun ccSearchRefinesMetadataWithoutLosingPaginationOnEmptyMatches() = runBlocking {
        MockWebServer().use { server ->
            val source = ManhwaSource("manhwa18cc", server.url("/").toString().trimEnd('/'), MangaDex.client())
            server.enqueue(MockResponse().setBody(ccCard() + "<div id='blog-pager'><li class='next'><a>Next</a></li></div>"))
            server.enqueue(MockResponse().setBody("""<div class='genres-content'><a href='/webtoon-genre/romance'>Romance</a></div>"""))
            val page = source.browse("a'b", 4, BrowseFilter(tags = setOf("/webtoon-genre/action")))
            assertTrue(page.titles.isEmpty())
            assertTrue(page.hasMore)
            assertEquals(1, page.paginationIds.size)
            assertEquals("a’b", server.takeRequest().requestUrl!!.queryParameter("q"))
            assertEquals("/webtoon/fixture", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun ccCanonicalizesOnlyValidGenreLinksAndPaginatesEitherSlashVariant() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val source = ManhwaSource("manhwa18cc", base, MangaDex.client())
            val links = """
                <a href='/webtoon-genre/action/'>Action</a><a href='/webtoon-genre/action'>Action</a>
                <a href='https://foreign.example/webtoon-genre/foreign/'>Foreign</a>
                <a href='/webtoon-genre/wrong/nested'>Nested</a><a href='/genre/action/'>Wrong site route</a>
            """.trimIndent()
            server.enqueue(MockResponse().setBody(links))
            assertEquals(listOf(SourceTag("/webtoon-genre/action", "Action")), source.tags())
            assertEquals("/", server.takeRequest().requestUrl!!.encodedPath)
            for ((index, id) in listOf("/webtoon-genre/action/", "/webtoon-genre/action").withIndex()) {
                server.enqueue(MockResponse().setBody(ccCard() + if (index == 0) "<ul id='blog-pager'><li class='next'><a>Next</a></li></ul>" else ""))
                val page = source.browse("", index + 1, BrowseFilter(tags = setOf(id)))
                assertEquals("/webtoon/fixture", sourcePath(page.titles.single().id))
                assertEquals(index == 0, page.hasMore)
                assertEquals("/webtoon-genre/action/${index + 1}", server.takeRequest().requestUrl!!.encodedPath)
            }
            for (invalid in listOf("/webtoon-genre/action/nested/", "https://foreign.example/webtoon-genre/action/",
                "/genre/action/", "/webtoon-genre/%2e%2e/", "/webtoon-genre/action\\other")) {
                server.enqueue(MockResponse().setBody(""))
                val malformed = BrowseFilter(tags = setOf(invalid))
                assertTrue(invalid, runCatching { source.browse("fixture", 1, malformed) }.exceptionOrNull() is IllegalArgumentException)
            }
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun comDetailGenreUsesNumericBrowseIdForBothLegacySlashVariants() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val source = ManhwaSource("manhwa18", base, MangaDex.client())
            val catalog = """<span data-genre-id='83'>Sci-Fi</span><a data-genre-id='83' href='/genre/Science-Fiction/'></a>"""
            val title = Manga(sourceId("manhwa18", "/manga/fixture"), "Fixture", "", "")
            for (suffix in listOf("/", "")) {
                val detail = """<div class='series-information'><a href='/genre/Science-Fiction$suffix'>Sci-Fi</a>
                    <a href='/genre/Science-Fiction/'>Sci-Fi</a></div>"""
                server.enqueue(MockResponse().setBody(detail))
                server.enqueue(MockResponse().setBody(catalog))
                server.enqueue(MockResponse().setBody(comCard()))
                val cold = ManhwaSource("manhwa18", base, MangaDex.client())
                val tag = cold.details(title).metadata().single()
                assertEquals("/genre/Science-Fiction", tag.id)
                val saved = SavedSearch("fixture", "Sci-Fi", NavigationState(tab = 1, source = "manhwa18",
                    filter = BrowseFilter(tags = setOf(tag.id, "/genre/Science-Fiction$suffix"))))
                val restored = savedSearches(savedSearchJson(listOf(saved))).single()
                assertEquals(saved, restored)
                val result = source.browse("", 1, restored.navigation.filter)
                assertEquals(title.id, result.titles.single().id)
                assertEquals("/manga/fixture", server.takeRequest().requestUrl!!.encodedPath)
                val lookup = server.takeRequest().requestUrl!!
                assertEquals("/tim-kiem", lookup.encodedPath)
                assertNull(lookup.queryParameter("accept_genres"))
                assertEquals("83", server.takeRequest().requestUrl!!.queryParameter("accept_genres"))
                assertEquals("83", source.parseDetails(Jsoup.parse(detail, base), title).metadata().single().id)
                server.enqueue(MockResponse().setBody(catalog))
                val options = source.tags()
                assertEquals(listOf("83"), options.map { it.id })
                assertEquals(setOf("83"), selectedBrowseTagIds("manhwa18", restored.navigation.filter.tags, options))
                server.takeRequest()
            }
        }
    }

    @Test fun cloudflareOriginCertificateFailuresRetryTheWwwHost() = runBlocking {
        MockWebServer().use { server ->
            val client = MangaDex.client().newBuilder()
                .dns(object : okhttp3.Dns {
                    override fun lookup(hostname: String) = listOf(java.net.InetAddress.getByName("127.0.0.1"))
                })
                .build()
            val source = ManhwaSource("manhwa18", "http://manhwa18.com:${server.port}", client)
            server.enqueue(MockResponse().setResponseCode(526).setBody("<html>origin certificate</html>"))
            server.enqueue(MockResponse().setBody("<div class='series-name'><a>Overgeared</a></div>"))
            val book = source.details(Manga(sourceId("manhwa18", "/manga/fixture"), "Old", "", ""))
            assertEquals("Overgeared", book.title)
            assertEquals("manhwa18.com:${server.port}", server.takeRequest().getHeader("Host"))
            val retry = server.takeRequest()
            assertEquals("www.manhwa18.com:${server.port}", retry.getHeader("Host"))
            assertEquals("/manga/fixture", retry.requestUrl!!.encodedPath)
        }
    }

    @Test fun wwwFallbackKeepsRelativeLinksAndReportsActionableFailures() = runBlocking {
        MockWebServer().use { server ->
            val client = MangaDex.client().newBuilder().dns(object : okhttp3.Dns {
                override fun lookup(hostname: String) = listOf(java.net.InetAddress.getByName("127.0.0.1"))
            }).build()
            val source = ManhwaSource("manhwa18", "http://manhwa18.com:${server.port}", client)
            server.enqueue(MockResponse().setResponseCode(526))
            server.enqueue(MockResponse().setBody(comCard()))
            val title = source.browse("", 1, BrowseFilter()).titles.single()
            server.enqueue(MockResponse().setResponseCode(526))
            server.enqueue(MockResponse().setBody(
                """<ul class='list-chapters'><a href='fixture/chapter-1'>Chapter 1</a></ul>"""
            ))
            assertEquals("/manga/fixture/chapter-1", sourcePath(source.chapters(title.id).single().id))
            server.enqueue(MockResponse().setResponseCode(526))
            server.enqueue(MockResponse().setBody("<title>Just a moment</title>"))
            try {
                source.details(title)
                fail("Expected verification to be reported from the approved alias")
            } catch (e: SourceVerificationRequired) {
                assertEquals("manhwa18", e.source)
            }
        }
    }

    @Test fun ccRefinementKeepsVerifiedMatchesAndRetriesOnlyUncertainRows() = runBlocking {
        MockWebServer().use { server ->
            var retry = false
            val valid = """<div class="genres-content"><a href="/webtoon-genre/action">Action</a></div>"""
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                    "/search" -> MockResponse().setBody(ccCard("good") + ccCard("temporary") + ccCard("malformed"))
                    "/webtoon/good" -> MockResponse().setBody(valid)
                    "/webtoon/temporary" -> if (retry) MockResponse().setBody(valid) else MockResponse().setResponseCode(404)
                    "/webtoon/malformed" -> MockResponse().setBody("""<div class="genres-content"><a href="/unknown">Action</a></div>""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val source = ManhwaSource("manhwa18cc", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val filter = BrowseFilter(tags = setOf("/webtoon-genre/action/"))
            val page = source.browse("fixture", 1, filter)
            assertEquals(listOf("/webtoon/good"), page.titles.map { sourcePath(it.id) })
            assertEquals(listOf("/webtoon/temporary", "/webtoon/malformed"), page.incompleteMetadata.map { sourcePath(it.id) })
            assertEquals(3, page.paginationIds.size)
            retry = true
            val recovered = source.refineMetadata(BrowsePage(page.incompleteMetadata, false), filter, "fixture")
            assertEquals(listOf("/webtoon/temporary"), recovered.titles.map { sourcePath(it.id) })
            assertEquals(listOf("/webtoon/malformed"), recovered.incompleteMetadata.map { sourcePath(it.id) })
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun wwwFallbackAppliesOnlyToManhwa18Origins() {
        assertEquals("https://www.manhwa18.com/manga/x", manhwaWwwUrl("https://manhwa18.com/manga/x"))
        assertEquals("https://www.manhwa18.cc/webtoon/x", manhwaWwwUrl("https://manhwa18.cc/webtoon/x"))
        assertNull(manhwaWwwUrl("https://min.manhwa18.net/x"))
        assertNull(manhwaWwwUrl("https://cdn.pornwa.club/x"))
    }

    @Test fun legacyCdnImageHostsUseOnlyVerifiedReplacements() {
        assertEquals(
            "https://min.manhwa18.net/chapters/manga/chapters/chap-106/1.jpg",
            manhwaImageFallback("https://cdn.manhwa18.com/chapters/manga/chapters/chap-106/1.jpg", "manhwa18"),
        )
        assertEquals(
            "https://min.manhwa18.net/manhwa18/vnwa/chapters/99597/1.png",
            manhwaImageFallback("https://cdn.manhwa18.net/manhwa18/vnwa/chapters/99597/1.png", "manhwa18"),
        )
        assertEquals(
            "https://www.manhwa18.com/1.jpg",
            manhwaImageFallback("https://manhwa18.com/1.jpg", "manhwa18"),
        )
        assertNull(manhwaImageFallback("https://cdn.manhwa18.com/chapters/1.jpg", "manhwa18cc"))
        assertNull(manhwaImageFallback("https://img33.manhwa18.cc/chapters/1.jpg", "manhwa18cc"))
        assertNull(manhwaImageFallback("https://cdn.pornwa.club/1.jpg", "manhwa18"))
        assertNull(manhwaImageFallback("http://cdn.manhwa18.com/chapters/1.jpg", "manhwa18"))
        assertNull(manhwaImageFallback("https://user:pass@cdn.manhwa18.com/chapters/1.jpg", "manhwa18"))
    }

    @Test fun chapterAgeImageHostsOnlyUseVerifiedFallbacks() {
        val com = ManhwaSource("manhwa18", "https://manhwa18.com", MangaDex.client())
        val legacy =
            com.parsePages(
                Jsoup.parse(
                    """<div id='chapter-content'>
                        <img data-src='https://cdn.manhwa18.com/chapters/manga/chapters/chap-106/1.jpg'>
                        <img data-src='https://cdn.manhwa18.net/manhwa18/vnwa/chapters/99597/2.png'>
                    </div>""",
                    "https://manhwa18.com/",
                )
            )
        assertEquals(
            listOf(
                "https://min.manhwa18.net/chapters/manga/chapters/chap-106/1.jpg",
                "https://min.manhwa18.net/manhwa18/vnwa/chapters/99597/2.png",
            ),
            legacy.map { manhwaImageFallback(it, "manhwa18") },
        )
        val current =
            com.parsePages(
                Jsoup.parse(
                    """<div id='chapter-content'>
                        <img data-src='https://min.manhwa18.net/manhwa18/vnwa/chapters/99597/1.png'>
                        <img data-src='https://cdn.pornwa.club/643/1/1.jpg'>
                        <img data-src='https://cdn.pornwa.us/643/1/2.jpg'>
                    </div>""",
                    "https://manhwa18.com/",
                )
            )
        assertEquals(3, current.size)
        assertTrue(current.all { manhwaImageFallback(it, "manhwa18") == null })
        val cc = ManhwaSource("manhwa18cc", "https://manhwa18.cc", MangaDex.client())
        val shards =
            cc.parsePages(
                Jsoup.parse(
                    "<div class='read-content'><img data-src='https://img11.manhwa18.cc/chapters/1.jpg'></div>",
                    "https://manhwa18.cc/",
                )
            )
        assertEquals(listOf("https://img11.manhwa18.cc/chapters/1.jpg"), shards)
        assertNull(manhwaImageFallback(shards.single(), "manhwa18cc"))
    }

    @Test fun sourceNamespacesAndImageReferersNeverOverlap() {
        val sources = Sources(MangaDex.client())
        for ((key, origin) in listOf("manhwa18" to "https://manhwa18.com", "manhwa18cc" to "https://manhwa18.cc")) {
            val id = sourceId(key, "/manga/fixture")
            assertEquals("$origin/manga/fixture", sourcePageUrl(id))
            assertEquals("$origin/", sources.imageRequest("https://cdn.example/1.jpg", id).header("Referer"))
            assertTrue(allowsVerificationNavigation(key, "$origin/manga/fixture", true))
            assertFalse(allowsVerificationNavigation(key, "https://evil.example/", true))
        }
    }
    @Test fun ccTextSearchAlphabetizesOnlyItsFetchedPage() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(ccCard("zebra") + ccCard("alpha")))
            val source = ManhwaSource("manhwa18cc", server.url("/").toString().trimEnd('/'), MangaDex.client())
            val page = source.browse("fixture", 2, BrowseFilter(sort = "Title (this page)"))
            assertEquals(listOf("Fixture alpha", "Fixture zebra"), page.titles.map { it.title })
            assertEquals(listOf("/webtoon/zebra", "/webtoon/alpha"), page.paginationIds.map(::sourcePath))
        }
    }

}
