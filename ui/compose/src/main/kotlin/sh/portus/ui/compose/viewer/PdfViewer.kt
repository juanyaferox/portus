package sh.portus.ui.compose.viewer

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** Page size in PDF points (1/72 inch). */
private data class PdfPageSize(val width: Int, val height: Int)

/**
 * A PDF opened with the platform [PdfRenderer]. The renderer is not thread-safe and allows one open
 * page at a time, so every call (open, render, close) runs on the document's own single thread.
 */
private class PdfDocument private constructor(
    private val renderer: PdfRenderer,
    private val fd: ParcelFileDescriptor,
    private val thread: ExecutorCoroutineDispatcher,
) {
    val pageCount: Int = renderer.pageCount

    suspend fun pageSize(index: Int): PdfPageSize = withContext(thread) {
        val page = renderer.openPage(index)
        try {
            PdfPageSize(page.width.coerceAtLeast(1), page.height.coerceAtLeast(1))
        } finally {
            page.close()
        }
    }

    suspend fun render(index: Int, size: IntSize): Bitmap = withContext(thread) {
        val page = renderer.openPage(index)
        try {
            createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(android.graphics.Color.WHITE) // pages are transparent by default
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        } finally {
            page.close()
        }
    }

    /** Queued behind any render in flight, so the renderer is never closed while drawing. */
    fun close() {
        thread.executor.execute {
            runCatching { renderer.close() }
            runCatching { fd.close() }
        }
        thread.close()
    }

    companion object {
        suspend fun open(path: String): PdfDocument {
            val thread = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "portus-pdf").apply { isDaemon = true }
            }.asCoroutineDispatcher()
            var opened: PdfDocument? = null
            try {
                return withContext(thread) {
                    val fd = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
                    try {
                        PdfDocument(PdfRenderer(fd), fd, thread).also { opened = it }
                    } catch (t: Throwable) {
                        fd.close()
                        throw t
                    }
                }
            } catch (t: Throwable) {
                // The viewer was closed while the document opened: nobody else will close it.
                opened?.close() ?: thread.close()
                throw t
            }
        }
    }
}

private sealed interface PdfLoad {
    data object Loading : PdfLoad
    data class Ready(val document: PdfDocument, val firstPage: PdfPageSize) : PdfLoad
    data class Failed(val passwordProtected: Boolean) : PdfLoad
}

/** Widest bitmap rendered for a page; beyond this, zooming scales the bitmap (memory stays bounded). */
private const val MAX_RENDER_WIDTH_PX = 2048
private const val MAX_ZOOM = 4f

/** 64 MB drawn: a canvas refuses a bitmap over 100 MB, and a web page saved as one tall page asks for more. */
private const val MAX_RENDER_PIXELS = 16 * 1024 * 1024

/** The bitmap of a page [widthPx] wide, smaller when the page is so tall that it would not fit in memory. */
private fun PdfPageSize.renderedAt(widthPx: Int): IntSize {
    val heightPx = widthPx.toFloat() * height / width
    val shrink = min(1f, sqrt(MAX_RENDER_PIXELS / (widthPx * heightPx)))
    return IntSize((widthPx * shrink).toInt().coerceAtLeast(1), (heightPx * shrink).toInt().coerceAtLeast(1))
}

/** Pages of a downloaded PDF: vertical scroll, pinch / double-tap zoom and a page indicator. */
@Composable
internal fun PdfDocumentView(path: String, onOpenExternally: () -> Unit) {
    val load by produceState<PdfLoad>(PdfLoad.Loading, path) {
        val document = try {
            PdfDocument.open(path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            value = PdfLoad.Failed(passwordProtected = true)
            return@produceState
        } catch (e: Throwable) {
            value = PdfLoad.Failed(passwordProtected = false)
            return@produceState
        }
        try {
            value = PdfLoad.Ready(document, document.pageSize(0))
        } catch (e: CancellationException) {
            document.close()
            throw e
        } catch (e: Throwable) {
            document.close()
            value = PdfLoad.Failed(passwordProtected = false)
            return@produceState
        }
        awaitDispose { document.close() }
    }

    when (val state = load) {
        PdfLoad.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = PortusThemeTokens.colors.accent)
        }
        is PdfLoad.Failed -> CenteredMessage(
            title = if (state.passwordProtected) "PDF protegido con contraseña" else "No se pudo abrir el PDF",
            detail = if (state.passwordProtected) {
                "Ábrelo con otra app para introducir la contraseña."
            } else {
                "El archivo está dañado o usa funciones que Android no puede mostrar."
            },
            primaryLabel = "Abrir con otra app",
            onPrimary = onOpenExternally,
        )
        is PdfLoad.Ready -> PdfPages(document = state.document, firstPage = state.firstPage)
    }
}

@Composable
private fun PdfPages(document: PdfDocument, firstPage: PdfPageSize) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val density = LocalDensity.current
    val cache = remember(document) {
        val budget = (Runtime.getRuntime().maxMemory() / 5).coerceAtMost(96L * 1024 * 1024).toInt()
        object : LruCache<Int, Bitmap>(budget) {
            override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
        }
    }
    // Each page is measured when it comes up; until then it takes the room of the first one.
    val pageSizes = remember(document) { mutableStateMapOf(0 to firstPage) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val listState = rememberLazyListState()
    val horizontal = rememberScrollState()
    val scope = rememberCoroutineScope()

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(colors.canvas)) {
        val viewportWidthPx = constraints.maxWidth.coerceAtLeast(1)
        val pageWidthPx = (viewportWidthPx * zoom).roundToInt()
        val pageWidthDp = with(density) { pageWidthPx.toDp() }

        fun zoomTo(target: Float, focusX: Float) {
            val newZoom = target.coerceIn(1f, MAX_ZOOM)
            val ratio = newZoom / zoom
            if (ratio == 1f) return
            // Keep the point under the fingers in place horizontally while the pages grow or shrink.
            val newScroll = ((horizontal.value + focusX) * ratio - focusX).roundToInt()
            val first = listState.firstVisibleItemIndex
            val firstOffset = (listState.firstVisibleItemScrollOffset * ratio).roundToInt()
            zoom = newZoom
            scope.launch {
                horizontal.scrollTo(newScroll.coerceAtLeast(0))
                listState.scrollToItem(first, firstOffset)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pinchToZoom { factor, centroid -> zoomTo(zoom * factor, centroid.x) }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { pos -> zoomTo(if (zoom > 1.01f) 1f else 2f, pos.x) })
                }
                .horizontalScroll(horizontal, enabled = zoom > 1f),
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .width(pageWidthDp)
                    .fillMaxHeight(),
            ) {
                items(count = document.pageCount, key = { it }) { index ->
                    PdfPageImage(
                        document = document,
                        index = index,
                        page = pageSizes[index] ?: firstPage,
                        measure = { pageSizes.getOrPut(index) { document.pageSize(index) } },
                        renderWidthPx = (pageWidthPx - with(density) { 24.dp.roundToPx() })
                            .coerceIn(1, MAX_RENDER_WIDTH_PX),
                        cache = cache,
                    )
                }
            }
        }

        val currentPage by remember { derivedStateOf { listState.firstVisibleItemIndex + 1 } }
        Text(
            text = "$currentPage / ${document.pageCount}",
            style = mono.meta,
            color = colors.textPrimary,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp)
                .background(colors.surfaceElevated.copy(alpha = 0.92f), RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun PdfPageImage(
    document: PdfDocument,
    index: Int,
    page: PdfPageSize,
    measure: suspend () -> PdfPageSize,
    renderWidthPx: Int,
    cache: LruCache<Int, Bitmap>,
) {
    val colors = PortusThemeTokens.colors
    // Shows whatever is cached for the page (maybe at another zoom) while the right size renders.
    val bitmap by produceState(initialValue = cache.get(index), index, renderWidthPx) {
        val cached = cache.get(index)
        val rendered = try {
            val size = measure().renderedAt(renderWidthPx)
            if (cached != null && cached.width == size.width) {
                value = cached
                return@produceState
            }
            if (cached != null) delay(140) // pinch in progress: wait for the size to settle
            document.render(index, size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@produceState // keep the placeholder; the page stays readable in other apps
        }
        cache.put(index, rendered)
        value = rendered
    }
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .aspectRatio(page.width.toFloat() / page.height.toFloat())
            .background(Color.White, RoundedCornerShape(2.dp)),
    ) {
        if (image != null) {
            Image(bitmap = image, contentDescription = "Página ${index + 1}", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        } else {
            CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
        }
    }
}

/**
 * Two-finger pinch reported as a zoom factor around the fingers' centroid. Watches the Initial pass
 * and consumes pinch moves so the page list doesn't scroll under the zoom; one finger still scrolls.
 */
private fun Modifier.pinchToZoom(onZoom: (factor: Float, centroid: Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                val factor = event.calculateZoom()
                if (factor != 1f) onZoom(factor, event.calculateCentroid(useCurrent = true))
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}
