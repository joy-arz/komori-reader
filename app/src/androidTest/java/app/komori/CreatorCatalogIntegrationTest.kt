package app.komori

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.komori.data.*
import app.komori.ui.*
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CreatorCatalogIntegrationTest {
    @Test fun allWith120CreatorsPublishesIncrementallyAndReturnsFromAnAuthorWithoutRefetching() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val creators = (1..120).map { Creator(sourceId("nhentai", "/author/fast-$it"), "Creator $it", "author") }
        val slow = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app) { creator, _, _ ->
                calls += creator.id
                if (creator == creators.first()) slow.await()
                BrowsePage(listOf(Manga(sourceId("nhentai", "/gallery/${creators.indexOf(creator)}"), creator.name, "", "")), false)
            }
            vm.showAuthorWorks(creators)
        }
        try {
            withTimeout(5000) { vm.authorFeed.first { it.loading && it.items.any { title -> title.title == "Creator 2" } } }
            assertTrue(calls.size <= 3)
            compose.runOnUiThread { vm.showAuthorWorks(listOf(creators[79])) }
            withTimeout(5000) { vm.authorFeed.first { !it.loading && it.context == listOf(creators[79].id) } }
            val count = calls.size
            compose.runOnUiThread { vm.showAuthorWorks(creators) }
            assertFalse(vm.authorFeed.value.loading)
            assertTrue(vm.authorFeed.value.items.any { it.title == "Creator 2" })
            assertEquals(count, calls.size)
            slow.complete(Unit)
            compose.runOnUiThread { vm.refreshAuthors() }
            withTimeout(5000) { vm.authorFeed.first { !it.loading && it.items.any { title -> title.title == "Creator 1" } } }
            assertTrue(calls.size > count)
        } finally { compose.runOnUiThread { vm.viewModelScope.cancel() } }
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun mixedCreatorFeedMapsAllSixLanguagesAndFiltersFallbackPagesLocally() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val creators = listOf(
            Creator("e723c95d-d7d8-47f3-bc3f-60a9d2569c4e", "MangaDex fixture", "author"),
            Creator(sourceId("nhentai", "/artist/fixture/"), "Nhentai fixture", "artist"),
            Creator(sourceId("zap", "/artist/fixture/"), "Zap fixture", "artist"),
        )
        val keys = creators.map { sourceKey(it.id) }
        val settings = MutableStateFlow(Settings(enabledSources = keys.joinToString(","), adultSourcesConfirmed = true))
        val offlineSource = Sources(OkHttpClient.Builder().addInterceptor {
            throw IOException("Unexpected network request: ${it.request().url}")
        }.build())
        // UI code, language badge name, then the native BrowseFilter value in creator order.
        val choices = listOf(
            listOf("en", "English", "en", "english", "en"),
            listOf("jp", "Japanese", "ja", "japanese", "jp"),
            listOf("sp", "Spanish", "es", "", "es"),
            listOf("fr", "French", "fr", "", "fr"),
            listOf("kr", "Korean", "ko", "", "kr"),
            listOf("ch", "Chinese", "zh", "chinese", ""),
        )
        for ((code, label, dex, nhentai, zap) in choices) {
            val native = keys.zip(listOf(dex, nhentai, zap)).toMap()
            val filter = AuthorWorkFilter(language = code, category = "Doujinshi", tags = "Fantasy, $label")
            val language = SourceTag("/language/${label.lowercase()}/", label, "language")
            val category = SourceTag("/category/doujinshi/", "Doujinshi", "category")
            val fantasy = SourceTag("/tag/fantasy/", "Fantasy")
            val folklore = SourceTag("/parody/folklore/", "$label folklore", "parody")
            val matching = keys.associateWith { fixtureWork(it, "match", language, category, fantasy, folklore) }
            val paginate = code == "sp"
            val firstPages = keys.associateWith { key ->
                val decoys = buildList {
                    add(fixtureWork(key, "language-is-not-a-tag", language, category, fantasy))
                    add(fixtureWork(key, "category-is-not-a-tag", language, category.copy(name = "Fantasy Doujinshi"), folklore))
                    add(fixtureWork(key, "tag-is-not-a-category", language, category.copy(type = "tag"), fantasy, folklore))
                    if (native.getValue(key).isEmpty()) {
                        add(fixtureWork(key, "wrong-language", SourceTag("/language/english/", "English", "language"),
                            category, fantasy, folklore))
                    }
                }
                // For Spanish, all first pages are locally empty; only Nhentai has another page.
                BrowsePage(if (paginate) decoys else decoys + matching.getValue(key), paginate && key == "nhentai")
            }
            val calls = ConcurrentLinkedQueue<Triple<String, Int, BrowseFilter>>()
            lateinit var vm: ReaderViewModel
            compose.runOnUiThread {
                vm = ReaderViewModel(
                    app,
                    authorPage = { creator, page, browse ->
                        val key = sourceKey(creator.id)
                        calls += Triple(key, page, browse)
                        when {
                            page == 1 -> firstPages.getValue(key)
                            page == 2 && paginate && key == "nhentai" -> BrowsePage(listOf(matching.getValue(key)), false)
                            else -> error("Unexpected creator page: $key/$page")
                        }
                    },
                    savedState = SavedStateHandle(),
                    pageSource = offlineSource,
                    discoverySettings = settings,
                )
                vm.showAuthorWorks(creators, workFilter = filter)
            }
            try {
                val first = withTimeout(5000) { vm.authorFeed.first { it.filter == filter && !it.loading } }
                assertEquals(creators.map { it.id }, first.context)
                assertTrue("$label: ${first.errors}", first.errors.isEmpty())
                assertEquals("$label metadata failures", 0, first.incompleteMetadata)
                assertEquals("$label first-page requests", keys.size, calls.size)
                assertEquals("$label native languages", native, calls.associate { (key, page, browse) ->
                    assertEquals(1, page)
                    assertTrue(browse.tags.isEmpty())
                    assertEquals("", browse.category)
                    key to browse.language
                })
                assertEquals("$label visible titles", if (paginate) emptySet() else matching.values.map { it.id }.toSet(),
                    first.items.map { it.id }.toSet())
                assertEquals("$label has more", paginate, first.hasMore)
                if (paginate) {
                    compose.runOnUiThread { vm.loadAuthorWorks() }
                    val next = withTimeout(5000) { vm.authorFeed.first { !it.loading && !it.hasMore } }
                    assertTrue(next.errors.toString(), next.errors.isEmpty())
                    assertEquals(listOf(matching.getValue("nhentai").id), next.items.map { it.id })
                    assertEquals(keys.size + 1, calls.size)
                    val (key, page, browse) = calls.last()
                    assertEquals("nhentai", key)
                    assertEquals(2, page)
                    assertEquals("", browse.language)
                }
            } finally { compose.runOnUiThread { vm.viewModelScope.cancel() } }
        }
    }

    private fun fixtureWork(source: String, name: String, vararg metadata: SourceTag): Manga {
        val tags = JSONArray(metadata.map { tag ->
            JSONObject().put("id", tag.id).put("name", tag.name).put("type", tag.type)
        })
        return Manga(sourceId(source, "/title/$name"), name, "", "", tagsJson = tags.toString())
    }

    @Test fun asuraAndBothAtsumaruCatalogsReachCreatorProviderWithNativeRanking() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app) { creator, page, filter ->
                val key = sourceKey(creator.id)
                assertEquals(1, page)
                assertTrue(filter.sort in app.source.sorts(key))
                BrowsePage(listOf(Manga(sourceId(key, "/manga/creator-fixture"), filter.sort, "", "")), false)
            }
        }
        try {
            for (key in listOf("asura", "atsu", "atsuadult")) {
                val creator = Creator(sourceId(key, "/author/fixture"), "Fixture author", "author")
                for (sort in listOf(AuthorSort.LATEST, AuthorSort.POPULAR)) {
                    compose.runOnUiThread { vm.showAuthorWorks(listOf(creator), sort) }
                    val feed = withTimeout(5000) { vm.authorFeed.first { it.context == listOf(creator.id) && it.sort == sort && !it.loading } }
                    assertTrue(feed.errors.toString(), feed.errors.isEmpty())
                    assertEquals(listOf(sort.sourceSort(key)), feed.items.map { it.title })
                    assertEquals(key, sourceKey(feed.items.single().id))
                }
            }
        } finally { compose.runOnUiThread { vm.viewModelScope.cancel() } }
    }
}
