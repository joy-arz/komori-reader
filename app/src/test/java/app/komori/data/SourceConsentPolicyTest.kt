package app.komori.data

import org.junit.Assert.*
import org.junit.Test

class SourceConsentPolicyTest {
    @Test fun optedInLegacyChecksNeverReactivateDiscoveryAndRespectLiveToggles() = kotlinx.coroutines.runBlocking {
        val live = kotlinx.coroutines.flow.MutableStateFlow(Settings(enabledSources = "zap,weeb", legacyMangaDexChecks = true))
        val manual = libraryCheckAccess(live, manual = true)
        val scheduled = libraryCheckAccess(live, manual = false)
        val authors = libraryCheckAccess(live, manual = true, authors = true)
        assertTrue(manual.allows("mangadex"))
        assertFalse(SourceConsentPolicy.canDiscover("mangadex", live.value))
        assertFalse(scheduled.allows("mangadex"))
        assertFalse(manual.allows("zap"))
        assertFalse(authors.allows("weeb"))
        live.value = live.value.copy(checkAuthors = true, libraryCheckHours = 12, adultSourcesConfirmed = true)
        assertTrue(scheduled.allows("mangadex"))
        assertFalse(authors.allows("mangadex"))
        assertTrue(authors.allows("weeb"))
        assertTrue(scheduled.allows("zap"))
        live.value = live.value.copy(preferencesUnavailable = true)
        assertFalse(manual.allows("mangadex"))
    }

    @Test fun roomCreationBeforeConsentCannotPromoteAFreshInstallToLegacyDefaults() {
        val directory = java.nio.file.Files.createTempDirectory("source-install").toFile()
        try {
            assertTrue(SourceConsentPolicy.inheritLegacyDefaults(true, directory))
            assertFalse(SourceConsentPolicy.inheritLegacyDefaults(false, directory))
            // Relaunch after Room has created its file but before the first settings write.
            val inherit = SourceConsentPolicy.inheritLegacyDefaults(true, directory)
            val first = SourceConsentPolicy.initial(null, inherit, null)
            assertEquals(SourceConsentPolicy.defaultEnabled, first.enabled)
            assertFalse(first.confirmed)
            assertEquals(SourceConsentPolicy.Initial("zap", true), SourceConsentPolicy.initial("zap", inherit, true))
        } finally { directory.deleteRecursively() }
    }

    @Test fun discoveryRequiresReadableSettingsEnablementAndAdultConsent() {
        val fresh = Settings()
        assertTrue(SourceConsentPolicy.canDiscover("weeb", fresh))
        assertFalse(SourceConsentPolicy.canDiscover("mangadex", fresh))
        assertFalse(SourceConsentPolicy.canDiscover("zap", fresh.copy(enabledSources = "zap")))
        assertFalse(SourceConsentPolicy.canDiscover("zap", fresh.copy(adultSourcesConfirmed = true)))
        val approved = fresh.copy(enabledSources = "zap,mangadex", adultSourcesConfirmed = true)
        assertTrue(SourceConsentPolicy.canDiscover("zap", approved))
        assertTrue(SourceConsentPolicy.canDiscover("mangadex", approved))
        assertFalse(SourceConsentPolicy.canDiscover("unknown", approved.copy(enabledSources = "unknown")))
        assertTrue(SourceConsentPolicy.discoverySources(approved.copy(preferencesUnavailable = true)).isEmpty())
    }

    @Test fun toolsRequireBothApprovalAndEnablementForAdultSources() {
        val unapproved = Settings(enabledSources = "zap", adultSourcesConfirmed = false)
        assertFalse(SourceConsentPolicy.canUseSourceTools("zap", unapproved))
        val previouslyApproved = unapproved.copy(enabledSources = "demonic", adultSourcesConfirmed = true)
        assertFalse(SourceConsentPolicy.canUseSourceTools("zap", previouslyApproved))
        assertTrue(SourceConsentPolicy.canUseSourceTools("zap", previouslyApproved.copy(enabledSources = "zap")))
        assertTrue(SourceConsentPolicy.canUseSourceTools("weeb", previouslyApproved))
        assertFalse(SourceConsentPolicy.canUseSourceTools("unknown", previouslyApproved))
    }
    @Test fun freshInstallsEnableOnlyGeneralSources() {
        val initial = SourceConsentPolicy.initial(null, false, null)
        assertEquals("asura,hive,demonic,weeb,atsu", initial.enabled)
        assertFalse(initial.confirmed)
        assertTrue(SourceConsentPolicy.adultSources.none { it in initial.enabled.split(',') })
    }
    @Test fun implicitLegacyDefaultsStayEnabledOnUpgrade() {
        val initial = SourceConsentPolicy.initial(null, true, null)
        assertEquals(SourceConsentPolicy.legacyEnabled, initial.enabled)
        assertTrue(initial.confirmed)
    }
    @Test fun explicitUpgradeChoicesAreNeverReplacedByDefaults() {
        for (sources in listOf("", "weeb", "demonic,nhentai", "manhwa18cc")) {
            val initial = SourceConsentPolicy.initial(sources, true, null)
            assertEquals(sources, initial.enabled)
            assertEquals(sources.split(',').any { it in SourceConsentPolicy.adultSources }, initial.confirmed)
        }
    }
    @Test fun confirmationIsGlobalPersistentAndNeverNeededToDisable() {
        for (source in sourceNames.keys) {
            assertEquals(source in SourceConsentPolicy.adultSources, SourceConsentPolicy.needsConfirmation(source, true, false))
            assertFalse(SourceConsentPolicy.needsConfirmation(source, true, true))
            assertFalse(SourceConsentPolicy.needsConfirmation(source, false, false))
        }
        assertTrue(SourceConsentPolicy.initial("demonic", false, true).confirmed)
    }
}
