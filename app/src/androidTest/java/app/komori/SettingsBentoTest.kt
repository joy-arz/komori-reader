package app.komori

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.komori.ui.SettingsNavigation
import app.komori.ui.SettingsLanding
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SettingsBentoTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val destinations = listOf("Reading", "Sources", "App", "Support")

    @Test fun fullWidthCardsFrameTwoEqualMiddleCards() {
        val opened = mutableListOf<String>()
        show(288.dp, 1f) { opened += it }
        val (reading, sources, app, support) = destinations.map { card(it).getUnclippedBoundsInRoot() }
        assertEquals((reading.right - reading.left).value, (support.right - support.left).value, 1f)
        assertTrue(reading.right - reading.left > sources.right - sources.left)
        assertEquals((sources.right - sources.left).value, (app.right - app.left).value, 1f)
        assertEquals(sources.top, app.top)
        assertEquals(sources.bottom, app.bottom)
        assertTrue(reading.bottom < sources.top)
        assertTrue(sources.right < app.left)
        assertTrue(app.bottom < support.top)

        destinations.forEach { card(it).assertIsDisplayed().assertHasClickAction().performClick() }
        compose.runOnIdle { assertEquals(destinations, opened) }
    }

    @Test fun narrowScreenStacksCardsWhenLargeTextNeedsMoreRoom() {
        val opened = mutableListOf<String>()
        show(288.dp, 2f) { opened += it }
        val (sources, app) = listOf("Sources", "App").map { card(it).getUnclippedBoundsInRoot() }
        assertTrue(sources.bottom < app.top)
        destinations.forEach { card(it).performScrollTo().assertIsDisplayed().performClick() }
        compose.runOnIdle { assertEquals(destinations, opened) }
    }

    @Test fun artworkUsesSpareRoomWithoutAddingScrollOnShortScreens() {
        val height = androidx.compose.runtime.mutableStateOf(590.dp)
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    SettingsLanding(Modifier.width(320.dp).height(height.value)) {}
                }
            }
        }
        val artwork = compose.onNodeWithTag("Settings artwork", useUnmergedTree = true)
        artwork.assertExists().assertIsDisplayed()
        assertTrue(card("Support").getUnclippedBoundsInRoot().bottom < artwork.getUnclippedBoundsInRoot().top)
        compose.runOnUiThread { height.value = 325.dp }
        artwork.assertDoesNotExist()
        card("Support").performScrollTo().assertIsDisplayed()
    }

    private fun card(title: String) = compose.onNodeWithContentDescription("Open $title settings")

    private fun show(width: Dp, fontScale: Float, choose: (String) -> Unit) {
        compose.runOnUiThread {
            compose.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    MaterialTheme {
                        Box(Modifier.width(width).verticalScroll(rememberScrollState())) {
                            SettingsNavigation(choose = choose)
                        }
                    }
                }
            }
        }
    }
}
