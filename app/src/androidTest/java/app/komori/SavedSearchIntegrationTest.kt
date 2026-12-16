package app.komori

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.*
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.komori.data.*
import app.komori.ui.*
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SavedSearchIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun Interceptor.Chain.fixture(body: String, code: Int = 200) =
        Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).code(code)
            .message("Fixture").body(body.toResponseBody()).build()

    @Test fun restoredSourceClearsOldOptionsWhileLoadingAndAfterFailedTagFetch() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val startedA = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val completedA = CountDownLatch(1)
        val aCalls = AtomicInteger()
        val bCalls = AtomicInteger()
        val seenGenre = CompletableDeferred<String?>()
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            private fun terminal(call: Call) {
                if (call.request().url.encodedPath == "/manga/tag" && aCalls.get() == 2) completedA.countDown()
            }
            override fun callEnd(call: Call) = terminal(call)
            override fun callFailed(call: Call, ioe: IOException) = terminal(call)
        }).addInterceptor { chain ->
            val url = chain.request().url
            when {
                url.encodedPath == "/manga/tag" -> {
                    val name = if (aCalls.incrementAndGet() == 1) "Previous taxonomy" else {
                        startedA.countDown()
                        check(releaseA.await(10, TimeUnit.SECONDS))
                        "Late previous taxonomy"
                    }
                    chain.fixture("""{"data":[{"id":"old","attributes":{"name":{"en":"$name"}}}]}""")
                }
                url.encodedPath == "/manga" -> chain.fixture("""{"data":[]}""")
                url.encodedPath == "/browse/comics" && url.queryParameter("page") != null -> {
                    seenGenre.complete(url.queryParameter("genres"))
                    chain.fixture("")
                }
                url.encodedPath == "/browse/comics" -> {
                    bCalls.incrementAndGet()
                    chain.fixture("Unavailable fixture", 404)
                }
                else -> throw AssertionError("Unexpected request: $url")
            }
        }.build()
        val source = Sources(client)
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app, null, SavedStateHandle(), source,
                MutableStateFlow(Settings(enabledSources = "mangadex,asura")), online = { true })
            vm.chooseSource("mangadex")
            vm.loadTags()
        }
        try {
            withTimeout(5000) { vm.tags.first { it.forSource("mangadex").isNotEmpty() } }
            compose.runOnUiThread { vm.loadTags() }
            assertTrue(withContext(Dispatchers.IO) { startedA.await(5, TimeUnit.SECONDS) })

            val savedFilter = BrowseFilter(tags = setOf("action"), sort = "Latest updates")
            compose.runOnUiThread { vm.restoreSearch(SavedSearch("asura-fixture", "Asura fixture",
                NavigationState(tab = 1, source = "asura", filter = savedFilter))) }
            withTimeout(5000) { vm.activeSource.first { it == "asura" } }
            assertEquals("action", withTimeout(5000) { seenGenre.await() })
            compose.runOnUiThread {
                assertEquals(savedFilter, vm.browseFilter.value)
                assertFalse(vm.tagsLoading.value)
                assertTrue(vm.tags.value.options.isEmpty())
                vm.loadTags()
            }
            val replacementError = withTimeout(5000) { vm.tagsError.first { it != null } }
            releaseA.countDown()
            assertTrue(withContext(Dispatchers.IO) { completedA.await(5, TimeUnit.SECONDS) })
            compose.runOnUiThread {
                assertTrue(vm.tags.value.options.isEmpty())
                assertEquals(replacementError, vm.tagsError.value)
                assertFalse(vm.tagsLoading.value)
                assertEquals(savedFilter, vm.browseFilter.value)
                assertEquals(1, bCalls.get())
            }
        } finally {
            releaseA.countDown()
            compose.runOnUiThread { vm.viewModelScope.cancel() }
        }
    }

    @Test fun oversizeSearchShowsRejectionInDialogAndIsNotSaved() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val before = app.settings.flow.first().savedSearches
        val dismissed = AtomicBoolean()
        val source = Sources(OkHttpClient.Builder().addInterceptor { it.fixture("""{"data":[]}""") }.build())
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app, null, SavedStateHandle(), source,
                MutableStateFlow(Settings(enabledSources = "mangadex")), online = { true })
            vm.chooseSource("mangadex")
            vm.search("q".repeat(513))
            val snapshot = vm.currentSearchSnapshot()
            compose.activity.setContent {
                MaterialTheme { SaveSearchDialog(vm, snapshot, dismiss = { dismissed.set(true) }) }
            }
        }
        try {
            compose.onNodeWithText("Save", substring = false).performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("512 characters", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Save search").assertIsDisplayed()
            assertFalse("A rejected save must keep the dialog open", dismissed.get())
            assertEquals(before, app.settings.flow.first().savedSearches)
        } finally {
            compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} }
            val existing = savedSearches(before).map { it.id }.toSet()
            savedSearches(app.settings.flow.first().savedSearches)
                .filter { it.id !in existing && it.name == "q".repeat(100) }.forEach { app.settings.removeSearch(it.id) }
        }
    }

    @Test fun restoringAStoredSearchDoesNotGrantSourcePermission() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val deniedRequests = AtomicInteger()
        val source = Sources(OkHttpClient.Builder().addInterceptor {
            deniedRequests.incrementAndGet()
            it.fixture("")
        }.build())
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app, null, SavedStateHandle(), source,
                MutableStateFlow(Settings(enabledSources = "mangadex")), online = { true })
            vm.restoreSearch(SavedSearch("denied", "Denied", NavigationState(tab = 1,
                source = "zap", filter = BrowseFilter(tags = setOf("fixture")))))
        }
        try {
            val error = withTimeout(5000) { vm.error.first { it != null } }
            assertTrue(error.orEmpty().contains("Enable this source"))
            assertEquals(0, deniedRequests.get())
            assertNotEquals("zap", vm.activeSource.value)
        } finally { compose.runOnUiThread { vm.viewModelScope.cancel() } }
    }

    @Test fun revokedSourceCannotSilentlySaveTheReplacementSearchFromAnOpenDialog() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val before = app.settings.flow.first().savedSearches
        val permissions = MutableStateFlow(Settings(enabledSources = "mangadex,asura"))
        val source = Sources(OkHttpClient.Builder().addInterceptor { it.fixture("""{"data":[]}""") }.build())
        val dismissed = AtomicBoolean()
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app, null, SavedStateHandle(), source, permissions, online = { true })
            vm.chooseSource("mangadex")
            vm.search("Original fixture")
            val snapshot = vm.currentSearchSnapshot()
            compose.activity.setContent { MaterialTheme { SaveSearchDialog(vm, snapshot) { dismissed.set(true) } } }
        }
        try {
            compose.onNodeWithText("Original fixture").assertIsDisplayed()
            permissions.value = Settings(enabledSources = "asura")
            withTimeout(5000) { vm.discoverySources.first { it == listOf("asura") } }
            compose.runOnUiThread { vm.ensureDiscoverSource(listOf("asura")) }
            assertEquals("asura", vm.activeSource.value)
            compose.onNodeWithText("Save", substring = false).performClick()
            compose.onNodeWithText("Enable this source", substring = true).assertIsDisplayed()
            assertFalse(dismissed.get())
            assertEquals(before, app.settings.flow.first().savedSearches)
        } finally { compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} } }
    }

    @Test fun savedSearchesSurviveDiskReopenAndWritesPreserveUnreadableLegacyRows() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val file = File(app.cacheDir, "saved-search-${UUID.randomUUID()}.preferences_pb")
        suspend fun withStore(block: suspend (SettingsStore, androidx.datastore.core.DataStore<Preferences>) -> Unit) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val data = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
            try { block(SettingsStore(app, preferences = data), data) }
            finally { scope.cancel(); scope.coroutineContext[Job]?.join() }
        }
        val unreadable = JSONObject().put("id", "large-legacy").put("name", "Unreadable")
            .put("navigation", NavigationState(tab = 1, source = "asura",
                filter = BrowseFilter(tags = setOf("a".repeat(32768)))).encode())
        val key = stringPreferencesKey("savedSearches")
        val restored = SavedSearch("new", "x".repeat(98) + "😀", NavigationState(tab = 1, source = "mangadex",
            query = "q".repeat(510) + "😀", filter = BrowseFilter("Title", (1..20).map { "tag-$it" }.toSet(),
                language = "ja", category = "ko", status = "completed", ratings = setOf("safe", "erotica"))))
        try {
            withStore { store, data ->
                store.enableSource("mangadex", true)
                data.edit { it[key] = JSONArray().put(unreadable).toString() }
                store.saveSearch(restored)
                val saved = store.flow.first().savedSearches
                assertEquals(unreadable.toString(), JSONArray(saved).getJSONObject(0).toString())
                assertEquals(listOf(restored), savedSearches(saved))
                for (bad in listOf(restored.copy(id = "bad", name = "x\uD83D"),
                    restored.copy(id = "bad", navigation = restored.navigation.copy(query = "x\uD83D")))) {
                    assertTrue(runCatching { store.saveSearch(bad) }.exceptionOrNull() is IllegalArgumentException)
                    assertEquals(saved, data.data.first()[key])
                }
                store.enableSource("mangadex", false)
                assertTrue(runCatching { store.saveSearch(restored.copy(id = "revoked")) }.exceptionOrNull() is DiscoveryDenied)
                assertEquals(saved, data.data.first()[key])
            }
            withStore { store, data ->
                assertEquals(listOf(restored), savedSearches(store.flow.first().savedSearches))
                store.removeSearch(restored.id)
                val remaining = JSONArray(data.data.first()[key])
                assertEquals(1, remaining.length())
                assertEquals(unreadable.toString(), remaining.getJSONObject(0).toString())
                store.enableSource("mangadex", true)
                val escaped = """[{"id":"malformed","name":"\uD800","navigation":"{}"},{"id":"other","name":"Other","navigation":"{}"}]"""
                data.edit { it[key] = escaped }
                assertTrue(runCatching { store.saveSearch(restored) }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(runCatching { store.removeSearch("other") }.exceptionOrNull() is IllegalArgumentException)
                assertEquals(escaped, data.data.first()[key])
            }
            assertEquals("x".repeat(99), searchNamePrefix("x".repeat(99) + "😀"))
            assertEquals(restored.name, searchNamePrefix(restored.name + "ignored"))
        } finally { file.delete() }
    }
}
