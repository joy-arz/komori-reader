package app.komori

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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
import app.komori.ui.TitleBackdropTopScrim
import app.komori.ui.titleBackdropOpacity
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
            for (cover in listOf(Color.Black, Color.White)) {
                val canvas = colors.background
                val brightestOverlay = canvas.copy(alpha = TitleBackdropTopScrim)
                    .compositeOver(cover.copy(alpha = titleBackdropOpacity(canvas)).compositeOver(canvas))
                check(colors.onSurface, brightestOverlay, 4.5f)
                check(colors.onSurfaceVariant, brightestOverlay, 4.5f)
                check(colors.primary, brightestOverlay, 4.5f)
            }
            // The shared dock indicator can pass under either active or muted ink.
            val pillHighlight = Color.White.copy(alpha = .10f).compositeOver(colors.secondaryContainer)
            for (stop in listOf(colors.surfaceContainerHighest, colors.secondaryContainer, pillHighlight)) {
                check(colors.onSurfaceVariant, stop, 4.5f)
                check(colors.primary, stop, 3f)
                check(colors.onSurface, stop, 4.5f)
            }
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
        for ((index, title) in rows.withIndex()) {
            app.dao.putManga(title)
            app.dao.putShelf(Shelf(title.id, saved = true, lastRelease = id.takeIf { title == book }))
            OfflineTitleAssets.cover(app, title.id).apply {
                parentFile?.mkdirs()
                outputStream().use { output ->
                    val cover = fixtureCover(index)
                    try { cover.compress(Bitmap.CompressFormat.PNG, 100, output) } finally { cover.recycle() }
                }
            }
        }
        app.dao.putChapters(listOf(Chapter(id, book.id, JSONObject()
            .put("id", id)
            .put("attributes", JSONObject().put("chapter", "7").put("volume", "2")
                .put("title", chapter.title).put("pages", 2).put("translatedLanguage", "en"))
            .put("relationships", org.json.JSONArray().put(JSONObject().put("type", "manga").put("id", book.id)))
            .toString())))
        app.dao.putProgress(Progress(id, book.id, chapter.key, 0))
        repeat(2) { index -> pageFile(app, id, index).apply { parentFile?.mkdirs(); writeBytes(image) } }
        app.dao.putDownload(Download(id, book.id, chapter.label, 2, 2, "Complete"))
        val pausedFixtureId = "capture-forest-paused"
        app.dao.putDownload(Download(pausedFixtureId, rows[1].id, "Chapter 2", 3, 0, "Paused"))
        app.dao.putCreator(Creator("e4d54171-f15b-42bf-a2a1-2717ea99ad91", "Lea Santos", "author"))
        app.dao.putCreator(Creator("e4d54171-f15b-42bf-a2a1-2717ea99ad92", "Akira Moss", "author"))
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
            val target = compose.onAllNodesWithContentDescription(label).filter(hasClickAction()).onFirst()
            target.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
            target.assertIsSelected().assertWidthIsAtLeast(48.dp)
        }
        try {
            waitText(book.title)
            compose.onNodeWithContentDescription("Library updates").assertDoesNotExist()
            val search = compose.onNodeWithContentDescription("Search library").assertWidthIsAtLeast(48.dp)
            val refresh = compose.onNodeWithContentDescription("Refresh library")
            assertTrue(search.fetchSemanticsNode().boundsInRoot.left >= refresh.fetchSemanticsNode().boundsInRoot.right ||
                stamp.endsWith("-large") && search.fetchSemanticsNode().boundsInRoot.top > refresh.fetchSemanticsNode().boundsInRoot.top)
            if (stamp.startsWith("360x640") && !stamp.endsWith("-large") && previous.compact) {
                val coverColumns = rows.map { title ->
                    compose.onNodeWithContentDescription(title.title).fetchSemanticsNode().boundsInRoot.left
                }
                assertTrue("Compact Library should fit three cover columns: $coverColumns", coverColumns.distinct().size == 3)
            }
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
            compose.onNodeWithText("Browse titles").assertDoesNotExist()
            shot("discover")
            if (!stamp.endsWith("-large")) {
                compose.runOnUiThread { vm.searchQuery.value = "one" }
                val openSearch = compose.onNodeWithContentDescription("Open search")
                openSearch.assertWidthIsAtLeast(48.dp).performClick()
                val editor = compose.onNode(hasSetTextAction())
                editor.assertTextContains("one")
                editor.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetSelection) {
                    it(0, 0, false)
                }
                compose.onNodeWithContentDescription("Close search").performClick()
                openSearch.performClick()
                editor.assert(SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.TextSelectionRange,
                    androidx.compose.ui.text.TextRange(3),
                ))
                compose.onNodeWithContentDescription("Close search").performClick()
                compose.runOnUiThread { vm.searchQuery.value = "" }
            }
            compose.runOnUiThread {
                vm.results.value = emptyList()
                vm.error.value = "MangaDex could not connect. Check your connection and try again."
            }
            waitText("Couldn’t load MangaDex")
            shot("discover-error")
            compose.runOnUiThread { vm.error.value = null }
            tab("Authors")
            compose.waitUntil(8_000) { vm.authorFeed.value.context.isNotEmpty() && !vm.authorFeed.value.loading }
            compose.runOnUiThread { vm.authorFeed.value = vm.authorFeed.value.copy(items = rows, errors = emptyList()) }
            waitText("Works & manga")
            shot("authors")
            tab("Downloads")
            waitText(rows[1].title)
            shot("downloads")
            // The completed card can be below the fold at 200% text.
            compose.onNodeWithText("Offline", useUnmergedTree = true).performClick()
            waitText(book.title)
            compose.onNodeWithText(book.title).performClick()
            waitText(chapter.label)
            tab("Settings")
            waitText("Settings")
            val settingsTiles = listOf("Reading", "Sources", "App", "Support").map {
                compose.onNodeWithContentDescription("Open $it settings")
                    .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
            }
            val (reading, sources, appTile, support) = settingsTiles
            check(reading.left == sources.left && reading.right == appTile.right)
            check(sources.top == appTile.top && sources.right < appTile.left)
            check(reading.bottom < sources.top && appTile.bottom < support.top)
            shot("settings")
            compose.runOnUiThread {
                vm.selected.value = book
                vm.chapters.value = listOf(chapter,
                    chapter.copy(id = "$id-alt", groupNames = "Alternate Lettering Team", groups = listOf("alternate")),
                    chapter.copy(id = "$id-future", number = "8", unavailable = true))
            }
            waitText(book.title)
            compose.waitUntil(8_000) { compose.onAllNodesWithTag("title-cover-backdrop").fetchSemanticsNodes().size == 1 }
            shot("title")
            compose.runOnUiThread { vm.read(chapter) }
            compose.waitUntil(8_000) { vm.readerReady.value && vm.readerFrame.value != null }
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
            app.dao.removeDownload(pausedFixtureId)
            app.settings.choice("theme", previous.theme)
            app.settings.libraryView(previous.libraryStart, default = true)
            app.settings.libraryView(previous.lastLibraryView)
        }
    }

    /** Original test-only artwork: no live sources, stock images or bundled production assets. */
    private fun fixtureCover(index: Int): Bitmap {
        val palettes = listOf(
            intArrayOf(0xff283752.toInt(), 0xff101827.toInt(), 0xfff5cc8f.toInt()),
            intArrayOf(0xff914330.toInt(), 0xff361d28.toInt(), 0xfffae2b9.toInt()),
            intArrayOf(0xff285b58.toInt(), 0xff122e36.toInt(), 0xffd4e7be.toInt()),
        )
        val (top, bottom, ink) = palettes[index]
        val bitmap = Bitmap.createBitmap(280, 400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 280f, 400f, top, bottom, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 280f, 400f, paint)
        paint.shader = null
        paint.color = ink
        canvas.drawCircle(165f - index * 30, 195f, 47f, paint)
        paint.color = bottom
        val ridge = Path().apply {
            moveTo(0f, 272f)
            lineTo(64f, 216f + 9 * index)
            lineTo(111f, 244f)
            lineTo(164f, 221f - 9 * index)
            lineTo(280f, 281f)
            lineTo(280f, 400f)
            lineTo(0f, 400f)
            close()
        }
        canvas.drawPath(ridge, paint)
        paint.color = ink
        paint.strokeWidth = 2f
        canvas.drawLine(24f, 328f, 256f, 328f, paint)
        paint.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        paint.textSize = 30f
        val titles = listOf(listOf("THE LAST", "TICKET"), listOf("A MAP OF", "ORDINARY THINGS"), listOf("BIRDSONG ON", "PLATFORM FIVE"))
        titles[index].forEachIndexed { row, word -> canvas.drawText(word, 24f, 72f + 36 * row, paint) }
        paint.textSize = 15f
        canvas.drawText("KOMORI   /   NO. 0${index + 1}", 24f, 354f, paint)
        return bitmap
    }
}
