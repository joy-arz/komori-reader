package app.komori.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.data.CompressionUiState

@Composable
internal fun CompressScreen(vm: ReaderViewModel) {
    val state by vm.compression.collectAsStateWithLifecycle()
    CompressScreen(state, onStart = vm::startCompression, onStop = vm::cancelCompression)
}

@Composable
internal fun CompressScreen(state: CompressionUiState, onStart: () -> Unit, onStop: () -> Unit) {
    val titles = state.titles
    val originalCount = remember(titles) { titles.count { it.originalChapters > 0 } }
    val compressedCount = remember(titles) { titles.count { it.compressedChapters > 0 } }
    val pendingCleanup = remember(titles) { titles.sumOf { it.pendingCleanup } }
    val canStart = !state.running && (state.resumable || originalCount > 0 || pendingCleanup > 0)
    var confirm by rememberSaveable(canStart) { mutableStateOf(false) }

    if (confirm && canStart && !state.resumable) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Compress all downloads?") },
            text = {
                Text(
                    "Only downloaded chapter pages are processed. JPEG pages may lose some image quality.\n\n" +
                        "Original files are permanently replaced only if the compressed result is verified " +
                        "and smaller. This can’t be undone.",
                    Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onStart()
                }) { Text("Compress all") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(ShelfSpacing.Gutter),
        verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
    ) {
        item {
            OutlinePanel {
                Text(
                    "Save space by compressing downloaded chapter pages. Other files aren’t changed.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (state.running) {
                    CompressionProgress(state.completed, state.total)
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                    ) { Text("Stop compression") }
                } else {
                    if (state.resumable) CompressionProgress(state.completed, state.total)
                    ActionButton(onClick = { if (state.resumable) onStart() else confirm = true }, enabled = canStart) {
                        Text(if (state.resumable) "Resume compression" else "Compress all")
                    }
                }
                state.message?.let { message ->
                    Text(
                        message,
                        if (state.running) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        item {
            OutlinePanel {
                Text(
                    "Downloaded manga",
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text("Manga with original chapters: $originalCount", style = MaterialTheme.typography.bodyMedium)
                Text("Manga with compressed chapters: $compressedCount", style = MaterialTheme.typography.bodyMedium)
                if (pendingCleanup > 0) Text(
                    "$pendingCleanup chapter(s) have pending compression cleanup. Run Compress all to retry.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Each manga is counted once per group. Manga with both kinds of chapters appear in both counts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (titles.isEmpty()) {
            item {
                Text("No downloaded chapters to show.", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            item { ShelfSection("Chapters by title") }
            items(titles, key = { it.id }) { title ->
                OutlinePanel {
                    Column(verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                        Text(title.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Original chapters: ${title.originalChapters} · Compressed chapters: ${title.compressedChapters}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompressionProgress(completed: Int, total: Int) {
    if (total > 0) {
        val processed = completed.coerceIn(0, total)
        Text("$processed of $total chapters processed", style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(progress = { processed.toFloat() / total }, modifier = Modifier.fillMaxWidth())
    } else {
        Text("Preparing compression…", style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
