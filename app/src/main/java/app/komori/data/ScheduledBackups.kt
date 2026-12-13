package app.komori.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import androidx.work.*
import app.komori.BuildConfig
import app.komori.KomoriApp
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class BackupDocument(val id: String, val name: String, val regularFile: Boolean)

internal interface BackupFolder {
    fun create(name: String, bytes: ByteArray): String
    fun read(id: String): ByteArray
    fun list(): List<BackupDocument>
    fun delete(id: String): Boolean
}

internal class DocumentBackupFolder(private val context: Context, private val tree: Uri) : BackupFolder {
    private val resolver get() = context.contentResolver
    private val root get() = DocumentsContract.getTreeDocumentId(tree)
    private fun document(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    override fun create(name: String, bytes: ByteArray): String {
        val uri = DocumentsContract.createDocument(resolver, document(root), "application/json", name)
            ?: throw IOException("The backup folder could not create a document.")
        try {
            (resolver.openOutputStream(uri, "wt") ?: throw IOException("The backup document cannot be written.")).use { it.write(bytes); it.flush() }
            return DocumentsContract.getDocumentId(uri)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw e
        }
    }
    override fun read(id: String): ByteArray =
        (resolver.openInputStream(document(id)) ?: throw IOException("The saved backup cannot be verified.")).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size().toLong() + count > MAX_BACKUP_BYTES) throw InvalidBackup("The saved backup exceeds 16 MiB.")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    override fun list(): List<BackupDocument> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
        val rows = resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS), null, null, null)
            ?: throw IOException("The backup folder cannot be listed.")
        return rows.use { cursor ->
            fun checkExtras() {
                if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                    cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)
                ) throw IOException("The backup folder listing is incomplete.")
            }
            checkExtras()
            val idColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val flagsColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_FLAGS)
            val documents = buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getString(idColumn)
                    val name = cursor.getString(nameColumn)
                    val mime = cursor.getString(mimeColumn)
                    if (id.isNullOrBlank() || id == root || name.isNullOrBlank() || mime.isNullOrBlank() || cursor.isNull(flagsColumn))
                        throw IOException("The backup folder returned incomplete document metadata.")
                    val flags = cursor.getInt(flagsColumn)
                    val regular = mime != Document.MIME_TYPE_DIR && flags and Document.FLAG_VIRTUAL_DOCUMENT == 0 &&
                        (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || flags and Document.FLAG_PARTIAL == 0)
                    add(BackupDocument(id, name, regular))
                }
            }
            checkExtras()
            if (documents.size != cursor.count) throw IOException("The backup folder listing is incomplete.")
            documents
        }
    }
    override fun delete(id: String) = DocumentsContract.deleteDocument(resolver, document(id))
}

/** Device-local identity, not Settings, a document folder, or a restorable backup field. */
internal class BackupWriterIdentity(noBackupDirectory: File) {
    private val file = AtomicFile(File(noBackupDirectory, "metadata-backup-writer"))

    fun loadOrCreate(): UUID? = try {
        try {
            read()
        } catch (_: FileNotFoundException) {
            val writer = UUID.randomUUID()
            val output = file.startWrite()
            try {
                output.write(writer.toString().toByteArray(Charsets.US_ASCII))
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
            // AtomicFile logs some commit failures rather than throwing them.
            read()?.takeIf { it == writer }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun read(): UUID? {
        val name = file.readFully().toString(Charsets.US_ASCII)
        return UUID.fromString(name).takeIf { it.toString() == name }
    }
}

internal object BackupRetention {
    private const val PREFIX = "komori-auto-v2-"
    private const val SNAPSHOT_ID = "[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"

    suspend fun save(folder: BackupFolder, bytes: ByteArray, retain: Int, writer: UUID?,
        now: Long = System.currentTimeMillis(), canPrune: suspend () -> Boolean = { true }): Int {
        require(retain in setOf(3, 7, 14))
        BackupCodec.decode(bytes)
        val scope = currentCoroutineContext()
        scope.ensureActive()
        // The older matcher requires a timestamp immediately after "komori-auto-".
        val prefix = "$PREFIX${writer ?: "unowned"}-"
        val name = "$prefix${now.coerceAtLeast(0).toString().padStart(19, '0')}-${UUID.randomUUID()}.json"
        val id = folder.create(name, bytes)
        try {
            val saved = folder.read(id)
            if (!saved.contentEquals(bytes)) throw IOException("Backup read-back verification failed. Previous backups were retained.")
            BackupCodec.decode(saved)
        } catch (e: Exception) {
            runCatching { folder.delete(id) }
            throw e
        }
        // A successful save must not confer delete authority when the identity is unavailable.
        if (writer == null) return 1
        val rows = listForRetention(folder) ?: return 1
        val current = BackupDocument(id, name, regularFile = true)
        if (current !in rows) return 1
        val ownedName = Regex("$prefix[0-9]{19}-$SNAPSHOT_ID\\.json")
        val owned = rows.filter { ownedName.matches(it.name) }
        if (owned.map { it.name }.toSet().size != owned.size) return 1

        var failed = 0
        var kept = 1
        val surplus = mutableListOf<BackupDocument>()
        for (row in owned.filter { it.id != id && it.regularFile }.sortedByDescending { it.name }) {
            scope.ensureActive()
            try {
                BackupCodec.decode(folder.read(row.id))
                if (kept < retain) kept++ else surplus += row
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        // Reads may take time on cloud storage. Recheck the selected parent's inventory before deleting.
        if (surplus.isNotEmpty() && listForRetention(folder) != rows) return failed + 1
        for (row in surplus) {
            scope.ensureActive()
            // A slow delete can outlive the current folder selection or retention setting.
            if (!canPrune()) return failed + 1
            scope.ensureActive()
            try {
                if (!folder.delete(row.id)) failed++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        return failed
    }

    private fun listForRetention(folder: BackupFolder): Set<BackupDocument>? = try {
        val rows = folder.list()
        rows.toSet().takeIf { rows.map { it.id }.toSet().size == rows.size }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

object BackupScheduler {
    fun schedule(context: Context, settings: Settings) {
        val manager = WorkManager.getInstance(context)
        if (settings.backupDays == 0 || settings.backupFolder.isEmpty()) {
            manager.cancelUniqueWork("metadata-backup-periodic")
            return
        }
        val request = PeriodicWorkRequestBuilder<MetadataBackupWorker>(settings.backupDays.toLong(), TimeUnit.DAYS)
            .setInitialDelay(settings.backupDays.toLong(), TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()).build()
        manager.enqueueUniquePeriodicWork("metadata-backup-periodic", ExistingPeriodicWorkPolicy.UPDATE, request)
    }
    fun now(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork("metadata-backup-now", ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<MetadataBackupWorker>().setInputData(workDataOf("manual" to true))
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build()).build())
}

class MetadataBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = gate.withLock {
        val app = applicationContext as KomoriApp
        val settings = app.settings.flow.first()
        val manual = inputData.getBoolean("manual", false)
        if (settings.backupFolder.isEmpty() || settings.backupDays == 0 && !manual) return@withLock Result.success()
        try {
            val bytes = BackupRepository(app.database).export(BuildConfig.VERSION_NAME)
            val status = withContext(Dispatchers.IO) {
                val writer = app.noBackupFilesDir?.let { BackupWriterIdentity(it).loadOrCreate() }
                val failed = BackupRetention.save(DocumentBackupFolder(app, Uri.parse(settings.backupFolder)),
                    bytes, settings.backupRetention, writer) {
                    val current = app.settings.flow.first()
                    current.backupFolder == settings.backupFolder && current.backupRetention == settings.backupRetention &&
                        (manual || current.backupDays != 0)
                }
                when {
                    writer == null -> " Backup rotation was skipped because installation ownership could not be verified."
                    failed > 0 -> " Some older files could not be verified or pruned."
                    else -> ""
                }
            }
            app.settings.backupResult("Backup saved and verified.$status", System.currentTimeMillis())
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val message = when (e) {
                is SecurityException -> "Backup folder access expired. Choose the folder again."
                is InvalidBackup -> e.message ?: "Backup validation failed."
                else -> "Backup failed. Check folder access and free storage. Previous backups were retained."
            }
            app.settings.backupResult(message)
            if (e is IOException && e !is InvalidBackup && runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
    companion object { private val gate = Mutex() }
}
