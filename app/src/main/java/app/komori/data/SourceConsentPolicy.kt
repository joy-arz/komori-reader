package app.komori.data

import java.io.File
import java.io.IOException

object SourceConsentPolicy {
    val adultSources = setOf("zap", "imhentai", "nhentai", "manhwa18", "manhwa18cc", "atsuadult") + indonesianSources
    const val defaultEnabled = "asura,hive,demonic,weeb,atsu"
    const val legacyEnabled = "demonic,weeb,zap,imhentai,nhentai,manhwa18,manhwa18cc"

    data class Initial(val enabled: String, val confirmed: Boolean)

    /** Presence only; never stores consent or replaces explicit DataStore choices. */
    internal fun inheritLegacyDefaults(existingData: Boolean, directory: File): Boolean {
        val fresh = File(directory, "fresh-source-defaults")
        if (existingData) return !fresh.exists()
        try {
            fresh.createNewFile()
        } catch (_: IOException) {
            // Storage failure must not enable legacy defaults on a new installation.
        }
        return false
    }

    fun initial(existing: String?, legacyInstall: Boolean, confirmed: Boolean?): Initial {
        val enabled = existing ?: if (legacyInstall) legacyEnabled else defaultEnabled
        return Initial(enabled, confirmed ?: enabled.split(',').any { it in adultSources })
    }

    fun needsConfirmation(source: String, enabled: Boolean, confirmed: Boolean) =
        enabled && source in adultSources && !confirmed

    fun canDiscover(source: String, settings: Settings): Boolean =
        !settings.preferencesUnavailable && source in sourceNames &&
            source in settings.enabledSources.split(',') &&
            (source !in adultSources || settings.adultSourcesConfirmed)

    fun discoverySources(settings: Settings): List<String> =
        enabledSourceOrder(settings).filter { canDiscover(it, settings) }

    /** This gates catalog diagnostics and browser launch, not access to saved titles. */
    fun canUseSourceTools(source: String, settings: Settings): Boolean =
        !settings.preferencesUnavailable && source in selectableSourceNames && (source !in adultSources ||
            settings.adultSourcesConfirmed && source in settings.enabledSources.split(','))
}
