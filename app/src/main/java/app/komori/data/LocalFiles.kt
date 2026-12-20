package app.komori.data

import android.content.ContentProviderClient
import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.DeadObjectException
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.room.withTransaction
import app.komori.KomoriApp
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private const val LOCAL_LIMIT = 512L * 1024 * 1024
private const val MAX_LOCAL_PAGES = 10000
private val localExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp", "heic", "heif")
private const val ARCHIVE_LIMIT = LOCAL_LIMIT + 4L * 1024 * 1024

fun naturalFileKey(name: String): String = Regex("\\d+").replace(name.lowercase(Locale.ROOT)) { match ->
    val digits = match.value.trimStart('0').ifEmpty { "0" }
    "${digits.length.toString().padStart(4, '0')}:$digits"
}

private suspend fun copyLocalBytes(
    input: InputStream, output: OutputStream, limit: Long, digest: MessageDigest? = null,
    beforeRead: ((Long) -> Unit)? = null,
    beforeWrite: (() -> Unit)? = null,
): Long {
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        beforeRead?.invoke(total)
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0 && beforeRead != null) throw IOException("The CBZ provider stream made no progress.")
        total += count
        if (total > limit) throw ContentFailure("Local file exceeds its import/export size limit.")
        beforeWrite?.invoke()
        digest?.update(buffer, 0, count)
        storageOperation { output.write(buffer, 0, count) }
    }
    return total
}

internal class LimitedArchive(private val input: InputStream) : InputStream() {
    private var total = 0L
    override fun read(): Int = input.read().also { if (it >= 0) count(1) }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = input.read(bytes, offset, length).also { if (it > 0) count(it) }
    private fun count(size: Int) { total += size; if (total > ARCHIVE_LIMIT) throw ContentFailure("CBZ archives are limited to 516 MiB compressed.") }
    override fun close() = input.close()
}

private fun archiveReadWait(fd: FileDescriptor, declaredLength: Long, owner: CoroutineContext): ((Long) -> Unit)? {
    try {
        val mode = Os.fstat(fd).st_mode
        if (!OsConstants.S_ISFIFO(mode) && !OsConstants.S_ISSOCK(mode)) return null
    } catch (e: ErrnoException) {
        throw IOException("Could not prepare the CBZ provider stream.", e)
    }
    val poll = arrayOf(StructPollfd().apply {
        this.fd = fd
        events = OsConstants.POLLIN.toShort()
    })
    return { consumed ->
        // Only this import reads its end of the pipe. Wait for data or EOF
        // before reading; API 26 may not wake a blocked reader on cross-thread close.
        // A length-delimited asset can return EOF even while the writer is open.
        if (declaredLength < 0 || consumed < declaredLength) {
            try {
                do {
                    owner.ensureActive()
                } while (Os.poll(poll, 100) == 0)
                owner.ensureActive()
                if (poll[0].revents.toInt() and OsConstants.POLLNVAL != 0)
                    throw IOException("The CBZ provider descriptor closed unexpectedly.")
            } catch (e: ErrnoException) {
                owner.ensureActive()
                throw IOException("Could not read the CBZ provider stream.", e)
            }
        }
    }
}

private suspend fun copyArchive(app: KomoriApp, uri: Uri, archive: File, checkSpace: () -> Unit) =
    coroutineScope {
        val owner = currentCoroutineContext()
        val opening = CancellationSignal()
        val resolver = app.contentResolver
        val active = AtomicReference<InputStream?>()
        var provider: ContentProviderClient? = null
        var beforeRead: ((Long) -> Unit)? = null
        fun closeSource() { active.getAndSet(null)?.close() }
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally {
                if (!owner.isActive) {
                    // Release a stalled SAF read or signal an openDocument still in progress.
                    runCatching { closeSource() }
                    runCatching { opening.cancel() }
                }
            }
        }
        try {
            val input = if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
                // The resolver's read-only typed route drops the signal in older
                // DocumentsProvider versions. Open ordinary documents directly.
                val direct = if (DocumentsContract.isDocumentUri(app, uri)) {
                    val client = resolver.acquireUnstableContentProviderClient(uri)
                    provider = client
                    try {
                        client?.openAssetFile(uri, "r", opening)
                    } catch (_: FileNotFoundException) {
                        // A virtual document may only be available through its typed stream.
                        owner.ensureActive()
                        null
                    } catch (_: DeadObjectException) {
                        // Let the resolver reacquire the provider, as on the ordinary read path.
                        owner.ensureActive()
                        null
                    }
                } else null
                (direct ?: resolver.openAssetFileDescriptor(uri, "r", opening))?.let { descriptor ->
                    try {
                        beforeRead = archiveReadWait(descriptor.fileDescriptor, descriptor.declaredLength, owner)
                        descriptor.createInputStream()
                    } catch (e: Exception) {
                        runCatching { descriptor.close() }
                        throw e
                    }
                }
            } else resolver.openInputStream(uri)
            val source = LimitedArchive(input ?: throw ContentFailure("Could not open the chosen CBZ."))
            // Polling streams stay owned by the reader: do not close their fd under poll.
            if (beforeRead == null) active.set(source)
            try {
                owner.ensureActive()
                storageOperation { archive.outputStream() }.use { target ->
                    copyLocalBytes(source, target, ARCHIVE_LIMIT, beforeRead = beforeRead, beforeWrite = checkSpace)
                }
            } finally {
                if (beforeRead != null) source.close()
            }
        } catch (e: Exception) {
            owner.ensureActive()
            throw e
        } finally {
            try { closeSource() } finally {
                closer.cancel()
                provider?.close()
            }
        }
    }

object LocalFiles {
    private val imports = Mutex()

    suspend fun recoverInterrupted(app: KomoriApp) = imports.withLock {
        File(app.filesDir, "local-staging").listFiles().orEmpty().forEach { it.deleteRecursively() }
        val ids = app.dao.observeDownloads().first().mapTo(linkedSetOf()) { it.releaseId }
        File(app.filesDir, "chapters").listFiles().orEmpty()
            .filter { sourceKey(it.name) == "local" }.forEach { ids.add(it.name) }
        for (id in ids) {
            currentCoroutineContext().ensureActive()
            ChapterFiles.tryLocked(id) {
                val root = chapterStorageRoot(app, id)
                val publication = PublishedChapter(root)
                try {
                    ChapterCompression.recover(root, id)
                    val published = publication.current()
                    val checkpoint = publication.pendingCheckpoint(published)
                    if (checkpoint != null) {
                        // Only the worker may write a new Room checkpoint. Startup can finish
                        // retirement when Room already committed the exact published count.
                        val row = app.dao.download(id)
                        if (row?.state == "Complete" && row.total == checkpoint && row.done == checkpoint) {
                            val owner = currentCoroutineContext()
                            publication.verifyCheckpointPages(published, checkpoint) { owner.ensureActive() }
                            publication.syncResumedWorkerReplacement(published)
                            publication.discardSuperseded(id, published)
                        }
                    } else {
                        if (published == root && sourceKey(id) == "local" && app.dao.download(id) == null) {
                            ChapterFiles.withoutReaderPins(id) { root.deleteRecursively() }
                        } else {
                            publication.pruneSupersededStages(id, published, selectNewest = true)
                            publication.removeTransferTemporaries(published)
                        }
                    }
                } catch (_: IOException) {
                    // A bad pointer or a reader pin isn't permission to clean this chapter.
                }
            }
        }
    }

    suspend fun importArchive(app: KomoriApp, uri: Uri, progress: (String) -> Unit): Manga =
        importArchive(app, uri, { it.usableSpace }, progress)

    internal suspend fun importArchive(
        app: KomoriApp, uri: Uri, availableBytes: (File) -> Long, progress: (String) -> Unit,
    ): Manga = withContext(Dispatchers.IO) {
        val title = displayName(app, uri).substringBeforeLast('.').ifBlank { "Imported comic" }.take(1000)
        stage(app, title, progress) { directory ->
            fun checkSpace() {
                if (availableBytes(directory) < 64L * 1024 * 1024)
                    throw StorageFailure("Free at least 64 MB to import pages.")
            }
            checkSpace()
            val archive = File(directory, "input.cbz")
            copyArchive(app, uri, archive, ::checkSpace)
            val inventory = cbzInventory(archive)
            val pages = mutableListOf<Pair<String, File>>()
            val names = mutableSetOf<String>()
            var total = 0L
            val sink = object : OutputStream() {
                override fun write(value: Int) {}
                override fun write(bytes: ByteArray, offset: Int, length: Int) {}
            }
            try {
                ZipInputStream(archive.inputStream().buffered()).use { zip ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = zip.nextEntry ?: break
                        val expected = inventory.remove(entry.name)
                            ?: throw ContentFailure("CBZ entries do not match the archive directory.")
                        val name = entry.name.replace('\\', '/')
                        if (name.startsWith('/') || name.split('/').any { it == ".." } ||
                            '\u0000' in name || Regex("^[A-Za-z]:").containsMatchIn(name))
                            throw ContentFailure("CBZ contains an unsafe entry path.")
                        if (!names.add(name)) throw ContentFailure("CBZ contains duplicate entry names.")
                        val image = !entry.isDirectory && name.substringAfterLast('.').lowercase(Locale.ROOT) in localExtensions
                        val limit = minOf(if (image) MAX_IMAGE_BYTES else 1024L * 1024, LOCAL_LIMIT - total)
                        if (expected.size > limit) throw ContentFailure("CBZ exceeds its expanded or entry size limit.")
                        val crc = CRC32()
                        val checked = CheckedInputStream(zip, crc)
                        val file = if (image) {
                            if (pages.size >= MAX_LOCAL_PAGES) throw ContentFailure("A local comic can contain at most 10,000 pages.")
                            checkSpace()
                            File(directory, "staged-${pages.size}")
                        } else null
                        val count = if (file == null) copyLocalBytes(checked, sink, limit) else
                            storageOperation { file.outputStream() }.use {
                                copyLocalBytes(checked, it, limit, beforeWrite = ::checkSpace)
                            }
                        zip.closeEntry()
                        if (count != expected.size || crc.value != expected.crc || CbzEntry(entry) != expected)
                            throw ContentFailure("A CBZ entry failed its size or checksum verification.")
                        total += count
                        if (file != null) {
                            if (!validImage(file)) throw ContentFailure("CBZ contains an unreadable image page on this device.")
                            pages += name to file
                            progress("Importing ${pages.size} pages")
                        }
                    }
                }
            } catch (_: java.io.EOFException) {
                throw ContentFailure("The CBZ ended before an entry was complete.")
            }
            if (inventory.isNotEmpty()) throw ContentFailure("CBZ entries are missing from the archive.")
            if (!archive.delete()) throw StorageFailure("Could not remove the temporary CBZ before publishing.")
            pages
        }
    }

    suspend fun importFolder(app: KomoriApp, tree: Uri, progress: (String) -> Unit): Manga = try {
        withContext(Dispatchers.IO) { importFolderOnIo(app, tree, progress) }
    } catch (e: SecurityException) {
        throw ContentFailure("Folder access permission was lost. Choose the folder again and retry.", e)
    }

    private suspend fun importFolderOnIo(app: KomoriApp, tree: Uri, progress: (String) -> Unit): Manga {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, root)
        val title = displayName(app, rootUri).ifBlank { "Imported folder" }.take(1000)
        return stage(app, title, progress) { directory ->
            val listings = FolderListings(app.contentResolver)
            val pages = mutableListOf<Pair<String, File>>()
            val pending = ArrayDeque<Triple<String, String, Int>>()
            val visited = mutableSetOf<String>()
            pending.add(Triple(root, "", 0))
            var total = 0L
            var entries = 0
            while (pending.isNotEmpty()) {
                val (parent, prefix, depth) = pending.removeFirst()
                if (!visited.add(parent)) continue
                if (visited.size > 20000 || depth > 8) throw ContentFailure("The selected folder exceeds the import depth/entry limit.")
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
                listings.read(children, progress) { cursor ->
                    val expectedEntries = cursor.count
                    if (expectedEntries < 0 || expectedEntries > 20_000 - entries)
                        throw ContentFailure("The selected folder contains too many entries.")
                    var observedEntries = 0
                    while (cursor.moveToNext()) {
                        observedEntries++
                        entries++
                        if (entries > 20000) throw ContentFailure("The selected folder contains too many entries.")
                        currentCoroutineContext().ensureActive()
                        val id = cursor.getString(0)?.takeIf { it.isNotEmpty() }
                            ?: throw ContentFailure("The folder provider returned a page without a document ID.")
                        val name = cursor.getString(1).orEmpty()
                        if (name.length > 512 || id.length > 4096) throw ContentFailure("Folder contains an oversized file name.")
                        if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) pending.add(Triple(id, "$prefix$name/", depth + 1))
                        else if (name.substringAfterLast('.').lowercase(Locale.ROOT) in localExtensions) {
                            if (pages.size >= MAX_LOCAL_PAGES) throw ContentFailure("A local comic can contain at most 10,000 pages.")
                            ensureSpace(directory)
                            val page = File(directory, "staged-${pages.size}")
                            val document = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                            val input = app.contentResolver.openInputStream(document) ?: throw ContentFailure("Could not read a page from this folder.")
                            total += input.use { source -> page.outputStream().use { copyLocalBytes(source, it, minOf(MAX_IMAGE_BYTES, LOCAL_LIMIT - total)) } }
                            if (!validImage(page)) throw ContentFailure("Folder contains an unreadable image.")
                            pages += "$prefix$name" to page
                            progress("Importing ${pages.size} pages")
                        }
                    }
                    if (observedEntries != expectedEntries)
                        throw ContentFailure("The folder listing ended before all entries were read. Retry the import.")
                }
            }
            pages
        }
    }

    private suspend fun stage(app: KomoriApp, title: String, progress: (String) -> Unit, read: suspend (File) -> List<Pair<String, File>>): Manga = imports.withLock {
        val token = UUID.randomUUID().toString()
        val stage = File(app.filesDir, "local-staging/$token").apply { if (!mkdirs()) throw StorageFailure("Could not prepare local import storage.") }
        val chapterId = sourceId("local", "/chapter/$token/")
        val destination = chapterDirectory(app, chapterId)
        var committed = false
        try {
            val pages = read(stage).sortedWith(compareBy<Pair<String, File>> { naturalFileKey(it.first) }.thenBy { it.first })
            if (pages.isEmpty()) throw ContentFailure("No supported JPEG, PNG, WebP, GIF or AVIF pages were found.")
            pages.forEachIndexed { index, (_, file) ->
                currentCoroutineContext().ensureActive()
                val target = File(stage, "$index.img")
                if (!file.renameTo(target)) throw StorageFailure("Could not order imported pages.")
                writePageDigest(target)
            }
            val mangaId = sourceId("local", "/book/$token/")
            val manga = Manga(mangaId, title, "Imported on this device. Original files are unchanged.", Uri.fromFile(File(destination, "0.img")).toString())
            val chapter = Chapter(chapterId, mangaId, JSONObject().put("id", chapterId)
                .put("attributes", JSONObject().put("chapter", "1").put("title", title).put("translatedLanguage", "en").put("pages", pages.size))
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", mangaId))).toString())
            progress("Saving imported comic")
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                destination.parentFile!!.mkdirs()
                if (!stage.renameTo(destination)) throw StorageFailure("Could not publish imported pages.")
                app.database.withTransaction {
                    app.dao.putManga(manga)
                    app.dao.saveFeed(mangaId, "en", listOf(chapter))
                    app.dao.putShelf(Shelf(mangaId, saved = true, touched = System.currentTimeMillis()))
                    app.dao.putDownload(Download(chapterId, mangaId, "Imported comic", pages.size, pages.size, "Complete"))
                }
                committed = true
            }
            manga
        } catch (_: java.util.zip.ZipException) {
            throw ContentFailure("CBZ contains invalid entries or corrupt ZIP data.")
        } finally {
            stage.deleteRecursively()
            if (!committed) destination.deleteRecursively()
        }
    }

    suspend fun export(
        app: KomoriApp, download: Download, uri: Uri?, tree: Uri?,
        onDestinationAccess: () -> Unit = {},
        progress: (String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        ChapterFiles.locked(download.releaseId) {
            val current = app.dao.download(download.releaseId) ?: throw ContentFailure("This download no longer exists.")
            if (current.state != "Complete" || current.total <= 0) throw ContentFailure("Complete this chapter before exporting it.")
            val archive = OwnedTemporaryFiles.create(File(app.cacheDir, "exports"), "comic-", ".cbz")
            try {
                var total = 0L
                ZipOutputStream(archive.outputStream()).use { zip ->
                    zip.setLevel(0)
                    repeat(current.total) { index ->
                        currentCoroutineContext().ensureActive()
                        ensureSpace(archive.parentFile!!)
                        val page = pageFile(app, current.releaseId, index)
                        if (repairMarker(app, current.releaseId, index).exists() || !validImage(page)) throw ContentFailure("A downloaded page needs repair before export.")
                        val extension = ImageFormats.info(page)?.mime?.let(ImageFormats::exportExtension)
                            ?: throw ContentFailure("This image format cannot be exported as CBZ.")
                        val signature = File(page.parentFile, "${page.name}.sha256")
                        // Legacy unsigned pages pass image checks as before; do not create
                        // new trust metadata just because they were exported.
                        val digest = if (signature.exists()) MessageDigest.getInstance("SHA-256") else null
                        val expected = digest?.let {
                            signature.takeIf { it.length() == 64L }?.readText()
                                ?: throw ContentFailure("A downloaded page needs repair before export.")
                        }
                        zip.putNextEntry(ZipEntry("${(index + 1).toString().padStart(5, '0')}.$extension"))
                        total += page.inputStream().use { copyLocalBytes(it, zip, minOf(MAX_IMAGE_BYTES, LOCAL_LIMIT - total), digest) }
                        if (digest != null && digest.digest().joinToString("") { "%02x".format(it) } != expected)
                            throw ContentFailure("A downloaded page needs repair before export.")
                        zip.closeEntry()
                        progress("Exporting ${index + 1} / ${current.total} pages")
                    }
                }
                currentCoroutineContext().ensureActive()
                val destination = uri ?: tree?.let { folder ->
                    onDestinationAccess()
                    try {
                        DocumentsContract.createDocument(app.contentResolver, DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder)),
                            "application/vnd.comicbook+zip", exportName(current))
                    } catch (e: SecurityException) {
                        throw ContentFailure("The export folder is no longer accessible. Choose it again and retry.", e)
                    } ?: throw ContentFailure("Could not create the CBZ in the preferred folder. Choose it again and retry.")
                } ?: throw ContentFailure("Choose an export document or folder.")
                var copied = false
                try {
                    currentCoroutineContext().ensureActive()
                    onDestinationAccess()
                    val output = try {
                        app.contentResolver.openOutputStream(destination, "wt")
                    } catch (e: SecurityException) {
                        throw StorageFailure("The export destination is not accessible. Choose a new destination and retry.", e)
                    } catch (e: FileNotFoundException) {
                        throw StorageFailure("Could not open the export destination. Choose a new destination and retry.", e)
                    } ?: throw StorageFailure("Could not open the export destination. Choose a new destination and retry.")
                    try {
                        output.use { target -> archive.inputStream().use { copyLocalBytes(it, target, ARCHIVE_LIMIT) } }
                    } catch (e: IOException) {
                        throw StorageFailure("Could not finish writing the CBZ. The export destination may be incomplete.", e)
                    }
                    currentCoroutineContext().ensureActive()
                    copied = true
                } finally {
                    // Only a document created by this operation is ours to delete.
                    if (!copied && uri == null) withContext(NonCancellable) {
                        runCatching { DocumentsContract.deleteDocument(app.contentResolver, destination) }
                    }
                }
            } finally { OwnedTemporaryFiles.discard(archive) }
        }
    }

    fun exportName(download: Download) = download.label.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(100).ifBlank { "Comic" } + ".cbz"

    private fun displayName(app: KomoriApp, uri: Uri): String = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0).orEmpty() else ""
    }.orEmpty()

    private fun ensureSpace(directory: File) {
        if (directory.usableSpace < 64L * 1024 * 1024) throw StorageFailure("Free at least 64 MB to import or export pages.")
    }
}
