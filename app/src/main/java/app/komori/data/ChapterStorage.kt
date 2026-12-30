package app.komori.data

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

private const val ACTIVE_GENERATION = "active-generation"
private const val ROOM_CHECKPOINT = "pending-room-checkpoint"
private val generationName = Regex("generation-[0-9a-f]{64}")
private val pageArtifact = Regex("[0-9]+[.]img([.]sha256|[.]repair)?")
private val transferTemporary = Regex("((page-[0-9]+-|chapter-control-)[0-9]+|[0-9]+[.]img[.]sha256)[.]part")
private const val MAX_STAGED_MANIFEST_BYTES = 16L * 1024 * 1024
internal const val MAX_CHAPTER_PAGES = 10_000

internal fun storageDigest(value: String) =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

/** Keep existing legal path components in place; encoded routes over NAME_MAX never had a legacy file. */
internal fun chapterStorageRoot(context: Context, id: String): File =
    if (id.toByteArray().size <= 255 && id.isNotEmpty() && id !in setOf(".", "..") && '/' !in id && '\u0000' !in id)
        File(context.filesDir, "chapters/$id")
    else File(context.filesDir, "chapters-v2/${storageDigest(id)}")

/** The original layout stays readable without a pointer. Only atomic publication changes this path. */
fun chapterDirectory(context: Context, id: String): File = PublishedChapter(chapterStorageRoot(context, id)).current()

fun pageFile(context: Context, id: String, page: Int) = File(chapterDirectory(context, id), "$page.img")

internal class PublishedChapter(private val root: File) {
    /** Read the pointer without assuming its target still exists. */
    fun selectedDirectory(): File {
        val pointer = File(root, ACTIVE_GENERATION)
        if (Files.isSymbolicLink(root.toPath()) || Files.isSymbolicLink(pointer.toPath()))
            throw StorageFailure("Could not verify the saved chapter generation. Existing files were kept.")
        if (!pointer.exists()) return root
        val name = storageOperation {
            if (!pointer.isFile || pointer.length() != "generation-".length + 64L)
                throw StorageFailure("Could not read the saved chapter generation. Existing files were kept.")
            try { pointer.readText() }
            catch (e: java.io.FileNotFoundException) { if (!pointer.exists()) return root else throw e }
        }
        if (!generationName.matches(name)) throw StorageFailure("Could not read the saved chapter generation.")
        return File(root, name)
    }

    fun current(): File = selectedDirectory().also {
        if (it != root && (Files.isSymbolicLink(it.toPath()) || !it.isDirectory))
            throw StorageFailure("The saved chapter generation is missing or invalid. Existing files were kept.")
    }

    fun replacement(identity: String): File = File(root, "generation-${storageDigest(identity)}")

    fun syncResumedWorkerReplacement(directory: File) {
        ChapterCompression.syncGeneration(directory)
        ChapterCompression.syncDirectory(root)
    }

    fun publish(directory: File, pages: Int) {
        check(directory.parentFile == root && generationName.matches(directory.name))
        check(pages in 1..MAX_CHAPTER_PAGES)
        writeChapterControlFile(File(directory, ROOM_CHECKPOINT), pages.toString())
        ChapterCompression.syncDirectory(directory)
        writeChapterControlFile(File(root, ACTIVE_GENERATION), directory.name)
    }

    fun publishCompression(directory: File) {
        check(directory.parentFile == root && generationName.matches(directory.name))
        writeChapterControlFile(File(root, ACTIVE_GENERATION), directory.name)
    }

    fun restoreCompressionPredecessor(directory: File) {
        if (directory == root) {
            if (!File(root, ACTIVE_GENERATION).delete()) throw StorageFailure("Could not restore the original chapter pointer.")
        } else publishCompression(directory)
    }

    fun pendingCheckpoint(directory: File): Int? =
        if (directory == root) null else File(directory, ROOM_CHECKPOINT).takeIf { existsOrLinked(it) }?.let {
            if (!regularFile(it) || it.length() !in 1..10)
                throw StorageFailure("Could not read the pending chapter checkpoint. Existing files were kept.")
            storageOperation {
                it.readText().toIntOrNull()?.takeIf { count -> count in 1..MAX_CHAPTER_PAGES }
                    ?: throw StorageFailure("Could not read the pending chapter checkpoint. Existing files were kept.")
            }
        }

    /** Even a damaged checkpoint is not permission for queue cleanup to remove published pages. */
    fun hasPendingCheckpoint(): Boolean =
        current().let(::hasPendingCheckpointIn)

    private fun hasPendingCheckpointIn(directory: File): Boolean =
        directory != root && existsOrLinked(File(directory, ROOM_CHECKPOINT))

    private fun existsOrLinked(file: File) = Files.isSymbolicLink(file.toPath()) || file.exists()
    private fun regularFile(file: File) = !Files.isSymbolicLink(file.toPath()) && file.isFile

    private fun stageFiles(directory: File): Array<File>? =
        if (directory.parentFile != root || !generationName.matches(directory.name) ||
            Files.isSymbolicLink(directory.toPath()) || !directory.isDirectory) null
        else directory.listFiles()?.takeIf { files ->
            files.all { regularFile(it) && (it.name == "manifest" || it.name == ROOM_CHECKPOINT ||
                pageArtifact.matches(it.name) || transferTemporary.matches(it.name)) }
        }

    private fun ownedStage(directory: File): Boolean {
        val files = stageFiles(directory) ?: return false
        val manifest = files.firstOrNull { it.name == "manifest" } ?: return false
        return manifest.length() in 1..MAX_STAGED_MANIFEST_BYTES &&
            runCatching { replacement(manifest.readText()) == directory }.getOrDefault(false)
    }

    fun verifyCheckpointManifest(directory: File, pages: Int) {
        val manifest = File(directory, "manifest")
        if (!regularFile(manifest) || manifest.length() !in 1..MAX_STAGED_MANIFEST_BYTES)
            throw StorageFailure("Could not verify the published chapter manifest. The pending checkpoint was kept.")
        val identity = storageOperation { manifest.readText() }
        if (replacement(identity) != directory || !manifestHasPages(identity, pages))
            throw StorageFailure("The published manifest does not match its pending checkpoint. Existing files were kept.")
    }

    fun verifyCheckpointPages(directory: File, pages: Int, checkActive: () -> Unit) {
        verifyCheckpointManifest(directory, pages)
        if (!(0 until pages).all {
                checkActive()
                reusablePage(directory, it, requireDigest = true)
            })
            throw StorageFailure("Published pages could not be verified. The pending checkpoint was kept.")
    }

    /** Caller holds the chapter lock. Do not advance Room or reclaim an unverified replacement. */
    fun finishCommittedCheckpoint(id: String, row: Download?, checkActive: () -> Unit) {
        if (row?.state != "Complete" || row.done != row.total) return
        val directory = selectedDirectory()
        if (!directory.isDirectory || Files.isSymbolicLink(directory.toPath())) return
        val pages = pendingCheckpoint(directory) ?: return
        if (pages != row.total) return
        verifyCheckpointPages(directory, pages, checkActive)
        syncResumedWorkerReplacement(directory)
        discardSuperseded(id, directory)
    }

    private fun manifestHasPages(identity: String, pages: Int) =
        identity.split('\n').let { it.size == pages && it.none(String::isBlank) }

    fun requireWritableManifest(identity: String, pages: Int) {
        if (identity.toByteArray().size.toLong() !in 1..MAX_STAGED_MANIFEST_BYTES)
            throw ContentFailure("The chapter page list is too large to save safely.")
        if (!manifestHasPages(identity, pages))
            throw ContentFailure("The chapter page list could not be saved safely.")
    }

    /** The worker passes the unpublished generation derived from the incoming manifest. */
    fun requireUsableReplacement(directory: File, pages: Int) {
        if (!existsOrLinked(directory)) return
        val files = stageFiles(directory)
        // A crash before the first manifest rename leaves only regular control temporaries.
        // The caller removes them after validation. Never adopt pages without a manifest.
        val uninitialized = files != null && files.all {
            it.name.startsWith("chapter-control-") && transferTemporary.matches(it.name)
        }
        if (current() == directory || !uninitialized && !ownedStage(directory))
            throw StorageFailure("Could not verify replacement staging. Existing files were kept.")
        if (hasPendingCheckpointIn(directory) && pendingCheckpoint(directory) != pages)
            throw StorageFailure("The replacement checkpoint does not match the page list. Existing files were kept.")
    }

    /** Called under the chapter lock, after the current pending checkpoint has been handled. */
    fun pruneSupersededStages(id: String, published: File, keep: File? = null, selectNewest: Boolean = false) =
        pruneSupersededStages(id, published, keep, selectNewest, roomCommitted = false)

    private fun pruneSupersededStages(id: String, published: File, keep: File?, selectNewest: Boolean, roomCommitted: Boolean) {
        if (current() != published || (!roomCommitted && hasPendingCheckpointIn(published)) ||
            ChapterCompression.hasJournal(root)) return
        val stages = root.listFiles().orEmpty().filter {
            it != published && !hasPendingCheckpointIn(it) && ownedStage(it)
        }
        val retained = keep ?: if (selectNewest)
            stages.maxWithOrNull(compareBy<File>({ it.lastModified() }, { it.name }))
        else null
        val obsolete = stages.filter { it != retained } + root.listFiles().orEmpty().filter {
            it != published && it != keep && !hasPendingCheckpointIn(it) && ChapterCompression.ownsGeneration(root, it)
        }
        if (obsolete.isNotEmpty()) {
            if (obsolete.any { ChapterCompression.ownsGeneration(root, it) }) {
                // A resumed ordinary publication can reach pruning without
                // returning through publish() after its pointer switch.
                ChapterCompression.syncGeneration(published)
                ChapterCompression.syncDirectory(root)
            }
            // Under the chapter lock a newly pinned reader can only see `published`.
            // Avoid holding the global reader monitor across disk cleanup.
            ChapterFiles.requireNotReading(id)
            for (stage in obsolete) {
                if (!stage.deleteRecursively()) throw StorageFailure("Could not reclaim obsolete replacement staging.")
            }
        }
    }

    fun removeTransferTemporaries(directory: File) {
        directory.listFiles().orEmpty().filter { regularFile(it) && transferTemporary.matches(it.name) }.forEach { it.delete() }
    }

    /** Called only after publication and its Room checkpoint. Cleanup failures cannot change lookup. */
    fun discardSuperseded(id: String, directory: File) {
        if (directory == root || ChapterCompression.hasJournal(root)) return
        val checkpoint = File(directory, ROOM_CHECKPOINT)
        runCatching {
            if (current() != directory || (existsOrLinked(checkpoint) && !regularFile(checkpoint))) return
            ChapterFiles.requireNotReading(id)
            pruneSupersededStages(id, directory, keep = null, selectNewest = false, roomCommitted = true)
            val originals = root.listFiles() ?: throw StorageFailure("Could not inspect the original chapter.")
            originals.filter { regularFile(it) && (it.name == "manifest" || pageArtifact.matches(it.name)) }
                .forEach { if (!it.delete()) throw StorageFailure("Could not remove an original chapter file.") }
            if (existsOrLinked(checkpoint)) {
                // Retain the recovery signal until predecessor retirement is durable.
                ChapterCompression.syncDirectory(root)
                if (!checkpoint.delete()) throw StorageFailure("Could not clear the chapter checkpoint.")
                ChapterCompression.syncDirectory(directory)
            }
        }
    }
}

internal fun writeChapterControlFile(file: File, text: String) = storageOperation {
    val temporary = File.createTempFile("chapter-control-", ".part", file.parentFile)
    try {
        temporary.outputStream().use { output ->
            output.write(text.toByteArray())
            output.fd.sync()
        }
        if (!temporary.renameTo(file)) throw StorageFailure("Could not publish saved chapter information.")
    } finally {
        temporary.delete()
    }
}
