package app.komori.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsLanding(modifier: Modifier = Modifier, choose: (String) -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = ShelfSpacing.Gutter).roundedScrollViewport()) {
        var navigationHeight by remember { mutableIntStateOf(0) }
        val remaining = maxHeight - with(LocalDensity.current) { navigationHeight.toDp() } - ShelfSpacing.Small
        val hasRoom = navigationHeight > 0 && maxWidth >= 240.dp && remaining >= 144.dp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            SettingsNavigation(Modifier.onSizeChanged { navigationHeight = it.height }, choose)
            if (hasRoom) {
                SettingsArtwork(Modifier.fillMaxWidth().height(remaining.coerceAtMost(240.dp)))
            }
        }
    }
}

/** Offline adaptation of a staggered manga panel header, using original Komori shapes. */
@Composable
private fun SettingsArtwork(modifier: Modifier) {
    val shape = MaterialTheme.shapes.small
    val ink = Color(0xFF17131D)
    val lilac = Color(0xFFC9B4EF)
    Box(
        modifier.clip(shape).background(ink).border(1.dp, lilac.copy(alpha = .30f), shape)
            .testTag("Settings artwork").clearAndSetSemantics { },
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val panels = listOf(.24f, .11f, .19f, .30f)
            val panelColors = listOf(Color(0xFF292330), Color(0xFF433452), Color(0xFF30263E), Color(0xFF241E2F))
            val panelWidth = .21f * w
            panels.forEachIndexed { index, start ->
                val panel = Offset((.055f + index * .228f) * w, start * h)
                drawRect(panelColors[index], panel, Size(panelWidth, .77f * h))
                for (line in 1..8) {
                    val d = line * panelWidth / 9
                    drawLine(lilac.copy(alpha = .10f), panel + Offset(d, 0f),
                        panel + Offset(0f, d), strokeWidth = 1.dp.toPx())
                }
                drawLine(lilac.copy(alpha = .30f), panel, panel + Offset(panelWidth, 0f), strokeWidth = 1.dp.toPx())
            }
            // The dark foreground silhouette replaces the external illustration.
            val scale = minOf(w * .47f, h * 1.24f)
            val x = w * .73f - scale / 2
            val y = h * .48f - scale / 2
            drawCircle(lilac.copy(alpha = .24f), scale * .45f, Offset(w * .74f, h * .46f))
            drawCircle(lilac.copy(alpha = .18f), scale * .36f, Offset(w * .74f, h * .46f))
            val bat = Path().apply {
                moveTo(x, y + .37f * scale)
                quadraticTo(x + .24f * scale, y + .39f * scale, x + .40f * scale, y + .49f * scale)
                lineTo(x + .42f * scale, y + .31f * scale)
                lineTo(x + .49f * scale, y + .41f * scale)
                lineTo(x + .51f * scale, y + .41f * scale)
                lineTo(x + .58f * scale, y + .31f * scale)
                lineTo(x + .60f * scale, y + .49f * scale)
                quadraticTo(x + .76f * scale, y + .39f * scale, x + scale, y + .37f * scale)
                quadraticTo(x + .92f * scale, y + .54f * scale, x + .84f * scale, y + .66f * scale)
                quadraticTo(x + .71f * scale, y + .56f * scale, x + .65f * scale, y + .72f * scale)
                quadraticTo(x + .56f * scale, y + .62f * scale, x + .50f * scale, y + .79f * scale)
                quadraticTo(x + .44f * scale, y + .62f * scale, x + .35f * scale, y + .72f * scale)
                quadraticTo(x + .29f * scale, y + .56f * scale, x + .16f * scale, y + .66f * scale)
                quadraticTo(x + .08f * scale, y + .54f * scale, x, y + .37f * scale)
                close()
            }
            drawPath(bat, ink)
            drawRect(Brush.horizontalGradient(listOf(ink, Color.Transparent), endX = .72f * w))
        }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth(.65f).padding(ShelfSpacing.Gutter),
            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
        ) {
            Text("Komori", color = Color(0xFFF9F2FF), fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black,
                style = MaterialTheme.typography.headlineMedium)
            Text("READ AT YOUR OWN PACE", Modifier.background(lilac).padding(horizontal = 6.dp, vertical = 2.dp),
                color = ink, style = MaterialTheme.typography.labelSmall)
        }
    }
}
