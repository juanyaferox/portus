package sh.portus.ui.compose.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * In-memory cache of decoded thumbnails so scrolling a photo folder never decodes the same file
 * twice. A thumbnail is about 1.4 MB decoded (512 px on its short side), so the budget is a slice
 * of the heap: a sixth of it, between 24 and 96 MB.
 */
private object ThumbnailMemoryCache {
    private val budgetBytes = (Runtime.getRuntime().maxMemory() / 6).coerceIn(24L shl 20, 96L shl 20).toInt()
    private val cache = object : LruCache<String, ImageBitmap>(budgetBytes) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun get(path: String): ImageBitmap? = cache.get(path)
    fun put(path: String, bitmap: ImageBitmap) {
        cache.put(path, bitmap)
    }
}

/** Decodes a cached thumbnail off the main thread (null while loading or when it fails). */
@Composable
fun rememberThumbnail(path: String?): State<ImageBitmap?> =
    produceState(initialValue = path?.let(ThumbnailMemoryCache::get), path) {
        if (path == null) {
            value = null
            return@produceState
        }
        ThumbnailMemoryCache.get(path)?.let {
            value = it
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
        }?.also { ThumbnailMemoryCache.put(path, it) }
    }

sealed interface LocalImageState {
    data object Loading : LocalImageState
    data class Ready(val bitmap: ImageBitmap) : LocalImageState
    data object Failed : LocalImageState
}

/**
 * Decodes a full image for the viewer, downsampled to at most [maxDimensionPx] on the longest side
 * (keeps memory bounded on 50 MP photos while staying sharp when zoomed).
 */
@Composable
fun rememberViewerImage(path: String, maxDimensionPx: Int): State<LocalImageState> =
    produceState<LocalImageState>(initialValue = LocalImageState.Loading, path, maxDimensionPx) {
        value = withContext(Dispatchers.IO) {
            runCatching { decodeForViewer(path, maxDimensionPx) }.getOrNull()
                ?.let { LocalImageState.Ready(it.asImageBitmap()) }
                ?: LocalImageState.Failed
        }
    }

private fun decodeForViewer(path: String, maxDim: Int): Bitmap? {
    val file = File(path)
    if (!file.isFile) return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        runCatching {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = max(w, h).toFloat() / maxDim
                if (scale > 1f) {
                    decoder.setTargetSize((w / scale).roundToInt().coerceAtLeast(1), (h / scale).roundToInt().coerceAtLeast(1))
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}
