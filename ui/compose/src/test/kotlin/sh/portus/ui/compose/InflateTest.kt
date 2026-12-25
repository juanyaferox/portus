package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.PortusInflate

/**
 * The upload key's way in and out, as drawn: it waits a beat, inflates from a point as a growing
 * circle until its whole (square) shape shows, and deflates back to nothing when it goes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class InflateTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var shown by mutableStateOf(false)

    /** What a frame shows of the key: how many of its pixels, how wide they spread, and how much of their box they fill. */
    private data class Drawn(val pixels: Int, val width: Int, val fill: Float)

    private fun launch() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                PortusInflate(visible = shown, modifier = Modifier.align(Alignment.Center)) {
                    Box(Modifier.size(64.dp).background(Color.Red).testTag("key"))
                }
            }
        }
        frames(0)
    }

    private fun frames(millis: Long) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    private fun drawn(): Drawn {
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var count = 0
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = -1; var maxY = -1
        px.forEachIndexed { i, c ->
            val red = (c shr 16) and 0xFF > 200 && (c shr 8) and 0xFF < 60 && c and 0xFF < 60
            if (red) {
                count++
                val x = i % bitmap.width
                val y = i / bitmap.width
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
        }
        if (count == 0) return Drawn(0, 0, 0f)
        return Drawn(count, maxX - minX + 1, count.toFloat() / ((maxX - minX + 1) * (maxY - minY + 1)))
    }

    /** 64 dp at xxhdpi. */
    private val side = 192
    private val fullKey = side * side

    @Test
    fun itWaitsABeatThenInflatesAsACircleUntilTheWholeShapeShows() {
        launch()
        assertEquals("hidden: nothing drawn", 0, drawn().pixels)

        shown = true
        frames(60)
        assertEquals("still waiting for the dock to settle", 0, drawn().pixels)

        val inflating = List(20) { frames(16); drawn() }
        assertTrue("it grows: $inflating", inflating.first().pixels < fullKey / 4 && inflating.last().pixels > fullKey / 2)
        // Big enough to measure, and still narrower than the square, so only the circle can be cut.
        val measurable = inflating.filter { it.pixels >= 400 && it.width <= side * 2 / 3 }
        assertTrue("some frames of it growing: $inflating", measurable.isNotEmpty())
        measurable.forEach { assertTrue("a circle fills π/4 of its box: $it", it.fill in 0.72f..0.84f) }

        frames(900)
        val settled = drawn()
        assertTrue("the whole key once settled: $settled", settled.pixels >= fullKey * 97 / 100)
        assertTrue("its own square shape, not a circle: $settled", settled.fill > 0.97f)
    }

    @Test
    fun goingAwayItDeflatesToNothingQuickly() {
        shown = true
        launch()
        frames(1_000)
        assertTrue(drawn().pixels >= fullKey * 97 / 100)

        shown = false
        frames(80)
        val deflating = drawn()
        assertTrue("shrinking: $deflating", deflating.pixels in 1 until fullKey * 3 / 4)

        frames(200)
        assertEquals("gone within a fifth of a second", 0, drawn().pixels)
        compose.onAllNodes(hasTestTag("key")).assertCountEquals(0)
    }
}
