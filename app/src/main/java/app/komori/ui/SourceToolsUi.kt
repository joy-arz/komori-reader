package app.komori.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SaveSearchDialog(vm: ReaderViewModel, snapshot: NavigationState, dismiss: () -> Unit) {
    var name by remember(snapshot) { mutableStateOf(searchNamePrefix(snapshot.query)) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!saving) dismiss() }, title = { Text("Save search") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = searchNamePrefix(it); failure = null }, label = { Text("Search name") },
                singleLine = true, enabled = !saving)
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(enabled = !saving && name.isNotBlank(), onClick = {
            saving = true
            failure = null
            scope.launch {
                try {
                    vm.saveSearch(name, snapshot)
                    dismiss()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    failure = connectionMessage(error)
                } finally {
                    saving = false
                }
            }
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text("Cancel") } })
}

internal fun searchNamePrefix(value: String): String {
    val limit = 100
    if (value.length <= limit) return value
    val splitsPair = value[limit - 1].isHighSurrogate() && value[limit].isLowSurrogate()
    return value.take(if (splitsPair) limit - 1 else limit)
}

@Composable
internal fun SavedSearchDialog(vm: ReaderViewModel, dismiss: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val rows = remember(settings.savedSearches) { savedSearches(settings.savedSearches) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Saved searches") }, text = {
        LazyColumn(Modifier.heightIn(max = 400.dp)) {
            if (rows.isEmpty()) item { Text("Save a search from Discover's source options.") }
            items(rows, key = { it.id }) { row ->
                Column {
                    Text(row.name, style = MaterialTheme.typography.titleSmall)
                    Text("${sourceNames[row.navigation.source]} · ${row.navigation.filter.searchType} · ${row.navigation.filter.sort.ifEmpty { "Default sort" }}", style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { vm.restoreSearch(row); dismiss() }) { Text("Open") }
                        TextButton(onClick = { vm.removeSavedSearch(row.id) }) { Text("Delete") }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("Close") } })
}

@Composable
internal fun SourceDiagnostics(vm: ReaderViewModel) {
    val statuses by vm.sourceStatus.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    Text("Source capabilities", style = MaterialTheme.typography.titleMedium)
    Text("Toggles control Discover and automatic checks. Existing Library titles remain accessible.", style = MaterialTheme.typography.bodySmall)
    sourceNames.forEach { (key, name) ->
        key(key) {
            // Keep a stable layout child for each provider as consent adds or removes its controls.
            Column(verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                if (SourceConsentPolicy.canUseSourceTools(key, settings)) {
                    Text("${sourceSearchTypes(key).joinToString()} · ${vm.app.source.sorts(key).joinToString()}", style = MaterialTheme.typography.bodySmall)
                    Text(statuses[key] ?: "Native access has not been checked in this session.", style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { vm.testSource(key) }) { Text("Test access") }
                        VerifySourceButton(vm, key)
                    }
                } else {
                    Text("Confirm and enable this source in Settings to use its diagnostics.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun SourceDnsSettings(selected: SourceDnsProvider, choose: (SourceDnsProvider) -> Unit) {
    var show by remember { mutableStateOf(false) }
    Column {
        Text("DNS over HTTPS", style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { show = true }) { Text("DNS provider: ${selected.label}") }
        Text("For native catalog and image lookups. If a provider cannot resolve a name, Komori tries device DNS. Browser verification uses your device’s network settings.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (show) AlertDialog(
        onDismissRequest = { show = false },
        title = { Text("DNS provider") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                SourceDnsProvider.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(option == selected, role = Role.RadioButton, onClick = {
                                choose(option)
                                show = false
                            }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(option == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(option.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { show = false }) { Text("Cancel") } },
    )
}
