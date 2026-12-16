package app.komori.ui

import app.komori.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AuthorWorkFilterTest {
    private val creator = Creator("zap:creator", "Example Artist", "artist")
    private val title = Manga("zap:book", "Forest letters", "", "", tagsJson = """[{"id":"/language/english/","name":"English","type":"language"},{"id":"/category/doujinshi/","name":"Doujinshi","type":"category"},{"id":"/tag/fantasy/","name":"Fantasy","type":"tag"}]""")

    @Test fun filtersMetadataAndOwnerNamesAndRoundTrips() {
        val filter = AuthorWorkFilter(setOf("zap"), "artist", "en", "doujinshi", "fantasy", "Saved", "Reading")
        assertTrue(filter.matches(title, listOf(creator)))
        assertTrue(filter.matchesLibrary(Shelf(title.id, saved = true)))
        assertFalse(filter.matchesLibrary(null))
        assertEquals(filter, AuthorWorkFilter.decode(filter.encode()))
        assertFalse(filter.copy(language = "jp").matches(title, listOf(creator)))
        assertFalse(filter.copy(tags = "fantasy, missing").matches(title, listOf(creator)))
        assertFalse(filter.copy(sources = setOf("nhentai")).matches(title, listOf(creator)))
    }

    @Test fun mapsEveryVisibleLanguageToEachSourcesAllowedValueOrMetadataFallback() {
        val choices = authorLanguageChoices
        val bySource = mapOf(
            "mangadex" to listOf("en", "ja", "es", "fr", "ko", "zh"),
            "nhentai" to listOf("english", "japanese", "", "", "", "chinese"),
            "zap" to listOf("en", "jp", "es", "fr", "kr", ""),
            "imhentai" to listOf("en", "jp", "es", "fr", "kr", ""),
            "asura" to listOf("en", "", "", "", "", ""),
            "atsu" to listOf("en", "", "", "", "", ""),
            "atsuadult" to listOf("en", "", "", "", "", ""),
        )
        for ((source, expected) in bySource) {
            val actual = choices.map { language ->
                authorBrowseFilter(source, AuthorSort.LATEST, AuthorWorkFilter(language = language)).language
            }
            assertEquals(source, expected, actual)
            assertTrue(actual.filter(String::isNotEmpty).all { value -> sourceBrowseLanguages(source).any { it.id == value } })
        }
    }

    @Test fun requiredTagsNeverMatchLanguageOrCategoryBadges() {
        assertFalse(AuthorWorkFilter(tags = "English").matches(title, listOf(creator)))
        assertFalse(AuthorWorkFilter(tags = "Doujinshi").matches(title, listOf(creator)))
        val parody = title.copy(tagsJson = """[{"id":"moon","name":"Moon voyage","type":"parody"}]""")
        assertTrue(AuthorWorkFilter(tags = "moon").matches(parody, listOf(creator)))
        assertFalse(AuthorWorkFilter(category = "moon").matches(parody, listOf(creator)))
    }

    @Test fun nativeMangaDexLanguageMatchDoesNotNeedDetailMetadata() = runBlocking<Unit> {
        val creator = Creator("dex-author", "Fixture", "author")
        val title = Manga("dex-title", "Native language match", "", "")
        var detailCalls = 0
        val filter = AuthorWorkFilter(language = "jp")
        val catalog = AuthorCatalog(listOf(creator), filter = filter, enrich = {
            detailCalls++
            throw java.io.IOException("Details unavailable")
        }) { _, _ ->
            assertEquals("ja", authorBrowseFilter("mangadex", AuthorSort.LATEST, filter).language)
            BrowsePage(listOf(title), false)
        }
        assertTrue(catalog.loadNext().isEmpty())
        assertEquals(listOf(title), catalog.items)
        assertEquals(0, detailCalls)
        assertEquals(0, catalog.incompleteMetadataCount)
    }

    @Test fun emptyFilteredPagesDoNotEndCreatorPagination() = runBlocking {
        val catalog = AuthorCatalog(listOf(creator), filter = AuthorWorkFilter(query = "match")) { _, page ->
            BrowsePage(listOf(title.copy(id = "zap:$page", title = if (page == 2) "A match" else "Other")), page < 2)
        }
        catalog.loadNext(); assertTrue(catalog.items.isEmpty()); assertTrue(catalog.hasMore)
        catalog.loadNext(); assertEquals(listOf("A match"), catalog.items.map { it.title }); assertFalse(catalog.hasMore)
    }

    @Test fun openingExcludedManagedCreatorClearsOnlySourceConstraint() {
        val filter = AuthorWorkFilter(sources = setOf("mangadex"), query = "Forest", library = "Saved")
        assertFalse(filter.includesSource(creator.id))
        assertEquals(filter.copy(sources = emptySet()), filter.forCreator(creator.id))
        assertEquals(filter, filter.forCreator("mangadex:author:test"))
    }
}
