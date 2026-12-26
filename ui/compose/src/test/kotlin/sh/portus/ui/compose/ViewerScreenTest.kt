package sh.portus.ui.compose

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerEffect
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.presentation.viewer.ViewerStore
import sh.portus.presentation.viewer.ViewerWindow
import sh.portus.ui.compose.viewer.ViewerScreen

/** Moving through a text file: where a search and its results leave the reader. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class ViewerScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val intents = mutableListOf<ViewerIntent>()
    private val scrollRequests = MutableSharedFlow<ViewerEffect.ScrollToLine>(extraBufferCapacity = 8)
    private var content by mutableStateOf(text(""))

    private fun text(body: String) = ViewerContentUi.Text(
        hostId = "h1",
        remotePath = "/srv/notes.txt",
        fileName = "notes.txt",
        isLoading = false,
        lines = ViewerStore.splitDisplayLines(body),
    )

    private fun show(shown: ViewerContentUi.Text) {
        content = shown
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize()) { ViewerScreen(content, onIntent = { intents += it }, scrollRequests = scrollRequests) }
            }
        }
        compose.waitForIdle()
    }

    private fun scrollTo(line: Int, column: Int) {
        compose.runOnIdle { scrollRequests.tryEmit(ViewerEffect.ScrollToLine(line, column)) }
        compose.waitForIdle()
    }

    /** Where [word] is drawn, once found in the line that holds it. */
    private fun boundsOf(word: String): Rect {
        val node = compose.onNodeWithText(word, substring = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts) }
        val start = layouts.single().layoutInput.text.text.indexOf(word)
        return layouts.single().getBoundingBox(start).translate(node.positionInRoot)
    }

    private fun assertOnScreen(word: String) {
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val bounds = boundsOf(word)
        assertTrue("$word at $bounds is out of $screen", screen.contains(bounds.topLeft) && screen.contains(bounds.bottomRight))
    }

    @Test
    fun aMatchDeepInsideALongWrappedLineIsOnScreen() {
        val long = "word ".repeat(380)
        show(text(List(20) { long }.joinToString("\n") + "\n" + long + "needle"))
        scrollTo(line = 20, column = long.length)
        assertOnScreen("needle")
    }

    @Test
    fun aMatchFarToTheRightIsOnScreenWithoutLineWrap() {
        val body = List(50) { "short" } + ("word ".repeat(200) + "needle") + List(50) { "short" }
        show(text(body.joinToString("\n")).copy(wrapLines = false))
        scrollTo(line = 50, column = 1_000)
        assertOnScreen("needle")
    }

    @Test
    fun aMatchCutByTheSplitOfALongLineIsPaintedInBothPieces() {
        val lines = ViewerStore.splitDisplayLines("x".repeat(1_997) + "needle end")
        show(text("").copy(lines = lines, matches = ViewerStore.computeMatches(lines, "needle"), currentMatch = 0))
        fun painted(piece: String) = compose.onNodeWithText(piece, substring = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].single().spanStyles.filter { it.item.background.isSpecified }.map { it.start..it.end }
        assertEquals(listOf(1_997..2_000), painted("xnee"))
        assertEquals(listOf(0..3), painted("dle end"))
    }

    @Test
    fun aSearchStartsFromTheFirstLineOnScreen() {
        show(text((0 until 500).joinToString("\n") { "line $it" }).copy(searchOpen = true))
        scrollTo(line = 300, column = 0)
        compose.onNode(hasSetTextAction()).performTextInput("x")
        compose.waitForIdle()
        val search = intents.filterIsInstance<ViewerIntent.UpdateSearch>().single()
        assertTrue("from ${search.fromLine}", search.fromLine in 290..300)
    }

    @Test
    fun backClosesTheSearchBeforeTheViewer() {
        show(text("one line").copy(searchOpen = true))
        fun back() {
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
        }
        back()
        assertEquals(listOf<ViewerIntent>(ViewerIntent.ToggleSearch), intents)
        content = content.copy(searchOpen = false)
        compose.waitForIdle()
        back()
        assertEquals(listOf(ViewerIntent.ToggleSearch, ViewerIntent.Close), intents)
    }

    @Test
    fun aLongPressSelectsTextAcrossLinesWithoutTheirNumbers() {
        show(text((1..400).joinToString("\n") { "word$it goes here" }))
        compose.onNodeWithText("word3 goes here").performTouchInput {
            down(centerLeft + Offset(5f, 0f))
            advanceEventTime(1_000)
            moveBy(Offset(5f, 0f))
            moveBy(Offset(0f, height * 1f))
            up()
        }
        compose.waitForIdle()
        assertEquals("word3 goes here\nword4", copySelection())

        // The lines of a selection may leave the screen, and the file may change under it.
        scrollTo(line = 300, column = 0)
        scrollTo(line = 0, column = 0)
        assertEquals("word3 goes here\nword4", copySelection())
        content = text("another file")
        compose.waitForIdle()
        compose.onNodeWithText("another file").assertExists()
    }

    @Test
    fun tailViewHidesFakeLineNumbers() {
        show(
            text("last request 99999\nlast request 100000").copy(
                window = ViewerWindow.TAIL,
                windowLabel = "Últimos 1 MB de 230 MB",
                canSwitchWindow = true,
                showLineNumbers = true,
            ),
        )
        compose.onNodeWithText("last request 99999").assertExists()
        compose.onNodeWithText("1").assertDoesNotExist()
        compose.onNodeWithContentDescription("Más acciones").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Números de línea").assertDoesNotExist()
    }

    private fun copySelection(): String {
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        // The selection handles are windows of their own.
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        compose.waitForIdle()
        return clipboard.primaryClip?.getItemAt(0)?.text.toString()
    }
}
