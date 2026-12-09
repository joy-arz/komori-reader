package app.komori

import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import app.komori.data.*
import app.komori.domain.Release
import app.komori.ui.KomoriScreen
import app.komori.ui.Day
import app.komori.ui.Night
import app.komori.ui.ReaderViewModel
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in capture for a disposable emulator, using app layouts and deterministic offline data. */
class OverhaulScreensTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun themeTextAndControlContrast() {
        fun check(foreground: Color, background: Color, minimum: Float) {
            val luminances = listOf(foreground.luminance(), background.luminance()).sorted()
            val ratio = (luminances[1] + .05f) / (luminances[0] + .05f)
            assertTrue("$foreground on $background: $ratio < $minimum", ratio >= minimum)
        }
        for (colors in listOf(Day, Night)) {
            check(colors.onBackground, colors.background, 4.5f)
            check(colors.onSurface, colors.surface, 4.5f)
            check(colors.onSurfaceVariant, colors.surfaceContainer, 4.5f)
            check(colors.onPrimary, colors.primary, 4.5f)
            check(colors.onSecondaryContainer, colors.secondaryContainer, 4.5f)
            check(colors.onPrimaryContainer, colors.primaryContainer, 4.5f)
            check(colors.primary, colors.surfaceContainerHigh, 4.5f)
            check(colors.primary, colors.surfaceContainerLow, 4.5f)
            check(colors.onErrorContainer, colors.errorContainer, 4.5f)
            check(colors.outline, colors.background, 3f)
        }
        check(Night.onSurfaceVariant, Night.surfaceContainerHigh, 4.5f)
        check(Night.onSurfaceVariant, Night.surfaceContainer, 4.5f)
    }

    @Test fun capturesNativeScreens() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val stamp = InstrumentationRegistry.getArguments().getString("capture") ?: ""
        assumeTrue(stamp.matches(Regex("(360x640|411x891|800x1024)-(light|dark)(-large)?")))
        val app = compose.activity.application as KomoriApp
        val previous = app.settings.flow.first()
        val device = UiDevice.getInstance(instrumentation)
        val book = Manga(
            "e4d54171-f15b-42bf-a2a1-2717ea99ad87",
            "The City at the End of the Line and the Keeper of the Last Ticket",
            "A conductor keeps the last train running through a city about to go dark.",
            "",
            status = "ongoing",
        )
        val id = "e4d54171-f15b-42bf-a2a1-2717ea99ad88"
        val chapter = Release(id, book.id, "7", "2", "A chapter with a deliberately long name to check wrapping", "en",
            listOf("fixture-group"), "Independent Lettering Team", 2)
        val rows = listOf(
            book,
            Manga("e4d54171-f15b-42bf-a2a1-2717ea99ad89", "A Map of Ordinary Things", "", ""),
            Manga("e4d54171-f15b-42bf-a2a1-2717ea99ad90", "Birdsong on Platform Five", "", ""),
        )
        val image = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAMCAIAAADQ/GvKAAAAEklEQVR4nGOQi7LBihhGJdARAIU1Q4GWkBX+AAAAAElFTkSuQmCC"
        )
        for (title in rows) {
            app.dao.putManga(title)
            app.dao.putShelf(Shelf(title.id, saved = true, lastRelease = id.takeIf { title == book }))
        }
        app.dao.putChapters(listOf(Chapter(id, book.id, JSONObject()
            .put("id", id)
            .put("attributes", JSONObject().put("chapter", "7").put("volume", "2")
                .put("title", chapter.title).put("pages", 2).put("translatedLanguage", "en"))
            .put("relationships", org.json.JSONArray().put(JSONObject().put("type", "manga").put("id", book.id)))
            .toString())))
        app.dao.putProgress(Progress(id, book.id, chapter.key, 0))
        repeat(2) { index -> pageFile(app, id, index).apply { parentFile?.mkdirs(); writeBytes(image) } }
        OfflineTitleAssets.cover(app, book.id).apply { parentFile?.mkdirs(); writeBytes(image) }
        app.dao.putDownload(Download(id, book.id, chapter.label, 2, 2, "Complete"))
        app.dao.putCreator(Creator("e4d54171-f15b-42bf-a2a1-2717ea99ad91", "A very long creator name for testing wraps", "author"))
        app.settings.choice("theme", if ("dark" in stamp) "dark" else "light")
        app.settings.libraryView("collection:Saved", default = true)
        lateinit var vm: ReaderViewModel
        compose.runOnUiThread {
            vm = ReaderViewModel(app, Sources(OkHttpClient.Builder().addInterceptor {
                throw IOException("No network in the UI capture fixture")
            }.build()))
            compose.activity.setContent { KomoriScreen(vm) }
        }
        fun shot(screen: String) {
            compose.waitForIdle()
            device.executeShellCommand("screencap -p /data/local/tmp/komori-$stamp-$screen.png")
        }
        fun waitText(text: String) = compose.waitUntil(8_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        fun tab(label: String) {
            compose.onAllNodesWithContentDescription(label).filter(hasClickAction()).onFirst()
                .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        }
        try {
            waitText(book.title)
            shot("library")
            compose.onNodeWithText("Liked").performScrollTo().performClick()
            waitText("Your next story starts here")
            shot("library-empty")
            compose.onNodeWithText("Saved").performScrollTo().performClick()
            compose.runOnUiThread {
                vm.activeSource.value = "mangadex"
                // Keep the first screen full without auto-paginating into the offline stub.
                vm.results.value = rows + List(24) { index ->
                    Manga("capture-discover-$index", "Platform Journal · Volume ${index + 1}", "", "")
                }
            }
            tab("Discover")
            waitText("Discover")
            shot("discover")
            compose.runOnUiThread {
                vm.results.value = emptyList()
                vm.error.value = "MangaDex could not connect. Check your connection and try again."
            }
            waitText("Couldn’t load MangaDex")
            shot("discover-error")
            compose.runOnUiThread { vm.error.value = null }
            tab("Authors")
            compose.waitUntil(8_000) { vm.authorFeed.value.context.isNotEmpty() && !vm.authorFeed.value.loading }
            shot("authors")
            tab("Downloads")
            waitText(chapter.label)
            shot("downloads")
            tab("Settings")
            waitText("Settings")
            shot("settings")
            compose.runOnUiThread {
                vm.selected.value = book
                vm.chapters.value = listOf(chapter,
                    chapter.copy(id = "$id-alt", groupNames = "Alternate Lettering Team", groups = listOf("alternate")),
                    chapter.copy(id = "$id-future", number = "8", unavailable = true))
            }
            waitText(book.title)
            shot("title")
            compose.runOnUiThread { vm.read(chapter) }
            compose.waitUntil(8_000) { vm.readerReady.value && vm.readerFile.value != null }
            compose.onNodeWithContentDescription("Reading area").performTouchInput { click(center) }
            // Showing the chrome also reveals Android's system bars. Let the real
            // window-insets transition settle before checking the control bounds.
            val closeReader = compose.onNodeWithContentDescription("Close reader")
            compose.waitUntil(8_000) { closeReader.isDisplayed() }
            closeReader.assertTouchWidthIsEqualTo(48.dp)
            shot("reader")
            instrumentation.sendStatus(2, android.os.Bundle().apply {
                putLong("readerFixturePssKiB", android.os.Debug.getPss())
            })
        } finally {
            compose.runOnUiThread { vm.viewModelScope.cancel(); compose.activity.setContent {} }
            app.settings.choice("theme", previous.theme)
            app.settings.libraryView(previous.libraryStart, default = true)
            app.settings.libraryView(previous.lastLibraryView)
        }
    }
}
