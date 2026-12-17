@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.komori.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.BuildConfig
import app.komori.data.*

@Composable
internal fun Toggle(title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = change)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked, null)
    }
}

@Composable
internal fun SettingsToggle(title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    ShelfCard {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = ShelfSpacing.Target)
                .toggleable(value = checked, role = Role.Switch, onValueChange = change)
                .padding(horizontal = ShelfSpacing.Medium, vertical = ShelfSpacing.Small),
            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked, onCheckedChange = null)
        }
    }
}

@Composable
internal fun SettingsNavigation(choose: (String) -> Unit) {
    val entries = listOf(
        Triple("Reading", "Reader and Library", KomoriIcons.MenuBook),
        Triple("Sources", "Catalogs and order", KomoriIcons.Explore),
        Triple("App", "Theme, storage and backups", KomoriIcons.Tune),
        Triple("Support", "Help and project info", KomoriIcons.PersonOutline),
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = ShelfSpacing.Medium)) {
        val columns = if (maxWidth >= 272.dp) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium)) {
            entries.chunked(columns).forEach { entriesInRow ->
                Row(
                    Modifier.height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
                ) {
                    entriesInRow.forEach { (title, detail, icon) ->
                        SettingsDestination(title, detail, icon, Modifier.weight(1f).fillMaxHeight()) { choose(title) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsDestination(title: String, detail: String, icon: ImageVector, modifier: Modifier, open: () -> Unit) {
    ShelfCard(modifier) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 116.dp)
                .clickable(role = Role.Button, onClick = open)
                .semantics { contentDescription = "Open $title settings" }
                .padding(ShelfSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).clip(MaterialTheme.shapes.extraSmall)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Icon(KomoriIcons.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SettingsHeading(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
internal fun SettingsScreen(vm: ReaderViewModel, settings: Settings) {
    var section by rememberSaveable { mutableStateOf("") }
    BackHandler(section.isNotEmpty()) { section = "" }
    val pendingAdultSource by vm.pendingAdultSource.collectAsStateWithLifecycle()
    if (pendingAdultSource != null) AlertDialog(
        onDismissRequest = vm::dismissAdultSource,
        title = { Text("Adults only · 18+") },
        text = {
            Text(
                "Adult sources contain sexually explicit material intended only for people aged 18 or older. Are you 18 or older? Your confirmation applies to all adult sources.",
                Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { TextButton(onClick = { vm.confirmAdultSource() }) { Text("I am 18 or older") } },
        dismissButton = { TextButton(onClick = vm::dismissAdultSource) { Text("No, keep disabled") } },
    )
    Column(Modifier.fillMaxSize()) {
        if (section.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(horizontal = ShelfSpacing.Gutter).roundedScrollViewport().verticalScroll(rememberScrollState())) {
                SettingsNavigation { section = it }
            }
            return@Column
        }
        TextButton(
            onClick = { section = "" },
            modifier = Modifier.padding(horizontal = ShelfSpacing.Small).heightIn(min = ShelfSpacing.Target),
        ) {
            Icon(KomoriIcons.ArrowBack, null, Modifier.size(16.dp))
            Spacer(Modifier.width(ShelfSpacing.Tight))
            Text("All settings")
        }
        key(section) {
            if (section == "Support") SupportPage()
            else LazyColumn(
                modifier = Modifier.weight(1f).padding(horizontal = ShelfSpacing.Gutter).roundedScrollViewport(),
                contentPadding = PaddingValues(
                    top = ShelfSpacing.Medium,
                    bottom = ShelfSpacing.Section,
                ),
                verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
            ) {
                if (section == "Sources") {
                    val enabled = settings.enabledSources.split(',')
                    val default = enabledSourceOrder(settings).firstOrNull()
                    item { SourceDnsSettings(settings.sourceDnsProvider, vm::chooseSourceDns) }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                            SettingsHeading("Sources")
                            Text(
                                "Hold a handle and drag to reorder. The first enabled source opens in Discover.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(ShelfSpacing.Small))
                        }
                        // Keep all source handles composed together for continuous drag and accessibility scrolling.
                        sourceOrder(settings.sources).forEachIndexed { index, key ->
                            key(key) {
                                val name = sourceNames.getValue(key)
                                val isEnabled = key in enabled
                                var rowHeight by remember { mutableIntStateOf(64) }
                                Column(Modifier.fillMaxWidth().onSizeChanged { rowHeight = it.height }) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = ShelfSpacing.Target)
                                            .padding(vertical = ShelfSpacing.Small),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        SourceIcon(key)
                                        Column(
                                            Modifier.weight(1f).padding(horizontal = ShelfSpacing.Small),
                                            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
                                        ) {
                                            Text(
                                                "${index + 1}. $name${if (key == default) " · Default" else ""}",
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                if (isEnabled) "Enabled" else "Disabled",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (isEnabled) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Switch(
                                            isEnabled, { vm.enableSource(key, it) },
                                            Modifier.heightIn(min = ShelfSpacing.Target)
                                                .semantics { contentDescription = "Enable $name" },
                                        )
                                        ReorderHandle(name, rowHeight, index > 0, index < sourceNames.size - 1) {
                                            vm.moveSource(key, it)
                                        }
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                    item {
                        Column(
                            Modifier.padding(top = ShelfSpacing.Medium),
                            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
                        ) { SourceDiagnostics(vm) }
                    }
                    item {
                        TextButton(onClick = { vm.resetSourceOrder() }) {
                            Text("Reset source order")
                        }
                    }
                }
                if (section == "Reading") {
                    item { SettingsHeading("Reading") }
                    item {
                        SettingsToggle(
                            "Continue reading banner",
                            "Show the most recently read title in Library",
                            settings.showContinue,
                        ) {
                            vm.setting("showContinue", it)
                        }
                    }

                    item {
                        Column(
                            Modifier.padding(top = ShelfSpacing.Small),
                            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
                        ) {
                            ReaderCacheSettings(vm, settings)
                            HorizontalDivider()
                        }
                    }
                    item {
                        SettingsToggle(
                            "Continuous chapters",
                            "Scroll into the next webtoon chapter automatically",
                            settings.continuousChapters,
                        ) {
                            vm.setting("continuousChapters", it)
                        }
                    }
                    item {
                        Column(Modifier.padding(top = ShelfSpacing.Medium),
                            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight)) {
                            Text("Retry failed reader images", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Retry the failed image up to three times while it is visible.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small)) {
                                listOf(0, 3, 5, 10, 30).forEach { seconds ->
                                    FilterChip(
                                        settings.retrySeconds == seconds,
                                        { vm.retryInterval(seconds) },
                                        label = { Text(if (seconds == 0) "Off" else "${seconds}s") },
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    item {
                        SettingsToggle(
                            "Default to webtoon scrolling",
                            "Titles without a reader override use continuous scrolling",
                            settings.webtoon,
                        ) {
                            vm.setting("webtoon", it)
                        }
                    }
                    item {
                        SettingsToggle(
                            "Default to right-to-left paging",
                            "Used when webtoon is off and a title has no override",
                            settings.rtl,
                        ) {
                            vm.setting("rtl", it)
                        }
                    }
                    item {
                        SettingsToggle(
                            "Keep screen awake while reading",
                            "Only active inside the reader",
                            settings.keepScreenOn,
                        ) {
                            vm.setting("keepScreenOn", it)
                        }
                    }
                    item {
                        SettingsToggle(
                            "Resume your page",
                            "Off starts the current chapter from page one",
                            settings.resume,
                        ) {
                            vm.setting("resume", it)
                        }
                    }
                    item {
                        SettingsToggle(
                            "Open library titles in reader",
                            "Tap a cover to read immediately",
                            settings.direct,
                        ) {
                            vm.setting("direct", it)
                        }
                    }
                    item {
                        SettingsToggle(
                            "Smart Chapters",
                            "Collapse matching numbered releases",
                            settings.smart,
                        ) {
                            vm.setting("smart", it)
                        }
                    }
                    item {
                        Text("Default MangaDex chapter language", Modifier.padding(top = ShelfSpacing.Medium),
                            style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Title-specific choices can override this default. Other sources use their own available languages.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        var languageDialog by remember { mutableStateOf(false) }
                        TextButton(onClick = { languageDialog = true }) {
                            Text(languageName(settings.language))
                        }
                        if (languageDialog)
                            LanguagePicker(
                                settings.language,
                                emptyList(),
                                { languageDialog = false },
                            ) {
                                vm.language(it)
                                languageDialog = false
                            }
                        HorizontalDivider()
                    }
                    item {
                        SettingsToggle(
                            "Alphabetical library",
                            "Off keeps activity order in Saved, Liked and History, and the default title order elsewhere",
                            settings.libraryAlphabetical,
                        ) {
                            vm.setting("libraryAlphabetical", it)
                        }
                    }
                }
                if (section == "App") {
                    item { BackupSettings() }
                    item {
                        Column(Modifier.padding(top = ShelfSpacing.Section),
                            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium)) {
                            HorizontalDivider()
                            SettingsHeading("Downloads & appearance")
                        }
                    }
                    item {
                        SettingsToggle(
                            "Data-saving images",
                            "Use smaller images for new reads and downloads",
                            settings.saver,
                        ) {
                            vm.setting("saver", it)
                        }
                    }
                    item {
                        Column(Modifier.padding(vertical = ShelfSpacing.Medium)) {
                            BackgroundDownloadSettings()
                            HorizontalDivider()
                        }
                    }
                    item {
                        SettingsToggle(
                            "Wi-Fi-only downloads",
                            "Applies to newly queued or resumed downloads",
                            settings.wifi,
                        ) {
                            vm.setting("wifi", it)
                        }
                    }
                    item {
                        SettingsToggle(
                            "Compact layout",
                            "Smaller covers fit more titles on screen",
                            settings.compact,
                        ) { vm.setting("compact", it) }
                    }
                    item {
                        Text("Appearance", Modifier.padding(top = ShelfSpacing.Medium),
                            style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small)) {
                            listOf("system", "dark", "light").forEach { choice ->
                                FilterChip((if (settings.theme == "legacy") if (settings.dark) "dark" else "light" else settings.theme) == choice,
                                    { vm.choiceSetting("theme", choice) }, { Text(choice.replaceFirstChar { it.uppercase() }) })
                            }
                        }
                    }
                    item {
                        SettingsGroup { LocalFilesSettings(vm, settings) }
                    }
                    item {
                        SettingsGroup { LibraryCheckSettings(vm, settings) }
                    }
                    item {
                        SettingsGroup {
                            UpdateSettings()
                        }
                        SettingsToggle(
                            "Download updates on Wi-Fi",
                            "Automatically download verified updates on unmetered connections. Android confirms installation.",
                            settings.autoUpdateDownload,
                        ) {
                            vm.setting("autoUpdateDownload", it)
                        }
                    }
                    item {
                        Column(
                            Modifier.padding(top = ShelfSpacing.Section),
                            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
                        ) {
                            SettingsHeading("Komori ${BuildConfig.VERSION_NAME}")
                            Text(
                                "An independent, ad-free reader. Manga and chapter metadata are provided by the selected source. Translations belong to their credited scanlation groups. Library, likes, creator follows and reading progress are stored on this device.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = ShelfSpacing.Medium),
        verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
    ) {
        HorizontalDivider()
        content()
    }
}
