package app.komori.data

import app.komori.KomoriApp
import app.komori.domain.DownloadPolicy
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal fun imageDigest(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun writePageDigest(file: File) {
    val target = File(file.parentFile, "${file.name}.sha256")
    val temporary = File(file.parentFile, "${file.name}.sha256.part")
    try {
        temporary.writeText(imageDigest(file))
        if (!temporary.renameTo(target)) throw IOException("Could not save page integrity information.")
    } catch (e: Exception) {
        target.delete()
        throw e
    } finally { temporary.delete() }
}

internal fun decodableImage(file: File): Boolean {
    if (!validImage(file) || file.length() > MAX_IMAGE_BYTES) return false
    val info = ImageFormats.info(file) ?: return false
    var sample = 1
    while (info.width / sample > 1024 || info.height / sample > 1024) sample *= 2
    val image = try { ImageFormats.region(file, android.graphics.Rect(0, 0, info.width, info.height), sample) }
        catch (_: java.io.IOException) { return false }
    image.recycle()
    return true
}

data class DownloadStorage(val bytes: Long = 0, val chapters: Int = 0)
data class ReadDownloadPreview(val chapters: List<Download>, val bytes: Long, val titles: Map<String, String>)
data class IntegrityReport(val checked: Int, val damaged: Int, val baselined: Int, val skipped: Int)

class DownloadMaintenance(private val app: KomoriApp) {
    suspend fun storage(): DownloadStorage = withContext(Dispatchers.IO) {
        val rows = app.dao.observeDownloads().first()
        DownloadStorage(rows.sumOf { directoryBytes(chapterStorageRoot(app, it.releaseId)) }, rows.size)
    }

    suspend fun scan(onlyIds: Set<String>? = null, status: (String) -> Unit): IntegrityReport = withContext(Dispatchers.IO) {
        val rows = app.dao.observeDownloads().first().filter { onlyIds == null || it.releaseId in onlyIds }
        var checked = 0; var damaged = 0; var baselined = 0; var skipped = 0
        for ((index, row) in rows.withIndex()) {
            currentCoroutineContext().ensureActive()
            status("Checking chapter ${index + 1} of ${rows.size}…")
            if (row.state in DownloadPolicy.activeStates) { skipped++; continue }
            try { ChapterFiles.locked(row.releaseId) {
                val latest = app.dao.download(row.releaseId)
                val root = chapterStorageRoot(app, row.releaseId)
                if (latest == null || latest.state in DownloadPolicy.activeStates ||
                    latest.total !in 1..MAX_CHAPTER_PAGES || ChapterCompression.hasJournal(root)) {
                    skipped++
                    return@locked
                }
                val publication = PublishedChapter(root)
                val owner = currentCoroutineContext()
                publication.finishCommittedCheckpoint(row.releaseId, latest) { owner.ensureActive() }
                if (publication.hasPendingCheckpoint()) { skipped++; return@locked }
                val directory = chapterDirectory(app, row.releaseId)
                var valid = 0
                var signed = 0
                val invalidPages = mutableListOf<Int>()
                for (page in 0 until latest.total) {
                    currentCoroutineContext().ensureActive()
                    val file = File(directory, "$page.img")
                    val signature = File(file.parentFile, "${file.name}.sha256")
                    val good = !File(directory, "$page.img.repair").exists() && decodableImage(file) &&
                        (!signature.exists() || signature.length() == 64L && signature.readText() == imageDigest(file))
                    if (good) {
                        valid++
                        if (!signature.exists()) { writePageDigest(file); signed++ }
                    } else {
                        invalidPages += page
                    }
                }
                withContext(NonCancellable) {
                    ChapterFiles.invalidate(row.releaseId)
                    invalidPages.forEach { page ->
                        val marker = File(directory, "$page.img.repair")
                        // The absent directory already proves all its pages are missing.
                        if (directory.isDirectory && !marker.exists()) marker.writeText("")
                    }
                    app.dao.applyDownloadInspection(latest, valid)
                }
                checked++
                damaged += invalidPages.size
                baselined += signed
            } } catch (_: IOException) { skipped++ }
        }
        IntegrityReport(checked, damaged, baselined, skipped)
    }

    suspend fun previewRead(): ReadDownloadPreview = withContext(Dispatchers.IO) {
        val completed = app.dao.observeProgress().first().filter { it.completed }.map { it.releaseId }.toSet()
        val rows = app.dao.observeDownloads().first().filter { it.releaseId in completed && it.state !in DownloadPolicy.activeStates }
        val titles = rows.map { it.mangaId }.distinct().associateWith { app.dao.manga(it)?.title ?: "Unknown title" }
        ReadDownloadPreview(rows, rows.sumOf { directoryBytes(chapterStorageRoot(app, it.releaseId)) }, titles)
    }

    suspend fun deleteRead(preview: ReadDownloadPreview): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        for (row in preview.chapters) {
            currentCoroutineContext().ensureActive()
            // Verification can requeue without the chapter lock. Match the coordinator's
            // queue → chapter lock order from the live eligibility check through removal.
            withDownloadQueueMutation {
                ChapterFiles.locked(row.releaseId) {
                    val latest = app.dao.download(row.releaseId) ?: return@locked
                    if (latest != row || latest.state in DownloadPolicy.activeStates || app.dao.progress(row.releaseId)?.completed != true) return@locked
                    currentCoroutineContext().ensureActive()
                    withContext(NonCancellable) removal@{
                        try {
                            ChapterFiles.deleteDownloadFiles(row.releaseId, chapterStorageRoot(app, row.releaseId))
                        } catch (_: ContentFailure) {
                            // Reader pins and pending publications are skips, not a reason to stop the batch.
                            return@removal
                        }
                        app.dao.removeDownload(row.releaseId)
                        OfflineTitleAssets.removeIfUnused(app, latest.mangaId)
                        deleted++
                    }
                }
            }
        }
        deleted
    }
}

internal suspend fun directoryBytes(directory: File): Long {
    var bytes = 0L
    if (directory.exists()) for (file in directory.walkTopDown()) {
        currentCoroutineContext().ensureActive()
        if (file.isFile) bytes += file.length()
    }
    return bytes
}
