package app.komori

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.LibraryDatabase
import app.komori.data.LibraryUpdate
import app.komori.data.Manga
import app.komori.data.Shelf
import app.komori.data.Sources
import app.komori.ui.LibraryUpdatesScreen
import app.komori.ui.ReaderViewModel
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class LibraryUpdateTitlesTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun authorUpdatesNameAndOpenUnsavedWorksWithoutAddingThemToLibrary() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val client = OkHttpClient.Builder().addInterceptor { throw IOException("Offline author update fixture") }.build()
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), database = db, online = { false })
        }
        val first = Manga("fixture-work-a", "Birds at Dawn", "", "")
        val second = Manga("fixture-work-b", "After the Rain", "", "")
        val saved = Manga("fixture-saved", "A Saved Title", "", "")
        try {
            val dao = db.dao()
            listOf(first, second, saved).forEach { dao.putManga(it) }
            dao.putShelf(Shelf(saved.id, saved = true))
            dao.putLibraryUpdates(listOf(
                LibraryUpdate(first.id, "same-creator", "New work from Fixture Author", 40, "author"),
                LibraryUpdate(second.id, "same-creator", "New work from Fixture Author", 30, "author", seen = true),
                LibraryUpdate(saved.id, "chapter", "Chapter 1", 20),
                LibraryUpdate("fixture-orphan", "missing", "Missing work update", 10, "author"),
            ))
            assertEquals(listOf(saved.id), dao.observeManga().first().map { it.id })
            assertEquals(listOf(first.title, second.title, saved.title, null),
                dao.observeNamedLibraryUpdates().first().map { it.mangaTitle })
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    vm.updatesVisible.value = true
                    activity.setContent { MaterialTheme { LibraryUpdatesScreen(vm, vm::closeLibraryUpdates) } }
                }
                compose.waitUntil(5_000) { vm.libraryUpdates.value.size == 4 }
                compose.onNodeWithText(first.title).assertIsDisplayed()
                compose.onNodeWithText(second.title).assertIsDisplayed()
                compose.onNodeWithText("0 unseen · 1 updates").assertIsDisplayed()
                val list = compose.onNode(hasScrollAction())
                list.performScrollToNode(hasText(saved.title))
                compose.onNodeWithText(saved.title).assertIsDisplayed()
                list.performScrollToNode(hasText("Missing work update"))
                compose.onNodeWithText("Unavailable title").assertIsDisplayed()
                compose.onNodeWithText("Missing work update").assertHasNoClickAction()
                list.performScrollToNode(hasText(first.title))
                compose.onAllNodes(hasText("New work from Fixture Author"))[0].performClick()
                compose.waitUntil(5_000) { vm.selected.value?.id == first.id }
                assertNull(vm.reader.value)
                withTimeout(5_000) { dao.observeLibraryUpdates().first { rows -> rows.any { it.mangaId == first.id && it.seen } } }
            }
            assertEquals(listOf(saved.id), dao.observeManga().first().map { it.id })
            assertNull(dao.shelf(first.id))
            assertNull(dao.shelf(second.id))
            assertEquals(setOf(first.id, second.id), dao.observeLibraryUpdates().first().filter { it.seen }.map { it.mangaId }.toSet())
        } finally {
            withContext(Dispatchers.Main) { vm.closeReader() }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            client.dispatcher.executorService.shutdown()
        }
    }
}
