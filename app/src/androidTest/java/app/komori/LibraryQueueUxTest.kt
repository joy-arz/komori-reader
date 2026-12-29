package app.komori

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.data.*
import app.komori.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class LibraryQueueUxTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun renameKeepsOrderButStaleEditorCannotRecreateADeletedLibrary() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app) }
        val category = LibraryCategory(UUID.randomUUID().toString(), "Rename fixture", 123)
        try {
            app.dao.putCategory(category)
            vm.toggleLibraryShuffle(category.id, listOf("one", "two"))
            val newName = "Renamed ${category.id}"
            withContext(Dispatchers.Main) { vm.saveCategory(newName, category.id) }.join()
            assertEquals(category.copy(name = newName), app.dao.backupCategories().single { it.id == category.id })
            assertTrue(category.id in vm.libraryShuffle.value)
            withContext(Dispatchers.Main) { vm.deleteCategory(category.id) }.join()
            withContext(Dispatchers.Main) { vm.saveCategory(newName, category.id) }.join()
            assertFalse(app.dao.backupCategories().any { it.id == category.id })
            assertFalse(category.id in vm.libraryShuffle.value)
        } finally {
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            app.dao.deleteCategory(category.id)
        }
    }

    @Test fun customLibraryShuffleIsScopedAndResetsOnFreshLaunch() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val previous = app.settings.flow.first()
        val token = UUID.randomUUID().toString().take(8)
        val category = LibraryCategory("shuffle-$token", "Shuffle $token")
        val books = listOf(Manga("shuffle-a-$token", "A $token", "", ""), Manga("shuffle-b-$token", "B $token", "", ""))
        var vm: ReaderViewModel? = null
        fun launchLibrary() = compose.runOnUiThread {
            vm?.viewModelScope?.cancel()
            val fresh = ReaderViewModel(app).also { vm = it }
            compose.activity.setContent {
                MaterialTheme { Surface(Modifier.fillMaxSize().systemBarsPadding()) { Library(fresh) {} } }
            }
        }
        fun assertOrder(first: Manga, second: Manga) {
            compose.waitUntil(5000) { books.all { compose.onAllNodesWithText(it.title).fetchSemanticsNodes().isNotEmpty() } }
            // Adaptive columns can differ by one pixel, so aspect-ratio covers
            // push their captions to slightly different heights within one row.
            // Compare the card tops, and also verify each label is under its cover.
            fun card(book: Manga): androidx.compose.ui.unit.DpRect {
                val cover = compose.onNodeWithContentDescription(book.title).getUnclippedBoundsInRoot()
                val label = compose.onNodeWithText(book.title).getUnclippedBoundsInRoot()
                assertEquals(cover.left, label.left)
                assertTrue(label.top >= cover.bottom)
                return cover
            }
            val left = card(first)
            val right = card(second)
            assertTrue("Expected ${first.title} $left before ${second.title} $right", left.top < right.top ||
                (left.top == right.top && left.left < right.left))
        }
        try {
            compose.runOnUiThread { compose.activity.setContent {} }
            compose.waitForIdle()
            app.dao.putCategory(category)
            books.forEachIndexed { index, book ->
                app.dao.putManga(book)
                app.dao.putShelf(Shelf(book.id, saved = true, touched = Long.MAX_VALUE - index))
                app.dao.putMembership(CategoryMembership(book.id, category.id))
            }
            app.settings.set("compact", true)
            app.settings.libraryView("library:${category.id}", true)
            launchLibrary()
            val shuffle = compose.onNodeWithContentDescription("Shuffle library")
            val restore = compose.onNodeWithContentDescription("Restore library order")
            assertOrder(books[0], books[1])
            shuffle.assertIsEnabled().performClick()
            assertOrder(books[1], books[0])
            restore.performClick()
            assertOrder(books[0], books[1])
            shuffle.performClick()

            compose.onNodeWithText("Collection").performClick()
            restore.assertDoesNotExist()
            assertOrder(books[0], books[1])
            compose.onNodeWithText("Libraries").performClick()
            assertOrder(books[1], books[0])

            // Compose recreation alone may preserve state; a fresh app ViewModel must not.
            compose.runOnUiThread { compose.activity.setContent {} }
            compose.waitForIdle()
            launchLibrary()
            assertOrder(books[0], books[1])
            shuffle.assertIsEnabled()
            restore.assertDoesNotExist()
            assertEquals(books.map { it.id }.toSet(),
                app.dao.backupMemberships().filter { it.categoryId == category.id }.map { it.mangaId }.toSet())
        } finally {
            compose.runOnUiThread { vm?.viewModelScope?.cancel(); compose.activity.setContent {} }
            app.settings.set("compact", previous.compact)
            app.settings.libraryView(previous.libraryStart, true)
            app.settings.libraryView(previous.lastLibraryView)
            app.dao.deleteCategory(category.id)
            val db = app.database.openHelper.writableDatabase
            books.forEach {
                db.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(it.id))
                db.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(it.id))
            }
        }
    }

    @Test fun libraryTabsPersistLastAndPinnedViewsWithoutLeakingIntoCollections() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val previous = app.settings.flow.first()
        val token = UUID.randomUUID().toString().take(8)
        val first = LibraryCategory("ux-a-$token", "First $token", 1000)
        val second = LibraryCategory("ux-b-$token", "Second $token", 1001)
        val book = Manga("ux-book-$token", "Book $token", "", "")
        app.dao.putCategory(first); app.dao.putCategory(second)
        app.dao.putManga(book); app.dao.putShelf(Shelf(book.id, saved = false))
        app.dao.putMembership(CategoryMembership(book.id, second.id))
        // Drain the activity's original Library composition before seeding a start route.
        compose.runOnUiThread { compose.activity.setContent {} }
        compose.waitForIdle()
        app.settings.libraryView("last", true); app.settings.libraryView("collection:Saved")
        lateinit var vm: ReaderViewModel
        fun mountLibrary() = compose.runOnUiThread {
            compose.activity.setContent { MaterialTheme(colorScheme = Night, typography = ReaderTypography) {
                Surface(Modifier.fillMaxSize().background(Night.background).systemBarsPadding()) { Library(vm) {} }
            } }
        }
        fun unmountLibrary() {
            compose.runOnUiThread { compose.activity.setContent {} }
            compose.waitForIdle()
        }
        compose.runOnUiThread { vm = ReaderViewModel(app) }
        mountLibrary()
        fun waitView(value: String) { compose.waitUntil(5000) { runBlocking { app.settings.flow.first().lastLibraryView == value } } }
        try {
            compose.waitUntil(5000) { compose.onAllNodes(hasText("Collection") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Collection").assertIsSelected()
            compose.waitForIdle()
            // Membership alone does not put a title in Saved.
            compose.onAllNodesWithText(book.title).assertCountEquals(0)

            compose.onNodeWithText("Libraries", useUnmergedTree = true).performClick()
            compose.onNodeWithText("All", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithContentDescription("Manage libraries").assertIsDisplayed().assertHasClickAction().assertTouchWidthIsEqualTo(48.dp)
            compose.onNodeWithText(first.name).performClick()
            compose.onAllNodesWithText(book.title).assertCountEquals(0)
            compose.onNodeWithText(second.name).performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }
            // Selecting another custom library replaces the first instead of adding to it.
            compose.onNode(hasText(first.name) and isSelected()).assertDoesNotExist()
            compose.onNode(hasText(second.name) and isSelected()).assertIsSelected()
            assertTrue(app.dao.backupMemberships().any { it.mangaId == book.id && it.categoryId == second.id })
            assertEquals(false, app.dao.shelf(book.id)?.saved)
            waitView("library:${second.id}")

            compose.onNodeWithText("Images").performClick()
            compose.onNode(hasText("Images") and isSelected()).assertIsSelected()
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.onNode(hasText(second.name) and isSelected()).assertIsSelected()
            waitView("library:${second.id}")

            compose.onNodeWithText("Collection").performClick()
            compose.waitForIdle()
            compose.onAllNodesWithText(book.title).assertCountEquals(0)
            waitView("collection:Saved")
            app.dao.putShelf(Shelf(book.id, saved = true))
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }

            compose.onNodeWithText("Libraries", useUnmergedTree = true).performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText(second.name) and isSelected()).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty()
            }
            // Removing a custom-library membership leaves an explicitly saved title alone.
            app.dao.removeMembership(book.id, second.id)
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText("Collection").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }
            waitView("collection:Saved")

            app.dao.putMembership(CategoryMembership(book.id, second.id))
            compose.onNodeWithText("Libraries", useUnmergedTree = true).performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText(second.name) and isSelected()).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty()
            }
            // The read filter is based on unread chapter counts, not the Reading status.
            compose.onNodeWithContentDescription("Filter library").performClick()
            compose.onNodeWithText("Unread titles").performClick()
            compose.onNodeWithText("Apply").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithContentDescription("Filter library").performClick()
            compose.onNodeWithText("All").performClick()
            compose.onNodeWithText("Apply").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }
            waitView("library:${second.id}")
            unmountLibrary()
            val lastLaunch = app.settings.flow.first()
            assertEquals("last", lastLaunch.libraryStart)
            assertEquals("library:${second.id}", lastLaunch.lastLibraryView)
            mountLibrary()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText(second.name) and isSelected()).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasText(second.name) and isSelected()).assertIsDisplayed()
            compose.onNodeWithText("Collection").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }
            waitView("collection:Saved")

            unmountLibrary()
            app.settings.libraryView("library:${first.id}", true)
            mountLibrary()
            compose.waitUntil(5000) { compose.onAllNodes(hasText(first.name) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(first.name) and isSelected()).assertIsSelected()
            app.dao.deleteCategory(first.id)
            compose.waitUntil(5000) { runBlocking { app.settings.flow.first().lastLibraryView == "library:" } }
            compose.onAllNodesWithText(first.name).assertCountEquals(0)
            compose.onNode(hasText(second.name) and isSelected()).assertDoesNotExist()
            screenshot("komori-library-tabs")
        } catch (e: ComposeTimeoutException) {
            val diagnostic = runCatching {
                val stored = app.settings.flow.first()
                "Library launch settings: start=${stored.libraryStart}, last=${stored.lastLibraryView}\n" +
                    "Categories: ${app.dao.backupCategories().map { it.id }}\n" +
                    compose.onAllNodes(isRoot(), useUnmergedTree = true).printToString()
            }.getOrElse { "Could not capture Library timeout diagnostics: $it" }
            throw AssertionError(diagnostic, e)
        } finally {
            compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} }
            app.settings.libraryView(previous.libraryStart, true); app.settings.libraryView(previous.lastLibraryView)
            app.dao.deleteCategory(first.id); app.dao.deleteCategory(second.id)
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(book.id))
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
        }
    }

    @Test fun sourceHandleDragPersistsOrderAndAccessibleActionsMoveBack() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val previous = app.settings.flow.first()
        fun visibleOrder(sources: String) = sourceOrder(sources).filter { it in selectableSourceNames }
        val original = visibleOrder(previous.sources)
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app)
            compose.activity.setContent { MaterialTheme(colorScheme = Night, typography = ReaderTypography) {
                val settings by vm.settings.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize().background(Night.background).systemBarsPadding()) { SettingsScreen(vm, settings) }
            } }
        }
        try {
            compose.onNodeWithText("Sources").performClick()
            val first = sourceNames.getValue(original.first())
            val handle = compose.onNodeWithContentDescription("Reorder $first")
            val rowDistance = compose.onNodeWithContentDescription("Reorder ${sourceNames.getValue(original[1])}").fetchSemanticsNode().boundsInRoot.center.y - handle.fetchSemanticsNode().boundsInRoot.center.y
            handle.performTouchInput {
                down(center); advanceEventTime(650)
                moveBy(androidx.compose.ui.geometry.Offset(0f, rowDistance + 8f), 500)
                up()
            }
            compose.waitUntil(5000) { runBlocking { visibleOrder(app.settings.flow.first().sources).first() != original.first() } }
            assertEquals(previous.enabledSources, app.settings.flow.first().enabledSources)
            val earlier = compose.onNodeWithContentDescription("Reorder $first").fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Move earlier" }
            compose.runOnUiThread { assertTrue(earlier.action()) }
            compose.waitUntil(5000) { runBlocking { visibleOrder(app.settings.flow.first().sources) == original } }
            screenshot("komori-source-reorder")
        } finally {
            compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} }
            app.settings.sources(previous.sources)
        }
    }

    @Test fun queueScopesAndSelectionRemainExplicit() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val token = UUID.randomUUID().toString()
        val title = Manga("queue-$token", "Fixture series", "", "")
        val pending = Download("queue-ch-$token", title.id, "Chapter 2", 0, state = "Paused")
        val ready = Download("ready-ch-$token", title.id, "Chapter 1", 1, 1, "Complete")
        app.dao.putManga(title); app.dao.putDownload(pending); app.dao.putDownload(ready)
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread { vm = ReaderViewModel(app); compose.activity.setContent {
            MaterialTheme(colorScheme = Night, typography = ReaderTypography) { Surface(Modifier.fillMaxSize().background(Night.background).systemBarsPadding()) { Downloads(vm) } }
        } }
        try {
            val titleCard = compose.onNodeWithText(title.title)
            compose.waitUntil(5000) { compose.onAllNodesWithText(title.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Queue", useUnmergedTree = true).performClick()
            titleCard.assertTextContains("1 of 2 chapters downloaded")
            compose.onNodeWithText("Chapter 2").assertDoesNotExist()
            titleCard.performClick()
            compose.onNodeWithText("Chapter 2").assertExists()
            compose.onAllNodesWithText("Chapter 1").assertCountEquals(0)
            compose.onNodeWithText("Chapter 2").performTouchInput { longClick() }
            compose.onNodeWithContentDescription("Select download Chapter 2").assertIsOn()
            compose.onNodeWithContentDescription("End selection").performClick()
            compose.onNodeWithContentDescription("Back to download titles").performClick()
            compose.onNodeWithText("Offline", useUnmergedTree = true).performClick()
            titleCard.performClick()
            compose.onNodeWithText("Chapter 1").assertExists()
            compose.onAllNodesWithText("Chapter 2").assertCountEquals(0)
            screenshot("komori-queue-offline")
        } finally {
            compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} }
            app.dao.removeDownload(pending.releaseId); app.dao.removeDownload(ready.releaseId)
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(title.id))
        }
    }
    @Test fun selectionRemainsUsableAtLargeFontInNarrowRtlLayout() {
        val selection = MultiSelection(true, listOf("a"))
        var applied = emptyList<String>()
        compose.runOnUiThread { compose.activity.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.6f),
                androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl,
            ) {
                MaterialTheme(colorScheme = Night, typography = ReaderTypography) {
                    androidx.compose.foundation.layout.Box(Modifier.width(320.dp).testTag("selection-width")) {
                        SelectionBar(selection, listOf("a", "b"), listOf(BatchAction("Apply") { applied = it }))
                    }
                }
            }
        } }
        val limits = compose.onNodeWithTag("selection-width").fetchSemanticsNode().boundsInRoot
        for (node in listOf(compose.onNodeWithText("1 selected"), compose.onNodeWithText("Actions"), compose.onNodeWithContentDescription("End selection"))) {
            val bounds = node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.left >= limits.left && bounds.right <= limits.right)
        }
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.onNodeWithText("Select all").performClick()
        compose.onNodeWithText("2 selected").assertIsDisplayed()
        compose.onNodeWithText("Actions").performClick()
        compose.onNodeWithText("Apply").performClick()
        assertEquals(listOf("a", "b"), applied)
        compose.onAllNodesWithContentDescription("End selection").assertCountEquals(0)
    }

    private fun screenshot(name: String) {
        androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation())
            .executeShellCommand("screencap -p /data/local/tmp/$name.png")
    }
}
