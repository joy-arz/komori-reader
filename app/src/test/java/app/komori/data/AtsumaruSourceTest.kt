package app.komori.data

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AtsumaruSourceTest {
    private fun title(adult: Boolean = false) = JSONObject().put("id", "book1").put("title", "Fixture")
        .put("isAdult", adult).put("medium", "Comic").put("type", "Manga").put("status", "Ongoing")
        .put("poster", "posters/cover.png").put("synopsis", "<p>Synopsis</p>")
    private fun page(adult: Boolean = false) = JSONObject().put("mangaPage", title(adult)
        .put("scanlators", JSONArray().put(JSONObject().put("id", "group1").put("name", "Source team"))))
    private fun searchResults(vararg documents: JSONObject) = JSONObject()
        .put("hits", JSONArray(documents.map { JSONObject().put("document", it) }))
        .put("found", documents.size)

    @Test fun authorNewestAndPopularityUseDifferentNativeOrdersOnBothCatalogs() = runBlocking {
        MockWebServer().use { server ->
            for (key in atsumaruSources) {
                val adult = key == "atsuadult"
                val source = AtsumaruSource(key, OkHttpClient(), server.url("/").toString().trimEnd('/'))
                val creator = Creator(sourceId(key, "/author/fixture"), "Fixture", "author")
                for ((order, expected) in listOf(
                    AuthorCatalogOrder.NEWEST to "dateAdded:desc",
                    AuthorCatalogOrder.POPULAR to "views:desc",
                )) {
                    server.enqueue(MockResponse().setBody(searchResults(title(adult)).put("found", 75).toString()))
                    val page = source.browse("", 2, BrowseFilter(sort = order.sourceSort(key)), creator)
                    val request = server.takeRequest().requestUrl!!
                    assertEquals(expected, request.queryParameter("sort_by"))
                    assertEquals("2", request.queryParameter("page"))
                    assertTrue(request.queryParameter("filter_by")!!.contains("authors:=`Fixture`"))
                    assertEquals(listOf(sourceId(key, "/manga/book1")), page.titles.map { it.id })
                    assertTrue(page.hasMore)
                }
            }
        }
    }

    @Test fun normalAndAdultQueriesKeepNamespacesAndFiltersSeparate() = runBlocking {
        MockWebServer().use { server ->
            for (adult in listOf(false, true)) {
                val key = if (adult) "atsuadult" else "atsu"
                val source = AtsumaruSource(key, OkHttpClient(), server.url("/").toString().trimEnd('/'))
                server.enqueue(MockResponse().setBody(JSONObject().put("hits", JSONArray().put(JSONObject().put("document", title(adult))))
                    .put("found", 100).toString()))
                val result = source.browse("one & two", 2, BrowseFilter(sort = "Rating", tags = setOf("39"), category = "Manga", status = "completed"), null)
                val request = server.takeRequest().requestUrl!!
                assertEquals("/collections/manga/documents/search", request.encodedPath)
                assertEquals("one & two", request.queryParameter("q"))
                assertEquals("2", request.queryParameter("page"))
                assertEquals("mbRating:desc", request.queryParameter("sort_by"))
                val filters = request.queryParameter("filter_by")!!
                assertTrue(filters.contains("hidden:!=true")); assertTrue(filters.contains("medium:=Comic"))
                assertTrue(filters.contains("genreIds:=`39`")); assertTrue(filters.contains("type:=`Manga`")); assertTrue(filters.contains("status:=`Completed`"))
                val expected = if (adult) "(isAdult:=true || mbContentRating:=[`Erotica`,`Pornographic`])"
                    else "isAdult:=false && mbContentRating:!=[`Erotica`,`Pornographic`]"
                assertTrue(filters.contains(expected))
                assertEquals(key, sourceKey(result.titles.single().id))
                assertEquals("https://cdn.atsu.moe/static/posters/cover.png", result.titles.single().cover)
                assertTrue(result.hasMore)
            }
        }
    }
    @Test fun ratingOnlyAdultComicsAppearOnlyInTheAdultCatalog() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val hits = searchResults(
                title().put("id", "safe").put("mbContentRating", "Suggestive"),
                title(true).put("id", "flagged"),
                title().put("id", "jxBH").put("mbContentRating", "Erotica"),
                title().put("id", "rated").put("mbContentRating", "Pornographic"),
                title(true).put("id", "hidden").put("hidden", true),
                title(true).put("id", "novel").put("medium", "Novel"),
            )
            server.enqueue(MockResponse().setBody(hits.toString()))
            val regular = AtsumaruSource("atsu", OkHttpClient(), base).browse("", 1, BrowseFilter(), null)
            assertEquals(listOf(sourceId("atsu", "/manga/safe")), regular.titles.map { it.id })

            server.enqueue(MockResponse().setBody(hits.toString()))
            val adult = AtsumaruSource("atsuadult", OkHttpClient(), base).browse("", 1, BrowseFilter(), null)
            assertEquals(listOf("flagged", "jxBH", "rated").map { sourceId("atsuadult", "/manga/$it") }, adult.titles.map { it.id })
        }
    }
    @Test fun ratingOnlyAdultDetailsAndChaptersUseExactCatalogMatch() = runBlocking {
        MockWebServer().use { server ->
            val source = AtsumaruSource("atsuadult", OkHttpClient(), server.url("/").toString().trimEnd('/'))
            val native = "jxBH"
            val id = sourceId("atsuadult", "/manga/$native")
            val name = "I Drank the Love Potion Instead of My Husband"
            val detail = title().put("id", native).put("title", name)
            val indexed = JSONObject(detail.toString()).put("mbContentRating", "Erotica")

            server.enqueue(MockResponse().setBody(searchResults(indexed).toString()))
            val result = source.browse(name, 1, BrowseFilter(), null).titles.single()
            assertEquals(id, result.id)
            assertEquals(name, server.takeRequest().requestUrl!!.queryParameter("q"))

            server.enqueue(MockResponse().setBody(JSONObject().put("mangaPage", detail).toString()))
            server.enqueue(MockResponse().setBody(searchResults(indexed).toString()))
            assertEquals(id, source.details(result).id)
            assertEquals(native, server.takeRequest().requestUrl!!.queryParameter("id"))
            val lookup = server.takeRequest().requestUrl!!
            assertEquals("/collections/manga/documents/search", lookup.encodedPath)
            assertEquals("*", lookup.queryParameter("q"))
            assertTrue(lookup.queryParameter("filter_by")!!.endsWith(" && id:=`jxBH`"))

            server.enqueue(MockResponse().setBody(JSONObject().put("chapters",
                JSONArray().put(JSONObject().put("id", "chapter1").put("number", 1))).toString()))
            assertEquals(sourceId("atsuadult", "/read/jxBH/chapter1"), source.chapters(id).single().id)
            assertEquals("/api/manga/allChapters", server.takeRequest().requestUrl!!.encodedPath)
        }
    }
    @Test fun adultDetailsRejectSafeTitlesAndUnrelatedIndexHits() = runBlocking {
        MockWebServer().use { server ->
            val source = AtsumaruSource("atsuadult", OkHttpClient(), server.url("/").toString().trimEnd('/'))
            val id = sourceId("atsuadult", "/manga/book1")
            server.enqueue(MockResponse().setBody(page().toString()))
            server.enqueue(MockResponse().setBody(searchResults(
                title().put("mbContentRating", "Safe"),
                title(true).put("id", "anotherBook"),
            ).toString()))
            try {
                source.details(Manga(id, "", "", ""))
                fail("Expected the exact title to require an adult flag or rating")
            } catch (_: ContentFailure) { }
        }
    }
    @Test fun verificationChallengeOnTitleMetadataStopsChapterRequests() = runBlocking {
        MockWebServer().use { server ->
            val source = AtsumaruSource("atsu", OkHttpClient(), server.url("/").toString().trimEnd('/'))
            server.enqueue(MockResponse().setResponseCode(403).addHeader("cf-mitigated", "challenge"))
            server.enqueue(MockResponse().setBody("""{"chapters":[]}"""))
            try {
                source.chapters(sourceId("atsu", "/manga/book1"))
                fail("Expected browser verification")
            } catch (_: SourceVerificationRequired) { }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun fullChapterEndpointPreservesAlternatesNumbersGroupsAndManifestOrder() = runBlocking {
        MockWebServer().use { server ->
            val source = AtsumaruSource("atsu", OkHttpClient(), server.url("/").toString().trimEnd('/'))
            val id = sourceId("atsu", "/manga/book1")
            server.enqueue(MockResponse().setBody(page().toString()))
            val book = source.details(Manga(id, "Old", "", ""))
            assertEquals("Synopsis", book.description)
            assertEquals("/api/manga/page", server.takeRequest().requestUrl!!.encodedPath)
            val rows = JSONArray()
            for ((release, group) in listOf("chapter1" to "group1", "alternate1" to "group2")) rows.put(JSONObject()
                .put("id", release).put("scanlationMangaId", group).put("title", "Chapter 1.5").put("number", 1.5).put("pageCount", 2))
            server.enqueue(MockResponse().setBody(JSONObject().put("chapters", rows).toString()))
            val chapters = source.chapters(id)
            assertEquals("/api/manga/allChapters", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals(2, chapters.size)
            assertEquals("1.5", chapters[0].release().number)
            assertEquals("Source team", chapters[0].release().groupNames)
            assertEquals(chapters[0].release().key, chapters[1].release().key)
            assertNotEquals(chapters[0].id, chapters[1].id)
            // Repeated and out-of-order numbers prove the reading order comes from the array itself.
            val pages = JSONArray().put(JSONObject().put("number", 2).put("image", "/static/pages/book1/chapter1/1.avif"))
                .put(JSONObject().put("number", 2).put("image", "https://images.example/page.webp?signature=keep"))
                .put(JSONObject().put("number", 0).put("image", "/static/pages/book1/chapter1/0.webp"))
            server.enqueue(MockResponse().setBody(JSONObject().put("readChapter", JSONObject().put("id", "chapter1").put("pages", pages)).toString()))
            assertEquals(listOf(
                "https://cdn.atsu.moe/static/pages/book1/chapter1/1.avif",
                "https://images.example/page.webp?signature=keep",
                "https://cdn.atsu.moe/static/pages/book1/chapter1/0.webp",
            ), source.pages(chapters[0].id))
            assertEquals("chapter1", server.takeRequest().requestUrl!!.queryParameter("chapterId"))
        }
    }
    @Test fun wrongCatalogAndWrongChapterNeverBecomeReadableResults() = runBlocking {
        MockWebServer().use { server ->
            val source = AtsumaruSource("atsu", OkHttpClient(), server.url("/").toString().trimEnd('/'))
            server.enqueue(MockResponse().setBody(JSONObject().put("hits", JSONArray().put(JSONObject().put("document", title(true)))).put("found", 31).toString()))
            val filtered = source.browse("", 1, BrowseFilter(), null)
            assertTrue(filtered.titles.isEmpty()); assertTrue(filtered.hasMore); assertEquals(1, filtered.paginationIds.size)
            server.enqueue(MockResponse().setBody(JSONObject().put("readChapter", JSONObject().put("id", "wrong").put("pages", JSONArray())).toString()))
            try { source.pages(sourceId("atsu", "/read/book1/chapter1")); fail("Expected chapter ownership failure") } catch (_: ContentFailure) { }
            assertThrows(IllegalArgumentException::class.java) { source.imageUrl("http://untrusted.example/page.png") }
            assertEquals("https://cdn.atsu.moe/static/posters/test.avif?version=2", source.imageUrl("/static/posters/test.avif?version=2"))
            assertEquals("https://cdn.atsu.moe/static/posters/test.avif", source.imageUrl("https://cdn.atsu.moe/static/posters/test.avif"))
        }
    }
    @Test fun publishedImageFormatIsKeptAndSiblingRetryStaysNarrow() {
        val source = AtsumaruSource("atsu", OkHttpClient())
        assertEquals("https://cdn.atsu.moe/static/pages/book1/0.webp", source.imageUrl("/static/pages/book1/0.webp"))
        assertEquals(
            "https://cdn.atsu.moe/static/pages/book1/0.webp?token=keep",
            atsumaruImageAlternate("https://cdn.atsu.moe/static/pages/book1/0.avif?token=keep", "atsu"),
        )
        assertEquals(
            "https://cdn.atsu.moe/static/pages/book1/0.avif",
            atsumaruImageAlternate("https://cdn.atsu.moe/static/pages/book1/0.webp", "atsuadult"),
        )
        assertNull(atsumaruImageAlternate("https://cdn.atsu.moe/static/pages/book1/0.jpg", "atsu"))
        assertNull(atsumaruImageAlternate("https://cdn.atsu.moe/static/pages/book1/0.avif", "weeb"))
        assertNull(atsumaruImageAlternate("http://cdn.atsu.moe/static/pages/book1/0.avif", "atsu"))
    }
    @Test fun defaultsAndManualOrderKeepAdultSourceOffAndConsentShared() {
        assertEquals(listOf("asura", "hive", "demonic", "weeb", "atsu"), enabledSourceOrder(Settings()))
        assertEquals(listOf("weeb", "atsu", "atsuadult"), sourceOrder("weeb,mangadex").filter { it in setOf("weeb", "atsu", "atsuadult") })
        val manual = sourceNames.keys.toList().reversed().joinToString(",")
        assertEquals(manual.split(','), sourceOrder(manual))
        assertTrue(SourceConsentPolicy.needsConfirmation("atsuadult", true, false))
        assertFalse(SourceConsentPolicy.needsConfirmation("atsu", true, false))
        assertFalse(SourceConsentPolicy.needsConfirmation("atsuadult", true, true))
        for (key in atsumaruSources) {
            assertEquals("https://atsu.moe/manga/book1", sourcePageUrl(sourceId(key, "/manga/book1")))
            assertEquals("https://atsu.moe/", Sources(OkHttpClient()).imageRequest("https://cdn.atsu.moe/static/page.webp", sourceId(key, "/read/book1/chapter1")).header("Referer"))
        }
    }
    @Test fun capturedPublicApiResponsesParseWithoutFetchingImages() = runBlocking {
        val directory = System.getenv("KOMORI_ATSU_CAPTURE")
        assumeTrue("Optional public API captures", directory != null)
        MockWebServer().use { server ->
            val source = AtsumaruSource("atsu", OkHttpClient(), server.url("/").toString().trimEnd('/'))
            fun enqueue(name: String) = server.enqueue(MockResponse().setBody(File(directory, "atsu-$name.json").readText()))
            enqueue("verified-search")
            assertTrue(source.browse("witch", 1, BrowseFilter(), null).titles.isNotEmpty())
            enqueue("detail-oldid")
            val id = sourceId("atsu", "/manga/MU6Hs")
            assertTrue(source.details(Manga(id, "", "", "")).creatorsJson != "[]")
            enqueue("chapters")
            assertEquals(152, source.chapters(id).size)
            enqueue("pages")
            assertEquals(65, source.pages(sourceId("atsu", "/read/MU6Hs/EKPq8qm5")).size)
        }
    }
}
