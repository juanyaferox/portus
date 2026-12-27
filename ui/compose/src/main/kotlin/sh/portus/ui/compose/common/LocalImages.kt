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
import kotlin.math.min
import kotlin.math.sqrt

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

/** Decodes a full image for the viewer, off the main thread. */
@Composable
fun rememberViewerImage(path: String): State<LocalImageState> =
    produceState<LocalImageState>(initialValue = LocalImageState.Loading, path) {
        value = withContext(Dispatchers.IO) {
            runCatching { decodeForViewer(path) }.getOrNull()
                ?.let { LocalImageState.Ready(it.asImageBitmap()) }
                ?: LocalImageState.Failed
        }
    }

/** Enough for a photo, whole on screen and zoomed in. */
private const val VIEWER_LONG_SIDE = 2_560

/** The short side of a long screenshot or a panorama is as wide as the sharpest phone screen: it is read along it. */
private const val VIEWER_SHORT_SIDE = 1_440

/** 64 MB decoded; a canvas refuses to draw over 100 MB. */
private const val MAX_VIEWER_PIXELS = 16 * 1024 * 1024

/** The part of its size an image is decoded at: what a screen can show of it, within the memory budget. */
private fun viewerScale(width: Int, height: Int): Float {
    val wanted = max(VIEWER_LONG_SIDE.toFloat() / max(width, height), VIEWER_SHORT_SIDE.toFloat() / min(width, height))
    val affordable = sqrt(MAX_VIEWER_PIXELS / (width.toFloat() * height))
    return minOf(1f, wanted, affordable)
}

internal fun decodeForViewer(path: String): Bitmap? {
    val file = File(path)
    if (!file.isFile) return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        runCatching {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = viewerScale(w, h)
                if (scale < 1f) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
    }
    // Android 8 does not draw a bitmap longer than a GPU texture: only the long side counts.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= VIEWER_LONG_SIDE) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}
