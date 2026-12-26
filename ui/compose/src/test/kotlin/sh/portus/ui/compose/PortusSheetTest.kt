package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import sh.portus.designsystem.compose.components.PortusSheet
import sh.portus.designsystem.compose.theme.PortusTheme

/** However a sheet is closed (its keys, a tap outside, the system's back) it slides away once. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class PortusSheetTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var value by mutableStateOf<String?>("Dentro")
    private var dismissals by mutableIntStateOf(0)

    private fun show() {
        compose.setContent {
            PortusTheme {
                PortusSheet(value, onDismissRequest = { dismissals++; value = null }) { text ->
                    Text(text, Modifier.fillMaxWidth().height(300.dp))
                }
            }
        }
        compose.waitForIdle()
    }

    private fun top(): Dp = compose.onNodeWithText("Dentro").getUnclippedBoundsInRoot().top

    private fun advance(frames: Int) = repeat(frames) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    @Test
    fun closedByAKeyItSlidesAwayWithItsContent() {
        show()
        val rest = top()
        compose.mainClock.autoAdvance = false
        value = null
        advance(frames = 5)
        assertTrue("on its way down: ${top()} from $rest", top() > rest)
        advance(frames = 30)
        compose.onNodeWithText("Dentro").assertDoesNotExist()
    }

    @Test
    fun askedForAgainOnItsWayOutItComesBack() {
        show()
        val rest = top()
        compose.mainClock.autoAdvance = false
        value = null
        advance(frames = 5)
        assertTrue("on its way down", top() > rest)
        value = "Dentro"
        advance(frames = 60)
        assertEquals(rest, top())
    }

    @Test
    fun aTapOutsideClosesItOnce() {
        show()
        compose.onNodeWithText("Dentro").performTouchInput { down(center.copy(y = -400f)); up() }
        compose.waitForIdle()
        compose.onNodeWithText("Dentro").assertDoesNotExist()
        assertEquals(1, dismissals)
    }

    @Test
    fun backClosesItOnce() {
        show()
        compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Dentro").assertDoesNotExist()
        assertEquals(1, dismissals)
    }
}
