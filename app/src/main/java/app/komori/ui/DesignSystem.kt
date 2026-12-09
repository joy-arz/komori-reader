package app.komori.ui

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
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

private const val PillFeedbackMillis = 140

internal val Green = Color(0xFF39D353) // Bundled source icon border; not a theme accent.
private val Charcoal = Color(0xFF101814)
private val DayInk = Color(0xFF101E17)
private val DarkText = Color(0xFFF2FBF4)
private val DarkMuted = Color(0xFFABC4B4)
private val Jade = Color(0xFF096143)
private val PaleJade = Color(0xFFC6F0D6)
private val DarkJade = Color(0xFFBAF578)
private val DarkSelected = Color(0xFF263E2B)
private val DarkOnSelected = Color(0xFFD3FCC0)
internal val Night =
    darkColorScheme(
        primary = DarkJade,
        onPrimary = Color(0xFF152909),
        primaryContainer = DarkSelected,
        onPrimaryContainer = DarkOnSelected,
        secondary = Color(0xFF93DDB2),
        onSecondary = Color(0xFF102E25),
        secondaryContainer = DarkSelected,
        onSecondaryContainer = DarkOnSelected,
        tertiary = DarkJade,
        onTertiary = Color(0xFF102E25),
        tertiaryContainer = DarkSelected,
        onTertiaryContainer = DarkOnSelected,
        background = Charcoal,
        onBackground = DarkText,
        surface = Color(0xFF17271E),
        onSurface = DarkText,
        surfaceVariant = Color(0xFF22362B),
        onSurfaceVariant = DarkMuted,
        surfaceContainer = Color(0xFF1B2D23),
        surfaceContainerLow = Color(0xFF15241C),
        surfaceContainerHigh = Color(0xFF253B2E),
        surfaceContainerHighest = Color(0xFF304A39),
        surfaceContainerLowest = Color(0xFF0C140F),
        outline = Color(0xFF7FA48D),
        outlineVariant = Color(0xFF375343),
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
        background = Color(0xFFF4F8F2),
        onBackground = DayInk,
        surface = Color(0xFFFFFFFF),
        onSurface = DayInk,
        surfaceVariant = Color(0xFFE4F0E7),
        onSurfaceVariant = Color(0xFF44594C),
        surfaceContainer = Color(0xFFE7F2E9),
        surfaceContainerLow = Color(0xFFF0F7F0),
        surfaceContainerHigh = Color(0xFFDCEFE1),
        surfaceContainerHighest = Color(0xFFD1E7D8),
        surfaceContainerLowest = Color.White,
        outline = Color(0xFF638271),
        outlineVariant = Color(0xFFBDD6C5),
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
        headlineSmall = type(23, 28, FontWeight.SemiBold),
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
        shape = CircleShape,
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
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = ShelfSpacing.Gutter, vertical = ShelfSpacing.Tight),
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
    val shortLabels = listOf("Library", "Browse", "Authors", "Queue", "Settings")
    val icons =
        listOf(
            KomoriIcons.CollectionsBookmark,
            KomoriIcons.Explore,
            KomoriIcons.PersonOutline,
            KomoriIcons.Download,
            KomoriIcons.Tune,
        )
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = ShelfSpacing.Small),
        contentAlignment = Alignment.Center,
    ) {
        val sideInset = if (maxWidth >= 280.dp) ShelfSpacing.Medium else ShelfSpacing.Tight
        val showActiveLabel = maxWidth >= 328.dp && fontScale <= 1.3f
        Surface(
            modifier = Modifier.padding(horizontal = sideInset).widthIn(max = 440.dp).fillMaxWidth(),
            shape = CircleShape,
            color = Night.surfaceContainer,
            contentColor = Night.onSurface,
            border = BorderStroke(1.dp, Night.outlineVariant),
            shadowElevation = 3.dp,
        ) {
            Row(
                Modifier.background(Brush.verticalGradient(listOf(Night.surfaceContainerHigh, Night.surfaceContainer)))
                    .padding(ShelfSpacing.Tight).selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                labels.forEachIndexed { index, label ->
                    val active = selected == index
                    val expanded = active && showActiveLabel
                    val ink = if (active) Night.onPrimary else Night.onSurfaceVariant
                    val scale by animateFloatAsState(
                        if (active) 1f else .94f,
                        animationSpec = tween(PillFeedbackMillis),
                        label = "Navigation pill",
                    )
                    Box(
                        Modifier.weight(if (expanded) 1.9f else 1f)
                            .heightIn(min = ShelfSpacing.Target)
                            .clip(CircleShape)
                            .selectable(active, role = Role.Tab, onClick = { choose(index) })
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
                                .clip(CircleShape)
                                .background(if (active) Night.primary else Color.Transparent)
                                .heightIn(min = 36.dp)
                                .padding(horizontal = ShelfSpacing.Small),
                            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(icons[index], null, Modifier.size(ShelfSpacing.DenseIcon), tint = ink)
                            if (expanded) Text(
                                shortLabels[index],
                                style = MaterialTheme.typography.labelMedium,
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
}

/** The visible pill stays compact; selection and the 48dp target belong to its outer tab. */
@Composable
internal fun ShelfPillTab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        if (selected) colors.primaryContainer else colors.primaryContainer.copy(alpha = 0f),
        animationSpec = tween(PillFeedbackMillis),
        label = "Tab pill",
    )
    Box(
        modifier.heightIn(min = ShelfSpacing.Target).widthIn(min = ShelfSpacing.Target).clip(CircleShape)
            .selectable(selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant) {
            ProvideTextStyle(MaterialTheme.typography.labelMedium) {
                Row(
                    Modifier.clip(CircleShape)
                        .background(fill)
                        .heightIn(min = 32.dp)
                        .padding(horizontal = ShelfSpacing.Medium, vertical = ShelfSpacing.Tight),
                    horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content,
                )
            }
        }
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
