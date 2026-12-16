package app.komori

import android.database.Cursor
import android.database.MatrixCursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Read-only, local fixtures addressed by a tree URI with a test-owned UUID as its document ID.
 * A directory's optional .listing-mode affects only child queries, with transitions tracked
 * per document ID for the lifetime of this provider. Tests should use fresh UUIDs.
 */
class FolderImportTestProvider : DocumentsProvider() {
    private val startedTransitions = ConcurrentHashMap.newKeySet<String>()

    override fun onCreate() = true

    // Fixtures are addressed directly, not advertised in the system picker.
    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(
        projection ?: arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS)
    )

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        documentCursor(projection).apply { addDocument(documentId, fixture(documentId)) }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val directory = fixture(parentDocumentId)
        val children = directory.listFiles() ?: throw FileNotFoundException("Cannot list fixture directory")
        val marker = File(directory, LISTING_MODE)
        val mode = if (marker.isFile && isCanonical(marker)) marker.readText().trim() else "full"
        val listing = when (mode) {
            "full", "loading", "short-cursor" -> mode
            "loading-full", "loading-error", "loading-denied" ->
                if (startedTransitions.add(parentDocumentId)) "loading" else mode.removePrefix("loading-")
            else -> throw IllegalArgumentException("Unknown fixture listing mode: $mode")
        }
        if (listing == "denied") throw SecurityException("Fixture listing permission lost")

        val rows = children.asSequence()
            .filter { it.name != LISTING_MODE && isCanonical(it) && (it.isDirectory || it.isFile) }
            .sortedBy { it.name }
        return documentCursor(projection, stopsEarly = listing == "short-cursor").apply {
            (if (listing in setOf("full", "short-cursor")) rows else rows.take(1)).forEach { child ->
                addDocument("$parentDocumentId/${child.name}", child)
            }
            extras = Bundle().apply {
                when (listing) {
                    "loading" -> putBoolean(DocumentsContract.EXTRA_LOADING, true)
                    "error" -> putString(DocumentsContract.EXTRA_ERROR, "Fixture listing failed")
                }
            }
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        if (!documentId.startsWith("$parentDocumentId/")) return false
        return try {
            if (!fixture(parentDocumentId).isDirectory) return false
            fixture(documentId)
            true
        } catch (_: FileNotFoundException) {
            false
        }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Folder import fixtures are read-only")
        signal?.throwIfCanceled()
        val source = fixture(documentId)
        if (!source.isFile) throw FileNotFoundException("Not a fixture file")
        return ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun fixture(documentId: String): File {
        val segments = documentId.split('/')
        if (!ROOT_ID.matches(segments.first()) ||
            segments.any { it.isEmpty() || it == "." || it == ".." || it == LISTING_MODE || '\u0000' in it }
        ) {
            throw FileNotFoundException("Invalid fixture document ID")
        }

        // Start with the real cache path and require the entire fixture path to match
        // its canonical path. No symlink may escape the fixture base or alias a UUID.
        val base = File(requireNotNull(context).cacheDir.canonicalFile, "folder-import-fixtures")
        val file = File(base, documentId)
        if (!isCanonical(file) || (!file.isDirectory && (segments.size == 1 || !file.isFile))) {
            throw FileNotFoundException("Unknown fixture document")
        }
        return file
    }

    private fun isCanonical(file: File): Boolean = try {
        file.canonicalFile == file
    } catch (_: IOException) {
        false
    }

    private fun documentCursor(projection: Array<out String>?, stopsEarly: Boolean = false) = object : MatrixCursor(projection ?: arrayOf(
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS,
        Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED
    )) {
        override fun onMove(oldPosition: Int, newPosition: Int): Boolean =
            !(stopsEarly && newPosition == 1) && super.onMove(oldPosition, newPosition)
    }

    private fun MatrixCursor.addDocument(id: String, file: File) {
        val directory = file.isDirectory
        val mimeType = if (directory) Document.MIME_TYPE_DIR else {
            val extension = file.extension.lowercase(Locale.ROOT)
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }
        addRow(columnNames.map<String, Any?> { column ->
            when (column) {
                Document.COLUMN_DOCUMENT_ID -> id
                Document.COLUMN_DISPLAY_NAME -> file.name
                Document.COLUMN_MIME_TYPE -> mimeType
                Document.COLUMN_FLAGS -> 0
                Document.COLUMN_SIZE -> if (directory) null else file.length()
                Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                else -> null
            }
        }.toTypedArray<Any?>())
    }

    private companion object {
        const val LISTING_MODE = ".listing-mode"
        val ROOT_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    }
}
