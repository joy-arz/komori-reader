package app.komori.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@ShelfPreview
@Composable
private fun DownloadsOperationsPreview() = ShelfPreviewTheme {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(ShelfSpacing.Gutter),
        verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
    ) {
        DownloadHeading(active = 1, complete = 1) {
            IconButton(onClick = {}, modifier = Modifier.size(ShelfSpacing.Target)) {
                Icon(KomoriIcons.More, "Queue options", Modifier.size(ShelfSpacing.Icon))
            }
        }
        DownloadFilters("All", 3, 1, true, {}, {})
        HorizontalDivider()
        DownloadListRow(
            title = "Chapter 12 · The last tram home",
            state = "Downloading",
            statusLabel = "Downloading",
            detail = "Page 9 · 160 KB / 240 KB",
            progress = { LinearProgressIndicator(progress = { .45f }, modifier = Modifier.fillMaxWidth()) },
        ) {
            DownloadAction("Pause") {}
            DownloadAction("Read saved pages") {}
            DownloadAction("More") {}
        }
        DownloadListRow(
            title = "Chapter 11",
            state = "Needs repair",
            statusLabel = "Needs repair",
            detail = "5 / 22 pages",
            error = "Some saved pages are missing.",
        ) {
            DownloadAction("Repair") {}
            DownloadAction("More") {}
        }
        DownloadListRow(
            title = "Chapter 10",
            state = "Complete",
            statusLabel = "Complete",
            detail = "22 / 22 pages",
        ) {
            DownloadAction("Read offline") {}
            DownloadAction("More") {}
        }
    }
}

@ShelfPreview
@Composable
private fun SettingsOperationsPreview() = ShelfPreviewTheme {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = ShelfSpacing.Gutter),
        verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        SettingsNavigation("Reading") {}
        Text("Reading", style = MaterialTheme.typography.titleLarge)
        SettingsToggle("Continue reading banner", "Show the most recently read title in Library", true) {}
        SettingsToggle("Continuous chapters", "Scroll into the next webtoon chapter automatically", false) {}
        SettingsToggle("Default to right-to-left paging", "Used when webtoon is off and a title has no override", false) {}
    }
}
