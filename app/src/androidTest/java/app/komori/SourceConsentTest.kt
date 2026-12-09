package app.komori

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import app.komori.ui.SettingsScreen
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SourceConsentTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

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
            store.enableSource("mangadex", true)
            assertTrue("mangadex" in store.flow.first().enabledSources.split(','))
        }
        withStore(true, emptyMap()) { store ->
            assertEquals(SourceConsentPolicy.legacyEnabled, store.flow.first().enabledSources)
            assertTrue(store.flow.first().adultSourcesConfirmed)
        }
        for (choices in listOf("", "weeb", "mangadex,zap")) withStore(true, mapOf("enabledSources" to choices)) { store ->
            val value = store.flow.first()
            assertEquals(choices, value.enabledSources)
            assertEquals("zap" in choices, value.adultSourcesConfirmed)
        }
    }

    @Test fun firstAdultToggleCanBeDeclinedThenConfirmedOnceAcrossSourcesAndViewModels() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val previous = app.settings.flow.first()
        val currentModel = mutableStateOf<ReaderViewModel?>(null)
        try {
            sourceNames.keys.forEach { app.settings.enableSource(it, it in setOf("demonic", "weeb")) }
            app.settings.set("adultSourcesConfirmed", false)
            fun awaitSettings(predicate: (Settings) -> Boolean) {
                compose.waitUntil(5000) { currentModel.value?.settings?.value?.let(predicate) == true }
                assertTrue("The UI state must also be committed to storage", runBlocking { predicate(app.settings.flow.first()) })
            }
            val activity = compose.activity
            compose.runOnUiThread {
                currentModel.value = ReaderViewModel(app)
                // Mount a fresh host once instead of replacing the content of a live composition.
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        MaterialTheme {
                            currentModel.value?.let { model ->
                                val settings by model.settings.collectAsStateWithLifecycle()
                                SettingsScreen(model, settings)
                            }
                        }
                    }
                })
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
            compose.waitUntil(5000) { currentModel.value!!.pendingAdultSource.value == null }
            compose.onNodeWithContentDescription("Enable HentaiZap").performScrollTo().performClick()
            awaitSettings { "zap" in it.enabledSources.split(',') }
            compose.onNodeWithContentDescription("Enable HentaiZap").assertIsOn()
            compose.onNodeWithText("Adults only · 18+").assertDoesNotExist()
            compose.onNodeWithContentDescription("Enable Atsumaru 18+").performScrollTo().performClick()
            awaitSettings { "atsuadult" in it.enabledSources.split(',') }
            compose.onNodeWithContentDescription("Enable Atsumaru 18+").assertIsOn()
            compose.onNodeWithText("Adults only · 18+").assertDoesNotExist()
            compose.onNodeWithText("All settings").performClick()
            compose.runOnIdle {
                currentModel.value!!.viewModelScope.cancel()
                currentModel.value = ReaderViewModel(app)
            }
            awaitSettings { it.adultSourcesConfirmed && "atsuadult" in it.enabledSources.split(',') }
            compose.onNodeWithText("Sources").performClick()
            compose.onNodeWithContentDescription("Enable ImHentai").performScrollTo().performClick()
            awaitSettings { "imhentai" in it.enabledSources.split(',') }
            compose.onNodeWithContentDescription("Enable ImHentai").assertIsOn()
            compose.onNodeWithText("Adults only · 18+").assertDoesNotExist()
        } finally {
            withContext(Dispatchers.Main) { currentModel.value?.viewModelScope?.cancel() }
            for (key in sourceNames.keys) {
                if (key in previous.enabledSources.split(',') && key in SourceConsentPolicy.adultSources) app.settings.confirmAdultSource(key)
                else app.settings.enableSource(key, key in previous.enabledSources.split(','))
            }
            app.settings.set("adultSourcesConfirmed", previous.adultSourcesConfirmed)
        }
    }
}
