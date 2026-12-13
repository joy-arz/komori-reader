package app.komori.data

import android.content.Context
import java.io.File
import java.security.MessageDigest

private const val ACTIVE_GENERATION = "active-generation"
private const val ROOM_CHECKPOINT = "pending-room-checkpoint"
private val generationName = Regex("generation-[0-9a-f]{64}")

private fun storageDigest(value: String) =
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
    fun current(): File {
        val pointer = File(root, ACTIVE_GENERATION)
        if (!pointer.exists()) return root
        val name = storageOperation {
            try { pointer.readText() }
            catch (e: java.io.FileNotFoundException) { if (!pointer.exists()) return root else throw e }
        }
        if (!generationName.matches(name)) throw StorageFailure("Could not read the saved chapter generation.")
        return File(root, name)
    }

    fun replacement(identity: String): File = File(root, "generation-${storageDigest(identity)}")

    fun publish(directory: File, pages: Int) {
        check(directory.parentFile == root && generationName.matches(directory.name))
        writeChapterControlFile(File(directory, ROOM_CHECKPOINT), pages.toString())
        writeChapterControlFile(File(root, ACTIVE_GENERATION), directory.name)
    }

    fun pendingCheckpoint(directory: File): Int? =
        if (directory == root) null else File(directory, ROOM_CHECKPOINT).takeIf { it.exists() }?.let {
            storageOperation { it.readText().toIntOrNull()?.takeIf { count -> count > 0 } }
        }

    /** Even a damaged checkpoint is not permission for queue cleanup to remove published pages. */
    fun hasPendingCheckpoint(): Boolean =
        current().let { it != root && File(it, ROOM_CHECKPOINT).exists() }

    /** Called only after publication and its Room checkpoint. Cleanup failures cannot change lookup. */
    fun discardSuperseded(directory: File) {
        if (directory == root) return
        File(directory, ROOM_CHECKPOINT).delete()
        root.listFiles().orEmpty().forEach { file ->
            if (file != directory && (generationName.matches(file.name) || file.name == "manifest" ||
                    file.name.matches(Regex("[0-9]+[.]img([.]sha256|[.]repair)?")))) file.deleteRecursively()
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
