package app.komori.data

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val savedImageMutation = Mutex()

/**
 * Copies a verified reader page into the device picture library. Saved copies are independent
 * from chapter downloads: deleting one never deletes the other.
 */
internal object SavedImages {
    const val ALBUM = "Komori Reader"

    enum class Presence { Present, Absent, Unknown }

    data class Draft(
        val mangaId: String,
        val releaseId: String,
        val mangaTitle: String,
        val chapterLabel: String,
        val page: Int,
    )

    fun needsLegacyPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            (context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED ||
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)

    /** Blocking, read-only lookup. An inaccessible provider or volume is not evidence of absence. */
    fun presence(context: Context, image: SavedImage): Presence = try {
        val uri = Uri.parse(image.uri)
        when (uri.scheme) {
            "file" -> localFile(uri)?.let { filePresence(context, it) } ?: Presence.Unknown
            "content" -> providerPresence(context, uri).let { indexed ->
                if (indexed == Presence.Absent && legacyDeleteRecord(context, image)?.let {
                        filePresence(context, it.file) != Presence.Absent
                    } == true) Presence.Unknown else indexed
            }
            else -> Presence.Unknown
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Presence.Unknown
    }

    private fun providerPresence(context: Context, uri: Uri): Presence =
        if (!contentVolumeReadable(context, uri)) Presence.Unknown else
            context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media._ID), null, null, null)
                ?.use { if (it.count == 0) Presence.Absent else Presence.Present } ?: Presence.Unknown

    private fun contentVolumeReadable(context: Context, uri: Uri): Boolean {
        if (uri.authority != MediaStore.AUTHORITY) return true
        val volume = uri.pathSegments.firstOrNull() ?: return false
        return when {
            volume == "internal" -> true
            // Pre-Q saves used the primary Pictures directory via the aggregate "external" URI.
            volume == "external" -> !needsLegacyPermission(context) &&
                readableStorage(Environment.getExternalStorageState())
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> volume in MediaStore.getExternalVolumeNames(context)
            else -> false
        }
    }

    private fun readableStorage(state: String) =
        state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY

    private fun localFile(uri: Uri): File? =
        uri.path?.takeIf { it.startsWith("/") && uri.authority.isNullOrEmpty() }?.let(::File)

    private fun filePresence(context: Context, file: File): Presence = try {
        if (OsConstants.S_ISREG(Os.stat(file.path).st_mode)) Presence.Present else Presence.Unknown
    } catch (e: ErrnoException) {
        // File.exists()/isFile() cannot distinguish missing files from inaccessible storage.
        // Scoped storage may hide a legacy shared file, even on a mounted volume.
        if (e.errno == OsConstants.ENOENT &&
            readableStorage(Environment.getExternalStorageState(file)) &&
            !needsLegacyPermission(context) &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Environment.isExternalStorageLegacy(file))
        ) Presence.Absent else Presence.Unknown
    }

    suspend fun canOpen(context: Context, image: SavedImage): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openAssetFileDescriptor(Uri.parse(image.uri), "r")?.use { true } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun save(
        context: Context,
        source: File,
        info: ImageInfo,
        draft: Draft,
    ): SavedImage = withContext(Dispatchers.IO) {
        val extension = ImageFormats.exportExtension(info.mime)
            ?: throw ContentFailure("This image format cannot be saved to the gallery.")
        if (source.length() !in 1..MAX_IMAGE_BYTES) throw ContentFailure("This page image is empty or too large.")
        val id = UUID.randomUUID().toString()
        val name = savedImageFileName(draft, extension, id)
        val destination =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveToMediaStore(context, source, name, info.mime)
            else saveToLegacyPictures(context, source, name, info.mime)
        SavedImage(
            id = id,
            uri = destination.toString(),
            mangaId = draft.mangaId,
            releaseId = draft.releaseId,
            mangaTitle = draft.mangaTitle,
            chapterLabel = draft.chapterLabel,
            page = draft.page,
            fileName = name,
            mimeType = info.mime,
            width = info.width,
            height = info.height,
            savedAt = System.currentTimeMillis(),
        )
    }

    /** Remove the reference only after a confirmed delete or independently confirmed absence. */
    suspend fun remove(
        context: Context,
        dao: LibraryDao,
        id: String,
        legacy: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q,
    ): Boolean = savedImageMutation.withLock {
        val image = dao.savedImage(id) ?: return@withLock false
        delete(context, image, legacy)
        dao.removeSavedImage(id)
        true
    }

    suspend fun delete(
        context: Context,
        image: SavedImage,
        legacy: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q,
    ): Unit = withContext(Dispatchers.IO) {
        val uri = Uri.parse(image.uri)
        val failureMessage = "This saved image cannot be removed. Check gallery access and try again."
        try {
            when (uri.scheme) {
                "content" -> {
                    if (legacy) {
                        deleteLegacyContent(context, image, uri)
                    } else {
                        val saved = legacyDeleteRecord(context, image)
                        val canDeleteEntry = if (saved == null) true else {
                            // A media rescan can reassign the URI after a legacy partial delete.
                            // Do not ask the modern provider to delete an unverified entry.
                            val indexed = legacyIndexedFile(context, uri)
                            if (indexed != null && readIdentity(indexed) != saved)
                                throw IOException("Gallery entry changed its backing file.")
                            indexed != null
                        }
                        val deleted = canDeleteEntry && context.contentResolver.delete(uri, null, null) > 0
                        if ((!deleted && providerPresence(context, uri) != Presence.Absent) ||
                            (saved != null && filePresence(context, saved.file) != Presence.Absent)
                        ) throw StorageFailure(failureMessage)
                        if (saved != null) legacyDeleteJournal(context, image).delete()
                    }
                }
                "file" -> deleteFile(context, localFile(uri) ?: throw StorageFailure(failureMessage))
                else -> throw StorageFailure("This saved image location is no longer supported.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: StorageFailure) {
            throw e
        } catch (e: Exception) {
            throw StorageFailure(failureMessage, e)
        }
    }

    private data class LegacyFile(val file: File, val device: Long, val inode: Long) {
        fun unlink(context: Context) {
            if (filePresence(context, file) == Presence.Absent) return
            if (readIdentity(file) != this) throw IOException("Saved image location no longer identifies the same file.")
            deleteFile(context, file)
        }
    }

    private fun readIdentity(file: File): LegacyFile {
        val stat = Os.lstat(file.path)
        if (!OsConstants.S_ISREG(stat.st_mode))
            throw IOException("Saved image is not a regular file at the expected location.")
        return LegacyFile(file.canonicalFile, stat.st_dev, stat.st_ino)
    }

    private fun legacyDeleteJournal(context: Context, image: SavedImage): AtomicFile {
        require(image.id.matches(Regex("[a-zA-Z0-9_-]+")))
        return AtomicFile(File(context.noBackupFilesDir, "saved-image-deletes/${image.id}"))
    }

    private fun legacyDeleteRecord(context: Context, image: SavedImage): LegacyFile? {
        val journal = legacyDeleteJournal(context, image)
        val text = try { journal.readFully().toString(Charsets.UTF_8) } catch (e: FileNotFoundException) {
            if (journal.baseFile.exists()) throw e
            return null
        }
        val (device, inode, path) = text.split('\n', limit = 3)
        return LegacyFile(File(path), device.toLong(), inode.toLong())
    }

    private fun legacyIndexedFile(context: Context, uri: Uri): File? {
        val cursor = context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DATA), null, null, null)
            ?: throw IOException("Could not check the gallery entry.")
        return cursor.use {
            if (!it.moveToFirst()) null
            else it.getString(0)?.takeIf { path -> path.startsWith("/") }?.let(::File)
                ?: throw IOException("Gallery entry is missing its file location.")
        }
    }

    private fun deleteLegacyContent(context: Context, image: SavedImage, uri: Uri) {
        val resolver = context.contentResolver
        val saved = legacyDeleteRecord(context, image)
        val journal = legacyDeleteJournal(context, image)
        val indexed = legacyIndexedFile(context, uri)
        if (indexed == null) {
            if (providerPresence(context, uri) != Presence.Absent) throw IOException("Gallery entry is not confirmed absent.")
            saved?.unlink(context)
        } else {
            val album = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM)
            val canonical = indexed.canonicalFile
            if (uri.authority == MediaStore.AUTHORITY && canonical.parentFile != album.canonicalFile)
                throw IOException("Gallery entry is outside the saved images album.")
            if (saved != null && saved.file != canonical) throw IOException("Gallery entry changed its file location.")
            val file = if (filePresence(context, indexed) == Presence.Absent) null else readIdentity(indexed)
            if (saved != null && file != null && saved != file) throw IOException("Gallery entry changed its backing file.")
            if (saved == null && file != null) {
                // Persist authority before calling the provider: it may delete only its index, then
                // the explicit unlink can fail or the app can stop before retrying.
                val text = "${file.device}\n${file.inode}\n${file.file.path}"
                val output = journal.startWrite()
                try {
                    output.write(text.toByteArray(Charsets.UTF_8))
                    journal.finishWrite(output)
                } catch (e: Exception) {
                    journal.failWrite(output)
                    throw e
                }
                if (legacyDeleteRecord(context, image) != file) throw IOException("Could not record the saved image location.")
            }
            if (resolver.delete(uri, null, null) > 0) {
                file?.unlink(context)
            } else if (providerPresence(context, uri) != Presence.Absent ||
                file != null && filePresence(context, file.file) != Presence.Absent
            ) throw IOException("Gallery provider did not remove the saved copy.")
        }
        journal.delete()
    }

    private fun deleteFile(context: Context, file: File) {
        when (filePresence(context, file)) {
            Presence.Absent -> Unit
            Presence.Present -> try {
                Files.delete(file.toPath())
            } catch (e: NoSuchFileException) {
                if (filePresence(context, file) != Presence.Absent) throw e
            }
            Presence.Unknown -> throw IOException("Saved image file is not accessible.")
        }
    }

    private suspend fun saveToMediaStore(context: Context, source: File, name: String, mime: String): Uri {
        val resolver = context.contentResolver
        val collection =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(collection, values)
            ?: throw StorageFailure("Could not create a saved image in Pictures/$ALBUM.")
        try {
            val output = resolver.openOutputStream(uri)
                ?: throw StorageFailure("Could not open the saved image destination.")
            output.use { target ->
                source.inputStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_IMAGE_BYTES) throw ContentFailure("This page image is too large to save.")
                        target.write(buffer, 0, count)
                    }
                    if (total <= 0) throw ContentFailure("This page image is empty.")
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            if (e is ContentFailure || e is StorageFailure) throw e
            throw StorageFailure("Could not write this image to Pictures/$ALBUM.", e)
        }
    }

    private suspend fun saveToLegacyPictures(context: Context, source: File, name: String, mime: String): Uri {
        if (needsLegacyPermission(context))
            throw StorageFailure("Allow storage access to save images to Pictures/$ALBUM.")
        val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM)
        if (!directory.isDirectory && !directory.mkdirs())
            throw StorageFailure("Could not create Pictures/$ALBUM.")
        var target = File(directory, name)
        if (target.exists()) {
            val stem = name.substringBeforeLast('.')
            val extension = name.substringAfterLast('.')
            target = File(directory, "${stem}_${System.currentTimeMillis()}.$extension")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, target.name)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.DATA, target.absolutePath)
            },
        ) ?: throw StorageFailure("Could not create a saved image in Pictures/$ALBUM.")
        try {
            val output = resolver.openOutputStream(uri)
                ?: throw StorageFailure("Could not open the saved image destination.")
            output.use { destination ->
                source.inputStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_IMAGE_BYTES) throw ContentFailure("This page image is too large to save.")
                        destination.write(buffer, 0, count)
                    }
                    if (total <= 0) throw ContentFailure("This page image is empty.")
                }
            }
            MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf(mime), null)
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            target.delete()
            if (e is ContentFailure || e is StorageFailure) throw e
            throw StorageFailure("Could not write this image to Pictures/$ALBUM.", e)
        }
    }
}

internal data class SavedImagePruneResult(val removed: Int, val unchecked: Set<String>)

/** Inspection can only remove stale Room references; it has no gallery deletion operation. */
internal suspend fun pruneMissingSavedImageReferences(
    dao: LibraryDao,
    lookup: (SavedImage) -> SavedImages.Presence,
): SavedImagePruneResult = withContext(Dispatchers.IO) {
    savedImageMutation.withLock {
        var removed = 0
        val unchecked = mutableSetOf<String>()
        for (image in dao.savedImages()) {
            ensureActive()
            val first = lookup(image)
            val confirmed = if (first == SavedImages.Presence.Absent) lookup(image) else first
            when (confirmed) {
                SavedImages.Presence.Present -> Unit
                SavedImages.Presence.Absent -> {
                    dao.removeSavedImage(image.id)
                    removed++
                }
                SavedImages.Presence.Unknown -> unchecked += image.id
            }
        }
        SavedImagePruneResult(removed, unchecked)
    }
}

/** Builds a gallery-safe name while keeping the title, chapter and page recognizable. */
internal fun savedImageFileName(draft: SavedImages.Draft, extension: String, id: String): String {
    fun clean(value: String): String =
        value.replace(Regex("[\\\\/:*?\"<>|\\s\\p{Cntrl}]+"), "_")
            .trim('_', ' ', '.')
    // Android storage limits names by bytes, not characters. Keep the unique suffix intact
    // even for long CJK or emoji titles by capping only the descriptive components.
    fun utf8Prefix(value: String, maxBytes: Int): String {
        if (value.toByteArray(Charsets.UTF_8).size <= maxBytes) return value
        var bytes = 0
        var index = 0
        val out = StringBuilder()
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            val piece = String(Character.toChars(codePoint))
            val size = piece.toByteArray(Charsets.UTF_8).size
            if (bytes + size > maxBytes) break
            out.append(piece)
            bytes += size
            index += Character.charCount(codePoint)
        }
        return out.toString().trim('_')
    }
    val title = utf8Prefix(clean(draft.mangaTitle), 96).ifBlank { "Komori" }
    val chapter = utf8Prefix(clean(draft.chapterLabel), 64)
    val base = listOf(
        "Komori",
        title,
        chapter,
        "p${draft.page + 1}",
        Integer.toHexString(draft.mangaId.hashCode()),
        id.take(8),
    )
        .filter { it.isNotBlank() }
        .joinToString("_")
    return "$base.${clean(extension).lowercase()}"
}
