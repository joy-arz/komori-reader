package app.komori

import android.app.Application
import androidx.room.Room
import app.komori.data.*
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import app.komori.ui.CoverFallbackInterceptor
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

class KomoriApp : Application(), ImageLoaderFactory {
    private val applicationScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    internal val compressionBatch by lazy { CompressionBatch(this, applicationScope) }
    internal var downloadRuntime: DownloadRuntime? = null
    internal var startupRecovery: kotlinx.coroutines.Job? = null
        private set

    internal var legacySourceInstall = false
        private set

    override fun onCreate() {
        super.onCreate()
        legacySourceInstall = getDatabasePath("komori.db").exists() ||
            java.io.File(filesDir, "datastore/settings.preferences_pb").exists()
        // Room recovery and UI collectors can create the database before DataStore's
        // first edit. Record fresh provenance before either has a chance to run.
        inheritSourceDefaults = SourceConsentPolicy.inheritLegacyDefaults(legacySourceInstall, noBackupFilesDir)
        startupRecovery = applicationScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { AppUpdates.recoverTemporaryFiles(this@KomoriApp) }
                runCatching { app.komori.ui.ReaderCacheFiles.clean(java.io.File(cacheDir, "reader")) }
                runCatching { LocalFiles.recoverInterrupted(this@KomoriApp) }
            }
            val current = settings.flow.first()
            if (!current.preferencesUnavailable) {
                runCatching { LibraryCheckScheduler.schedule(this@KomoriApp, current) }.onFailure(::logStartupFailure)
                runCatching { BackupScheduler.schedule(this@KomoriApp, current) }.onFailure(::logStartupFailure)
                runCatching { kickDownloadQueue(this@KomoriApp) }.onFailure(::logStartupFailure)
            }
        }
    }

    private fun logStartupFailure(failure: Throwable) {
        if (failure is kotlinx.coroutines.CancellationException) throw failure
        android.util.Log.w("KomoriStartup", "Background recovery could not complete", failure)
    }

    val database by lazy {
        Room.databaseBuilder(this, LibraryDatabase::class.java, "komori.db")
            .addMigrations(SCROLL_MIGRATION, READER_MODE_MIGRATION, FEED_MIGRATION, METADATA_MIGRATION, ORGANIZATION_MIGRATION, LIBRARY_ORDER_MIGRATION, SAVED_IMAGES_MIGRATION)
            .build()
    }
    val dao
        get() = database.dao()

    private var inheritSourceDefaults = false
    val settings by lazy { SettingsStore(this, inheritSourceDefaults) }
    val sessions by lazy { SourceSessions(this) }
    val source by lazy { Sources(sessions.client(), MangaDex.client()) }

    override fun newImageLoader() =
        ImageLoader.Builder(this)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.12).build() }
            .okHttpClient(source.client)
            .components {
                add(CoverFallbackInterceptor(source.coverRecovery, DiscoveryAccess(settings.flow)))
                if (android.os.Build.VERSION.SDK_INT >= 28) add(coil.decode.ImageDecoderDecoder.Factory())
                else add(coil.decode.GifDecoder.Factory())
            }
            .crossfade(false)
            .build()
}
