@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.komori.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.data.LibraryCategory
import app.komori.data.Manga

@Composable
internal fun CategoryManagerDialog(vm: ReaderViewModel, dismiss: () -> Unit) {
    val categories by vm.categories.collectAsStateWithLifecycle()
    val preferences by vm.settings.collectAsStateWithLifecycle()
    var startMenu by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<LibraryCategory?>(null) }
    var deleting by remember { mutableStateOf<LibraryCategory?>(null) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Your libraries") }, text = {
        Column {
            Box {
                TextButton(onClick = { startMenu = true }) {
                    Text("On open: " + when {
                        preferences.libraryStart == "last" -> "Last viewed"
                        preferences.libraryStart.startsWith("collection:") -> LibraryCollection.fromRoute(preferences.libraryStart).label
                        else -> categories.find { "library:${it.id}" == preferences.libraryStart }?.name ?: "All library titles"
                    })
                }
                DropdownMenu(startMenu, { startMenu = false }) {
                    DropdownMenuItem(text = { Text("Remember last viewed") }, onClick = { vm.libraryView("last", true); startMenu = false })
                    LibraryCollection.entries.forEach { collection ->
                        DropdownMenuItem(text = { Text(collection.label) }, onClick = { vm.libraryView("collection:${collection.label}", true); startMenu = false })
                    }
                    DropdownMenuItem(text = { Text("All library titles") }, onClick = { vm.libraryView("library:", true); startMenu = false })
                    categories.forEach { library ->
                        DropdownMenuItem(text = { Text(library.name) }, onClick = { vm.libraryView("library:${library.id}", true); startMenu = false })
                    }
                }
            }
            if (categories.isNotEmpty()) Text("Hold a handle and drag to reorder.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(name, { name = it.take(100) }, label = { Text(if (editing == null) "New library" else "Rename library") }, singleLine = true)
            Row {
                TextButton(enabled = name.isNotBlank(), onClick = { vm.saveCategory(name, editing?.id); name = ""; editing = null }) { Text(if (editing == null) "Add" else "Save name") }
                if (editing != null) TextButton(onClick = { name = ""; editing = null }) { Text("Cancel edit") }
            }
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                itemsIndexed(categories, key = { _, it -> it.id }) { index, category ->
                    var rowHeight by remember { mutableIntStateOf(80) }
                    ListItem(leadingContent = { ReorderHandle(category.name, rowHeight, index > 0, index < categories.lastIndex) { vm.moveCategory(category.id, it) } }, headlineContent = { Text(category.name) }, modifier = Modifier.onSizeChanged { rowHeight = it.height }.clickable { editing = category; name = category.name },
                        supportingContent = { FlowRow {
                            TextButton(onClick = { deleting = category }) { Text("Delete") }
                        } })
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("Done") } })
    deleting?.let { category ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete ${category.name}?") },
            text = { Text("Titles, downloads and reading progress are kept.") },
            confirmButton = { TextButton(onClick = {
                if (editing?.id == category.id) { editing = null; name = "" }
                vm.deleteCategory(category.id)
                deleting = null
            }) { Text("Delete library") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
    }
}

@Composable
internal fun CategoryAssignmentDialog(
    vm: ReaderViewModel,
    ids: List<String>,
    titles: List<Manga> = emptyList(),
    currentIds: (() -> List<String>)? = null,
    dismiss: () -> Unit,
) {
    val categories by vm.categories.collectAsStateWithLifecycle()
    val memberships by vm.memberships.collectAsStateWithLifecycle()
    val changes = remember(ids) { mutableStateMapOf<String, Boolean>() }
    var manage by remember { mutableStateOf(false) }
    fun validIds(): Set<String> = ids.toSet().intersect(currentIds?.invoke()?.toSet() ?: ids.toSet())
    val availableIds = validIds()
    val assignedByLibrary = remember(memberships, availableIds) {
        memberships.filter { it.mangaId in availableIds }.groupingBy { it.categoryId }.eachCount()
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Libraries · ${availableIds.size} ${if (availableIds.size == 1) "title" else "titles"}") }, text = {
        Column {
            if (categories.isEmpty()) Text("Create a library to organize your titles.")
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(categories, key = { it.id }) { category ->
                    val count = assignedByLibrary[category.id] ?: 0
                    val checked = changes[category.id]
                    val state = if (checked == true || checked == null && availableIds.isNotEmpty() && count == availableIds.size) ToggleableState.On
                        else if (checked == false || count == 0) ToggleableState.Off else ToggleableState.Indeterminate
                    ListItem(headlineContent = { Text(category.name) }, leadingContent = {
                        TriStateCheckbox(state, onClick = null)
                    }, modifier = Modifier.triStateToggleable(
                        state = state,
                        role = Role.Checkbox,
                        enabled = availableIds.isNotEmpty(),
                        onClick = { changes[category.id] = state != ToggleableState.On },
                    ))
                }
            }
            TextButton(onClick = { manage = true }) { Text("Manage libraries") }
        }
    }, confirmButton = {
        TextButton(enabled = availableIds.isNotEmpty(), onClick = {
            val valid = validIds()
            if (valid.isNotEmpty()) vm.changeCategories(valid.toList(), changes.toMap(), titles.filter { it.id in valid })
            dismiss()
        }) { Text("Apply") }
    },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
    if (manage) CategoryManagerDialog(vm) { manage = false }
}

@Composable
internal fun LibraryFilterDialog(
    vm: ReaderViewModel,
    filters: LibraryFilters,
    apply: (LibraryFilters) -> Unit,
    dismiss: () -> Unit,
) {
    val titles by vm.library.collectAsStateWithLifecycle()
    var filtersChoice by remember(filters) { mutableStateOf(filters) }
    val availableSources = remember(titles) { librarySourceKeys(titles) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Filter Library") }, text = {
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            item { Text("Download status", style = MaterialTheme.typography.titleSmall) }
            items(
                listOf(
                    LibraryDownloadFilter.ALL to "All download states",
                    LibraryDownloadFilter.DOWNLOADED to "Downloaded",
                    LibraryDownloadFilter.NOT_DOWNLOADED to "Not downloaded",
                )
            ) { (key, label) ->
                LibraryRadioRow(label, filtersChoice.download == key) { filtersChoice = filtersChoice.copy(download = key) }
            }
            item { Text("Read status", style = MaterialTheme.typography.titleSmall) }
            items(
                listOf(
                    LibraryReadFilter.ALL to "All",
                    LibraryReadFilter.UNREAD to "Unread titles",
                    LibraryReadFilter.READ to "Read titles",
                )
            ) { (key, label) ->
                LibraryRadioRow(label, filtersChoice.read == key) { filtersChoice = filtersChoice.copy(read = key) }
            }
            item { ToolSwitch("Only favorites (Liked)", filtersChoice.favoritesOnly) { filtersChoice = filtersChoice.copy(favoritesOnly = it) } }
            item { Text("Reading status", style = MaterialTheme.typography.titleSmall) }
            item {
                LibraryCheckRow("All statuses", filtersChoice.statuses.isEmpty()) {
                    filtersChoice = filtersChoice.copy(statuses = emptySet())
                }
            }
            items(listOf("Plan to read", "Reading", "On hold", "Completed", "Dropped")) { status ->
                val selected = status in filtersChoice.statuses
                LibraryCheckRow(status, selected) { checked ->
                    filtersChoice = filtersChoice.copy(
                        statuses = if (checked) filtersChoice.statuses + status else filtersChoice.statuses - status,
                    )
                }
            }
            if (availableSources.isNotEmpty()) {
                item { Text("Sources", style = MaterialTheme.typography.titleSmall) }
                item {
                    LibraryCheckRow("All sources", filtersChoice.sources.isEmpty()) {
                        filtersChoice = filtersChoice.copy(sources = emptySet())
                    }
                }
                items(availableSources) { key ->
                    val selected = key in filtersChoice.sources
                    LibraryCheckRow(librarySourceLabel(key), selected) { checked ->
                        filtersChoice = filtersChoice.copy(
                            sources = if (checked) filtersChoice.sources + key else filtersChoice.sources - key,
                        )
                    }
                }
            }
        }
    }, confirmButton = {
        TextButton(onClick = { apply(filtersChoice); dismiss() }) { Text("Apply") }
    }, dismissButton = {
        Row {
            TextButton(onClick = {
                apply(LibraryFilters(category = filters.category))
                dismiss()
            }) { Text("Reset") }
            TextButton(onClick = dismiss) { Text("Cancel") }
        }
    })
}

@Composable
internal fun LibraryRadioRow(label: String, selected: Boolean, select: () -> Unit) {
    LibraryChoiceRow(label, Modifier.selectable(selected, role = Role.RadioButton, onClick = select)) {
        RadioButton(selected, onClick = null)
    }
}

@Composable
internal fun LibraryCheckRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    LibraryChoiceRow(label, Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = change)) {
        Checkbox(checked, onCheckedChange = null)
    }
}

@Composable
private fun LibraryChoiceRow(label: String, action: Modifier, indicator: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ShelfSpacing.Target).then(action).padding(horizontal = ShelfSpacing.Medium),
        horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        indicator()
        Text(label, Modifier.weight(1f).padding(vertical = ShelfSpacing.Tight))
    }
}
