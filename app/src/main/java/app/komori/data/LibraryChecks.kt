package app.komori.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import androidx.work.*
import app.komori.KomoriApp
import app.komori.MainActivity
import app.komori.R
import app.komori.domain.ChapterPolicy
import app.komori.domain.ChapterPreferences
import java.util.concurrent.TimeUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

object LibraryCheckScheduler {
    fun schedule(context: Context, settings: Settings) {
        val manager = WorkManager.getInstance(context)
        if (settings.libraryCheckHours == 0) {
            manager.cancelUniqueWork("library-periodic-check")
            manager.cancelAllWorkByTag("library-check-continuation")
            return
        }
        val request = PeriodicWorkRequestBuilder<LibraryCheckWorker>(settings.libraryCheckHours.toLong(), TimeUnit.HOURS)
            .setInitialDelay(settings.libraryCheckHours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints(settings)).build()
        manager.enqueueUniquePeriodicWork("library-periodic-check", ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun now(context: Context, settings: Settings) = WorkManager.getInstance(context)
        .enqueueUniqueWork("library-check-now", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<LibraryCheckWorker>().setInputData(workDataOf("manual" to true))
                .addTag("library-manual-refresh").setConstraints(constraints(settings)).build())

    internal fun constraints(settings: Settings) = Constraints.Builder()
        .setRequiredNetworkType(if (settings.checkWifi) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(true).build()
}

/** The legacy MangaDex opt-in is for chapter checks only, never new discovery. */
internal fun libraryCheckAccess(settings: Flow<Settings>, manual: Boolean, authors: Boolean = false) =
    DiscoveryAccess(settings.map { current ->
        when {
            !manual && current.libraryCheckHours == 0 || authors && !current.checkAuthors ->
                current.copy(enabledSources = "")
            !authors && current.legacyMangaDexChecks ->
                current.copy(enabledSources = current.enabledSources + ",mangadex")
            else -> current
        }
    })

internal suspend fun refreshSavedChapters(
    database: LibraryDatabase, access: DiscoveryAccess, bookId: String, settings: Settings,
    fetch: suspend (String) -> List<Chapter>,
) {
    val dao = database.dao()
    val key = sourceKey(bookId)
    val pref = dao.titlePreferences(bookId)
    val language = sourceReadingLanguage(bookId, settings.language, pref?.language.orEmpty())
    val oldFeed = dao.feed(bookId, language)
    val oldIds = oldFeed?.let { JSONArray(it.releaseIds).let { rows -> (0 until rows.length()).map { rows.getString(it) }.toSet() } }
    val old = oldIds?.let { ids -> dao.chapters(bookId).filter { it.id in ids }.map { it.release() } }
    if (dao.shelf(bookId)?.saved != true) return
    access.request(key) {
        val fresh = fetch(language)
        val selected = ChapterPolicy.select(fresh.map { it.release() }, ChapterPreferences(language, settings.smart, pref?.groupId.orEmpty(), pref?.strict ?: false))
        val completed = dao.observeProgressForManga(bookId).first().filter { it.completed }.map { it.chapterKey }.toSet()
        val added = LibraryUpdateDiff.chapters(old, selected, completed)
        database.withTransaction {
            access.check(key)
            // Another check or a foreground refresh may have committed in flight.
            if (dao.shelf(bookId)?.saved != true || dao.feed(bookId, language) != oldFeed) return@withTransaction
            dao.saveFeed(bookId, language, fresh)
            dao.putLibraryUpdates(added.map { LibraryUpdate(bookId, it.id, it.label, System.currentTimeMillis()) })
            access.check(key)
        }
    }
}

/** At most fifty titles per work request; continuations retain their cursor in WorkManager. */
class LibraryCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private fun shouldDefer(settings: Settings) = settings.preferencesUnavailable ||
        settings.checkWifi && applicationContext.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    override suspend fun doWork(): Result {
        val app = applicationContext as KomoriApp
        val settings = app.settings.flow.first()
        if (settings.preferencesUnavailable) return Result.retry()
        val manual = inputData.getBoolean("manual", false)
        if (!manual && settings.libraryCheckHours == 0) return Result.success()
        val after = inputData.getString("after").orEmpty()
        val cycle = inputData.getString("cycle") ?: "$id-${System.currentTimeMillis() / TimeUnit.HOURS.toMillis(12)}"
        val failuresBefore = inputData.getInt("failuresBefore", 0)
        val access = libraryCheckAccess(app.settings.flow, manual)
        val refreshSources = access.sources.first().toSet()
        val books = app.dao.observeShelf().first().filter { it.saved && sourceKey(it.mangaId) in refreshSources }
            .map { it.mangaId }.sorted().filter { it > after }
        var checked = 0
        var failed = 0
        var cursor = after
        val start = System.nanoTime()
        for (bookId in books.take(50)) {
            if (checked > 0 && System.nanoTime() - start > TimeUnit.MINUTES.toNanos(6)) break
            try {
                val current = app.settings.flow.first()
                if (shouldDefer(current)) return Result.retry()
                refreshSavedChapters(app.database, access, bookId, current) { language ->
                    app.source.chapters(bookId, language)
                }
            } catch (_: DiscoveryDenied) {
                // Revocation is not a refresh error.
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed++; app.settings.checkStatus("Some titles could not refresh: ${connectionMessage(e)}") }
            cursor = bookId
            checked++
        }
        val current = app.settings.flow.first()
        if (!manual && !current.preferencesUnavailable && current.libraryCheckHours == 0) return Result.success()
        if (shouldDefer(current)) return Result.retry()
        if (books.size > checked) {
            val continuation = OneTimeWorkRequestBuilder<LibraryCheckWorker>()
                .setInputData(workDataOf("after" to cursor, "cycle" to cycle, "manual" to manual, "failuresBefore" to (failed + failuresBefore)))
                .setConstraints(LibraryCheckScheduler.constraints(current))
                .addTag(if (manual) "library-manual-continuation" else "library-check-continuation")
                .addTag(if (manual) "library-manual-refresh" else "library-scheduled-refresh").build()
            WorkManager.getInstance(app).enqueueUniqueWork("library-check-$cycle-$cursor", ExistingWorkPolicy.KEEP, continuation).result.get()
            app.settings.checkStatus("Chapter checks continuing · ${if (failed > 0) "$failed refresh errors in this batch" else "next batch queued"}")
        } else {
            if (current.checkAuthors) failed += checkAuthors(app, manual) ?: return Result.retry()
            val failures = failed + failuresBefore
            app.settings.checkStatus(if (failures == 0) "Checks completed · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date())}"
                else "Checks completed with $failures refresh errors. Open affected sources to retry.")
        }
        app.dao.trimUpdates(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(90))
        publishNotification(app, app.settings.flow.first())
        return Result.success()
    }

    private suspend fun checkAuthors(app: KomoriApp, manual: Boolean): Int? {
        val access = libraryCheckAccess(app.settings.flow, manual, authors = true)
        val enabled = access.sources.first()
        val rotation = AuthorCheckRotation(app)
        val creators = rotation.candidates(app.dao.observeCreators().first().filter { sourceKey(it.id) in enabled })
        var errors = 0
        for (creator in creators) {
            if (shouldDefer(app.settings.flow.first())) return null
            var attempt: AuthorRequestOrder? = null
            try {
                val key = sourceKey(creator.id)
                val result = refreshScheduledAuthorCatalog(app.database, access, creator, onRequest = { attempt = it }) { filter ->
                    app.source.browse(key, "", 1, filter, creator)
                }
                when (result) {
                    AuthorRefreshResult.FULL -> rotation.attempted(creator.id, true, order = attempt)
                    AuthorRefreshResult.PARTIAL -> {
                        errors++
                        rotation.attempted(creator.id, false, order = attempt)
                    }
                    AuthorRefreshResult.SUPERSEDED, AuthorRefreshResult.UNFOLLOWED -> Unit
                }
            } catch (_: DiscoveryDenied) { }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                errors++
                attempt?.let { rotation.attempted(creator.id, false, order = it) }
            }
        }
        return errors
    }

    private suspend fun publishNotification(app: KomoriApp, settings: Settings) {
        if (!settings.notifyChapterUpdates) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val updates = app.dao.observeLibraryUpdates().first().count { !it.seen }
        if (updates == 0) return
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("library-updates", "Library updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(app, 81, Intent(app, MainActivity::class.java).putExtra("showUpdates", true), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(81, NotificationCompat.Builder(app, "library-updates").setSmallIcon(R.drawable.ic_stat_updates)
            .setContentTitle("Komori Library updates").setContentText("$updates new chapters or author works. Tap to review.")
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build())
    }
}

/** The author-discovery step shared by scheduled and manual library checks. */
internal enum class AuthorRefreshResult { FULL, PARTIAL, SUPERSEDED, UNFOLLOWED }

// WorkManager author requests share this application process. The process token
// makes sequence numbers persisted by a previous process ineligible for comparison.
private val authorRequestProcess = UUID.randomUUID().toString()
private val authorRequestSequence = AtomicLong()
private val authorBaselineLocks = Array(64) { Mutex() }

internal suspend fun refreshScheduledAuthorCatalog(
    database: LibraryDatabase,
    access: DiscoveryAccess,
    creator: Creator,
    onRequest: (AuthorRequestOrder) -> Unit = {},
    browse: suspend (BrowseFilter) -> BrowsePage,
): AuthorRefreshResult {
    val key = sourceKey(creator.id)
    return refreshAuthorCatalog(database, access, creator, onRequest = onRequest,
        revision = scheduledAuthorBaselineRevision(key)) {
        browse(BrowseFilter(sort = AuthorCatalogOrder.NEWEST.sourceSort(key)))
    }
}

internal suspend fun refreshAuthorCatalog(
    database: LibraryDatabase,
    access: DiscoveryAccess,
    creator: Creator,
    onRequest: (AuthorRequestOrder) -> Unit = {},
    revision: Int = LEGACY_AUTHOR_BASELINE_REVISION,
    browse: suspend () -> BrowsePage,
): AuthorRefreshResult {
    val dao = database.dao()
    fun needsBaseline(snapshot: CreatorSnapshot?) =
        snapshot == null || AuthorBaseline.decode(snapshot.titleIds).revision != revision
    val observed = dao.creatorSnapshot(creator.id)
    if (!needsBaseline(observed)) return refreshAuthorAttempt(database, access, creator, observed, revision, onRequest, browse)

    // Only establishment is serialized. A second request must start its fetch
    // after the first finishes, with the new baseline rather than a stale null.
    val lock = authorBaselineLocks[(creator.id.hashCode() and Int.MAX_VALUE) % authorBaselineLocks.size]
    val baseline = lock.withLock {
        val latest = dao.creatorSnapshot(creator.id)
        if (needsBaseline(latest)) refreshAuthorAttempt(database, access, creator, latest, revision, onRequest, browse) else null
    }
    return baseline ?: refreshAuthorAttempt(database, access, creator, dao.creatorSnapshot(creator.id), revision, onRequest, browse)
}

private suspend fun refreshAuthorAttempt(
    database: LibraryDatabase,
    access: DiscoveryAccess,
    creator: Creator,
    expected: CreatorSnapshot?,
    revision: Int,
    onRequest: (AuthorRequestOrder) -> Unit,
    browse: suspend () -> BrowsePage,
): AuthorRefreshResult {
    val dao = database.dao()
    if (dao.followedCreator(creator.id) != creator) return AuthorRefreshResult.UNFOLLOWED
    val request = AuthorRequestOrder(authorRequestProcess, authorRequestSequence.incrementAndGet())
    onRequest(request)
    val expectedBaseline = expected?.let { AuthorBaseline.decode(it.titleIds) }
    val key = sourceKey(creator.id)
    return access.request(key) {
        val page = browse()
        database.withTransaction {
            // Room may have queued this transaction while source access changed.
            access.check(key)
            if (dao.followedCreator(creator.id) != creator) return@withTransaction AuthorRefreshResult.UNFOLLOWED
            val current = dao.creatorSnapshot(creator.id)
            val baseline = current?.let { AuthorBaseline.decode(it.titleIds) }
            val rebased = current != expected
            if (rebased && baseline?.revision != revision) return@withTransaction AuthorRefreshResult.SUPERSEDED
            val late = baseline?.orderedBy?.isAfter(request) == true
            val firstForRevision = expectedBaseline?.revision != revision
            val evidence = expectedBaseline?.takeIf { it.revision == revision }?.let {
                it.known + it.unresolvedAtBaseline
            }.orEmpty()
            // Diff against both observed snapshots: an older known ID may have
            // fallen off the bounded current inventory while this request ran.
            val change = advanceAuthorBaseline(baseline, revision, page, late, silent = firstForRevision,
                additionallyKnown = evidence)
            val next = if (late) change.baseline else change.baseline.copy(orderedBy = request)
            val now = System.currentTimeMillis()
            page.titles.forEach { title ->
                val existing = dao.manga(title.id)
                if (existing == null) dao.putManga(title)
            }
            dao.insertNewAuthorUpdates(change.added.map { LibraryUpdate(it.id, creator.id, "New work from ${creator.name}", now, "author") })
            if (!late || next != baseline) {
                val checked = maxOf(now, (current?.checkedAt ?: 0L) + 1)
                dao.putCreatorSnapshot(CreatorSnapshot(creator.id, next.encode(), checked))
            }
            access.check(key)
            when {
                late -> AuthorRefreshResult.SUPERSEDED
                change.partial -> AuthorRefreshResult.PARTIAL
                else -> AuthorRefreshResult.FULL
            }
        }
    }
}

object LibraryUpdateDiff {
    fun chapters(previous: List<app.komori.domain.Release>?, fresh: List<app.komori.domain.Release>, completed: Set<String>): List<app.komori.domain.Release> {
        if (previous == null) return emptyList()
        val known = previous.filter { it.readable }.map { it.key }.toSet()
        return fresh.filter { it.readable && it.key !in known && it.key !in completed }.distinctBy { it.key }
    }

    fun works(previous: Set<String>?, fresh: List<Manga>): List<Manga> =
        if (previous == null) emptyList() else fresh.filter { it.id !in previous }.distinctBy { it.id }
}
