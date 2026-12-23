package app.komori

import androidx.test.runner.AndroidJUnitRunner
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File

/** Existing integration fixtures exercise the explicitly enabled full catalog. */
class KomoriTestRunner : AndroidJUnitRunner() {
    override fun onStart() {
        // The APK upgrade probe must see installed preferences before the normal test bootstrap
        // enables sources and grants consent. Discovery consent fixtures opt out too.
        val arguments = InstrumentationRegistry.getArguments()
        if (arguments.getString("upgradePreservationPhase") in setOf("seed", "verify") ||
            arguments.getString("isolatedDiscoveryConsent") == "true") {
            super.onStart()
            return
        }
        val app = targetContext.applicationContext as KomoriApp
        runBlocking {
            val initial = app.settings.flow.first()
            File(app.getExternalFilesDir(null), "source-install-state.json").writeText(JSONObject()
                .put("legacyInstall", app.legacySourceInstall)
                .put("enabledSources", initial.enabledSources)
                .put("adultConfirmed", initial.adultSourcesConfirmed).toString())
            if (!app.legacySourceInstall) {
                check(initial.enabledSources == SourceConsentPolicy.defaultEnabled)
                check(!initial.adultSourcesConfirmed)
            }
            // This runner is also compiled against the unmodified v0.8.25 app.
            for (key in sourceNames.keys.filterNot { it == "mangadex" }) {
                if (key in SourceConsentPolicy.adultSources) app.settings.confirmAdultSource(key)
                else app.settings.enableSource(key, true)
            }
        }
        super.onStart()
    }
}
