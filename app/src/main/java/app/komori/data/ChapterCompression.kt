package app.komori.data

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.komori.KomoriApp
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal data class CompressionOutcome(val savedBytes: Long)
internal class CompressionReaderBusy : ContentFailure("Close the reader, then resume compression.")
internal class CompressionCleanupNeedsRepair(cause: IOException) : ContentFailure(
    "The compressed chapter and its original are incomplete. Remaining files were kept. To download it again, remove this chapter from Downloads first.",
    cause,
)
internal data class CompressionTitle(
    val id: String, val name: String, val originalChapters: Int, val compressedChapters: Int, val pendingCleanup: Int = 0,
)
internal data class CompressionUiState(
    val titles: List<CompressionTitle> = emptyList(),
    val running: Boolean = false,
    val message: String? = null,
    val completed: Int = 0,
    val total: Int = 0,
    val resumable: Boolean = false,
)

/** Filesystem-only replacement; compression never writes a download or library row. */
internal object ChapterCompression {
    private const val JOURNAL = "compression-pending.json"
    private const val MARKER = "compression.json"
    private const val MANIFEST = "manifest"
    private const val MAX_PAGES = 10_000
    private const val RESERVE = 64L * 1024 * 1024
    private val tokenPattern = Regex("[0-9a-f-]{36}")
    private val generationPattern = Regex("generation-[0-9a-f]{64}")
    private val sha = Regex("[0-9a-f]{64}")
    private val pageName = Regex("(0|[1-9][0-9]{0,3})[.]img([.]sha256)?")
    private val temporaryControl = Regex("chapter-control-[0-9]+[.]part")

    private fun present(file: File) = file.exists() || Files.isSymbolicLink(file.toPath())
    private fun regular(file: File) = !Files.isSymbolicLink(file.toPath()) && file.isFile
    private fun directory(file: File) = !Files.isSymbolicLink(file.toPath()) && file.isDirectory
    private fun invalid(): Nothing = throw StorageFailure("Could not verify compression storage. Existing pages were kept.")
    private fun names(dir: File): Array<File> = if (directory(dir)) dir.listFiles() ?: invalid() else invalid()
    private fun json(file: File): JSONObject {
        if (!regular(file) || file.length() !in 1..4_194_304L) invalid()
        return try { JSONObject(file.readText()) } catch (_: JSONException) { invalid() }
    }

    fun hasJournal(root: File): Boolean = present(File(root, JOURNAL))

    // Even if extra or damaged files make a generation unsafe to reclaim, a
    // marker is enough to require durable publication of its successor.
    internal fun hasGenerationMarker(root: File, generation: File): Boolean =
        generation.parentFile == root && generationPattern.matches(generation.name) &&
            directory(generation) && present(File(generation, MARKER))

    internal fun ownsGeneration(root: File, generation: File): Boolean = runCatching {
        if (!hasGenerationMarker(root, generation)) return@runCatching false
        val marker = json(File(generation, MARKER))
        if (candidate(PublishedChapter(root), marker.optString("token")) != generation) return@runCatching false
        val pages = marker.optJSONObject("pages") ?: return@runCatching false
        val count = pages.length()
        if (count !in 1..MAX_PAGES || (0 until count).any { !sha.matches(pages.optString("$it.img")) })
            return@runCatching false
        val files = (0 until count).map { "$it.img" }.toSet()
        val allowed = files + files.map { "$it.sha256" } + files.map { "$it.repair" } + setOf(MANIFEST, MARKER)
        names(generation).all { regular(it) && it.name in allowed }
    }.getOrDefault(false)

    internal fun syncDirectory(dir: File) {
        try {
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try {
                if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) invalid()
                Os.fsync(fd)
            } finally { Os.close(fd) }
        } catch (e: ErrnoException) {
            throw StorageFailure("Could not sync the compressed chapter. Original pages were kept.", e)
        }
    }

    private fun syncFile(file: File) = RandomAccessFile(file, "rw").use { it.fd.sync() }
    internal fun syncGeneration(dir: File) {
        for (file in names(dir)) {
            if (!regular(file)) invalid()
            syncFile(file)
        }
        syncDirectory(dir)
    }

    private fun verifyReplacement(
        replacement: File, token: String, pages: List<String>, originals: JSONObject, checkActive: () -> Unit = {},
    ) {
        val marker = json(File(replacement, MARKER))
        val verified = marker.optJSONObject("pages") ?: invalid()
        val changed = marker.optJSONObject("changed") ?: invalid()
        if (marker.optString("token") != token || verified.length() != pages.size || changed.length() == 0 ||
            changed.keys().asSequence().any { !verified.has(it) || changed.optString(it) != verified.optString(it) }) invalid()
        for (name in pages) {
            checkActive()
            val file = File(replacement, name)
            val signature = File(replacement, "$name.sha256")
            val digest = verified.optString(name)
            if (!sha.matches(digest) || !regular(file) || !regular(signature) ||
                signature.length() != 64L || signature.readText() != digest ||
                imageDigest(file) != digest) invalid()
        }
        if (originals.has(MANIFEST)) {
            val manifest = File(replacement, MANIFEST)
            if (!regular(manifest) || imageDigest(manifest) != originals.optString(MANIFEST)) invalid()
        }
    }
    private fun candidate(publication: PublishedChapter, token: String): File {
        if (!tokenPattern.matches(token)) invalid()
        return publication.replacement("compression-v1:$token")
    }

    internal fun isCompressed(app: KomoriApp, id: String): Boolean = runCatching {
        val root = chapterStorageRoot(app, id)
        val publication = PublishedChapter(root)
        val active = publication.current()
        val marker = json(File(active, MARKER))
        if (candidate(publication, marker.optString("token")) != active) return@runCatching false
        val changed = marker.optJSONObject("changed") ?: return@runCatching false
        changed.keys().asSequence().any { name ->
            val digest = changed.optString(name)
            val signature = File(active, "$name.sha256")
            pageName.matches(name) && name.endsWith(".img") && sha.matches(digest) &&
                regular(File(active, name)) && regular(signature) && signature.length() == 64L && signature.readText() == digest
        }
    }.getOrDefault(false)

    suspend fun compress(
        app: KomoriApp, releaseId: String, availableBytes: (File) -> Long = { it.usableSpace },
        afterPublication: () -> Unit = {},
        batchId: String? = null,
        progress: (String) -> Unit = {},
    ): CompressionOutcome = withContext(Dispatchers.IO) {
        ChapterFiles.locked(releaseId) {
            val root = chapterStorageRoot(app, releaseId)
            val publication = PublishedChapter(root)
            recover(root, releaseId)
            val row = app.dao.download(releaseId)
            if (row == null || row.state != "Complete" || row.done != row.total || row.total !in 1..MAX_PAGES)
                return@locked CompressionOutcome(0)
            if (isCompressed(app, releaseId)) {
                val marker = json(File(publication.current(), MARKER))
                val saved = marker.optString("batchSavedBytes").toLongOrNull()?.coerceAtLeast(0) ?: 0
                return@locked CompressionOutcome(if (batchId != null && marker.optString("batch") == batchId) saved else 0)
            }
            ChapterFiles.requireCompressionIdle()
            val owner = currentCoroutineContext()
            publication.finishCommittedCheckpoint(releaseId, row) { owner.ensureActive() }
            if (publication.hasPendingCheckpoint()) throw ContentFailure("Wait for the download update to finish before compressing.")
            val current = publication.current()
            val allowedPages = (0 until row.total).map { "$it.img" }
            val originals = linkedMapOf<String, String>()
            fun reserve(bytes: Long) {
                if (availableBytes(root) < RESERVE + bytes)
                    throw StorageFailure("Not enough free space to stage this chapter. The original was kept.")
            }
            for (name in allowedPages) {
                currentCoroutineContext().ensureActive()
                ChapterFiles.requireCompressionIdle()
                val file = File(current, name)
                if (!regular(file) || present(File(current, "$name.repair")) || !validImage(file))
                    throw ContentFailure("This chapter needs repair before it can be compressed.")
                val digest = imageDigest(file)
                originals[name] = digest
                val signature = File(current, "$name.sha256")
                if (present(signature)) {
                    if (!regular(signature) || signature.length() != 64L || signature.readText() != digest)
                        throw ContentFailure("This chapter needs repair before it can be compressed.")
                    originals[signature.name] = imageDigest(signature)
                } else if (sourceKey(row.mangaId) != "local") {
                    // Do not replace a remote download whose original has no
                    // transfer proof. Imported chapters already validate on import.
                    return@locked CompressionOutcome(0)
                }
            }
            val manifest = File(current, MANIFEST)
            if (present(manifest)) {
                if (!regular(manifest) || manifest.length() !in 1..16_777_216L) invalid()
                originals[MANIFEST] = imageDigest(manifest)
            }
            // No unknown page artifacts may silently disappear from active lookup.
            if (names(current).any { it.name.endsWith(".img") && it.name !in originals }) invalid()
            reserve(allowedPages.maxOf { File(current, it).length() } + manifest.length())
            val token = UUID.randomUUID().toString()
            val replacement = candidate(publication, token)
            val journal = File(root, JOURNAL)
            if (present(journal) || present(replacement)) invalid()
            val record = JSONObject().put("token", token).put("source", if (current == root) "" else current.name)
                .put("count", row.total).put("originals", JSONObject(originals))
            var committed = false
            var failure: Throwable? = null
            try {
                writeChapterControlFile(journal, record.toString())
                syncDirectory(root)
                if (!replacement.mkdir()) invalid()
                val verified = linkedMapOf<String, String>()
                val changed = linkedMapOf<String, String>()
                var saved = 0L
                for ((index, name) in allowedPages.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    ChapterFiles.requireCompressionIdle()
                    val source = File(current, name)
                    val target = File(replacement, name)
                    reserve(source.length())
                    val info = ImageFormats.info(source) ?: throw ContentFailure("A downloaded page needs repair.")
                    val smaller = encodeSmallerPage(source, target, info)
                    if (!smaller) source.copyTo(target)
                    val digest = imageDigest(target)
                    if (smaller) {
                        changed[name] = digest
                        saved += source.length() - target.length()
                    } else if (digest != originals[name]) invalid()
                    verified[name] = digest
                    syncFile(target)
                    writeChapterControlFile(File(replacement, "$name.sha256"), digest)
                    progress("Compressing page ${index + 1} of ${row.total}")
                }
                currentCoroutineContext().ensureActive()
                if (saved <= 0) return@locked CompressionOutcome(0)
                originals[MANIFEST]?.let { digest ->
                    val copy = manifest.copyTo(File(replacement, MANIFEST))
                    if (imageDigest(copy) != digest) invalid()
                    syncFile(copy)
                }
                val markerFile = File(replacement, MARKER)
                val marker = JSONObject().put("token", token)
                    .put("pages", JSONObject(verified)).put("changed", JSONObject(changed))
                if (batchId != null) marker.put("batch", batchId).put("batchSavedBytes", "0".repeat(19))
                writeChapterControlFile(markerFile, marker.toString())
                // Include the retained digests, marker and pointer when deciding
                // whether this chapter actually frees space.
                val beforeBytes = originals.keys.sumOf { File(current, it).length() } +
                    if (current == root) 0L else current.name.length.toLong()
                val keptBytes = names(replacement).sumOf { it.length() } + replacement.name.length
                if (keptBytes >= beforeBytes) return@locked CompressionOutcome(0)
                val savedBytes = beforeBytes - keptBytes
                if (batchId != null) {
                    // Fixed width keeps the size comparison valid after saving the outcome.
                    marker.put("batchSavedBytes", savedBytes.toString().padStart(19, '0'))
                    writeChapterControlFile(markerFile, marker.toString())
                }
                verifyReplacement(replacement, token, allowedPages, JSONObject(originals)) {
                    owner.ensureActive()
                    ChapterFiles.requireCompressionIdle()
                }
                syncDirectory(replacement)
                syncDirectory(root)
                if (app.dao.download(releaseId) != row) throw ContentFailure("The download changed; its original was kept.")
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    ChapterFiles.publishCompression(releaseId) {
                        publication.publishCompression(replacement)
                        committed = true
                    }
                    afterPublication()
                    recover(root, releaseId)
                }
                CompressionOutcome(savedBytes)
            } catch (e: Throwable) {
                failure = e
                throw e
            } finally {
                if (!committed) {
                    try { withContext(NonCancellable) { recover(root, releaseId) } }
                    catch (cleanup: Throwable) { failure?.addSuppressed(cleanup) ?: throw cleanup }
                }
            }
        }
    }

    /** Caller holds the chapter lock. Never remove unknown files or follow a symlink. */
    internal fun recover(root: File, id: String) {
        val journal = File(root, JOURNAL)
        if (!present(journal)) return
        val publication = PublishedChapter(root)
        val record = json(journal)
        val token = record.optString("token")
        val replacement = candidate(publication, token)
        val sourceName = record.optString("source", "!")
        if (sourceName.isNotEmpty() && !generationPattern.matches(sourceName)) invalid()
        val source = if (sourceName.isEmpty()) root else File(root, sourceName)
        if (source == replacement) invalid()
        val count = record.optInt("count")
        if (count !in 1..MAX_PAGES) invalid()
        val originals = record.optJSONObject("originals") ?: invalid()
        val pages = (0 until count).map { "$it.img" }
        val allowed = pages.toSet() + pages.map { "$it.sha256" } + MANIFEST
        if (pages.any { !originals.has(it) } ||
            originals.keys().asSequence().any { it !in allowed || !sha.matches(originals.optString(it)) }) invalid()
        when (publication.selectedDirectory()) {
            source -> {
                if (!directory(source)) invalid()
                if (present(replacement)) {
                    val files = names(replacement)
                    if (files.any { !regular(it) || it.name !in allowed && it.name != MARKER &&
                            !temporaryControl.matches(it.name) }) invalid()
                    // Needed if this is a restarted rollback whose pointer
                    // rename was visible but not yet durable.
                    syncDirectory(root)
                    if (!replacement.deleteRecursively()) invalid()
                }
            }
            replacement -> {
                try {
                    if (!directory(replacement)) invalid()
                    verifyReplacement(replacement, token, pages, originals)
                } catch (e: IOException) {
                    // Roll back only if every original page and its recorded
                    // metadata still match. Do not replace a partially retired copy.
                    if (!directory(source) || originals.keys().asSequence().any { name ->
                            val file = File(source, name)
                            !regular(file) || imageDigest(file) != originals.optString(name)
                         }) throw CompressionCleanupNeedsRepair(e)
                    ChapterFiles.publishCompression(id) { publication.restoreCompressionPredecessor(source) }
                    syncDirectory(root)
                    recover(root, id)
                    return
                }
                // Once the switched pointer is durable, readers can only enter
                // the new generation. Compression never swaps while a reader is open.
                syncDirectory(root)
                if (present(source)) {
                    if (!directory(source)) invalid()
                    val owned = originals.keys().asSequence().map { File(source, it) }.filter(::present).toList()
                    if (owned.any { !regular(it) || imageDigest(it) != originals.optString(it.name) }) invalid()
                    owned.forEach { if (!it.delete()) invalid() }
                    syncDirectory(source)
                    if (source != root && names(source).isEmpty() && !source.delete()) invalid()
                }
            }
            else -> invalid()
        }
        syncDirectory(root)
        if (!journal.delete()) invalid()
        syncDirectory(root)
    }
}
