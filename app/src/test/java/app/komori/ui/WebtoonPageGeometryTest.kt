package app.komori.ui

import app.komori.data.boundedImageSample
import app.komori.data.sampledDimension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonPageGeometryTest {
    @Test fun tallAnimationRestoresBelowTheFirstNominalStrip() {
        val animated = WebtoonPageGeometry(width = 400, height = 3200, animated = true)
        val offset = animated.restore(.75f, displayWidth = 300f)
        assertEquals(1, animated.strips)
        assertEquals(2400, animated.displayedHeight(0, 300f))
        assertEquals(WebtoonPageGeometry.Offset(0, 1800), offset)
        assertEquals(.75f, animated.fraction(offset.strip, offset.pixels, 300f), 0f)
    }

    @Test fun shortReplacementRemapsAnAnchorOnARemovedStrip() {
        val original = WebtoonPageGeometry(400, 2500, animated = false)
        val replacement = WebtoonPageGeometry(400, 800, animated = false)
        assertEquals(WebtoonPageGeometry.Offset(0, 799), replacement.replace(original, 2, 152, 400f))
    }

    @Test fun replacementKeepsSourcePositionWhenWidthAndStripLayoutChange() {
        val original = WebtoonPageGeometry(400, 3200, animated = false)
        val replacement = WebtoonPageGeometry(800, 2400, animated = true)
        val anchor = replacement.replace(original, 1, 176, 400f)
        assertEquals(WebtoonPageGeometry.Offset(0, 600), anchor)
        assertEquals(.5f, replacement.fraction(anchor.strip, anchor.pixels, 400f), 0f)
    }

    @Test fun decodeSampleBoundsFullLongPageIncludingRoundedDimensions() {
        assertEquals(1, boundedImageSample(1280, 1024, 1))
        assertEquals(4, boundedImageSample(2049, 8193, 1))
        val width = Int.MAX_VALUE
        val height = Int.MAX_VALUE
        val sample = boundedImageSample(width, height, 1)
        assertTrue(sampledDimension(width, sample).toLong() * sampledDimension(height, sample) <= 4L * 1024 * 1024)
    }
}
