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
    val CompactCoverMin = 100.dp
}

internal val Green = Color(0xFF39D353) // Bundled source icon border; not a theme accent.
private val Charcoal = Color(0xFF121713)
private val DarkText = Color(0xFFE6EEE8)
private val DarkMuted = Color(0xFFB1C0B7)
private val Jade = Color(0xFF1F6256)
private val PaleJade = Color(0xFFD8ECE1)
private val DarkJade = Color(0xFF9ED6C3)
private val DarkSelected = Color(0xFF28483C)
private val DarkOnSelected = Color(0xFFC5EBDE)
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
        surface = Color(0xFF1B241E),
        onSurface = DarkText,
        surfaceVariant = Color(0xFF243029),
        onSurfaceVariant = DarkMuted,
        surfaceContainer = Color(0xFF1C2720),
        surfaceContainerLow = Color(0xFF161E18),
        surfaceContainerHigh = Color(0xFF243029),
        surfaceContainerHighest = Color(0xFF2C3A31),
        surfaceContainerLowest = Color(0xFF0C110E),
        outline = Color(0xFF87998D),
        outlineVariant = Color(0xFF35453A),
        inverseSurface = Color(0xFFE6EEE8),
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
        background = Color(0xFFF6F8F5),
        onBackground = Charcoal,
        surface = Color.White,
        onSurface = Charcoal,
        surfaceVariant = Color(0xFFE5EDE6),
        onSurfaceVariant = Color(0xFF56665D),
        surfaceContainer = Color(0xFFEDF2ED),
        surfaceContainerLow = Color(0xFFF2F6F1),
        surfaceContainerHigh = Color(0xFFE5EDE6),
        surfaceContainerHighest = Color(0xFFDDE8DF),
        surfaceContainerLowest = Color.White,
        outline = Color(0xFF748477),
        outlineVariant = Color(0xFFCCD8CF),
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
        headlineSmall = type(23, 30, FontWeight.Medium),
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
    browse: () -> Unit = {},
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
        if (back == null) RoundControl(KomoriIcons.Explore, "Browse sources", browse)
    }
}

@Composable
internal fun ShelfNavigation(selected: Int, choose: (Int) -> Unit) {
    val labels = listOf("Library", "Discover", "Authors", "Downloads", "Settings")
    val shortLabels = listOf("Library", "Browse", "Authors", "Downloads", "Settings")
    val icons =
        listOf(
            KomoriIcons.CollectionsBookmark,
            KomoriIcons.Explore,
            KomoriIcons.PersonOutline,
            KomoriIcons.Download,
            KomoriIcons.Tune,
        )
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        labels.forEachIndexed { index, label ->
            val active = selected == index
            Column(
                Modifier.weight(1f)
                    .heightIn(min = ShelfSpacing.Target)
                    .selectable(active, role = Role.Tab, onClick = { choose(index) })
                    .semantics { contentDescription = label }
                    .padding(vertical = ShelfSpacing.Tight),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.width(ShelfSpacing.Target).height(ShelfSpacing.Section)
                        .clip(MaterialTheme.shapes.small)
                        .background(if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icons[index], null, Modifier.size(ShelfSpacing.DenseIcon),
                        tint = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (LocalDensity.current.fontScale <= 1.3f || active) {
                    Text(
                        if (index == 3 && LocalDensity.current.fontScale > 1.3f) "Files" else shortLabels[index],
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
