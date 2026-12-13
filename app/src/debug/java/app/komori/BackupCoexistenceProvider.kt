package app.komori

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FileNotFoundException

/** Debug-only, same-signer document-protocol fixture. Never exposes app backups or user files. */
class BackupCoexistenceProvider : ContentProvider() {
    private val directory get() = File(requireNotNull(context).cacheDir, "backup-coexistence-fixture").apply { mkdirs() }
    override fun onCreate() = true

    private fun file(name: String): File {
        require(name.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9.-]*\\.json")))
        return File(directory, name)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        require(uri.pathSegments == listOf("tree", "root", "document", "root", "children"))
        val columns = requireNotNull(projection)
        return MatrixCursor(columns).apply {
            requireNotNull(directory.listFiles()).forEach { file ->
                addRow(columns.map {
                    when (it) {
                        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME -> file.name
                        Document.COLUMN_MIME_TYPE -> "application/json"
                        Document.COLUMN_FLAGS -> Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_WRITE
                        else -> null
                    }
                }.toTypedArray())
            }
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        requireNotNull(context).enforceCallingOrSelfPermission("app.komori.debug.permission.BACKUP_COEXISTENCE_FIXTURE", null)
        @Suppress("DEPRECATION")
        val uri = requireNotNull(extras?.getParcelable<Uri>("uri"))
        require(DocumentsContract.getTreeDocumentId(uri) == "root")
        val id = DocumentsContract.getDocumentId(uri)
        return when (method) {
            "android:createDocument" -> {
                require(id == "root")
                val name = requireNotNull(extras?.getString(Document.COLUMN_DISPLAY_NAME))
                if (!file(name).createNewFile()) throw FileNotFoundException("Fixture name already exists")
                Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, name)) }
            }
            "android:deleteDocument" -> {
                if (!file(id).delete()) throw FileNotFoundException("Fixture document missing")
                Bundle()
            }
            else -> error("Unsupported fixture call")
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(DocumentsContract.getTreeDocumentId(uri) == "root")
        return ParcelFileDescriptor.open(file(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode))
    }
    override fun getType(uri: Uri) = "application/json"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Use createDocument")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Use deleteDocument")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        error("Unsupported fixture update")
}
