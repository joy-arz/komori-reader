package app.komori

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.komori.data.Settings
import app.komori.data.SettingsStore
import app.komori.data.SourceDnsProvider
import app.komori.ui.SourceDnsSettings
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SourceDnsSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun selectsProviderAndReopensPersistedChoice() = runBlocking<Unit> {
        val context = compose.activity.applicationContext
        val file = File(context.cacheDir, "dns-${UUID.randomUUID()}.preferences_pb")
        suspend fun withStore(block: suspend (SettingsStore) -> Unit) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                block(SettingsStore(context, preferences = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })))
            } finally { scope.coroutineContext[Job]?.cancelAndJoin() }
        }
        try {
            withStore { store ->
                val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                compose.runOnUiThread {
                    compose.activity.setContent {
                        val settings by store.flow.collectAsState(Settings())
                        MaterialTheme {
                            SourceDnsSettings(settings.sourceDnsProvider) { provider ->
                                writes.launch { store.sourceDnsProvider(provider) }
                            }
                        }
                    }
                }
                try {
                    compose.onNodeWithText("DNS provider: Cloudflare").performClick()
                    compose.onNodeWithText("Google").performClick()
                    compose.waitUntil(5000) {
                        compose.onAllNodesWithText("DNS provider: Google").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("DNS provider: Google").assertIsDisplayed().performClick()
                    compose.onNodeWithText("OpenDNS").assertIsDisplayed()
                    compose.onNodeWithText("Device DNS").performScrollTo().performClick()
                    compose.waitUntil(5000) {
                        compose.onAllNodesWithText("DNS provider: Device DNS").fetchSemanticsNodes().isNotEmpty()
                    }
                } finally {
                    compose.runOnUiThread { compose.activity.setContent {} }
                    writes.coroutineContext[Job]?.cancelAndJoin()
                }
            }
            withStore { store ->
                assertEquals(SourceDnsProvider.DEVICE, store.flow.first().sourceDnsProvider)
                assertEquals(SourceDnsProvider.DEVICE, store.sourceDnsProviders.first())
            }
        } finally { file.delete() }
    }
}
