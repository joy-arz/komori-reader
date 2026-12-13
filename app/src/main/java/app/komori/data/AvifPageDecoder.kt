package app.komori.data

import android.graphics.Bitmap
import android.graphics.Rect
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import org.aomedia.avif.android.AvifDecoder

/** Still AVIF fallback for devices without platform support for the published bitstream. */
internal object AvifPageDecoder {
    // libavif decodes the source planes before scaling the output bitmap.
    private const val MAX_SOURCE_PIXELS = 16L * 1024 * 1024
    private const val MAX_SOURCE_EDGE = 16_384

    fun info(file: File): ImageInfo? = withAvif(file) { _, info -> info }

    fun region(file: File, rect: Rect, minimumSample: Int): Bitmap? = withAvif(file) { encoded, info ->
        val sample = boundedImageSample(info.width, info.height, minimumSample)
        val width = sampledDimension(info.width, sample)
        val height = sampledDimension(info.height, sample)
        val left = (rect.left / sample).coerceIn(0, width - 1)
        val top = (rect.top / sample).coerceIn(0, height - 1)
        val right = sampledDimension(rect.right, sample).coerceIn(left + 1, width)
        val bottom = sampledDimension(rect.bottom, sample).coerceIn(top + 1, height)
        val full = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var result: Bitmap? = null
        try {
            if (AvifDecoder.decode(encoded, encoded.remaining(), full, 1)) {
                result = if (right - left == width && bottom - top == height) full
                    else Bitmap.createBitmap(full, left, top, right - left, bottom - top)
            }
            result
        } finally {
            if (result !== full) full.recycle()
        }
    }

    private fun <T> withAvif(file: File, block: (ByteBuffer, ImageInfo) -> T?): T? = try {
        file.inputStream().use { input ->
            val length = input.channel.size()
            if (length !in 16..MAX_IMAGE_BYTES) return@use null
            // Check for an ISO BMFF file type box first; cached pages have no useful extension.
            val header = ByteArray(8)
            if (input.read(header) != header.size || String(header, 4, 4, Charsets.US_ASCII) != "ftyp") return@use null
            val encoded = input.channel.map(FileChannel.MapMode.READ_ONLY, 0, length)
            if (!AvifDecoder.isAvifImage(encoded)) return@use null
            val info = AvifDecoder.Info()
            if (!AvifDecoder.getInfo(encoded, encoded.remaining(), info) ||
                info.width !in 1..MAX_SOURCE_EDGE || info.height !in 1..MAX_SOURCE_EDGE ||
                info.width.toLong() * info.height > MAX_SOURCE_PIXELS
            ) return@use null
            block(encoded, ImageInfo(info.width, info.height, "image/avif", softwareAvif = true))
        }
    } catch (_: IOException) {
        null
    } catch (_: LinkageError) {
        // An unsupported ABI/library load failure should behave like other unsupported images.
        null
    }
}
