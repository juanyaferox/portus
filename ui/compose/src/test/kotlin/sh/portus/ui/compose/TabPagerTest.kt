package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle

/**
 * The three screens side by side, wired the way [PortusAppRoot] wires them: a swipe moves to the
 * neighbour in the dock's order, the dock jumps anywhere, and back still has the explorer as home.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class TabPagerTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var pages: PagerState
    private lateinit var scope: CoroutineScope
    private var swipeEnabled by mutableStateOf(true)

    /** The explorer's own steps back (folders); it handles back itself while any are left. */
    private val folderSteps = mutableStateListOf<String>()

    private fun launch(start: PortusTab) {
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                pages = rememberTabPages(start)
                scope = rememberCoroutineScope()
                rememberExplorerHomeBack(
                    onExplorer = pages.tab == PortusTab.BROWSER,
                    onGoToExplorer = { scope.launch { pages.show(PortusTab.BROWSER) } },
                )
                PortusTabPager(pages = pages, swipeEnabled = swipeEnabled, modifier = Modifier.fillMaxSize()) { tab ->
                    Box(Modifier.fillMaxSize()) { Text("pantalla ${tab.label}") }
                    if (tab == PortusTab.BROWSER) {
                        BackHandler(enabled = folderSteps.isNotEmpty()) { folderSteps.removeAt(folderSteps.lastIndex) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun swipe(towardsTheRight: Boolean) {
        compose.onRoot().performTouchInput { if (towardsTheRight) swipeLeft() else swipeRight() }
        compose.waitForIdle()
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun assertShown(tab: PortusTab) {
        assertEquals(tab, pages.tab)
        compose.onNodeWithText("pantalla ${tab.label}").assertIsDisplayed()
    }

    @Test
    fun swipingWalksTheScreensInTheDocksOrderAndStopsAtTheEnds() {
        launch(PortusTab.HOSTS)

        swipe(towardsTheRight = false)
        assertShown(PortusTab.HOSTS)

        swipe(towardsTheRight = true)
        assertShown(PortusTab.BROWSER)
        swipe(towardsTheRight = true)
        assertShown(PortusTab.SETTINGS)
        swipe(towardsTheRight = true)
        assertShown(PortusTab.SETTINGS)

        swipe(towardsTheRight = false)
        assertShown(PortusTab.BROWSER)
        swipe(towardsTheRight = false)
        assertShown(PortusTab.HOSTS)
    }

    @Test
    fun theDockStillJumpsStraightToAnyScreen() {
        launch(PortusTab.HOSTS)
        compose.runOnUiThread { scope.launch { pages.show(PortusTab.SETTINGS) } }
        compose.waitForIdle()
        assertShown(PortusTab.SETTINGS)
    }

    @Test
    fun aSwipeDoesNothingWhileSwipingIsOff() {
        launch(PortusTab.BROWSER)
        swipeEnabled = false
        compose.waitForIdle()

        swipe(towardsTheRight = true)
        assertShown(PortusTab.BROWSER)
        swipe(towardsTheRight = false)
        assertShown(PortusTab.BROWSER)
    }

    @Test
    fun afterSwipingAwayFromTheExplorerBackReturnsToItBeforeUndoingItsFolders() {
        folderSteps += listOf("/srv", "/srv/x")
        launch(PortusTab.BROWSER)

        swipe(towardsTheRight = false)
        assertShown(PortusTab.HOSTS)

        pressBack()
        assertShown(PortusTab.BROWSER)
        assertEquals("the folders wait until the explorer is back", listOf("/srv", "/srv/x"), folderSteps.toList())

        pressBack()
        assertEquals(listOf("/srv"), folderSteps.toList())
    }
}
