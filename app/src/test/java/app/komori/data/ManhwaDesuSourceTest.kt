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
            val source = ManhwaDesuSource(OkHttpClient(), server.url("/"))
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

    @Test fun liveNativeManhwaDesuSmoke() = runBlocking<Unit> {
        assumeTrue(System.getenv("KOMORI_MANHWADESU_SMOKE") == "1")
        val source = ManhwaDesuSource(MangaDex.client())
        val catalog = source.browse("", 1, BrowseFilter())
        assertTrue(catalog.hasMore)
        assertTrue(source.browse("", 2, BrowseFilter()).titles.any { title -> catalog.titles.none { it.id == title.id } })
        val title = source.browse("circles", 1, BrowseFilter()).titles.first { sourcePath(it.id) == "/komik/circles/" }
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
