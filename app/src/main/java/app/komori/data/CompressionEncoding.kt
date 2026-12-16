package app.komori.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

private const val COMPRESSION_DECODE_PIXELS = 4L * 1024 * 1024
private const val JPEG_MIME = "image/jpeg"
private const val PNG_MIME = "image/png"
private const val WEBP_MIME = "image/webp"

/** Called on IO under the chapter lock; [target] is disposable, never an installed page. */
internal fun encodeSmallerPage(source: File, target: File, info: ImageInfo): Boolean {
    // Never remove or open the installed page for writing, even if passed an alias.
    if (source.canonicalFile == target.canonicalFile) return false
    var accepted = false
    try {
        if (target.exists() && !target.delete()) throw IOException("Could not clear compression scratch file")
        val sourceSize = source.length()
        if (info.animated || info.width <= 0 || info.height <= 0 ||
            info.width.toLong() * info.height > COMPRESSION_DECODE_PIXELS ||
            sourceSize !in 1..MAX_IMAGE_BYTES
        ) return false

        val lossless = when (info.mime) {
            JPEG_MIME -> {
                if (!canReencodeJpeg(source, sourceSize, info)) return false
                false
            }
            PNG_MIME -> {
                if (!canReencodePng(source, sourceSize, info)) return false
                true
            }
            else -> return false
        }
        val format: Bitmap.CompressFormat
        val expectedMime: String
        if (!lossless) {
            format = Bitmap.CompressFormat.JPEG
            expectedMime = JPEG_MIME
        } else if (Build.VERSION.SDK_INT >= 30) {
            format = Bitmap.CompressFormat.WEBP_LOSSLESS
            expectedMime = WEBP_MIME
        } else {
            format = Bitmap.CompressFormat.PNG
            expectedMime = PNG_MIME
        }

        accepted = ImageFormats.decode {
            val bitmap = decodeCompressionBitmap(source, lossless) ?: return@decode false
            try {
                if (!bitmap.matchesPage(info)) return@decode false
                val written = target.outputStream().buffered().use { output ->
                    bitmap.compress(format, if (lossless) 100 else 84, output)
                }
                if (!written || target.length() !in 1 until sourceSize) return@decode false
                val result = ImageFormats.info(target) ?: return@decode false
                if (result.animated || result.mime != expectedMime ||
                    result.width != info.width || result.height != info.height
                ) return@decode false

                // Lossless codecs may still discard RGB in fully transparent pixels.
                // Compare the unpremultiplied round trip before allowing a replacement.
                val decoded = decodeCompressionBitmap(target, lossless) ?: return@decode false
                try {
                    decoded.matchesPage(info) && (!lossless || bitmap.sameAs(decoded))
                } finally {
                    decoded.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        }
        return accepted
    } catch (_: IOException) {
        return false
    } catch (_: IllegalArgumentException) {
        return false
    } catch (_: OutOfMemoryError) {
        return false
    } finally {
        if (!accepted && target.exists() && !target.delete()) {
            throw IOException("Could not remove rejected compression scratch file")
        }
    }
}

private fun decodeCompressionBitmap(file: File, lossless: Boolean): Bitmap? =
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inScaled = false
        inPremultiplied = !lossless
    })

private fun Bitmap.matchesPage(info: ImageInfo): Boolean =
    width == info.width && height == info.height &&
        config == Bitmap.Config.ARGB_8888 && colorSpace?.isSrgb == true

private fun canReencodeJpeg(file: File, size: Long, info: ImageInfo): Boolean =
    RandomAccessFile(file, "r").use { input ->
        if (size < 4 || input.readUnsignedShort() != 0xffd8) return false
        input.seek(size - 2)
        if (input.readUnsignedShort() != 0xffd9) return false
        input.seek(2)
        var baseline = false
        var hasExif = false
        repeat(1024) {
            if (input.readUnsignedByte() != 0xff) return false
            var marker: Int
            do { marker = input.readUnsignedByte() } while (marker == 0xff)
            if (marker < 0xc0 || marker in 0xd0..0xd9) return false
            val length = input.readUnsignedShort() - 2
            val end = input.filePointer + length
            if (length < 0 || end > size - 2) return false
            when (marker) {
                0xc0 -> {
                    if (baseline || length < 6 || input.readUnsignedByte() != 8 ||
                        input.readUnsignedShort() != info.height ||
                        input.readUnsignedShort() != info.width
                    ) return false
                    val components = input.readUnsignedByte()
                    if ((components != 1 && components != 3) || length != 6 + 3 * components) return false
                    baseline = true
                }
                // Other frame modes, hierarchical JPEG and Adobe color markers.
                in 0xc1..0xcf -> if (marker != 0xc4) return false
                0xde, 0xdf, 0xee -> return false
                0xe2 -> {
                    // Android may attach its ordinary sRGB ICC profile on encode.
                    // Accept only ICC here, never an MPF (multi-picture) payload.
                    // The full decoder still has to identify the colors as sRGB.
                    if (length < 14) return false
                    val header = ByteArray(12).also(input::readFully)
                    if (!header.contentEquals("ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII))) return false
                }
                0xe1 -> {
                    // Unknown APP1 metadata (e.g. XMP) may also carry display transforms.
                    if (hasExif || length < 6 || input.readInt() != 0x45786966 ||
                        input.readUnsignedShort() != 0
                    ) return false
                    hasExif = true
                }
                0xda -> {
                    if (!baseline) return false
                    if (!hasExif) return true
                    val exif = ExifInterface(file.path)
                    val orientation = exif.getAttribute(ExifInterface.TAG_ORIENTATION)
                    val color = exif.getAttribute(ExifInterface.TAG_COLOR_SPACE)
                    return (orientation == null || orientation == "0" || orientation == "1") &&
                        (color == null || color == "1")
                }
            }
            input.seek(end)
        }
        false
    }

private fun canReencodePng(file: File, size: Long, info: ImageInfo): Boolean =
    RandomAccessFile(file, "r").use { input ->
        if (input.readLong() != 0x89504e470d0a1a0aUL.toLong() ||
            input.readInt() != 13 || input.readInt() != 0x49484452 || // IHDR
            input.readInt() != info.width || input.readInt() != info.height ||
            input.readUnsignedByte() > 8 // ARGB_8888 cannot represent all 16-bit samples.
        ) return false
        input.seek(33) // signature + IHDR including its CRC
        var hasImageData = false
        var hasSrgb = false
        var hasColorTransform = false
        repeat(16_384) {
            val length = input.readInt()
            val type = input.readInt()
            val end = input.filePointer + length + 4 // payload and CRC
            if (length < 0 || end > size) return false
            when (type) {
                // Scan through IDAT as EXIF can also follow the image data.
                // acTL before IDAT announces APNG; skip malformed animation chunks too.
                0x6163544c, 0x6663544c, 0x66644154, // acTL, fcTL, fdAT
                0x65584966, 0x69434350, 0x63494350, // eXIf, iCCP, cICP
                0x6d444376, 0x634c4c69 -> return false // mDCv, cLLi
                0x73524742 -> hasSrgb = true // sRGB takes precedence over gAMA/cHRM
                0x67414d41, 0x6348524d -> hasColorTransform = true // gAMA, cHRM
                0x49444154 -> hasImageData = true // IDAT
                0x49454e44 -> return length == 0 && end == size && hasImageData &&
                    (hasSrgb || !hasColorTransform) // IEND
            }
            input.seek(end)
        }
        false
    }
