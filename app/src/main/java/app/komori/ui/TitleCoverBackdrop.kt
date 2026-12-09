package app.komori.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag

/** Create a tiny color field from the cover already decoded for the foreground. */
internal fun sampleTitleCover(drawable: Drawable?): Bitmap? {
    val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return null
    if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return null
    // Small enough that the scaled image reads as soft color, not competing artwork.
    return Bitmap.createBitmap(12, 16, Bitmap.Config.ARGB_8888).also { field ->
        Canvas(field).drawBitmap(bitmap, null, Rect(0, 0, field.width, field.height),
            Paint(Paint.FILTER_BITMAP_FLAG))
        val width = field.width
        val height = field.height
        val pixels = IntArray(width * height)
        field.getPixels(pixels, 0, width, 0, 0, width, height)
        val softened = IntArray(pixels.size) { index ->
            val x = index % width
            val y = index / width
            var a = 0
            var r = 0
            var g = 0
            var b = 0
            for (dy in -2..2) for (dx in -2..2) {
                val pixel = pixels[(y + dy).coerceIn(0, height - 1) * width + (x + dx).coerceIn(0, width - 1)]
                a += Color.alpha(pixel)
                r += Color.red(pixel)
                g += Color.green(pixel)
                b += Color.blue(pixel)
            }
            Color.argb(a / 25, r / 25, g / 25, b / 25)
        }
        field.setPixels(softened, 0, width, 0, 0, width, height)
    }
}

internal const val TitleBackdropTopScrim = .12f
internal fun titleBackdropOpacity(canvas: ComposeColor) = if (canvas.luminance() > .5f) .15f else .30f

@Composable
internal fun TitleCoverBackdrop(cover: Bitmap?, modifier: Modifier = Modifier) {
    if (cover == null) return
    val canvas = MaterialTheme.colorScheme.background
    val texture = remember(cover) { cover.asImageBitmap() }
    Box(modifier.testTag("title-cover-backdrop")) {
        Image(
            bitmap = texture,
            contentDescription = null,
            alpha = titleBackdropOpacity(canvas),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to canvas.copy(alpha = TitleBackdropTopScrim),
                    .42f to canvas.copy(alpha = .25f),
                    1f to canvas,
                ),
            ),
        )
    }
}
