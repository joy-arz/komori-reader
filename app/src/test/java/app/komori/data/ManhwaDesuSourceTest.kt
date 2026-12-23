package app.komori.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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
            assertTrue(runCatching { source.pages(chapter.id) }.exceptionOrNull() is ContentFailure)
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

    private fun manifest(protected: Boolean = false) = """
        <script id="md-reader-json" type="application/json">
        {"protected":$protected,"defaultSource":"Primary","sources":[
           {"source":"Backup","images":["https://images.example/backup.jpg"]},
           {"source":"Primary","images":["https://images.example/2.jpg","https://images.example/1.jpg"]}]}
        </script>
    """
}
