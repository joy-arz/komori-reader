package app.komori.ui

import android.content.Context
import android.net.Uri
import android.view.GestureDetector
import android.view.MotionEvent
import app.komori.data.ImageFormats
import app.komori.data.boundedImageSample
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import java.io.File
import kotlin.math.abs

/** Leaves pinch/double-tap zoom and zoomed panning with the tiled decoder. */
class ReaderImageView(context: Context) : SubsamplingScaleImageView(context) {
    init {
        setRegionDecoderFactory { CompatibleRegionDecoder() }
        // SubsamplingScaleImageView switches to a separate bitmap decoder when the page fits.
        setBitmapDecoderFactory { CompatibleBitmapDecoder() }
    }
    var onReaderTap: (Float, Float) -> Unit = { _, _ -> }
    var onReaderLongPress: ((Float, Float) -> Unit)? = null
    var onReaderSwipe: ((Float) -> Unit)? = null
    private var multiplePointers = false
    private var startedAtMinimum = false
    private var startX = 0f
    private var startY = 0f

    internal fun showPage(file: File, onRendered: () -> Unit, onBaseFailure: () -> Unit, onDetailFailure: () -> Unit) {
        setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
            override fun onImageLoaded() = onRendered()
            override fun onImageLoadError(e: Exception) = onBaseFailure()
            override fun onTileLoadError(e: Exception) {
                if (isImageLoaded) onDetailFailure() else onBaseFailure()
            }
        })
        setImage(ImageSource.uri(Uri.fromFile(file)))
    }

    private val gestures =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (!multiplePointers) onReaderTap(e.x / width.coerceAtLeast(1), e.y / height.coerceAtLeast(1))
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    if (!multiplePointers && isReady && scale <= minScale * 1.02f)
                        onReaderLongPress?.invoke(
                            e.x / width.coerceAtLeast(1),
                            e.y / height.coerceAtLeast(1),
                        )
                }
            },
        )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            multiplePointers = false
            startedAtMinimum = isReady && scale <= minScale * 1.02f
            startX = event.x
            startY = event.y
        }
        if (event.pointerCount > 1) multiplePointers = true
        gestures.onTouchEvent(event)
        val handled = super.onTouchEvent(event)
        // The image view normally releases its parent at a pan boundary. A paged
        // reader must retain this gesture until UP, even when the image cannot pan.
        if (onReaderSwipe != null && startedAtMinimum && !multiplePointers) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val dx = event.x - startX
                val dy = event.y - startY
                if (abs(dx) > width * 0.15f && abs(dx) > abs(dy) * 1.5f) onReaderSwipe?.invoke(dx)
            }
            if (
                event.actionMasked != MotionEvent.ACTION_UP &&
                    event.actionMasked != MotionEvent.ACTION_CANCEL
            ) {
                parent?.requestDisallowInterceptTouchEvent(true)
            }
        }
        return handled
    }
}

internal class CompatibleBitmapDecoder : com.davemorrissey.labs.subscaleview.decoder.ImageDecoder {
    override fun decode(context: Context, uri: Uri): android.graphics.Bitmap {
        try {
            return com.davemorrissey.labs.subscaleview.decoder.SkiaImageDecoder().decode(context, uri)
        } catch (_: RuntimeException) {
            // The platform bitmap decoder may not recognize a format supported by ImageFormats.
        }
        val file = File(requireNotNull(uri.path))
        val info = ImageFormats.info(file) ?: throw java.io.IOException("Unsupported image")
        return ImageFormats.region(file, android.graphics.Rect(0, 0, info.width, info.height), 1)
    }
}

internal class CompatibleRegionDecoder : com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder {
    private var file: java.io.File? = null
    private var native: com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder? = null
    override fun init(context: Context, uri: android.net.Uri): android.graphics.Point {
        val image = java.io.File(requireNotNull(uri.path))
        val decoder = com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder()
        try {
            val dimensions = ImageFormats.decode { decoder.init(context, uri) }
            native = decoder
            file = image
            return dimensions
        } catch (_: Exception) {
            if (decoder.isReady) decoder.recycle()
        }
        val info = ImageFormats.info(image) ?: throw java.io.IOException("Unsupported image")
        file = image
        return android.graphics.Point(info.width, info.height)
    }
    override fun decodeRegion(rect: android.graphics.Rect, sampleSize: Int): android.graphics.Bitmap =
        ImageFormats.decode {
            val boundedSample = boundedImageSample(rect.width(), rect.height(), sampleSize)
            native?.decodeRegion(rect, boundedSample) ?: ImageFormats.region(requireNotNull(file), rect, boundedSample)
        }
    override fun isReady() = native?.isReady() ?: (file != null)
    override fun recycle() { native?.recycle(); native = null; file = null }
}
