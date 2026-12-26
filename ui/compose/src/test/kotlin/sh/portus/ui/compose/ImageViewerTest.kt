package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.viewer.MediaKind
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.presentation.viewer.ViewerPhoto
import sh.portus.ui.compose.common.decodeForViewer
import sh.portus.ui.compose.viewer.ViewerScreen

/** An image of the viewer: how much of it is decoded and where the fingers take it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w384dp-h832dp-mdpi")
class ImageViewerTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    /** A blue image with a red square of [side] px around ([x], [y]). */
    private fun imageFile(width: Int, height: Int, x: Float = 0f, y: Float = 0f, side: Float = 0f): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        Canvas(bitmap).drawRect(x - side / 2, y - side / 2, x + side / 2, y + side / 2, Paint().apply { color = Color.RED })
        return folder.newFile("image.png").apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun show(file: File) {
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize()) {
                    ViewerScreen(
                        content = ViewerContentUi.Media(
                            hostId = "h1", remotePath = "/srv/image.png", fileName = "image.png", kind = MediaKind.IMAGE,
                            sizeLabel = "1 KB", mimeType = "image/png", localPath = file.path,
                        ),
                        onIntent = {},
                        scrollRequests = emptyFlow(),
                    )
                }
            }
        }
        compose.waitUntil(10_000) { redSquare() != null }
    }

    /** Where the red square is on screen: its centre and its width. */
    private fun redSquare(): Pair<Offset, Int>? {
        val root = compose.activity.window.decorView
        val screen = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { root.draw(Canvas(screen)) }
        val red = (0 until screen.width * screen.height).filter {
            screen.getPixel(it % screen.width, it / screen.width).let { p -> Color.red(p) > 200 && Color.blue(p) < 60 && Color.green(p) < 60 }
        }
        if (red.isEmpty()) return null
        val xs = red.map { it % screen.width }
        val ys = red.map { it / screen.width }
        return Offset((xs.min() + xs.max()) / 2f, (ys.min() + ys.max()) / 2f) to xs.max() - xs.min() + 1
    }

    private fun assertClose(expected: Offset, actual: Offset) =
        assertTrue("expected around $expected, was $actual", (expected - actual).getDistance() < 6f)

    @Test
    fun aDoubleTapZoomsAtTheFingerAndBack() {
        show(imageFile(400, 800, x = 100f, y = 200f, side = 20f))
        val (before, width) = redSquare()!!
        compose.onRoot().performTouchInput { doubleClick(before) }
        compose.waitForIdle()
        val (zoomed, zoomedWidth) = redSquare()!!
        assertTrue("$width px became $zoomedWidth", zoomedWidth > width * 2)
        assertClose(before, zoomed)
        compose.onRoot().performTouchInput { doubleClick(zoomed) }
        compose.waitForIdle()
        assertClose(before, redSquare()!!.first)
        assertTrue(abs(redSquare()!!.second - width) <= 1)
    }

    @Test
    fun aPinchZoomsBetweenTheFingers() {
        show(imageFile(400, 800, x = 100f, y = 200f, side = 20f))
        val (before, width) = redSquare()!!
        compose.onRoot().performTouchInput {
            pinch(before - Offset(20f, 0f), before - Offset(70f, 0f), before + Offset(20f, 0f), before + Offset(70f, 0f))
        }
        compose.waitForIdle()
        val (zoomed, zoomedWidth) = redSquare()!!
        assertTrue("$width px became $zoomedWidth", zoomedWidth > width * 2)
        assertClose(before, zoomed)
    }

    @Test
    fun aDoubleTapFillsTheWidthWithALongScreenshot() {
        show(imageFile(400, 8_000, x = 200f, y = 4_000f, side = 400f))
        assertTrue("fitted whole: ${redSquare()!!.second} px", redSquare()!!.second < 60)
        compose.onRoot().performTouchInput { doubleClick(redSquare()!!.first) }
        compose.waitForIdle()
        assertTrue("${redSquare()!!.second} px of 384", redSquare()!!.second >= 380)
    }

    /** Three photos of a folder as the store hands them over; [ready]: already on the phone. */
    private fun showPhotos(ready: Boolean = true): () -> ViewerContentUi.Media {
        val file = imageFile(400, 800, x = 200f, y = 400f, side = 20f)
        val photos = listOf("a.jpg", "b.jpg", "c.jpg").map {
            ViewerPhoto("/srv/fotos/$it", it, 1_024L, thumbnailPath = file.path, localPath = file.path.takeIf { ready })
        }
        fun at(index: Int) = ViewerContentUi.Media(
            hostId = "h1", remotePath = photos[index].remotePath, fileName = photos[index].fileName, kind = MediaKind.IMAGE,
            sizeLabel = "1 KB", mimeType = "image/jpeg", localPath = photos[index].localPath, photos = photos,
        )
        var content by mutableStateOf(at(0))
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize()) {
                    ViewerScreen(
                        content = content,
                        onIntent = { if (it is ViewerIntent.ShowPhoto) content = at(it.index) },
                        scrollRequests = emptyFlow(),
                    )
                }
            }
        }
        compose.waitUntil(10_000) { redSquare() != null }
        return { content }
    }

    @Test
    fun aSwipeGoesToTheNextPhotoAndBack() {
        val shown = showPhotos()
        compose.onNodeWithText("1/3 · 1 KB", substring = true).assertExists()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals("b.jpg", shown().fileName)
        compose.onNodeWithText("2/3 · 1 KB", substring = true).assertExists()
        compose.onRoot().performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals("a.jpg", shown().fileName)
    }

    @Test
    fun aZoomedPhotoMovesUnderTheFingerInsteadOfGivingWayToTheNext() {
        val shown = showPhotos()
        compose.onRoot().performTouchInput { doubleClick(redSquare()!!.first) }
        compose.waitForIdle()
        val (zoomed, _) = redSquare()!!
        compose.onRoot().performTouchInput { swipe(zoomed, zoomed - Offset(100f, 0f)) }
        compose.waitForIdle()
        assertEquals("a.jpg", shown().fileName)
        assertTrue("it moved from $zoomed to ${redSquare()!!.first}", redSquare()!!.first.x < zoomed.x - 60f)

        compose.onRoot().performTouchInput { doubleClick(redSquare()!!.first) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals("at its own size the swipe changes photo again", "b.jpg", shown().fileName)
    }

    @Test
    fun theThumbnailStandsInWhileThePhotoLoads() {
        showPhotos(ready = false)
        assertTrue(redSquare() != null)
    }

    @Test
    fun longImagesKeepTheDetailOfTheirShortSide() {
        fun decoded(width: Int, height: Int): Pair<Int, Int> {
            val bitmap = decodeForViewer(imageFile(width, height).path)!!
            return (bitmap.width to bitmap.height).also { folder.root.listFiles()!!.forEach(File::delete) }
        }
        assertEquals("a long screenshot", 1080 to 12_000, decoded(1080, 12_000))
        assertEquals("a panorama", 10_000 to 1_200, decoded(10_000, 1_200))
        assertEquals("a photo is cut down to what a screen shows", 2_560 to 1_920, decoded(4_000, 3_000))
        val (width, height) = decoded(3_000, 20_000)
        assertTrue("$width × $height is over the budget", width * height <= 16 * 1024 * 1024 && width > 1_000)
    }
}
