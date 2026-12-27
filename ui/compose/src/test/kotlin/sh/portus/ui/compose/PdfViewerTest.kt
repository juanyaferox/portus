package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.viewer.MediaKind
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.ui.compose.viewer.ViewerScreen

/** What the viewer asks of Android's PDF renderer, which draws nothing on the test machine. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w384dp-h832dp-mdpi", shadows = [PdfViewerTest.Renderer::class, PdfViewerTest.Page::class])
class PdfViewerTest {

    /** The document of each test: its pages, and what the viewer did with it. */
    private object Pdf {
        var pageCount = 1
        var pageSize = Point(595, 842)
        var opening = CountDownLatch(0)
        val openedPages = CopyOnWriteArrayList<Int>()
        val drawn = CopyOnWriteArrayList<Bitmap>()
        val created = AtomicLong()
        val closed = CopyOnWriteArrayList<Long>()
    }

    @Implements(PdfRenderer::class)
    @Suppress("unused", "UNUSED_PARAMETER")
    class Renderer {
        companion object {
            @JvmStatic
            @Implementation
            fun nativeCreate(fd: Int, size: Long): Long {
                Pdf.opening.await(10, TimeUnit.SECONDS)
                return Pdf.created.incrementAndGet()
            }

            @JvmStatic
            @Implementation
            fun nativeGetPageCount(document: Long): Int = Pdf.pageCount

            @JvmStatic
            @Implementation
            fun nativeOpenPageAndGetSize(document: Long, index: Int, size: Point): Long {
                Pdf.openedPages += index
                size.set(Pdf.pageSize.x, Pdf.pageSize.y)
                return 1L
            }

            @JvmStatic
            @Implementation
            fun nativeClose(document: Long) {
                Pdf.closed += document
            }
        }
    }

    @Implements(PdfRenderer.Page::class)
    @Suppress("unused", "UNUSED_PARAMETER")
    class Page {
        @Implementation
        fun render(destination: Bitmap, clip: Rect?, transform: Matrix?, mode: Int) {
            Pdf.drawn += destination
        }
    }

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private var open by mutableStateOf(true)

    private fun show(pageCount: Int, pageSize: Point, opening: CountDownLatch = CountDownLatch(0)) {
        Pdf.pageCount = pageCount
        Pdf.pageSize = pageSize
        Pdf.opening = opening
        val file = folder.newFile("book.pdf")
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize()) {
                    if (open) ViewerScreen(
                        content = ViewerContentUi.Media(
                            hostId = "h1", remotePath = "/srv/book.pdf", fileName = "book.pdf", kind = MediaKind.PDF,
                            sizeLabel = "1 KB", mimeType = "application/pdf", localPath = file.path,
                        ),
                        onIntent = {},
                        scrollRequests = emptyFlow(),
                    )
                }
            }
        }
    }

    @After
    fun forgetThePdf() {
        Pdf.openedPages.clear()
        Pdf.drawn.clear()
    }

    @Test
    fun aBookOpensWithoutMeasuringAllItsPages() {
        show(pageCount = 500, pageSize = Point(595, 842))
        compose.waitUntil(10_000) { Pdf.drawn.isNotEmpty() }
        compose.onNode(hasText("1 / 500")).assertExists()
        assertTrue("${Pdf.openedPages.distinct().size} pages opened", Pdf.openedPages.distinct().size < 10)
    }

    @Test
    fun aVeryTallPageFitsInWhatACanvasDraws() {
        show(pageCount = 1, pageSize = Point(100, 14_400))
        compose.waitUntil(10_000) { Pdf.drawn.isNotEmpty() }
        val page = Pdf.drawn.first()
        assertTrue("${page.byteCount shr 20} MB", page.byteCount <= 64 shl 20)
        assertTrue("${page.width} × ${page.height} is still 1 to 144", page.height / page.width in 135..150)
    }

    @Test
    fun leavingWhileThePdfOpensClosesIt() {
        val opening = CountDownLatch(1)
        show(pageCount = 1, pageSize = Point(595, 842), opening = opening)
        compose.waitForIdle()
        compose.runOnUiThread { open = false }
        compose.waitForIdle()
        val document = Pdf.created.get() + 1
        opening.countDown()
        compose.waitUntil("the PDF to be closed", 5_000) { document in Pdf.closed }
        assertTrue("${Pdf.openedPages.size} pages opened", Pdf.openedPages.isEmpty())
    }
}
