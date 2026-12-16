package app.komori.data

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One retry budget per import, shared by the root and all nested listings. */
internal class FolderListings(private val resolver: ContentResolver) {
    private var waitingBudget = 10_000L

    suspend fun read(
        uri: Uri, progress: (String) -> Unit, consume: suspend (Cursor) -> Unit,
    ) = coroutineScope {
        val owner = currentCoroutineContext()
        val signal = CancellationSignal()
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally {
                if (!owner.isActive) runCatching { signal.cancel() }
            }
        }
        try {
            var wait = 250L
            while (true) {
                owner.ensureActive()
                val ready = resolver.query(uri, COLUMNS, null, null, null, signal)?.use { cursor ->
                    if (!complete(cursor)) return@use false
                    consume(cursor)
                    // Honor updated extras if the cursor surfaces them. Remote
                    // cursors may cache extras for the life of this snapshot.
                    if (!complete(cursor)) stillLoading()
                    true
                } ?: throw ContentFailure("Could not list the selected folder. Check that it is available and retry.")
                if (ready) break
                if (wait > 1_000L || waitingBudget < wait) stillLoading()
                waitingBudget -= wait
                progress("Waiting for the folder provider…")
                delay(wait)
                wait *= 2
            }
        } catch (e: OperationCanceledException) {
            owner.ensureActive()
            throw ContentFailure("The provider stopped listing the selected folder. Retry the import.", e)
        } finally {
            canceller.cancel()
        }
    }

    private fun complete(cursor: Cursor): Boolean {
        val extras = cursor.extras
        if (extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
            throw ContentFailure("The provider could not list the selected folder. Check that it is available and retry.")
        }
        return !extras.getBoolean(DocumentsContract.EXTRA_LOADING)
    }

    private fun stillLoading(): Nothing =
        throw ContentFailure("The provider is still loading the selected folder. Wait for it to finish and retry.")

    private companion object {
        val COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
    }
}
