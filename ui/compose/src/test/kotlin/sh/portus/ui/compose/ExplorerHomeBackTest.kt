package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle

/**
 * System back between screens, wired the way [PortusAppRoot] wires it: the explorer is home, its own
 * steps (folders) come first, and leaving takes two backs with a hint in between.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class ExplorerHomeBackTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private enum class Screen { HOSTS, EXPLORER, SETTINGS }

    private var screen by mutableStateOf(Screen.HOSTS)

    /** The explorer's own steps back (folders); it handles back itself while any are left. */
    private val folderSteps = mutableStateListOf<String>()

    /** True once a back reached the system, i.e. the app was left. */
    private var leftTheApp = false

    private fun launch(start: Screen, steps: List<String> = emptyList()) {
        screen = start
        folderSteps += steps
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            // Registered before the app's own handlers: what the system does when nothing takes back.
            compose.activity.onBackPressedDispatcher.addCallback { leftTheApp = true }
        }
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                val exit = rememberExplorerHomeBack(
                    onExplorer = screen == Screen.EXPLORER,
                    onGoToExplorer = { screen = Screen.EXPLORER },
                )
                Box(Modifier.fillMaxSize()) {
                    if (screen == Screen.EXPLORER) {
                        BackHandler(enabled = folderSteps.isNotEmpty()) { folderSteps.removeAt(folderSteps.lastIndex) }
                    }
                    ExitHint(exit, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        settle()
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    /** Lets Compose see the state change first, then runs [millis] of frames. */
    private fun settle(millis: Long = 400) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    private fun hintShown(): Boolean = compose.onAllNodes(hasText(EXIT_HINT_TEXT)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun backFromServersLandsOnTheExplorer() {
        launch(Screen.HOSTS)
        pressBack()
        assertEquals(Screen.EXPLORER, screen)
        assertFalse(hintShown())
        assertFalse(leftTheApp)
    }

    @Test
    fun backFromSettingsLandsOnTheExplorer() {
        launch(Screen.SETTINGS)
        pressBack()
        assertEquals(Screen.EXPLORER, screen)
        assertFalse(leftTheApp)
    }

    @Test
    fun serversThenSettingsStillGoesStraightToTheExplorer() {
        launch(Screen.HOSTS)
        screen = Screen.SETTINGS
        settle()
        pressBack()
        assertEquals(Screen.EXPLORER, screen)
    }

    @Test
    fun onTheExplorerItsFolderStepsComeFirst() {
        launch(Screen.EXPLORER, steps = listOf("/srv", "/srv/x"))
        pressBack()
        assertEquals(listOf("/srv"), folderSteps.toList())
        pressBack()
        assertTrue(folderSteps.isEmpty())
        assertFalse("folder steps never arm the exit", hintShown())
        assertEquals(Screen.EXPLORER, screen)
    }

    @Test
    fun firstBackOnTheExplorerWarnsAndTheSecondLeaves() {
        launch(Screen.EXPLORER)
        pressBack()
        compose.onNodeWithText(EXIT_HINT_TEXT).assertIsDisplayed()
        assertEquals("the explorer never hands back to another screen", Screen.EXPLORER, screen)
        assertFalse(leftTheApp)

        pressBack()
        assertTrue(leftTheApp)
    }

    @Test
    fun theWarningLapsesAfterItsWindow() {
        launch(Screen.EXPLORER)
        pressBack()
        assertTrue(hintShown())

        settle(EXIT_WINDOW_MILLIS + 400)
        assertFalse(hintShown())

        pressBack()
        assertTrue("a fresh first back warns again", hintShown())
        assertFalse(leftTheApp)
    }

    @Test
    fun leavingTheExplorerDisarmsTheExit() {
        launch(Screen.EXPLORER)
        pressBack()
        screen = Screen.HOSTS
        settle()
        assertFalse(hintShown())

        pressBack()
        assertEquals(Screen.EXPLORER, screen)
        assertFalse(leftTheApp)
        assertFalse(hintShown())
    }
}
