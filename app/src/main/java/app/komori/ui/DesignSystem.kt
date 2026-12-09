package app.komori.ui

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
    val CompactCoverMin = 100.dp
}

private const val PillFeedbackMillis = 140

internal val Green = Color(0xFF39D353) // Bundled source icon border; not a theme accent.
private val Charcoal = Color(0xFF040906)
private val DayInk = Color(0xFF151817)
private val DarkText = Color(0xFFF5F7F6)
private val DarkMuted = Color(0xFFB4C6BA)
private val Jade = Color(0xFF126747)
private val PaleJade = Color(0xFFD6F1E5)
private val DarkJade = Color(0xFF52D998)
private val DarkSelected = Color(0xFF123626)
private val DarkOnSelected = Color(0xFFCCF9DF)
internal val Night =
    darkColorScheme(
        primary = DarkJade,
        onPrimary = Color(0xFF0C241A),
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
        surface = Color(0xFF0A140E),
        onSurface = DarkText,
        surfaceVariant = Color(0xFF122017),
        onSurfaceVariant = DarkMuted,
        surfaceContainer = Color(0xFF0D1A12),
        surfaceContainerLow = Color(0xFF08110B),
        surfaceContainerHigh = Color(0xFF14241A),
        surfaceContainerHighest = Color(0xFF1B2C21),
        surfaceContainerLowest = Color(0xFF030704),
        outline = Color(0xFF82988A),
        outlineVariant = Color(0xFF23392B),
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
        background = Color(0xFFF8F9F8),
        onBackground = DayInk,
        surface = Color(0xFFFFFFFF),
        onSurface = DayInk,
        surfaceVariant = Color(0xFFEDF0EE),
        onSurfaceVariant = Color(0xFF4B5650),
        surfaceContainer = Color(0xFFF0F2F1),
        surfaceContainerLow = Color(0xFFF5F7F6),
        surfaceContainerHigh = Color(0xFFE7EFEB),
        surfaceContainerHighest = Color(0xFFDDE7E2),
        surfaceContainerLowest = Color.White,
        outline = Color(0xFF6D7A73),
        outlineVariant = Color(0xFFD3DAD6),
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
        headlineSmall = type(24, 29, FontWeight.SemiBold).copy(letterSpacing = (-0.45).sp),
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
internal fun ShelfSearchColors(): TextFieldColors {
    val colors = MaterialTheme.colorScheme
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = colors.surface,
        unfocusedContainerColor = colors.surface,
        focusedBorderColor = colors.primary,
        unfocusedBorderColor = colors.outline,
    )
}

/** The visible pill stays compact; selection and the 48dp target belong to its outer tab. */
@Composable
internal fun ShelfPillTab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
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
                        .background(colors.surfaceContainer)
                        .background(fill)
                        .border(1.dp, if (selected) colors.primary.copy(alpha = .42f) else colors.outlineVariant, CircleShape)
                        .heightIn(min = if (compact) 28.dp else 32.dp)
                        .padding(horizontal = ShelfSpacing.Medium, vertical = ShelfSpacing.Tight),
                    horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content,
                )
            }
        }
    }
}

internal fun Modifier.roundedScrollViewport(): Modifier = clip(RoundedCornerShape(12.dp))

@Composable
internal fun ShelfCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
        content = content,
    )
}

@Composable
internal fun ShelfSection(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        modifier.fillMaxWidth().padding(horizontal = ShelfSpacing.Medium, vertical = ShelfSpacing.Tight)
            .semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
    )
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
