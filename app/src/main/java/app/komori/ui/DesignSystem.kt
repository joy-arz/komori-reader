package app.komori.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.tooling.preview.Preview

internal object ShelfSpacing {
    val Tight = 4.dp
    val Small = 8.dp
    val Medium = 12.dp
    val Gutter = 16.dp
    val Section = 24.dp
    val Target = 48.dp
    val Icon = 24.dp
    val DenseIcon = 20.dp
    val CoverMin = 150.dp
    val CompactCoverMin = 104.dp
}

internal val Green = Color(0xFF39D353) // Bundled source icon border; not a theme accent.
private val Charcoal = Color(0xFF191917)
private val DayInk = Color(0xFF26251E)
private val DarkText = Color(0xFFECEBE5)
private val DarkMuted = Color(0xFFB9B7AE)
private val Jade = Color(0xFF1F6256)
private val PaleJade = Color(0xFFDFEBE3)
private val DarkJade = Color(0xFF9ED6C3)
private val DarkSelected = Color(0xFF28342E)
private val DarkOnSelected = Color(0xFFC6E7DA)
internal val Night =
    darkColorScheme(
        primary = DarkJade,
        onPrimary = Color(0xFF102E25),
        primaryContainer = DarkSelected,
        onPrimaryContainer = DarkOnSelected,
        secondary = DarkJade,
        onSecondary = Color(0xFF102E25),
        secondaryContainer = DarkSelected,
        onSecondaryContainer = DarkOnSelected,
        tertiary = DarkJade,
        onTertiary = Color(0xFF102E25),
        tertiaryContainer = DarkSelected,
        onTertiaryContainer = DarkOnSelected,
        background = Charcoal,
        onBackground = DarkText,
        surface = Color(0xFF1E1E1B),
        onSurface = DarkText,
        surfaceVariant = Color(0xFF292925),
        onSurfaceVariant = DarkMuted,
        surfaceContainer = Color(0xFF242420),
        surfaceContainerLow = Color(0xFF1C1C19),
        surfaceContainerHigh = Color(0xFF292925),
        surfaceContainerHighest = Color(0xFF343430),
        surfaceContainerLowest = Color(0xFF151513),
        outline = Color(0xFF929087),
        outlineVariant = Color(0xFF393833),
        inverseSurface = DarkText,
        inverseOnSurface = Charcoal,
        inversePrimary = Jade,
        surfaceTint = Color.Transparent,
    )
internal val Day =
    lightColorScheme(
        primary = Jade,
        onPrimary = Color.White,
        primaryContainer = PaleJade,
        onPrimaryContainer = Color(0xFF17483F),
        secondary = Jade,
        onSecondary = Color.White,
        secondaryContainer = PaleJade,
        onSecondaryContainer = Color(0xFF17483F),
        tertiary = Jade,
        onTertiary = Color.White,
        tertiaryContainer = PaleJade,
        onTertiaryContainer = Color(0xFF17483F),
        background = Color(0xFFF7F7F4),
        onBackground = DayInk,
        surface = Color(0xFFFCFCF9),
        onSurface = DayInk,
        surfaceVariant = Color(0xFFECEBE5),
        onSurfaceVariant = Color(0xFF666458),
        surfaceContainer = Color(0xFFF1F0EB),
        surfaceContainerLow = Color(0xFFF4F3EF),
        surfaceContainerHigh = Color(0xFFECEBE5),
        surfaceContainerHighest = Color(0xFFE3E2DA),
        surfaceContainerLowest = Color.White,
        outline = Color(0xFF827E73),
        outlineVariant = Color(0xFFDEDDD6),
        inverseSurface = Charcoal,
        inverseOnSurface = DarkText,
        inversePrimary = DarkJade,
        surfaceTint = Color.Transparent,
    )
private fun type(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = FontFamily.SansSerif, fontSize = size.sp, lineHeight = height.sp, fontWeight = weight)

internal val ReaderTypography =
    Typography(
        displayLarge = type(40, 48, FontWeight.Medium),
        displayMedium = type(36, 44),
        displaySmall = type(32, 40),
        headlineLarge = type(30, 38, FontWeight.Medium),
        headlineMedium = type(26, 34, FontWeight.Medium),
        headlineSmall = type(24, 30).copy(fontFamily = FontFamily.Serif),
        titleLarge = type(20, 27, FontWeight.Medium),
        titleMedium = type(16, 22, FontWeight.Medium),
        titleSmall = type(14, 20, FontWeight.Medium),
        bodyLarge = type(16, 24),
        bodyMedium = type(14, 21),
        bodySmall = type(12, 18),
        labelLarge = type(14, 20, FontWeight.Medium),
        labelMedium = type(12, 17, FontWeight.Medium),
        labelSmall = type(11, 15),
    )
internal val ReaderShapes =
    Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(14.dp),
        large = RoundedCornerShape(18.dp),
        extraLarge = RoundedCornerShape(24.dp),
    )

@Composable
internal fun ActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.heightIn(min = ShelfSpacing.Target)
                .padding(horizontal = ShelfSpacing.Gutter, vertical = ShelfSpacing.Small),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
        }
    }
}

@Composable
internal fun RoundControl(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick, modifier.size(ShelfSpacing.Target)) {
        Icon(icon, label, Modifier.size(ShelfSpacing.DenseIcon), tint = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun RefreshControl(label: String, refreshing: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled && !refreshing, modifier = Modifier.size(48.dp).clip(CircleShape).semantics { contentDescription = if (refreshing) "$label in progress" else label }) {
        if (refreshing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(KomoriIcons.Refresh, null, Modifier.size(18.dp))
    }
}

@Composable
internal fun AppHeading(
    title: String,
    subtitle: String,
    back: (() -> Unit)? = null,
    browse: (() -> Unit)? = null,
    refresh: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = ShelfSpacing.Gutter, vertical = ShelfSpacing.Small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null)
            RoundControl(KomoriIcons.ArrowBack, "Back", back, Modifier.padding(end = 8.dp))
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            if (subtitle.isNotEmpty())
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        refresh?.invoke()
        if (back == null && browse != null) RoundControl(KomoriIcons.Explore, "Browse sources", browse)
    }
}

@Composable
internal fun ShelfNavigation(selected: Int, choose: (Int) -> Unit) {
    val labels = listOf("Library", "Discover", "Authors", "Downloads", "Settings")
    val shortLabels = listOf("Library", "Discover", "Authors", "Downloads", "Settings")
    val icons =
        listOf(
            KomoriIcons.CollectionsBookmark,
            KomoriIcons.Explore,
            KomoriIcons.PersonOutline,
            KomoriIcons.Download,
            KomoriIcons.Tune,
        )
    val colors = MaterialTheme.colorScheme
    val showLabels = LocalDensity.current.fontScale <= 1.3f
    Column(Modifier.background(colors.background)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val active = selected == index
                val ink = if (active) colors.primary else colors.onSurfaceVariant
                Box(
                    Modifier.weight(1f).heightIn(min = ShelfSpacing.Target)
                        .selectable(active, role = Role.Tab, onClick = { choose(index) })
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    if (active) Box(
                        Modifier.align(Alignment.TopCenter).size(14.dp, 2.dp)
                            .background(colors.primary, CircleShape),
                    )
                    Column(
                        Modifier.padding(vertical = ShelfSpacing.Small),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(icons[index], null, Modifier.size(ShelfSpacing.DenseIcon), tint = ink)
                        if (showLabels) Text(
                            shortLabels[index],
                            style = MaterialTheme.typography.labelSmall,
                            color = ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** A text tab, not a filter chip: the small rule marks selection without a colored tile. */
@Composable
internal fun ShelfTextTab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.heightIn(min = ShelfSpacing.Target).widthIn(min = ShelfSpacing.Target)
            .selectable(selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (selected) colors.onSurface else colors.onSurfaceVariant) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) {
                Row(
                    Modifier.padding(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Small),
                    horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content,
                )
            }
        }
        if (selected) Box(
            Modifier.align(Alignment.BottomCenter).size(18.dp, 2.dp)
                .background(colors.primary, CircleShape),
        )
    }
}

@Composable
internal fun OutlinePanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.padding(ShelfSpacing.Gutter),
            verticalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
            content = content,
        )
    }
}

@Preview(name = "Light", widthDp = 360, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", widthDp = 411, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light · 200%", widthDp = 360, uiMode = Configuration.UI_MODE_NIGHT_NO, fontScale = 2f)
@Preview(name = "Dark · 200%", widthDp = 360, uiMode = Configuration.UI_MODE_NIGHT_YES, fontScale = 2f)
internal annotation class ShelfPreview

@Composable
internal fun ShelfPreviewTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) Night else Day,
        typography = ReaderTypography,
        shapes = ReaderShapes,
    ) {
        Surface(color = MaterialTheme.colorScheme.background, content = content)
    }
}

@ShelfPreview
@Composable
private fun ShelfControlsPreview() = ShelfPreviewTheme {
    Column {
        AppHeading("An unusually long library title", "From your offline collection")
        OutlinePanel { ActionButton({}) { Text("Continue from the last saved chapter") } }
        ShelfNavigation(3) {}
    }
}
