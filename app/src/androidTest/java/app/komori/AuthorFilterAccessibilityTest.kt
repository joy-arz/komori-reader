package app.komori

import android.content.res.Configuration
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import app.komori.ui.AuthorFiltersDialog
import app.komori.ui.AuthorWorkFilter
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Before
import org.junit.After
import org.junit.Test

class AuthorFilterAccessibilityTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private var dismissFilter: () -> Unit = {}
    private var previousKeyboardSetting: Int? = null
    private var previousIdleTimeout = 10000L

    @Before fun showOnScreenKeyboard() {
        previousIdleTimeout = Configurator.getInstance().getWaitForIdleTimeout()
        Configurator.getInstance().setWaitForIdleTimeout(0)
        previousKeyboardSetting = device.executeShellCommand("settings get secure show_ime_with_hard_keyboard").trim().toIntOrNull()
        device.executeShellCommand("settings put secure show_ime_with_hard_keyboard 1")
    }

    @After fun restoreKeyboardSetting() {
        try {
            compose.runOnUiThread { dismissFilter() }
            compose.waitForIdle()
            // Finish the owned Activity before ActivityScenario launches its empty teardown Activity.
            val activity = compose.activity
            compose.runOnUiThread { activity.finish() }
        } finally {
            try {
                val value = previousKeyboardSetting
                device.executeShellCommand(if (value == null) "settings delete secure show_ime_with_hard_keyboard" else "settings put secure show_ime_with_hard_keyboard $value")
            } finally {
                Configurator.getInstance().setWaitForIdleTimeout(previousIdleTimeout)
            }
        }
    }

    private fun hasKeyboardOnboarding(node: AccessibilityNodeInfo?, depth: Int = 0): Boolean {
        if (node == null || depth > 30) return false
        if (node.text?.toString() == "Tap to Google Search and more") return true
        return (0 until node.childCount.coerceAtMost(100)).any { hasKeyboardOnboarding(node.getChild(it), depth + 1) }
    }

    private val actionLabels = listOf("Apply", "Cancel", "Reset filters")

    private fun nativeActions(windows: List<AccessibilityWindowInfo>): Map<String, Rect> {
        val bounds = mutableMapOf<String, Rect>()
        val packageName = instrumentation.targetContext.packageName
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            val label = node.text?.toString()
            if (label != null && label in actionLabels && node.isVisibleToUser &&
                node.packageName?.toString() == packageName
            ) {
                val rect = Rect().also(node::getBoundsInScreen)
                if (!rect.isEmpty) bounds.putIfAbsent(label, rect)
            }
            if (depth < 30 && bounds.size < actionLabels.size) {
                for (index in 0 until node.childCount) node.getChild(index)?.let { visit(it, depth + 1) }
            }
        }
        // Compose exports its nodes virtually. Walk the same window snapshot for all three
        // labels rather than relying on findAccessibilityNodeInfosByText on the provider.
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .forEach { it.root?.let { root -> visit(root, 0) } }
        return bounds
    }

    private fun requireKeyboardAndActions(): Map<String, Rect> {
        var previousBounds: Map<String, Rect>? = null
        var stableSince = 0L
        var onboardingHandled = false
        compose.waitUntil(5000) {
            val windows = instrumentation.uiAutomation.windows
            // Gboard reports its painted first-run bubble as invisible on API 26, so By.text omits it.
            val keyboardWindows = windows.filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            val onboarding = !onboardingHandled && keyboardWindows.any { hasKeyboardOnboarding(it.root) }
            if (onboarding) {
                onboardingHandled = true
                android.util.Log.i("KomoriAuthorFilter", "Preparing first-run Gboard window before native action checks")
                device.pressBack()
                compose.waitUntil(5000) {
                    instrumentation.uiAutomation.windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                }
                compose.onNodeWithText("Title or creator").performClick()
                previousBounds = null
                return@waitUntil false
            }
            val bounds = if (keyboardWindows.isNotEmpty()) nativeActions(windows) else emptyMap()
            if (bounds.size != actionLabels.size) {
                previousBounds = null
                return@waitUntil false
            }
            val now = android.os.SystemClock.uptimeMillis()
            if (bounds != previousBounds) {
                previousBounds = bounds
                stableSince = now
                false
            } else now - stableSince >= 100L
        }
        compose.onNodeWithText("Title or creator").assertHeightIsAtLeast(48.dp)
        for (label in actionLabels) compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction()
        return checkNotNull(previousBounds)
    }

    private fun tapAction(bounds: Map<String, Rect>, label: String) {
        val target = bounds.getValue(label)
        assertTrue("Could not inject touch for $label", device.click(target.centerX(), target.centerY()))
    }

    private fun showFilter(initial: AuthorWorkFilter, result: AtomicReference<AuthorWorkFilter>) {
        val activity = compose.activity
        val visible = mutableStateOf(true)
        dismissFilter = { visible.value = false }
        compose.runOnUiThread {
            activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, 1.5f),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    MaterialTheme {
                        if (visible.value) {
                            AuthorFiltersDialog(initial, listOf("zap", "nhentai"), {
                                result.set(it)
                                visible.value = false
                            }, { visible.value = false })
                        }
                    }
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Apply").fetchSemanticsNodes().size == 1 }
        compose.waitForIdle()
    }

    private fun exportCapture(file: java.io.File, extension: String) {
        val space = "\${IFS}"
        val command = "run-as${space}${instrumentation.targetContext.packageName}${space}cat${space}${file.absolutePath}>/data/local/tmp/komori-author-filter-failure.$extension"
        val output = device.executeShellCommand("sh -c $command")
        android.util.Log.i("KomoriAuthorFilter", "Capture $extension: $output")
    }

    private fun captureFailure(error: Throwable) {
        android.util.Log.e("KomoriAuthorFilter", "Filter acceptance failed", error)
        runCatching {
            val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
            repeat(roots.fetchSemanticsNodes().size) { roots[it].printToLog("KomoriAuthorFilter") }
        }
        for (label in listOf("Apply", "Cancel", "Reset filters")) {
            runCatching { compose.onNodeWithText(label).printToLog("KomoriAuthorAction") }
        }
        val windows = org.json.JSONArray()
        fun node(info: android.view.accessibility.AccessibilityNodeInfo, depth: Int): org.json.JSONObject {
            val bounds = android.graphics.Rect()
            info.getBoundsInScreen(bounds)
            val value = org.json.JSONObject().put("text", info.text?.toString()).put("description", info.contentDescription?.toString())
                .put("bounds", bounds.toShortString()).put("visible", info.isVisibleToUser).put("class", info.className?.toString())
            val children = org.json.JSONArray()
            if (depth < 30) for (index in 0 until info.childCount.coerceAtMost(100)) info.getChild(index)?.let { children.put(node(it, depth + 1)) }
            return value.put("children", children)
        }
        for (window in instrumentation.uiAutomation.windows) {
            val root = window.root
            windows.put(org.json.JSONObject().put("type", window.type).put("root", root?.let { node(it, 0) }))
        }
        val hierarchy = java.io.File(instrumentation.targetContext.cacheDir, "author-filter-failure.json")
        hierarchy.writeText(windows.toString(2))
        exportCapture(hierarchy, "json")
        // Capture directly; UiDevice.dumpWindowHierarchy waits for accessibility idle and can stall with an animated IME.
        val screenshot = java.io.File(instrumentation.targetContext.cacheDir, "author-filter-failure.png")
        if (device.takeScreenshot(screenshot)) {
            exportCapture(screenshot, "png")
        }
    }

    @Test fun filterActionsRemainReachableInLandscapeWithLargeRtlText() {
        val result = AtomicReference<AuthorWorkFilter>()
        try {
            device.setOrientationLeft()
            compose.waitUntil(5000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                    device.displayWidth > device.displayHeight
            }
            showFilter(AuthorWorkFilter(query = "active"), result)
            compose.onNodeWithText("Title or creator").performClick()
            val bounds = requireKeyboardAndActions()
            device.takeScreenshot(java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "authors-filters-landscape-rtl.png"))
            tapAction(bounds, "Reset filters")
            compose.onNodeWithText("Title or creator").assert(!hasText("active", substring = false))
            tapAction(requireKeyboardAndActions(), "Apply")
            compose.waitUntil(5000) { result.get() != null }
            assertEquals(AuthorWorkFilter(), result.get())
        } catch (error: Throwable) {
            runCatching { captureFailure(error) }
            throw error
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test fun filterFieldsAndApplyRemainAccessibleWithLargeTextAndRtl() {
        val result = AtomicReference<AuthorWorkFilter>()
        try {
            device.setOrientationNatural()
            compose.waitUntil(5000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                    device.displayHeight > device.displayWidth
            }
            showFilter(AuthorWorkFilter(), result)
            compose.onNodeWithText("Filter author works").assertIsDisplayed()
            compose.onNodeWithText("Title or creator").performClick()
            requireKeyboardAndActions()
            compose.onNodeWithText("Title or creator").performTextInput("forest")
            tapAction(requireKeyboardAndActions(), "Apply")
            compose.waitUntil(5000) { result.get() != null }
            assertEquals("forest", result.get()!!.query)
        } catch (error: Throwable) {
            runCatching { captureFailure(error) }
            throw error
        } finally {
            device.unfreezeRotation()
        }
    }
}
