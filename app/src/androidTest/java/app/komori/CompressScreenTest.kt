package app.komori

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.komori.data.CompressionTitle
import app.komori.data.CompressionUiState
import app.komori.data.NavigationState
import app.komori.ui.CompressScreen
import app.komori.ui.ShelfNavigation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CompressScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val ready = CompressionUiState(titles = listOf(
        CompressionTitle("mixed", "Mixed downloads", originalChapters = 3, compressedChapters = 2),
        CompressionTitle("original", "Original downloads", originalChapters = 4, compressedChapters = 0),
    ))

    @Test fun settingsAppearsLastAndBothTabsKeepTheirStoredIds() {
        val selected = mutableStateOf(NavigationState.decode("""{"tab":4}""")!!.tab)
        show { ShelfNavigation(selected.value) { selected.value = it } }

        val settings = compose.onNodeWithContentDescription("Settings")
        val compress = compose.onNodeWithContentDescription("Compress")
        val downloads = compose.onNodeWithContentDescription("Downloads")
        settings.assertIsSelected()
        assertTrue(downloads.fetchSemanticsNode().boundsInRoot.right <= compress.fetchSemanticsNode().boundsInRoot.left)
        assertTrue(compress.fetchSemanticsNode().boundsInRoot.right <= settings.fetchSemanticsNode().boundsInRoot.left)
        compress.performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(5, selected.value) }
        settings.performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(4, selected.value) }
    }

    @Test fun restoredSettingsScrollsIntoViewAtTheEndOfTheNarrowDock() {
        val selected = mutableStateOf(0)
        show {
            Box(Modifier.width(96.dp).testTag("Narrow dock viewport")) {
                ShelfNavigation(selected.value) { selected.value = it }
            }
        }
        val settings = compose.onNodeWithContentDescription("Settings")
        compose.runOnUiThread { selected.value = 4 }
        settings.assertIsSelected().assertIsDisplayed().assertWidthIsAtLeast(48.dp)
        val viewport = compose.onNodeWithTag("Narrow dock viewport").getUnclippedBoundsInRoot()
        assertTrue("Settings must scroll fully into view, not just partly",
            settings.getUnclippedBoundsInRoot().right <= viewport.right + 1.dp)
        compose.onNodeWithContentDescription("Compress").assertIsDisplayed().assertWidthIsAtLeast(48.dp)
    }

    @Test fun selectingCompressCountsMixedTitleOnceInEachGroup() {
        show {
            var selected by remember { mutableStateOf(0) }
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    if (selected == NavigationState.COMPRESS_TAB) {
                        CompressScreen(ready, onStart = {}, onStop = {})
                    }
                }
                ShelfNavigation(selected) { selected = it }
            }
        }

        val compress = compose.onNodeWithContentDescription("Compress")
        compose.onNodeWithContentDescription("Library").assertIsSelected()
        compose.onNodeWithText("Downloaded manga").assertDoesNotExist()
        compress.assertIsNotSelected()
        if (!compress.isDisplayed()) compress.performScrollTo()
        compress.performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Library").assertIsNotSelected()

        assertDownloadText("Manga with original chapters: 2")
        assertDownloadText("Manga with compressed chapters: 1")
        assertDownloadText("Mixed downloads")
        assertDownloadText("Original chapters: 3 · Compressed chapters: 2")
    }

    @Test fun startRequiresConfirmationAndRunningCompressionCanBeStopped() {
        var starts = 0
        var stops = 0
        show {
            var state by remember { mutableStateOf(ready) }
            CompressScreen(
                state,
                onStart = {
                    starts++
                    state = ready.copy(running = true, completed = 1, total = 7)
                },
                onStop = {
                    stops++
                    state = ready
                },
            )
        }

        val start = compose.onNodeWithText("Compress all")
        val dialogTitle = compose.onNodeWithText("Compress all downloads?")
        val stop = compose.onNodeWithText("Stop compression")
        stop.assertDoesNotExist()

        start.assertIsEnabled().performClick()
        dialogTitle.assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, starts) }
        compose.onNodeWithText("Cancel").performClick()
        dialogTitle.assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, starts) }

        start.performClick()
        dialogTitle.assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, starts) }
        compose.onNode(hasText("Compress all") and hasAnyAncestor(isDialog())).performClick()

        dialogTitle.assertDoesNotExist()
        start.assertDoesNotExist()
        compose.onNodeWithText("1 of 7 chapters processed").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, starts)
            assertEquals(0, stops)
        }
        stop.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, stops) }
        stop.assertDoesNotExist()
        start.assertIsEnabled()
    }

    private fun show(content: @Composable () -> Unit) {
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    Surface(Modifier.fillMaxSize().safeDrawingPadding()) { content() }
                }
            }
        }
    }

    private fun assertDownloadText(text: String) {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
            .performScrollToNode(hasText(text))
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
