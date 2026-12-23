package app.komori

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.*
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import app.komori.ui.UpdateViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SourceConsentTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun nativeSourceClientsUseAndroidDns() {
        val app = compose.activity.application as KomoriApp
        assertSame(Dns.SYSTEM, app.source.client.dns)
        assertSame(Dns.SYSTEM, MangaDex.client().dns)
    }

    @Test fun realStoreMigratesDefaultsPreservesChoicesAndRequiresAtomicConsent() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        suspend fun withStore(legacy: Boolean, values: Map<String, String>, block: suspend (SettingsStore) -> Unit) {
            val file = File(app.cacheDir, "source-consent-${UUID.randomUUID()}.preferences_pb")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val data = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
            try {
                data.edit { p -> values.forEach { (key, value) -> p[stringPreferencesKey(key)] = value } }
                block(SettingsStore(app, legacy, data))
            } finally { scope.cancel(); scope.coroutineContext[Job]?.join(); file.delete() }
        }
        withStore(false, emptyMap()) { store ->
            val fresh = store.flow.first()
            assertEquals("asura,hive,demonic,weeb,atsu", fresh.enabledSources)
            assertFalse(fresh.adultSourcesConfirmed)
            assertFalse("MangaDex is non-adult and disabled initially", "mangadex" in fresh.enabledSources.split(','))
            assertTrue(runCatching { store.enableSource("nhentai", true) }.isFailure)
            assertEquals("asura,hive,demonic,weeb,atsu", store.flow.first().enabledSources)
            store.confirmAdultSource("nhentai")
            store.enableSource("zap", true)
            store.enableSource("nhentai", false)
            assertTrue(store.flow.first().adultSourcesConfirmed)
            store.enableSource("nhentai", true)
            assertTrue("nhentai" in store.flow.first().enabledSources.split(','))
            assertTrue(runCatching { store.enableSource("mangadex", true) }.isFailure)
            store.enableSource("manhwadesu", true)
            assertTrue("manhwadesu" in store.flow.first().enabledSources.split(','))
        }
        withStore(true, emptyMap()) { store ->
            assertEquals(SourceConsentPolicy.legacyEnabled, store.flow.first().enabledSources)
            assertTrue(store.flow.first().adultSourcesConfirmed)
        }
        for (choices in listOf("", "weeb", "mangadex,zap")) withStore(true, mapOf("enabledSources" to choices)) { store ->
            val value = store.flow.first()
            assertEquals(choices.removePrefix("mangadex,"), value.enabledSources)
            assertEquals("zap" in choices, value.adultSourcesConfirmed)
            assertEquals("mangadex" in choices, value.legacyMangaDexChecks)
            store.enableSource("asura", true)
            assertEquals("mangadex" in choices, store.flow.first().legacyMangaDexChecks)
        }
    }

    @Test fun firstAdultToggleCanBeDeclinedThenConfirmedOnceAcrossSourcesAndViewModels() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val previous = app.settings.flow.first()
        try {
            sourceNames.keys.forEach { app.settings.enableSource(it, it in setOf("demonic", "weeb")) }
            app.settings.set("adultSourcesConfirmed", false)
            lateinit var model: ReaderViewModel
            val activity = compose.activity
            compose.runOnUiThread {
                val provider = ViewModelProvider(activity)
                provider[UpdateViewModel::class.java].dismiss()
                model = provider[ReaderViewModel::class.java]
                model.currentTab.value = 4
            }
            fun awaitSettings(predicate: (Settings) -> Boolean) {
                compose.waitUntil(5000) { predicate(model.settings.value) }
                assertTrue("The UI state must also be committed to storage", runBlocking { predicate(app.settings.flow.first()) })
            }
            awaitSettings { !it.adultSourcesConfirmed && it.enabledSources.split(',').toSet() == setOf("demonic", "weeb") }
            compose.onNodeWithText("Sources").performClick()
            compose.onNodeWithContentDescription("Enable Nhentai").performScrollTo().performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText("Adults only · 18+").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Adults only · 18+").assertIsDisplayed()
            assertFalse("nhentai" in app.settings.flow.first().enabledSources.split(','))
            compose.onNodeWithText("No, keep disabled").performClick()
            compose.onNodeWithText("Adults only · 18+").assertDoesNotExist()
            assertFalse(app.settings.flow.first().adultSourcesConfirmed)
            compose.onNodeWithContentDescription("Enable Nhentai").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText("Adults only · 18+").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("I am 18 or older").performClick()
            awaitSettings { it.adultSourcesConfirmed && "nhentai" in it.enabledSources.split(',') }
            compose.onNodeWithContentDescription("Enable Nhentai").assertIsOn()
            compose.waitUntil(5000) { model.pendingAdultSource.value == null }
            compose.onNodeWithContentDescription("Enable HentaiZap").performScrollTo().performClick()
            awaitSettings { "zap" in it.enabledSources.split(',') }
            compose.onNodeWithContentDescription("Enable HentaiZap").assertIsOn()
            compose.onNodeWithText("Adults only · 18+").assertDoesNotExist()
            compose.onNodeWithContentDescription("Enable Atsumaru 18+").performScrollTo().performClick()
            awaitSettings { "atsuadult" in it.enabledSources.split(',') }
            compose.onNodeWithContentDescription("Enable Atsumaru 18+").assertIsOn()
            compose.onNodeWithText("Adults only · 18+").assertDoesNotExist()
            val reopened = withContext(Dispatchers.Main) { ReaderViewModel(app) }
            try {
                withTimeout(5000) { reopened.settings.first { it.adultSourcesConfirmed && "atsuadult" in it.enabledSources.split(',') } }
                withContext(Dispatchers.Main) { reopened.enableSource("imhentai", true) }.join()
                awaitSettings { "imhentai" in it.enabledSources.split(',') }
                assertNull(reopened.pendingAdultSource.value)
            } finally {
                withContext(Dispatchers.Main) { reopened.viewModelScope.cancel() }
            }
            compose.onNodeWithContentDescription("Enable ImHentai").performScrollTo().assertIsOn()
            compose.onNodeWithText("Adults only · 18+").assertDoesNotExist()
        } finally {
            for (key in sourceNames.keys) {
                if (key in previous.enabledSources.split(',') && key in SourceConsentPolicy.adultSources) app.settings.confirmAdultSource(key)
                else app.settings.enableSource(key, key in previous.enabledSources.split(','))
            }
            app.settings.set("adultSourcesConfirmed", previous.adultSourcesConfirmed)
        }
    }
}
