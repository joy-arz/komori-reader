package app.komori

import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import app.komori.data.*
import app.komori.ui.*
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalTestApi::class)
class LibraryAuditUxTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun rememberedDownloadedCollectionShowsSavedAndUnsavedDownloads() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val previous = app.settings.flow.first()
        val token = UUID.randomUUID().toString()
        val saved = Manga("local:saved-$token", "Saved offline $token", "", "")
        val unsaved = Manga("local:unsaved-$token", "Unsaved offline $token", "", "")
        val pending = Manga("local:pending-$token", "Pending offline $token", "", "")
        val books = listOf(saved, unsaved, pending)
        books.forEachIndexed { index, book ->
            app.dao.putManga(book)
            app.dao.putDownload(Download("audit-$index-$token", book.id, "Ch. 1", 1, if (book == pending) 0 else 1, "Paused"))
        }
        app.dao.putShelf(Shelf(saved.id, saved = true))
        app.settings.libraryView("last", true)
        app.settings.libraryView("collection:Downloaded")
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app)
            compose.activity.setContent { MaterialTheme { Library(vm) {} } }
        }
        try {
            compose.waitUntil(5000) { compose.onAllNodes(hasText("Downloaded") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(5000) { compose.onAllNodesWithText(unsaved.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(saved.title).assertExists()
            compose.onNodeWithText(pending.title).assertDoesNotExist()
            assertNull(app.dao.shelf(unsaved.id))
        } finally {
            compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} }
            books.forEachIndexed { index, book ->
                app.dao.removeDownload("audit-$index-$token")
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(book.id))
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
            }
            app.settings.libraryView(previous.libraryStart, true)
            app.settings.libraryView(previous.lastLibraryView)
        }
    }

    @Test fun dismissHidesOnlyTheCurrentContinueSuggestion() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val previous = app.settings.flow.first()
        val token = UUID.randomUUID().toString()
        val a = Manga("local:a-$token", "First suggestion $token", "", "")
        val b = Manga("local:b-$token", "Second suggestion $token", "", "")
        app.dao.putManga(a)
        app.dao.putManga(b)
        val touched = System.currentTimeMillis()
        app.dao.putShelf(Shelf(a.id, saved = true, lastRelease = "chapter-a", touched = touched))
        app.settings.set("showContinue", true)
        app.settings.libraryView("collection:Saved", true)
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app)
            compose.activity.setContent { MaterialTheme { Library(vm) {} } }
        }
        try {
            val dismiss = compose.onNodeWithContentDescription("Dismiss this suggestion")
            compose.waitUntil(5000) { compose.onAllNodesWithText("Continue reading").fetchSemanticsNodes().isNotEmpty() }
            dismiss.performTouchInput { click() }
            dismiss.assertDoesNotExist()
            assertTrue(app.settings.flow.first().showContinue)
            assertEquals("chapter-a", app.dao.shelf(a.id)?.lastRelease)
            app.dao.putShelf(Shelf(b.id, saved = true, lastRelease = "chapter-b", touched = touched + 1))
            compose.waitUntil(5000) { compose.onAllNodesWithText("Continue reading").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(app.settings.flow.first().showContinue)
        } finally {
            compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} }
            listOf(a, b).forEach {
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(it.id))
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(it.id))
            }
            app.settings.set("showContinue", previous.showContinue)
            app.settings.libraryView(previous.libraryStart, true)
            app.settings.libraryView(previous.lastLibraryView)
        }
    }

    @Test fun restoredSelectionWaitsForDataAndConfirmationRevalidatesBeforeApplying() {
        compose.runOnUiThread {
            compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content).removeAllViews()
        }
        val restore = StateRestorationTester(compose)
        var available by mutableStateOf<List<String>?>(listOf("same", "removed"))
        var scope by mutableStateOf("first")
        var applied = emptyList<String>()
        lateinit var selection: MultiSelection
        restore.setContent {
            MaterialTheme {
                selection = rememberMultiSelection(available, scope)
                SelectionBar(selection, available.orEmpty(), listOf(BatchAction("Delete selected", true) { applied = it }))
            }
        }
        compose.runOnIdle { selection.toggle("same"); selection.toggle("removed"); available = null }
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Actions").assertIsNotEnabled()
        compose.runOnIdle { available = listOf("same", "removed") }
        compose.onNodeWithText("2 selected").assertIsDisplayed()
        compose.onNodeWithText("Actions").performClick()
        compose.onNodeWithText("Delete selected").performClick()
        compose.runOnIdle { available = listOf("same") }
        compose.onNodeWithText("Confirm").performClick()
        assertEquals(listOf("same"), applied)

        compose.runOnIdle { selection.toggle("same"); scope = "second" }
        compose.onNodeWithContentDescription("End selection").assertDoesNotExist()
        compose.runOnIdle { selection.toggle("same"); available = null }
        compose.onNodeWithText("Actions").assertIsNotEnabled()
        compose.runOnIdle { available = listOf("same") }
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithContentDescription("End selection").assertDoesNotExist()
    }

    @Test fun manageOpensAnExcludedAuthorAndBackExitsSelectionBeforeManage() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val token = UUID.randomUUID().toString()
        val mangaDex = Creator("mangadex:author:$token", "00 MangaDex $token", "author")
        val excluded = Creator("asura:author:$token", "01 Excluded $token", "author")
        app.dao.putCreator(mangaDex)
        app.dao.putCreator(excluded)
        lateinit var vm: ReaderViewModel
        var rootBacks = 0
        compose.runOnUiThread {
            vm = ReaderViewModel(app) { creator, _, _ ->
                BrowsePage(listOf(Manga("${sourceKey(creator.id)}:work-$token", "Catalog ${creator.name}", "", "")), false)
            }
            compose.activity.setContent {
                MaterialTheme {
                    BackHandler { rootBacks++ }
                    Authors(vm)
                }
            }
        }
        fun back() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        try {
            compose.waitUntil(5000) { vm.authorFeed.value.context.containsAll(listOf(mangaDex.id, excluded.id)) }
            compose.onNodeWithContentDescription("Filter author works").performClick()
            compose.onNodeWithText("MangaDex").performClick()
            compose.onNodeWithText("Apply").performClick()
            compose.waitUntil(5000) { vm.authorFeed.value.filter.sources == setOf("mangadex") }
            compose.onNodeWithText("Manage").performClick()
            compose.onNodeWithContentDescription("Manage author ${excluded.name}").performTouchInput { longClick() }
            compose.onNodeWithText("1 selected").assertIsDisplayed()
            back()
            compose.onNodeWithText("Manage following").assertIsDisplayed()
            compose.onNodeWithContentDescription("End selection").assertDoesNotExist()
            back()
            compose.onNodeWithText("Following", substring = false).assertIsDisplayed()
            assertEquals(0, rootBacks)

            compose.onNodeWithText("Manage").performClick()
            compose.onNodeWithContentDescription("Manage author ${excluded.name}").performTouchInput { click() }
            compose.waitUntil(5000) { vm.authorFeed.value.context == listOf(excluded.id) && !vm.authorFeed.value.loading }
            compose.onNode(hasText(excluded.name) and isSelected()).assertExists()
            back()
            compose.waitUntil(5000) { vm.authorFeed.value.context.containsAll(listOf(mangaDex.id, excluded.id)) }
            assertEquals(0, rootBacks)
            back()
            assertEquals(1, rootBacks)
        } finally {
            compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} }
            app.dao.removeCreator(mangaDex.id)
            app.dao.removeCreator(excluded.id)
        }
    }

    @Test fun filterRowsAndWrappedUpdateChoicesHaveOneTouchOwnerInNarrowRtl() {
        var read by mutableStateOf(false)
        var liked by mutableStateOf(false)
        var hours by mutableIntStateOf(24)
        compose.runOnUiThread {
            compose.activity.setContent {
                CompositionLocalProvider(
                    LocalDensity provides Density(1f, 2f),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    MaterialTheme {
                        Column(Modifier.width(164.dp).testTag("controls")) {
                            LibraryRadioRow("Read titles", read) { read = true }
                            LibraryCheckRow("Only liked", liked) { liked = it }
                            LibraryCheckChoices(hours) { hours = it }
                        }
                    }
                }
            }
        }
        val radio = compose.onNodeWithText("Read titles").assertIsNotSelected()
        val bounds = radio.getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top >= 48.dp)
        radio.performTouchInput { click() }
        compose.onNodeWithText("Read titles").assertIsSelected()
        compose.onNodeWithText("Only liked").assertIsOff().performTouchInput { click() }
        compose.onNodeWithText("Only liked").assertIsOn()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(5)
        val off = compose.onNodeWithText("Off").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val every = compose.onNodeWithText("Every 12h").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val controls = compose.onNodeWithTag("controls").fetchSemanticsNode().boundsInRoot
        assertTrue(every.top > off.top && every.left >= controls.left && every.right <= controls.right)
        compose.onNodeWithText("Every 12h").performTouchInput { click() }.assertIsSelected()
    }
}
