package app.komori.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ManhwaDesuSourceTest {
    private val card = """
        <article class="md-card">
          <a class="md-card-cover" href="/komik/example/"><img data-lazy-src="https://images.example/cover.jpg"></a>
          <a class="md-card-title" href="/komik/example/">Example</a>
          <p class="md-card-excerpt">Summary</p>
        </article>
    """.trimIndent()

    @Test fun nativeCatalogSearchChaptersAndOrderedReader() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "manhwadesu", server.url("/"))
            fun respond(html: String) = server.enqueue(MockResponse().setBody(html))
            respond(card + card.replace("/komik/example/", "/komik/example") +
                card.replace("/komik/example/", "https://foreign.example/komik/example/") +
                """<div class="md-pager"><a href="/page/2/?s=Example%20title">2</a></div>""")
            respond(card.replace("example", "other"))
            val first = source.browse("Example title", 1, BrowseFilter())
            assertTrue(first.hasMore)
            val title = first.titles.single()
            assertEquals("/komik/example/", sourcePath(title.id))
            assertEquals("https://images.example/cover.jpg", title.cover)
            assertFalse(source.browse("Example title", 2, BrowseFilter()).hasMore)
            assertEquals("Example title", server.takeRequest().requestUrl!!.queryParameter("s"))
            val next = server.takeRequest().requestUrl!!
            assertEquals("/page/2/", next.encodedPath)
            assertEquals("Example title", next.queryParameter("s"))

            respond("""<h1 class="md-sh-title">Example full</h1><div class="md-syn">Full description</div>""")
            assertEquals("Full description", source.details(title).description)
            respond("""
                <div id="chapterlist"><ul>
                  <li data-num="1.5"><a href="/example-chapter-1-5/"><span class="chapternum">Chapter 1.5</span></a></li>
                  <li data-num="1.5"><a href="/example-chapter-1-5"><span class="chapternum">Chapter 1.5</span></a></li>
                </ul></div>
            """)
            val chapter = source.chapters(title.id).single().release()
            assertEquals("1.5", chapter.number)
            assertEquals("id", chapter.language)
            assertTrue(chapter.readable)
            respond(manifest())
            assertEquals(listOf("https://images.example/2.jpg", "https://images.example/1.jpg"), source.pages(chapter.id))
            respond(manifest(protected = true))
            assertTrue(runCatching { source.pages(chapter.id) }.exceptionOrNull() is ContentFailure)
            respond(manifest().replace("https://images.example/1.jpg", "http://images.example/1.jpg"))
            assertTrue("A short backup must not replace a two-page chapter",
                runCatching { source.pages(chapter.id) }.exceptionOrNull() is ContentFailure)
            respond(manifest().replace("https://images.example/1.jpg", "http://images.example/1.jpg")
                .replace("\"https://images.example/backup.jpg\"", "\"https://images.example/b2.jpg\",\"https://images.example/b1.jpg\""))
            assertEquals(listOf("https://images.example/b2.jpg", "https://images.example/b1.jpg"), source.pages(chapter.id))
            respond(manifest().replace("https://images.example/", "http://images.example/"))
            assertTrue(runCatching { source.pages(chapter.id) }.exceptionOrNull() is ContentFailure)
        }
    }

    @Test fun manhwaDesuDoesNotCountDuplicateOrForeignChapterLinksTowardDeclaredTotal() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "manhwadesu", server.url("/"))
            server.enqueue(MockResponse().setBody("""
                <button id="mdTabChapter">Chapters <small>2</small></button>
                <div id="chapterlist"><ul>
                  <li><a href="/sample-chapter-1/">Chapter 1</a></li>
                  <li><a href="/sample-chapter-1">Duplicate</a></li>
                  <li><a href="https://foreign.example/sample-chapter-2/">Foreign</a></li>
                </ul></div>
            """))
            assertTrue(runCatching {
                source.chapters(sourceId("manhwadesu", "/komik/sample/"))
            }.exceptionOrNull() is ContentFailure)
        }
    }

    @Test fun manhwaDesuIsOptInAndMangaDexIsNotOfferedAsANewSource() {
        assertFalse("mangadex" in selectableSourceNames)
        assertEquals("MangaDex", sourceName("legacy-id"))
        assertFalse(SourceConsentPolicy.canDiscover("manhwadesu", Settings()))
        val enabled = Settings(enabledSources = "manhwadesu")
        assertFalse(SourceConsentPolicy.canDiscover("manhwadesu", enabled))
        assertTrue(SourceConsentPolicy.canDiscover("manhwadesu", enabled.copy(adultSourcesConfirmed = true)))
    }

    @Test fun manhwaDesuKeepsUnnumberedEndChapterAndUsesAnAvailableReaderSource() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "manhwadesu", server.url("/"))
            fun respond(html: String) = server.enqueue(MockResponse().setBody(html))
            respond("""<div id="chapterlist"><ul class="md-chlist">
                <li data-num="END" data-id="54029"><a href="/guru-bk-di-ewe-siswa-nakal-chapter-end/">
                  <span class="chapternum">END</span><time class="chapterdate" datetime="2024-04-25T00:35:02+00:00">2 thn lalu</time>
                </a></li></ul></div>""")
            val chapter = source.chapters(sourceId("manhwadesu", "/komik/guru-bk-di-ewe-siswa-nakal/")).single()
            val release = chapter.release()
            assertNull(release.number)
            assertEquals("END", release.title)
            assertEquals("END", release.label)
            assertEquals("id", release.language)
            assertTrue(release.readable)
            assertEquals("/komik/guru-bk-di-ewe-siswa-nakal/",
                server.takeRequest().requestUrl!!.encodedPath)

            respond("""<script type="application/json" id="md-reader-json">
                {"protected":false,"is_novel":false,"sources":[
                  {"source":"Backup","images":["https://images.example/2.jpg"]},
                  {"source":"Primary","images":["https://images.example/1.jpg"]}]}
            </script>""")
            assertEquals(listOf("https://images.example/2.jpg"), source.pages(chapter.id))
            assertEquals("/guru-bk-di-ewe-siswa-nakal-chapter-end/",
                server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun manhwaDesuExtractsStatusAndGenresAndBrowsesGenrePages() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "manhwadesu", server.url("/"))
            fun respond(html: String) = server.enqueue(MockResponse().setBody(html))
            val title = Manga(sourceId("manhwadesu", "/komik/example/"), "Old", "", "",
                tagsJson = """[{"id":"/genres/old/","name":"Old","type":"tag"}]""")
            respond("""
                <h1 class="md-sh-title">Example full</h1>
                <div class="md-syn">Full description</div>
                <div class="md-sh-cover"><img data-src="https://images.example/cover.jpg"></div>
                <div class="md-sh-genres">
                  <a href="${server.url("/")}genres/drama/">Drama</a>
                  <a href="/genres/comedy/">Comedy</a>
                  <a href="/genres/drama/">Duplicate</a>
                  <a href="https://foreign.example/genres/action/">Foreign</a>
                </div>
                <div class="md-sh-tags"><a class="md-pill" href="/komik/?type=Manga">Manga</a>
                  <span class="md-pill md-pill-st md-pst-ongoing">Ongoing</span></div>
            """.trimIndent())
            val details = source.details(title)
            assertEquals("Example full", details.title)
            assertEquals("ongoing", details.status)
            assertEquals(listOf("/genres/drama/", "/genres/comedy/"),
                details.metadata().map { it.id })
            assertEquals(listOf("Drama", "Comedy"), details.metadata().map { it.name })
            assertTrue(details.metadata().all { it.type == "tag" })
            assertEquals("/komik/example/", server.takeRequest().requestUrl!!.encodedPath)

            respond(card + """<div class="pagination"><a class="next page-numbers" href="/genres/drama/page/2/">Next</a></div>""")
            val first = source.browse("", 1, BrowseFilter(tags = setOf("/genres/drama/")))
            assertEquals(1, first.titles.size)
            assertTrue(first.hasMore)
            assertEquals("/genres/drama/", server.takeRequest().requestUrl!!.encodedPath)

            respond(card.replace("example", "other"))
            val second = source.browse("", 2, BrowseFilter(tags = setOf("/genres/drama")))
            assertEquals(1, second.titles.size)
            assertFalse(second.hasMore)
            assertEquals("/genres/drama/page/2/", server.takeRequest().requestUrl!!.encodedPath)

            val before = server.requestCount
            assertTrue(runCatching {
                source.browse("", 1, BrowseFilter(tags = setOf("/genres/drama/../meta/")))
            }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching {
                source.browse("example", 1, BrowseFilter(tags = setOf("/genres/drama/")))
            }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(before, server.requestCount)
        }
    }

    @Test fun mangaPoiExtractsStatusAndGenresAndKeepsUnnumberedChapterLabels() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "mangapoi", server.url("/"))
            fun respond(html: String) = server.enqueue(MockResponse().setBody(html))
            val title = Manga(sourceId("mangapoi", "/series/sample/"), "Old", "", "",
                tagsJson = """[{"id":"/genre/old/","name":"Old","type":"tag"}]""")
            respond("""
                <div class="series-title"><h2>Sample full</h2></div>
                <div class="series-synops">Full description</div>
                <div class="series-thumb"><img data-src="https://images.example/cover.jpg"></div>
                <div class="series-genres">
                  <a href="${server.url("/")}genre/drama/" rel="tag">Drama</a>
                  <a href="/genre/romance/" rel="tag">Romance</a>
                  <a href="/genre/drama/" rel="tag">Duplicate</a>
                  <a href="https://foreign.example/genre/action/" rel="tag">Foreign</a>
                </div>
                <div class="series-infoz block"><span class="type Manhwa">Manhwa</span><span class="status Ongoing">Ongoing</span></div>
            """.trimIndent())
            val details = source.details(title)
            assertEquals("Sample full", details.title)
            assertEquals("ongoing", details.status)
            assertEquals(listOf("/genre/drama/", "/genre/romance/"), details.metadata().map { it.id })
            assertEquals(listOf("Drama", "Romance"), details.metadata().map { it.name })
            assertTrue(details.metadata().all { it.type == "tag" })
            assertEquals("/series/sample/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""
                <ul class="series-chapterlist">
                  <li><div class="flexch-infoz"><a href="/sample-chapter-41/" title="Sample Chapter 41">
                    <span> Chapter 41</span><span class="date">December 23, 2026</span></a></div></li>
                  <li><div class="flexch-infoz"><a href="/sample-chapter-extra/" title="Sample Extra">
                    <span> Extra </span><span class="date">December 20, 2026</span></a></div></li>
                  <li><div class="flexch-infoz"><a href="https://foreign.example/sample-chapter-42/"><span>Chapter 42</span></a></div></li>
                </ul>
            """.trimIndent())
            val chapters = source.chapters(title.id).map { it.release() }
            assertEquals(2, chapters.size)
            assertEquals("41", chapters[0].number)
            assertEquals("Chapter 41", chapters[0].title)
            assertNull(chapters[1].number)
            assertEquals("Extra", chapters[1].title)
            assertEquals("Extra", chapters[1].label)
            assertEquals("/series/sample/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""<div class="flexbox2-item"><div class="flexbox2-content">
                <a href="/series/sample/" title="Sample"><img data-src="https://images.example/cover.jpg"></a>
                </div></div><div class="pagination"><a class="next page-numbers" href="/genre/romance/page/2/">Next</a></div>""")
            val first = source.browse("", 1, BrowseFilter(tags = setOf("/genre/romance/")))
            assertEquals(1, first.titles.size)
            assertTrue(first.hasMore)
            assertEquals("/genre/romance/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""<div class="flexbox2-item"><div class="flexbox2-content">
                <a href="/series/sample/" title="Sample"><img data-src="https://images.example/cover.jpg"></a>
                </div></div>""")
            assertFalse(source.browse("", 2, BrowseFilter(tags = setOf("/genre/romance"))).hasMore)
            assertEquals("/genre/romance/page/2/", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun liveNativeManhwaDesuSmoke() = runBlocking<Unit> {
        assumeTrue(System.getenv("KOMORI_MANHWADESU_SMOKE") == "1")
        val source = IndonesianComicSource(MangaDex.client(), "manhwadesu")
        val catalog = source.browse("", 1, BrowseFilter())
        assertTrue(catalog.hasMore)
        assertTrue(source.browse("", 2, BrowseFilter()).titles.any { title -> catalog.titles.none { it.id == title.id } })
        val title = source.browse("circles", 1, BrowseFilter()).titles.first { sourcePath(it.id) == "/komik/circles/" }
        assertTrue(source.details(title).description.isNotBlank())
        val chapter = source.chapters(title.id).first { it.release().number == "1" }
        assertTrue(source.pages(chapter.id).size > 1)
    }

    @Test fun mangaPoiUsesNativeSearchAndExcludesAdImages() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "mangapoi", server.url("/"))
            fun respond(html: String) = server.enqueue(MockResponse().setBody(html))
            respond("""<div class="flexbox2-item"><div class="flexbox2-content">
                <a href="/series/sample/" title="Sample"><img data-src="https://images.example/cover.jpg"></a>
                </div></div>""")
            val book = source.browse("sample", 1, BrowseFilter()).titles.single()
            assertEquals("sample", server.takeRequest().requestUrl!!.queryParameter("s"))
            assertEquals(sourceId("mangapoi", "/series/sample/"), book.id)
            respond("""<ul class="series-chapterlist"><li><div class="flexch-infoz">
                <a href="/sample-chapter-1/"><span> Chapter 1</span><span class="date">December 23, 2026</span></a></div></li></ul>""")
            val release = source.chapters(book.id).single().release()
            assertEquals("1", release.number)
            respond("""<div class="reader-area"><img src="https://ads.example/ad.jpg">
                <div class="lazy-img-wrapper"><img data-src="https://images.example/1.webp"></div>
                <div class="lazy-img-wrapper"><img data-src="https://images.example/2.webp"></div></div>""")
            assertEquals(listOf("https://images.example/1.webp", "https://images.example/2.webp"), source.pages(release.id))
        }
    }

    @Test fun liveNativeMangaPoiSmoke() = runBlocking<Unit> {
        assumeTrue(System.getenv("KOMORI_MANHWADESU_SMOKE") == "1")
        val source = IndonesianComicSource(MangaDex.client(), "mangapoi")
        assertTrue(source.browse("", 1, BrowseFilter()).hasMore)
        val title = source.browse("intimate tutoring", 1, BrowseFilter()).titles.first { sourcePath(it.id) == "/series/intimate-tutoring/" }
        assertTrue(source.details(title).description.isNotBlank())
        val chapter = source.chapters(title.id).first { it.release().number == "1" }
        assertTrue(source.pages(chapter.id).size > 1)
    }

    @Test fun komikDewasaIsOptInAndKeepsIndonesianLanguageAndRoutes() {
        assertTrue("komikdewasa" in SourceConsentPolicy.adultSources)
        assertEquals("KomikDewasa", sourceNames["komikdewasa"])
        assertFalse(SourceConsentPolicy.canDiscover("komikdewasa", Settings()))
        val enabled = Settings(enabledSources = "komikdewasa")
        assertFalse(SourceConsentPolicy.canDiscover("komikdewasa", enabled))
        assertFalse(SourceConsentPolicy.canUseSourceTools("komikdewasa", enabled))
        val approved = enabled.copy(adultSourcesConfirmed = true)
        assertTrue(SourceConsentPolicy.canDiscover("komikdewasa", approved))
        assertTrue(SourceConsentPolicy.canUseSourceTools("komikdewasa", approved))
        val id = sourceId("komikdewasa", "/komik/example/")
        assertEquals("https://komikdewasa.art/komik/example/", sourcePageUrl(id))
        assertEquals("id", sourceReadingLanguage(id, "en"))
        assertEquals("https://komikdewasa.art/",
            Sources(OkHttpClient()).imageRequest("https://warungkomikcdn.icu/1.jpg", id).header("Referer"))
        assertTrue(allowsVerificationNavigation("komikdewasa", "https://komikdewasa.art/komik/example/", true))
        assertFalse(allowsVerificationNavigation("komikdewasa", "https://warungkomikcdn.icu/1.jpg", true))
    }

    private fun dewasaCard(slug: String, title: String) = """
        <div class="bs"><div class="bsx">
          <a href="/komik/$slug/" title="$title"><div class="limit">
            <img src="https://i1.wp.com/komikdewasa.art/wp-content/uploads/$slug.jpg?resize=285,425" class="ts-post-image">
          </div></a>
          <div class="bigor"><div class="tt"><a href="/komik/$slug/">$title</a></div></div>
        </div></div>
    """.trimIndent()

    @Test fun komikDewasaBrowsesMainCatalogAndGenrePagesAndRejectsUnsupportedFilters() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "komikdewasa", server.url("/"))
            fun respond(html: String) = server.enqueue(MockResponse().setBody(html))
            respond("""
                <div class="listupd popularslider">${dewasaCard("popular", "Popular")}</div>
                <div class="listupd"><div class="bsx"><a href="/about/">Not a title</a></div></div>
                <div class="bixbox"><div class="listupd">
                  ${dewasaCard("example", "Example")}${dewasaCard("example", "Duplicate")}
                </div></div>
                <div class="series-gen"><div class="listupd">${dewasaCard("sidebar", "Sidebar")}</div></div>
                <div class="pagination"><a class="next page-numbers" href="/page/2/">Next</a></div>
            """.trimIndent())
            val first = source.browse("", 1, BrowseFilter())
            assertEquals(listOf("/komik/example/"), first.titles.map { sourcePath(it.id) })
            assertEquals("Example", first.titles.single().title)
            assertEquals("https://i1.wp.com/komikdewasa.art/wp-content/uploads/example.jpg?resize=285,425",
                first.titles.single().cover)
            assertTrue(first.hasMore)
            assertEquals("/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""<div class="listupd">${dewasaCard("other", "Other")}</div>""")
            val second = source.browse("", 2, BrowseFilter())
            assertEquals(listOf("Other"), second.titles.map { it.title })
            assertFalse(second.hasMore)
            assertEquals("/page/2/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""
                <div class="listupd">${dewasaCard("example", "Example")}</div>
                <div class="pagination"><a class="next page-numbers" href="/genres/drama/page/2/">Next</a></div>
            """.trimIndent())
            val genre = source.browse("", 1, BrowseFilter(tags = setOf("/genres/drama/")))
            assertEquals(1, genre.titles.size)
            assertTrue(genre.hasMore)
            assertEquals("/genres/drama/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""<div class="listupd">${dewasaCard("other", "Other")}</div>""")
            val genreNext = source.browse("", 2, BrowseFilter(tags = setOf("/genres/drama")))
            assertEquals(1, genreNext.titles.size)
            assertFalse(genreNext.hasMore)
            assertEquals("/genres/drama/page/2/", server.takeRequest().requestUrl!!.encodedPath)

            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/genres/drama/"))
            respond("""<div class="listupd">${dewasaCard("example", "Page one again")}</div>""")
            assertTrue(runCatching {
                source.browse("", 2, BrowseFilter(tags = setOf("/genres/drama/")))
            }.exceptionOrNull() is ContentFailure)
            assertEquals("/genres/drama/page/2/", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals("/genres/drama/", server.takeRequest().requestUrl!!.encodedPath)

            val before = server.requestCount
            for (invalid in listOf(
                BrowseFilter(sort = "Latest"),
                BrowseFilter(tags = setOf("/genres/a/", "/genres/b/")),
                BrowseFilter(tags = setOf("https://foreign.example/genres/drama/")),
                BrowseFilter(tags = setOf("/genres/drama/../meta/")),
                BrowseFilter(language = "id"),
                BrowseFilter(category = "manga"),
                BrowseFilter(status = "completed"),
            )) {
                assertTrue(runCatching { source.browse("", 1, invalid) }.exceptionOrNull() is IllegalArgumentException)
            }
            assertTrue(runCatching { source.browse("", 0, BrowseFilter()) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching {
                source.browse("example", 1, BrowseFilter(tags = setOf("/genres/drama/")))
            }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(before, server.requestCount)
        }
    }

    @Test fun komikDewasaNonTitleHitsAdvanceOnceAndNextLinksStillRequireTheRightListing() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "komikdewasa", server.url("/"))
            val body = """[{"id":17,"type":"post","title":"News","url":"${server.url("/news/")}"}]"""
            val endpoint = server.url("/wp-json/wp/v2/search")
            server.enqueue(MockResponse().setHeader("X-WP-TotalPages", "3").setBody(body))
            val first = source.browse("test", 1, BrowseFilter())
            assertTrue(first.titles.isEmpty())
            assertTrue(first.hasMore)
            assertTrue(first.paginationIds.isNotEmpty())
            server.enqueue(MockResponse().setHeader("Link", """<$endpoint?page=3>; type="application/json";rel = "next"; title="More"""").setBody(body))
            val repeated = source.browse("test", 2, BrowseFilter())
            assertTrue(repeated.hasMore)
            assertEquals(first.paginationIds, repeated.paginationIds)
            for (bad in listOf("$endpoint?page=2&search=other", "$endpoint?page=3", "https://other.example/wp-json/wp/v2/search?page=2")) {
                server.enqueue(MockResponse().setHeader("Link", "<$bad>; rel=next").setBody(body))
                assertFalse(source.browse("test", 1, BrowseFilter()).hasMore)
            }
        }
    }

    @Test fun komikDewasaSearchUsesRestApiAndKeepsOnlyMangaResults() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "komikdewasa", server.url("/"))
            server.enqueue(MockResponse().setHeader("X-WP-TotalPages", "2").setBody("""
                [
                  {"id":1,"title":"(NO SENSOR) Si Gadis &amp; Teman","url":"${server.url("/komik/si-gadis/")}","type":"post","subtype":"manga"},
                  {"id":2,"title":"Duplicate","url":"${server.url("/komik/si-gadis/")}","type":"post","subtype":"manga"},
                  {"id":3,"title":"Foreign","url":"https://foreign.example/komik/foreign/","type":"post","subtype":"manga"},
                  {"id":4,"title":"Post","url":"${server.url("/post/not-a-manga/")}","type":"post","subtype":"manga"},
                  {"id":5,"title":"Nested","url":"${server.url("/komik/si-gadis/notice/")}","type":"post","subtype":"manga"},
                  {"id":6,"title":"","url":"${server.url("/komik/empty-title/")}","type":"post","subtype":"manga"}
                ]
            """.trimIndent()))
            val first = source.browse("si gadis", 1, BrowseFilter())
            assertEquals(listOf("/komik/si-gadis/"), first.titles.map { sourcePath(it.id) })
            assertEquals("(NO SENSOR) Si Gadis & Teman", first.titles.single().title)
            assertEquals("", first.titles.single().cover)
            assertTrue(first.hasMore)
            val request = server.takeRequest().requestUrl!!
            assertEquals("/wp-json/wp/v2/search", request.encodedPath)
            assertEquals("si gadis", request.queryParameter("search"))
            assertEquals("20", request.queryParameter("per_page"))
            assertEquals("1", request.queryParameter("page"))

            server.enqueue(MockResponse().setHeader("X-WP-TotalPages", "2").setBody("[]"))
            val second = source.browse("si gadis", 2, BrowseFilter())
            assertTrue(second.titles.isEmpty())
            assertFalse(second.hasMore)
            assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("page"))

            val nextLink = "<" + server.url("/wp-json/wp/v2/search?page=5") + ">; rel=\"next\""
            server.enqueue(MockResponse().setHeader("Link", nextLink).setBody("[]"))
            assertTrue(source.browse("si gadis", 4, BrowseFilter()).hasMore)
            assertEquals("4", server.takeRequest().requestUrl!!.queryParameter("page"))

            val previousLink = "<" + server.url("/wp-json/wp/v2/search?page=5") + ">; rel=\"prev\""
            server.enqueue(MockResponse().setHeader("Link", previousLink).setBody("[]"))
            assertFalse(source.browse("si gadis", 5, BrowseFilter()).hasMore)
        }
    }

    @Test fun mangaPoiAcceptsExplicitEmptySearchButNotBrokenResults() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "mangapoi", server.url("/"))
            server.enqueue(MockResponse().setBody("<main><div class='pagenon'><h2>No Post Found</h2></div></main>"))
            val result = source.browse("unknown", 1, BrowseFilter())
            assertTrue(result.titles.isEmpty())
            assertFalse(result.hasMore)
            server.enqueue(MockResponse().setBody("<main><h2>Catalog layout changed</h2></main>"))
            assertTrue(runCatching { source.browse("unknown", 1, BrowseFilter()) }.exceptionOrNull() is ContentFailure)
        }
    }

    @Test fun komikDewasaDetailsChaptersAndReaderUseKomikDewasaSelectors() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "komikdewasa", server.url("/"))
            fun respond(html: String) = server.enqueue(MockResponse().setBody(html))
            val title = Manga(sourceId("komikdewasa", "/komik/example/"), "Old", "", "",
                tagsJson = """[{"id":"/genres/old/","name":"Old","type":"tag"}]""")
            respond("""
                <div class="seriestuhead">
                  <h1 class="entry-title" itemprop="name"> Example Full </h1>
                  <div class="entry-content entry-content-single" itemprop="description">Full description</div>
                </div>
                <div class="seriestucont"><div class="seriestucontl">
                  <div class="thumb"><img src="https://i1.wp.com/komikdewasa.art/wp-content/uploads/cover.jpg?resize=300,425"></div>
                  <table class="infotable"><tbody>
                    <tr><td>Alternative</td><td>Other title</td></tr>
                    <tr><td>Status</td><td>Completed</td></tr>
                    <tr><td>Type</td><td>Manga</td></tr>
                  </tbody></table>
                  <div class="seriestugenre">
                    <a href="${server.url("/genres/ahegao/")}" rel="tag">Ahegao</a>
                    <a href="/genres/drama/" rel="tag">Drama</a>
                    <a href="/genres/drama/" rel="tag">Duplicate</a>
                    <a href="https://foreign.example/genres/action/" rel="tag">Foreign</a>
                    <a href="/genres/../meta/" rel="tag">Bad</a>
                    <a href="/komik/not-a-genre/" rel="tag">Not genre</a>
                  </div>
                </div></div>
            """.trimIndent())
            val details = source.details(title)
            assertEquals("Example Full", details.title)
            assertEquals("Full description", details.description)
            assertEquals("https://i1.wp.com/komikdewasa.art/wp-content/uploads/cover.jpg?resize=300,425", details.cover)
            assertEquals("completed", details.status)
            assertEquals(listOf("/genres/ahegao/", "/genres/drama/"), details.metadata().map { it.id })
            assertEquals(listOf("Ahegao", "Drama"), details.metadata().map { it.name })
            assertTrue(details.metadata().all { it.type == "tag" })
            assertEquals("/komik/example/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""
                <div id="chapterlist"><ul class="clstyle">
                  <li data-num="01"><div class="chbox">
                    <div class="eph-num"><a href="/example-chapter-01/"><span class="chapternum"> Chapter 01 </span><span class="chapterdate">23/12/2026</span></a></div>
                    <div class="dt"><a href="https://www.mediafire.com/file/first">Download</a></div>
                  </div></li>
                  <li data-num="08 END"><div class="chbox">
                    <div class="eph-num"><a href="/example-chapter-08-end/"><span class="chapternum">Chapter 08 END</span><span class="chapterdate">23/12/2026</span></a></div>
                    <div class="dt"><a href="https://www.mediafire.com/file/second">Download</a></div>
                  </div></li>
                  <li data-num="EXTRA"><div class="chbox">
                    <div class="eph-num"><a href="/example-chapter-extra/"><span class="chapternum">Bonus Story</span><span class="chapterdate">22/12/2026</span></a></div>
                  </div></li>
                  <li data-num="01"><div class="chbox"><div class="eph-num">
                    <a href="/example-chapter-01/"><span class="chapternum">Chapter 01</span></a>
                  </div></div></li>
                  <li><div class="eph-num"><a href="https://foreign.example/example-chapter-02/"><span class="chapternum">Chapter 02</span></a></div></li>
                </ul></div>
            """.trimIndent())
            val chapters = source.chapters(title.id)
            assertEquals(3, chapters.size)
            val first = chapters[0].release()
            assertEquals("01", first.number)
            assertEquals("Chapter 01", first.title)
            assertEquals("Ch. 01", first.label)
            assertEquals("id", first.language)
            assertTrue(first.readable)
            val end = chapters[1].release()
            assertEquals("08", end.number)
            assertEquals("Chapter 08 END", end.title)
            assertEquals("Ch. 08", end.label)
            val bonus = chapters[2].release()
            assertNull(bonus.number)
            assertEquals("Bonus Story", bonus.title)
            assertEquals("Bonus Story", bonus.label)
            assertEquals("/komik/example/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""
                <div id="readerarea" class="rdminimal">
                  <p><img src="https://warungkomikcdn.icu/kakarotto/1.jpg"></p>
                  <p><img src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" data-src="https://warungkomikcdn.icu/kakarotto/2.jpg"></p>
                  <p><img src="https://komikdewasa.art/readerarea.svg"></p>
                </div>
                <div id="readerarea-loading"><img src="https://komikdewasa.art/readerarea.svg"></div>
                <div class="kln"><img src="https://warungkomikcdn.icu/kakarotto/AREA-IKLAN-400.png"></div>
            """.trimIndent())
            assertEquals(listOf("https://warungkomikcdn.icu/kakarotto/1.jpg", "https://warungkomikcdn.icu/kakarotto/2.jpg"),
                source.pages(end.id))
            assertEquals("/example-chapter-08-end/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""<div id="readerarea"></div><div id="readerarea-loading"><img src="https://warungkomikcdn.icu/area.png"></div>""")
            assertTrue(runCatching { source.pages(end.id) }.exceptionOrNull() is ContentFailure)
        }
    }

    @Test fun komikDewasaAcceptsAlternateSameOriginReaderRoutes() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val source = IndonesianComicSource(OkHttpClient(), "komikdewasa", server.url("/"))
            fun respond(html: String) = server.enqueue(MockResponse().setBody(html))
            val title = sourceId("komikdewasa", "/komik/madloki-jam-pelajaran/")
            respond("""
                <div id="chapterlist"><ul>
                  <li data-num="01"><div class="eph-num"><a href="/komik-madloki-jam-pelajaran/">
                    <span class="chapternum">Chapter 01 - End</span></a></div></li>
                  <li data-num="01"><div class="eph-num"><a href="/15532-2/">
                    <span class="chapternum">Chapter 01 - End</span></a></div></li>
                  <li><div class="eph-num"><a href="/guru-bk-di-ewe-siswa-nakal-01-end/">
                    <span class="chapternum">Chapter 01 END</span></a></div></li>
                  <li><div class="eph-num"><a href="/example-chapter-02/">
                    <span class="chapternum">Chapter 02</span></a></div></li>
                  <li><div class="eph-num"><a href="/sandiwara-madloki-lewd-audio-cerita-1/">
                    <span class="chapternum">Chapter 01 - Hanya bisa didownload</span></a></div></li>
                  <li><div class="eph-num"><a href="https://foreign.example/foreign-chapter-03/">
                    <span class="chapternum">Chapter 03</span></a></div></li>
                  <li><div class="eph-num"><a href="/komik/not-a-chapter/">
                    <span class="chapternum">Not a chapter</span></a></div></li>
                  <li><div class="eph-num"><a href="/genres/drama/">
                    <span class="chapternum">Not a chapter</span></a></div></li>
                  <li data-num="01"><div class="eph-num"><a href="/15532-2/">
                    <span class="chapternum">Chapter 01 - End</span></a></div></li>
                </ul></div>
            """.trimIndent())
            val chapters = source.chapters(title)
            assertEquals(listOf(
                "/komik-madloki-jam-pelajaran/",
                "/15532-2/",
                "/guru-bk-di-ewe-siswa-nakal-01-end/",
                "/example-chapter-02/",
                "/sandiwara-madloki-lewd-audio-cerita-1/",
            ), chapters.map { sourcePath(it.id) })
            assertEquals(listOf("01", "01", "01", "02", "01"), chapters.map { it.release().number })
            assertEquals("Chapter 01 - End", chapters[0].release().title)
            assertEquals("/komik/madloki-jam-pelajaran/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""
                <div id="readerarea" class="rdminimal">
                  <div id="readerarea">
                    <p><img src="https://warungkomikcdn.icu/kakarotto/1.jpg"></p>
                    <p><img src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" data-src="https://i2.wp.com/komikdewasa.art/wp-content/uploads/2.jpg"></p>
                    <p><img src="https://komikdewasa.art/readerarea.svg"></p>
                  </div>
                  <div id="readerarea-loading"><img src="https://komikdewasa.art/readerarea.svg"></div>
                  <div class="kln"><img src="https://warungkomikcdn.icu/kakarotto/AREA-IKLAN-400.png"></div>
                </div>
            """.trimIndent())
            assertEquals(listOf(
                "https://warungkomikcdn.icu/kakarotto/1.jpg",
                "https://i2.wp.com/komikdewasa.art/wp-content/uploads/2.jpg",
            ), source.pages(chapters[1].id))
            assertEquals("/15532-2/", server.takeRequest().requestUrl!!.encodedPath)

            respond("""<div id="readerarea" class="rdminimal"></div>""")
            assertTrue(runCatching { source.pages(chapters[4].id) }.exceptionOrNull() is ContentFailure)
            assertEquals("/sandiwara-madloki-lewd-audio-cerita-1/", server.takeRequest().requestUrl!!.encodedPath)

            val before = server.requestCount
            assertTrue(runCatching { source.pages(title) }.exceptionOrNull() is ContentFailure)
            assertEquals(before, server.requestCount)
        }
    }

    @Test fun komikDewasaRejectsReaderChromeAndUsesInnermostReaderArea() = runBlocking<Unit> {
        fun sourceReturning(body: String) = IndonesianComicSource(
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(body.toResponseBody("text/html".toMediaType())).build()
            }.build(),
            "komikdewasa",
        )
        val chapter = sourceId("komikdewasa", "/15532-2/")
        val chromeOnly = sourceReturning("""
            <div id="readerarea">
              <p><img src="https://komikdewasa.art/wp-content/uploads/2022/03/donasi-saweria-copy.png"></p>
            </div>
        """.trimIndent())
        assertTrue(runCatching { chromeOnly.pages(chapter) }.exceptionOrNull() is ContentFailure)

        val nested = sourceReturning("""
            <div id="readerarea" class="rdminimal">
              <div id="readerarea">
                <img src="https://v1.rdkomik.xyz/page-1.jpg">
                <img data-src="https://i3.wp.com/komikdewasa.art/wp-content/uploads/page-2.jpg">
                <img data-src="/wp-content/uploads/loading.png" src="/wp-content/uploads/chapter/page-3.webp">
              </div>
              <div id="readerarea-loading"><img src="https://komikdewasa.art/readerarea.svg"></div>
              <div class="kln">
                <img src="https://warungkomikcdn.icu/AREA-IKLAN-400.png">
                <img src="https://komikdewasa.art/wp-content/uploads/banner.png">
              </div>
            </div>
        """.trimIndent())
        assertEquals(listOf(
            "https://v1.rdkomik.xyz/page-1.jpg",
            "https://i3.wp.com/komikdewasa.art/wp-content/uploads/page-2.jpg",
            "https://komikdewasa.art/wp-content/uploads/chapter/page-3.webp",
        ), nested.pages(chapter))
        val malformed = sourceReturning("""
            <div id="readerarea">
                <img src="https://v1.rdkomik.xyz/page-1.jpg">
                <img data-src="http://v1.rdkomik.xyz/page-2.jpg">
                <img src="https://v1.rdkomik.xyz/page-3.jpg">
            </div>
        """)
        assertTrue(runCatching { malformed.pages(chapter) }.exceptionOrNull() is ContentFailure)
    }

    @Test fun liveNativeKomikDewasaSmoke() = runBlocking<Unit> {
        assumeTrue(System.getenv("KOMORI_MANHWADESU_SMOKE") == "1")
        val source = IndonesianComicSource(MangaDex.client(), "komikdewasa")
        val catalog = source.browse("", 1, BrowseFilter())
        assertTrue(catalog.titles.isNotEmpty())
        assertTrue(catalog.hasMore)
        val second = source.browse("", 2, BrowseFilter())
        assertTrue(second.titles.any { title -> catalog.titles.none { it.id == title.id } })
        val title = source.browse("si gadis", 1, BrowseFilter()).titles.first { sourcePath(it.id) == "/komik/si-gadis-nakal/" }
        val details = source.details(title)
        assertTrue(details.description.isNotBlank() || details.metadata().isNotEmpty())
        val genre = details.metadata().first().id
        assertTrue(source.browse("", 1, BrowseFilter(tags = setOf(genre))).titles.isNotEmpty())
        val chapter = source.chapters(title.id).first { it.release().number?.toBigDecimalOrNull() == "1".toBigDecimal() }
        assertTrue(source.pages(chapter.id).size > 1)
    }

    private fun manifest(protected: Boolean = false) = """
        <script id="md-reader-json" type="application/json">
        {"protected":$protected,"defaultSource":"Primary","sources":[
           {"source":"Backup","images":["https://images.example/backup.jpg"]},
           {"source":"Primary","images":["https://images.example/2.jpg","https://images.example/1.jpg"]}]}
        </script>
    """
}
