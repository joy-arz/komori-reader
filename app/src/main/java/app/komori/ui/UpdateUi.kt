package app.komori.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.komori.BuildConfig
import app.komori.data.AppUpdate
import app.komori.data.sameArtifact
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun UpdateDialog(vm: UpdateViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installing by remember { mutableStateOf(false) }
    var permissionArtifact by remember { mutableStateOf<Pair<File, AppUpdate>?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshCache() }
    fun install(expected: Pair<File, AppUpdate>) {
        if (installing) return
        val (file, update) = vm.readyArtifact() ?: return
        if (expected.first != file || !update.sameArtifact(expected.second)) return
        installing = true
        scope.launch {
            try {
                val intent = try { vm.updater.installIntent(file, update) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { vm.rejectCachedArtifact(file, update); return@launch }
                val ready = vm.readyArtifact() ?: return@launch
                if (ready.first == file && update.sameArtifact(ready.second)) {
                    try { context.startActivity(intent) }
                    catch (_: Exception) {
                        vm.refreshCache()
                        if (vm.state.value.file == file) vm.message(
                            "Android could not open the installer. Retry or install the APK from GitHub.")
                    }
                }
            } finally { installing = false }
        }
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val expected = permissionArtifact
            permissionArtifact = null
            if (context.packageManager.canRequestPackageInstalls()) expected?.let { install(it) }
            else vm.message("Allow Komori to install updates, then tap Install update again.")
        }
    if (state.show && state.update != null)
        AlertDialog(
            onDismissRequest = vm::snooze,
            title = { Text("Komori ${state.update!!.version}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(state.message)
                    if (state.update!!.releaseNotes.isNotBlank()) {
                        Text("Release notes", style = MaterialTheme.typography.titleSmall)
                        Text(state.update!!.releaseNotes, Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
                    }
                    if (state.downloading) {
                        LinearProgressIndicator(
                            progress = { state.percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("${state.percent}%", style = MaterialTheme.typography.labelMedium)
                    }
                    if (state.file == null && !state.downloading && !BuildConfig.DEBUG)
                        Text(
                            "Download size: ${"%.1f".format(state.update!!.size / 1_000_000.0)} MB. Your library and downloads stay on this device.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                }
            },
            confirmButton = {
                if (!state.downloading)
                    TextButton(
                        onClick = {
                            if (state.file == null) vm.download()
                            else vm.readyArtifact()?.let { ready ->
                                if (context.packageManager.canRequestPackageInstalls()) install(ready)
                                else {
                                    try {
                                        permissionArtifact = ready
                                        permission.launch(vm.updater.permissionIntent())
                                    } catch (_: Exception) {
                                        permissionArtifact = null
                                        vm.message("Open Android Settings and allow Komori to install unknown apps.")
                                    }
                                }
                            }
                        },
                        enabled = !state.busy && !installing && vm.updater.canDownload,
                    ) {
                        Text(if (state.file == null) "Download update" else "Install update")
                    }
            },
            dismissButton = { TextButton(onClick = vm::snooze) { Text("Snooze 24h") } },
        )
}

@Composable
fun UpdateSettings(vm: UpdateViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    Text("App updates", style = MaterialTheme.typography.titleLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("stable" to "Stable", "preview" to "Preview").forEach { (key, label) ->
            FilterChip(state.channel == key, { vm.channel(key) }, { Text(label) }, enabled = !state.downloading)
        }
    }
    Text("Preview includes prereleases. Automatic checks use HTTP cache validators and a six-hour cooldown.", style = MaterialTheme.typography.bodySmall)
    Text(state.message, style = MaterialTheme.typography.bodyMedium)
    Row {
        TextButton(onClick = { if (state.checking) vm.cancelCheck() else vm.check(true) }, enabled = !state.downloading) {
            Text(if (state.checking) "Cancel update check" else "Check for updates")
        }
        if (state.update != null)
            TextButton(onClick = vm::show) {
                Text(if (state.file != null) "Install update" else "View update")
            }
    }
}

@Composable
fun UpdateBanner(vm: UpdateViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    if (state.update != null && !state.show && state.snoozedUntil <= System.currentTimeMillis()) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    if (state.downloading) "Updating · ${state.percent}%"
                    else "Komori ${state.update!!.version} available",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                )
                TextButton(onClick = vm::show) {
                    Text(if (state.file != null) "Install" else "Review")
                }
            }
        }
    }
}
