package app.komori.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.os.Build
import java.io.File
import java.io.IOException

private const val DECODE_PIXELS = 4L * 1024 * 1024

internal fun sampledDimension(size: Int, sample: Int): Int = ((size.toLong() + sample - 1) / sample).toInt()

internal fun boundedImageSample(width: Int, height: Int, minimumSample: Int): Int {
    var sample = minimumSample.coerceIn(1, 1 shl 30)
    while (sampledDimension(width, sample).toLong() * sampledDimension(height, sample) > DECODE_PIXELS) {
        sample = (sample.toLong() * 2).coerceAtMost(1L shl 30).toInt()
    }
    return sample
}

internal data class ImageInfo(
    val width: Int,
    val height: Int,
    val mime: String,
    val animated: Boolean = false,
    val softwareAvif: Boolean = false,
) {
    val canAnimate: Boolean get() = animated && width.toLong() * height <= 4L * 1024 * 1024
}

internal object ImageFormats {
    // Paged tiles and Webtoon strips can compete during a mode change. Serialize their
    // native working buffers too, not just publication into the strip bitmap cache.
    private val decodeLock = Any()
    fun <T> decode(block: () -> T): T = synchronized(decodeLock, block)

    fun info(file: File): ImageInfo? {
        if (!file.isFile || file.length() !in 1..MAX_IMAGE_BYTES) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth > 0 && options.outHeight > 0) {
            val mime = options.outMimeType.orEmpty()
            val animated = mime == "image/gif" || mime == "image/webp" && file.inputStream().use {
                val header = ByteArray(21)
                it.read(header) == 21 && String(header, 12, 4, Charsets.US_ASCII) == "VP8X" && header[20].toInt() and 2 != 0
            }
            return ImageInfo(options.outWidth, options.outHeight, mime, animated)
        }
        return platformInfo(file) ?: decode { AvifPageDecoder.info(file) }
    }

    private fun platformInfo(file: File): ImageInfo? {
        if (Build.VERSION.SDK_INT < 28) return null
        return try {
            var result: ImageInfo? = null
            decode {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    result = ImageInfo(info.size.width, info.size.height, info.mimeType, info.isAnimated)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSize(1, 1)
                }.recycle()
            }
            result
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    /** Keep normal long pages tiled; fallback decodes are bounded, including on API 26. */
    @Suppress("DEPRECATION")
    fun region(file: File, rect: Rect, sample: Int): Bitmap = decode {
        val regionSample = boundedImageSample(rect.width(), rect.height(), sample)
        val native = try { BitmapRegionDecoder.newInstance(file.path, false) } catch (_: IOException) { null }
        if (native != null) {
            try {
                native.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = regionSample })
                    ?.let { return@decode it }
            } finally { native.recycle() }
        }
        fallbackRegion(file, rect, regionSample)
    }

    private fun fallbackRegion(file: File, rect: Rect, sample: Int): Bitmap {
        val info = info(file) ?: throw IOException("Unsupported or damaged image on this device")
        // On API 28+ cropping does not imply that the decoder only works on the crop.
        // Limit the full target size before requesting even a very small slice.
        val boundedSample = boundedImageSample(info.width, info.height, sample)
        if (info.softwareAvif) return AvifPageDecoder.region(file, rect, boundedSample)
            ?: throw IOException("Unsupported or damaged image on this device")
        fun crop(width: Int, height: Int): Rect {
            val left = (rect.left / boundedSample).coerceIn(0, width - 1)
            val top = (rect.top / boundedSample).coerceIn(0, height - 1)
            return Rect(left, top, sampledDimension(rect.right, boundedSample).coerceIn(left + 1, width),
                sampledDimension(rect.bottom, boundedSample).coerceIn(top + 1, height))
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val width = sampledDimension(info.width, boundedSample)
                    val height = sampledDimension(info.height, boundedSample)
                    decoder.setTargetSize(width, height)
                    decoder.crop = crop(width, height)
                }
            } catch (e: IOException) {
                return AvifPageDecoder.region(file, rect, boundedSample) ?: throw e
            } catch (e: IllegalArgumentException) {
                return AvifPageDecoder.region(file, rect, boundedSample) ?: throw e
            }
        }
        val full = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = boundedSample })
            ?: return AvifPageDecoder.region(file, rect, boundedSample)
            ?: throw IOException("Unsupported or damaged image on this device")
        val crop = crop(full.width, full.height)
        if (crop.width() == full.width && crop.height() == full.height) return full
        try {
            return Bitmap.createBitmap(full, crop.left, crop.top, crop.width(), crop.height())
        } finally { full.recycle() }
    }

    fun exportExtension(mime: String): String? = when (mime) {
        "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/webp" -> "webp"; "image/gif" -> "gif"
        "image/avif" -> "avif"; "image/heif", "image/heic" -> "heic"; "image/bmp", "image/x-ms-bmp" -> "bmp"
        else -> null
    }
}
