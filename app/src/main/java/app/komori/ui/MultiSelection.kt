package app.komori.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode

/** Selections above this size are intentionally not persisted across process recreation. */
private const val MAX_SAVED_SELECTION = 200

@Stable
internal class MultiSelection(active: Boolean = false, ids: List<String> = emptyList()) {
    var active by mutableStateOf(active)
    var ids by mutableStateOf(ids)

    fun toggle(id: String) {
        active = true
        ids = if (id in ids) ids - id else ids + id
    }

    fun clear() {
        active = false
        ids = emptyList()
    }

    fun validIds(available: Collection<String>, requested: List<String> = ids): List<String> {
        if (!active || available.isEmpty()) return emptyList()
        val current = available.toHashSet()
        val selected = if (requested === ids) current else ids.toHashSet()
        return requested.filter { it in current && it in selected }
    }
}

/** null is a provisional dataset, not evidence that restored IDs no longer exist. */
@Composable
internal fun rememberMultiSelection(available: List<String>?, scope: String = ""): MultiSelection {
    val selection =
        rememberSaveable(
            scope,
            saver =
                listSaver<MultiSelection, String>(
                    // Very large selections must not be written to the saved-state Bundle.
                    save = {
                        if (it.active && it.ids.size <= MAX_SAVED_SELECTION) listOf(scope) + it.ids
                        else emptyList()
                    },
                    restore = {
                        if (it.firstOrNull() == scope) MultiSelection(true, it.drop(1)) else MultiSelection()
                    },
                )
        ) {
            MultiSelection()
        }
    LaunchedEffect(selection, available) {
        if (available != null) selection.ids = selection.validIds(available)
    }
    BackHandler(selection.active) { selection.clear() }
    return selection
}

internal data class BatchAction(
    val label: String,
    val destructive: Boolean = false,
    val run: (List<String>) -> Unit,
)

@Composable
internal fun SelectionBar(
    selection: MultiSelection,
    available: List<String>,
    actions: List<BatchAction>,
) {
    if (!selection.active) return
    val selected = remember(selection, available, selection.ids) { selection.validIds(available) }
    var menu by remember(selection) { mutableStateOf(false) }
    var pending by remember(selection) { mutableStateOf<Pair<String, List<String>>?>(null) }
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { selection.clear() }, modifier = Modifier.semantics { contentDescription = "End selection" }) {
            Icon(KomoriIcons.Close, null)
        }
        Text(
            "${selected.size} selected",
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelLarge,
        )
        TextButton(
            enabled = available.isNotEmpty(),
            onClick = {
                selection.ids = if (selection.validIds(available).size == available.size) emptyList() else available
            }
        ) {
            Text(if (selected.size == available.size && available.isNotEmpty()) "Clear" else "Select all")
        }
        Box {
            TextButton(enabled = selected.isNotEmpty(), onClick = { menu = true }) {
                Text("Actions")
            }
            DropdownMenu(menu, { menu = false }) {
                actions.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(action.label) },
                        onClick = {
                            menu = false
                            val ids = selection.validIds(available)
                            if (ids.isEmpty()) return@DropdownMenuItem
                            if (action.destructive) pending = action.label to ids
                            else {
                                action.run(ids)
                                selection.clear()
                            }
                        },
                    )
                }
            }
        }

    }
    pending?.let { (label, ids) ->
        val action = actions.firstOrNull { it.label == label && it.destructive }
        val valid = selection.validIds(available, ids)
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(label) },
            text = { Text(if (valid.isEmpty()) "These items are no longer available." else "Apply to ${valid.size} selected items?") },
            confirmButton = {
                TextButton(
                    enabled = action != null && valid.isNotEmpty(),
                    onClick = {
                        val current = selection.validIds(available, ids)
                        if (current.isNotEmpty()) action?.run?.invoke(current)
                        pending = null
                        selection.clear()
                    }
                ) {
                    Text("Confirm")
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}
