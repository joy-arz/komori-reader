package app.komori.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.LruCache
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Cache only viewport-sized strips, never a complete long webtoon image. */
internal object WebtoonStripCache {
    private val cache =
        object :
            LruCache<String, Bitmap>(
                minOf(8L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 32).toInt()
            ) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
            // Do not recycle on eviction: a visible composable may still hold this bitmap.
        }
    private val decode = Mutex()
    private val revisions = LruCache<String, Long>(512)

    fun revision(file: File, replacement: Long = 0L): Long {
        if (replacement != 0L) revisions.put(file.absolutePath, replacement)
        return revisions.get(file.absolutePath) ?: 0L
    }

    fun key(file: File, top: Int, bottom: Int, width: Int, revision: Long = revision(file)) =
        "${file.path}:${file.lastModified()}:${file.length()}:$top:$bottom:$width:$revision"

    fun peek(key: String): Bitmap? = cache.get(key)

    @Suppress("DEPRECATION")
    suspend fun load(
        file: File,
        top: Int,
        bottom: Int,
        sourceWidth: Int,
        displayWidth: Int,
        revision: Long = revision(file),
    ): Bitmap =
        withContext(Dispatchers.IO) {
          ReaderCacheFiles.leased(file) {
            val key = key(file, top, bottom, displayWidth, revision)
            cache.get(key)
                ?: decode.withLock {
                    cache.get(key)
                        ?: run {
                            coroutineContext.ensureActive()
                            var sample = 1
                            while (sourceWidth.toLong() / (sample * 2L) >= displayWidth.coerceAtLeast(1)) sample *= 2
                            val bitmap = app.komori.data.ImageFormats.region(file, Rect(0, top, sourceWidth, bottom), sample)
                            if (!coroutineContext.isActive) {
                                bitmap.recycle()
                                coroutineContext.ensureActive()
                            }
                            cache.put(key, bitmap)
                            bitmap
                        }
                }
          }
        }
}
