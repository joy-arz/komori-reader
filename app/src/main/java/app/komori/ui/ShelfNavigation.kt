package app.komori.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.komori.data.NavigationState

private val DockShape = RoundedCornerShape(24.dp)
private val DockPill = RoundedCornerShape(20.dp)
private val DockPadding = 5.dp
private val TabPadding = 6.dp
private val IconSize = 20.dp
private val LabelGap = 5.dp
private const val ActiveWeight = 1.9f
private const val DockMotionMillis = 150

private val CompressIcon = ImageVector.Builder("Compress", 24.dp, 24.dp, 24f, 24f)
    .addPath(
        pathData = PathParser().parsePathString(
            "M4,9h16v2H4ZM4,13h16v2H4ZM11,2h2v3l2,-2 1.4,1.4L12,9 7.6,4.4 9,3l2,2ZM11,22h2v-3l2,2 1.4,-1.4L12,15 7.6,19.6 9,21l2,-2Z",
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()

private data class DockDestination(val tab: Int, val name: String, val label: String, val icon: ImageVector)

// Display order is independent of the IDs stored in NavigationState.
private val Destinations = listOf(
    DockDestination(0, "Library", "Library", KomoriIcons.CollectionsBookmark),
    DockDestination(1, "Discover", "Browse", KomoriIcons.Explore),
    DockDestination(2, "Authors", "Authors", KomoriIcons.PersonOutline),
    DockDestination(3, "Downloads", "Queue", KomoriIcons.Download),
    DockDestination(NavigationState.COMPRESS_TAB, "Compress", "Compress", CompressIcon),
    DockDestination(4, "Settings", "Settings", KomoriIcons.Tune),
)

/** The released Komori dock, with a native shared indicator after UI Layouts' Animated Tabs. */
@Composable
internal fun ShelfNavigation(selected: Int, choose: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val labelStyle = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val maxLabelWidth = remember(measurer, labelStyle, density) {
        with(density) {
            Destinations.maxOf { measurer.measure(it.label, style = labelStyle).size.width }.toDp()
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, colors.background)))
            .navigationBarsPadding()
            .padding(vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        val available = maxWidth.coerceAtMost(480.dp)
        val compactWidth = ShelfSpacing.Target * Destinations.size
        val padding = (available - compactWidth).coerceIn(0.dp, DockPadding * 2) / 2
        val minExpandedSlot = ShelfSpacing.Target.coerceAtLeast(
            (IconSize + LabelGap + maxLabelWidth + TabPadding * 2) / ActiveWeight,
        )
        val expandedWidth = minExpandedSlot * (Destinations.lastIndex + ActiveWeight)
        // Reduce the outer gutter before giving up the active label or sacrificing touch targets.
        val expanded = available - padding * 2 >= expandedWidth && density.fontScale <= 1.3f
        val activeWeight = if (expanded) ActiveWeight else 1f
        val minWidth = if (expanded) expandedWidth else compactWidth
        val inset = ((available - padding * 2 - minWidth) / 2).coerceIn(0.dp, 24.dp)
        val viewportWidth = available - padding * 2 - inset * 2
        val innerWidth = viewportWidth.coerceAtLeast(minWidth)
        val unit = innerWidth / (Destinations.lastIndex + activeWeight)
        val scroll = rememberScrollState()
        val scrollable = viewportWidth < innerWidth
        val selectedIndex = Destinations.indexOfFirst { it.tab == selected }
        if (scrollable) {
            LaunchedEffect(selectedIndex, viewportWidth, unit, density) {
                val offset = unit * (selectedIndex + .5f) - viewportWidth / 2
                scroll.scrollTo(with(density) { offset.roundToPx().coerceAtLeast(0) })
            }
        }
        val motion = updateTransition(selectedIndex, label = "Dock selection")
        val indicatorIndex by motion.animateFloat(
            transitionSpec = { tween(DockMotionMillis, easing = FastOutSlowInEasing) },
            label = "Shared pill position",
        ) { it.toFloat() }

        Box(
            Modifier.width(viewportWidth + padding * 2)
                .shadow(5.dp, DockShape)
                .clip(DockShape)
                .background(colors.surfaceContainer.copy(alpha = .93f))
                .background(
                    Brush.verticalGradient(
                        listOf(colors.surfaceContainerHighest.copy(alpha = .58f), Color.Transparent),
                    ),
                )
                .border(
                    1.dp,
                    Brush.verticalGradient(listOf(colors.outline.copy(alpha = .65f), colors.outlineVariant)),
                    DockShape,
                )
                .padding(horizontal = padding)
                .then(if (scrollable) Modifier.horizontalScroll(scroll) else Modifier),
        ) {
            Box(
                Modifier.offset { IntOffset((unit * indicatorIndex).roundToPx(), 5.dp.roundToPx()) }
                    .size(width = unit * activeWeight, height = 38.dp)
                    .clip(DockPill)
                    .background(colors.secondaryContainer)
                    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = .10f), Color.Transparent))),
            )
            Row(Modifier.width(innerWidth).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                Destinations.forEachIndexed { index, (tab, name, shortName, icon) ->
                    val active = selected == tab
                    Row(
                        Modifier.weight(if (active) activeWeight else 1f)
                            .height(ShelfSpacing.Target)
                            .clip(DockPill)
                            .selectable(active, role = Role.Tab, onClick = { choose(tab) })
                            .semantics { contentDescription = name }
                            .padding(horizontal = TabPadding),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            icon, null, Modifier.size(IconSize),
                            tint = if (active) colors.primary else colors.onSurfaceVariant,
                        )
                        if (active && expanded) {
                            Spacer(Modifier.width(LabelGap))
                            Text(
                                shortName,
                                Modifier.clearAndSetSemantics {}.graphicsLayer {
                                    alpha = (1f - kotlin.math.abs(indicatorIndex - index) / .8f).coerceIn(0f, 1f)
                                },
                                style = labelStyle,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
