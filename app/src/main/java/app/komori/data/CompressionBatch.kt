package app.komori.data

import android.text.format.Formatter
import android.util.AtomicFile
import app.komori.KomoriApp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal val Download.canCompress get() = state == "Complete" && total > 0 && done == total

/** A process-wide, user-resumable batch. The chapter journal still owns file publication and rollback. */
internal class CompressionBatch(
    private val app: KomoriApp,
    private val scope: CoroutineScope,
    directory: File = app.filesDir,
    private val compress: suspend (String, String, (String) -> Unit) -> CompressionOutcome =
        { id, batchId, progress -> ChapterCompression.compress(app, id, batchId = batchId, progress = progress) },
) {
    private val plan = AtomicFile(File(directory, "compress-batch-plan.json"))
    private val checkpoint = AtomicFile(File(directory, "compress-batch-checkpoint.json"))
    private val gate = Mutex()
    private var job: Job? = null
    private val mutableStatus = MutableStateFlow(CompressionUiState())
    val status = mutableStatus.asStateFlow()
    private val mutableRevision = MutableStateFlow(0)
    val revision = mutableRevision.asStateFlow()

    private data class Cursor(val next: Int = 0, val changed: Int = 0, val failed: Int = 0, val saved: Long = 0)
    private data class Batch(val id: String, val ids: List<String>, val cursor: Cursor)

    init {
        scope.launch(Dispatchers.IO) {
            gate.withLock {
                try {
                    load()?.let { show(it, "Compression paused. Resume to continue.", running = false) }
                } catch (_: Exception) {
                    mutableStatus.value = CompressionUiState(message = "Could not read saved compression progress.")
                }
            }
        }
    }

    @Synchronized fun start() {
        if (job?.isCompleted == false) return
        job = scope.launch(Dispatchers.IO) { gate.withLock { run() } }
    }

    @Synchronized fun stop() { job?.cancel() }

    private fun load(): Batch? {
        val raw = try { checkpoint.readFully() } catch (_: java.io.FileNotFoundException) {
            if (!checkpoint.baseFile.exists()) return null
            throw StorageFailure("Could not open saved compression progress.")
        }
        val cursor = JSONObject(raw.toString(Charsets.UTF_8))
        val array = JSONArray(plan.readFully().toString(Charsets.UTF_8))
        val ids = (0 until array.length()).map { array.getString(it) }
        val next = cursor.getInt("next")
        check(next in 0..ids.size)
        return Batch(cursor.getString("batch"), ids,
            Cursor(next, cursor.getInt("changed"), cursor.getInt("failed"), cursor.getLong("saved")))
    }

    private fun write(file: AtomicFile, text: String) {
        val data = text.toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(data)
            stream.fd.sync()
            file.finishWrite(stream)
            // AtomicFile reports rename errors via logging rather than throwing.
            if (!file.readFully().contentEquals(data)) throw StorageFailure("Could not save compression progress.")
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        ChapterCompression.syncDirectory(file.baseFile.parentFile!!)
    }

    private fun save(batchId: String, cursor: Cursor) = write(checkpoint, JSONObject().put("batch", batchId)
        .put("next", cursor.next).put("changed", cursor.changed).put("failed", cursor.failed)
        .put("saved", cursor.saved).toString())

    private fun show(batch: Batch, message: String, running: Boolean) {
        mutableStatus.value = CompressionUiState(running = running, message = message,
            completed = batch.cursor.next, total = batch.ids.size, resumable = batch.cursor.next < batch.ids.size)
    }

    private suspend fun run() {
        var batch: Batch? = null
        try {
            mutableStatus.update { it.copy(running = true, message = "Checking downloaded chapters…") }
            val rows = app.dao.observeDownloads().first().associateBy { it.releaseId }
            var active = load() ?: run {
                val ids = rows.values.mapNotNull { row ->
                    currentCoroutineContext().ensureActive()
                    val pending = ChapterCompression.hasJournal(chapterStorageRoot(app, row.releaseId))
                    if (pending || (row.canCompress && !ChapterCompression.isCompressed(app, row.releaseId)))
                        row.releaseId to pending else null
                }.sortedByDescending { it.second }.map { it.first }
                if (ids.isEmpty()) {
                    mutableStatus.value = CompressionUiState(message = "No completed downloads need compression.")
                    return
                }
                write(plan, JSONArray(ids).toString())
                val id = java.util.UUID.randomUUID().toString()
                save(id, Cursor())
                Batch(id, ids, Cursor())
            }
            batch = active
            var lastFailure: String? = null
            while (active.cursor.next < active.ids.size) {
                currentCoroutineContext().ensureActive()
                val id = active.ids[active.cursor.next]
                val label = rows[id]?.label ?: "Downloaded chapter"
                show(active, "Preparing $label…", running = true)
                var next = active.cursor
                try {
                    val result = if (rows[id] == null) CompressionOutcome(0) else compress(id, active.id) { progress ->
                        mutableStatus.update { it.copy(message = "$label · $progress") }
                    }
                    if (result.savedBytes > 0) next = next.copy(changed = next.changed + 1, saved = next.saved + result.savedBytes)
                } catch (e: CompressionReaderBusy) {
                    show(active, "Compression paused while the reader is open. Close it, then tap Resume compression.", false)
                    return
                } catch (e: IOException) {
                    lastFailure = connectionMessage(e)
                    if (ChapterCompression.hasJournal(chapterStorageRoot(app, id)) && e !is CompressionCleanupNeedsRepair) {
                        show(active, "Compression paused because $label still needs cleanup. $lastFailure", false)
                        return
                    }
                    next = next.copy(failed = next.failed + 1)
                }
                next = next.copy(next = next.next + 1)
                save(active.id, next)
                active = active.copy(cursor = next)
                batch = active
            }
            val cursor = active.cursor
            val kept = cursor.next - cursor.changed - cursor.failed
            // Remove the cursor first: without it an abandoned plan is never resumed.
            checkpoint.delete()
            if (checkpoint.baseFile.exists()) throw StorageFailure("Could not clear the completed compression batch.")
            ChapterCompression.syncDirectory(checkpoint.baseFile.parentFile!!)
            plan.delete()
            val summary = "${cursor.changed} compressed · $kept kept as-is · ${cursor.failed} not completed · " +
                "${Formatter.formatShortFileSize(app, cursor.saved)} saved."
            show(active, listOfNotNull(summary, lastFailure).joinToString(" "), false)
        } catch (e: CancellationException) {
            batch?.let { show(it, "Compression paused. Resume to continue.", false) }
            throw e
        } catch (e: Exception) {
            mutableStatus.update { it.copy(message = connectionMessage(e)) }
        } finally {
            mutableStatus.update { it.copy(running = false) }
            mutableRevision.update { it + 1 }
        }
    }
}
