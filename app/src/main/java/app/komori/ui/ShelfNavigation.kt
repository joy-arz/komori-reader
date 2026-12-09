package app.komori.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val DockShape = RoundedCornerShape(32.dp)
private val DockPill = RoundedCornerShape(26.dp)
private val DockPadding = 5.dp
private const val ActiveWeight = 1.9f
private const val DockMotionMillis = 240

private val Destinations = listOf(
    Triple("Library", "Library", KomoriIcons.CollectionsBookmark),
    Triple("Discover", "Browse", KomoriIcons.Explore),
    Triple("Authors", "Authors", KomoriIcons.PersonOutline),
    Triple("Downloads", "Queue", KomoriIcons.Download),
    Triple("Settings", "Settings", KomoriIcons.Tune),
)

/** The released Komori dock, with a native shared indicator after UI Layouts' Animated Tabs. */
@Composable
internal fun ShelfNavigation(selected: Int, choose: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, colors.background)))
            .navigationBarsPadding()
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        val inset = when {
            maxWidth >= 286.dp -> 18.dp
            maxWidth >= 258.dp -> 4.dp
            else -> 0.dp
        }
        val innerWidth = maxWidth.coerceAtMost(480.dp) - inset * 2 - DockPadding * 2
        // Reserve 48dp for each icon slot, including during the weight transition.
        val expanded = innerWidth >= 288.dp && fontScale <= 1.3f
        val activeWeight = if (expanded) ActiveWeight else 1f
        val unit = innerWidth / (Destinations.lastIndex + activeWeight)
        val motion = updateTransition(selected, label = "Dock selection")
        val indicatorIndex by motion.animateFloat(
            transitionSpec = { tween(DockMotionMillis, easing = FastOutSlowInEasing) },
            label = "Shared pill position",
        ) { it.toFloat() }

        Box(
            Modifier.width(innerWidth + DockPadding * 2)
                .shadow(8.dp, DockShape)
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
                .padding(DockPadding),
        ) {
            Box(
                Modifier.offset(x = unit * indicatorIndex)
                    .size(width = unit * activeWeight, height = ShelfSpacing.Target)
                    .clip(DockPill)
                    .background(colors.secondaryContainer)
                    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = .10f), Color.Transparent))),
            )
            Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                Destinations.forEachIndexed { index, (name, shortName, icon) ->
                    val active = selected == index
                    val weight by motion.animateFloat(
                        transitionSpec = { tween(DockMotionMillis, easing = FastOutSlowInEasing) },
                        label = "$name dock width",
                    ) { if (it == index) activeWeight else 1f }
                    val reveal = if (expanded) ((weight - 1.4f) / .5f).coerceIn(0f, 1f) else 0f
                    Row(
                        Modifier.weight(weight)
                            .height(ShelfSpacing.Target)
                            .clip(DockPill)
                            .selectable(active, role = Role.Tab, onClick = { choose(index) })
                            .semantics { contentDescription = name }
                            .padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            icon, null, Modifier.size(20.dp),
                            tint = if (active) colors.primary else colors.onSurfaceVariant,
                        )
                        if (active && reveal > 0f) {
                            Spacer(Modifier.width(5.dp))
                            Text(
                                shortName,
                                Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = reveal },
                                style = MaterialTheme.typography.labelSmall,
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
