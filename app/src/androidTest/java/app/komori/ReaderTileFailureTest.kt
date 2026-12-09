package app.komori

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import app.komori.ui.ReaderImageView
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderTileFailureTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val rendered = AtomicInteger()
    private val baseFailures = AtomicInteger()
    private val detailFailures = AtomicInteger()

    @Test fun initialTileFailureDoesNotReportRendered() {
        val decoder = FixtureDecoder().apply { failTiles.set(true) }
        show(decoder)
        try {
            compose.waitUntil(5000) { baseFailures.get() > 0 }
            assertEquals(0, rendered.get())
            assertEquals(0, detailFailures.get())
        } finally { unmount() }
    }

    @Test fun zoomTileFailureKeepsTheAlreadyRenderedBaseImage() {
        val decoder = FixtureDecoder()
        val view = show(decoder)
        try {
            compose.waitUntil(5000) { rendered.get() > 0 }
            compose.runOnIdle {
                decoder.failTiles.set(true)
                view().setScaleAndCenter(1f, PointF(4096f, 4096f))
            }
            compose.waitUntil(5000) { detailFailures.get() > 0 }
            compose.runOnIdle { assertTrue(view().isImageLoaded) }
            assertEquals(0, baseFailures.get())
        } finally { unmount() }
    }

    private fun show(decoder: FixtureDecoder): () -> ReaderImageView {
        lateinit var image: ReaderImageView
        compose.runOnUiThread {
            compose.activity.setContent {
                AndroidView(factory = { context ->
                    ReaderImageView(context).also {
                        image = it
                        it.setRegionDecoderFactory { decoder }
                        it.setMaxScale(5f)
                        it.showPage(File(context.cacheDir, "fake-tiled-page.img"),
                            { rendered.incrementAndGet() },
                            { baseFailures.incrementAndGet() },
                            { detailFailures.incrementAndGet() })
                    }
                }, modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.recycle() })
            }
        }
        return { image }
    }

    private fun unmount() {
        compose.runOnUiThread { compose.activity.setContent {} }
        compose.waitForIdle()
    }

    private class FixtureDecoder : ImageRegionDecoder {
        val failTiles = AtomicBoolean()
        override fun init(context: Context, uri: Uri) = Point(8192, 8192)
        override fun decodeRegion(rect: Rect, sampleSize: Int): Bitmap {
            if (failTiles.get()) throw IOException("Fixture tile failure")
            return Bitmap.createBitmap(
                (rect.width() / sampleSize).coerceAtLeast(1),
                (rect.height() / sampleSize).coerceAtLeast(1),
                Bitmap.Config.RGB_565,
            )
        }
        override fun isReady() = true
        override fun recycle() = Unit
    }
}
