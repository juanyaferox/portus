package sh.portus.ui.compose

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.viewer.EditorPromptUi
import sh.portus.presentation.viewer.TextEditorUi
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.presentation.viewer.ViewerStore
import sh.portus.ui.compose.viewer.ViewerScreen
import sh.portus.ui.compose.viewer.numberedRows

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xxhdpi")
class TextEditorScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val intents = mutableListOf<ViewerIntent>()
    private var isShown by mutableStateOf(true)
    private lateinit var content: MutableState<ViewerContentUi.Text>

    private fun viewer(text: String) = ViewerContentUi.Text(
        hostId = "h1",
        remotePath = "/srv/app.conf",
        fileName = "app.conf",
        isLoading = false,
        lines = ViewerStore.splitDisplayLines(text),
        canEdit = true,
    )

    private fun editing(text: String, cursor: Int = 0) = viewer(text).copy(editor = TextEditorUi(text, cursor = cursor))

    /** The screen with the draft going to the state and back, as with the store. */
    private fun show(first: ViewerContentUi.Text) {
        content = mutableStateOf(first)
        compose.setContent {
            PortusTheme {
                if (isShown) {
                    ViewerScreen(
                        content = content.value,
                        onIntent = {
                            intents += it
                            if (it is ViewerIntent.UpdateDraft) {
                                content.value = content.value.run { copy(editor = editor!!.copy(draft = it.text, cursor = it.cursor)) }
                            }
                        },
                        scrollRequests = emptyFlow(),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private val field get() = compose.onNode(hasSetTextAction())
    private val editor get() = content.value.editor!!

    private fun layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.runOnUiThread { field.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results) }
        return results.single()
    }

    @Test
    fun editingStartsAtTheFirstLineOnScreen() {
        show(viewer((1..200).joinToString("\n") { "line $it" }))
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(120)
        compose.onNodeWithContentDescription("Editar").performClick()
        assertEquals(listOf<ViewerIntent>(ViewerIntent.Edit(fromLine = 120)), intents)

        content.value = content.value.copy(canEdit = false)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Editar").assertDoesNotExist()
    }

    @Test
    fun theEditorOpensWithTheCursorLineOnTop() {
        val text = (1..200).joinToString("\n") { "\tline $it" }
        show(editing(text, cursor = text.indexOf("line 120")))
        field.performTouchInput { click(Offset(1f, 1f)) }
        compose.waitForIdle()
        assertEquals(text.indexOf("\tline 120"), editor.cursor)
    }

    @Test
    fun theDraftIsWhatTheFieldHasAndTheFieldComesBackWithIt() {
        show(editing("port=80\n", cursor = 7))
        field.assertIsFocused()
        compose.onNodeWithContentDescription("Guardar").assertIsNotEnabled()
        field.performTextInput("80")
        compose.waitForIdle()
        assertEquals("port=8080\n" to 9, editor.draft to editor.cursor)
        compose.onNodeWithContentDescription("Guardar").assertIsEnabled()

        compose.onNodeWithContentDescription("Deshacer").performClick()
        compose.waitForIdle()
        assertEquals("port=80\n", editor.draft)
        compose.onNodeWithContentDescription("Rehacer").performClick()
        compose.waitForIdle()
        assertEquals("port=8080\n", editor.draft)

        // The activity is made again, as when the phone goes to the dark theme.
        isShown = false
        compose.waitForIdle()
        isShown = true
        compose.waitForIdle()
        field.performTextInput("!")
        compose.waitForIdle()
        assertEquals("port=8080!\n", editor.draft)
    }

    @Test
    fun theLastKeyIsSavedToo() {
        show(editing("a", cursor = 1))
        field.performTextInput("b")
        compose.waitForIdle()
        val type = field.fetchSemanticsNode().config[SemanticsActions.InsertTextAtCursor].action!!
        val save = compose.onNodeWithContentDescription("Guardar").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        // One right after the other, with no time for the screen to tell the draft in between.
        compose.runOnUiThread {
            type(AnnotatedString("c"))
            save()
        }
        val saved = intents.indexOf(ViewerIntent.SaveDraft())
        assertEquals(ViewerIntent.UpdateDraft("abc", 3), intents[saved - 1])
    }

    @Test
    fun theNumbersAreThoseOfTheFileThoughItsLinesWrap() {
        val text = (1..60).joinToString("\n") { "line $it " + "word ".repeat(if (it % 2 == 0) 30 else 0) }
        show(editing(text))
        val rows = layout()
        val shown = rows.layoutInput.text
        // From every row, also those in the middle of a wrapped line.
        for (first in 0 until rows.lineCount - 1) {
            val top = rows.getLineTop(first) + 1
            for ((row, number) in rows.numberedRows(top, top + 600)) {
                assertTrue("row $row is not line $number", shown.startsWith("line $number ", rows.getLineStart(row)))
            }
        }
        assertEquals(60, rows.numberedRows(0f, rows.size.height.toFloat()).size)
    }

    @Test
    fun tabsAreWideButStayTabs() {
        show(editing("all:\n\tmake\n", cursor = 10))
        assertEquals("all:\n    make\n", layout().layoutInput.text.text)
        field.performTextInput(" -j")
        compose.waitForIdle()
        assertEquals("all:\n\tmake -j\n", editor.draft)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun theKeyboardNeitherCorrectsNorSuggests() {
        val info = EditorInfo()
        compose.setContent {
            PortusTheme {
                InterceptPlatformTextInput(
                    PlatformTextInputInterceptor { request, next ->
                        request.createInputConnection(info)
                        next.startInputMethod(request)
                    },
                ) {
                    ViewerScreen(editing("port=80\n"), onIntent = {}, scrollRequests = emptyFlow())
                }
            }
        }
        compose.waitForIdle()
        val flags = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        assertEquals(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE, info.inputType and flags)
    }

    @Test
    fun whatStopsASaveIsToldAndAnswered() {
        show(editing("port=80\n"))
        fun edit(change: TextEditorUi.() -> TextEditorUi) {
            content.value = content.value.copy(editor = editor.change())
            compose.waitForIdle()
        }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(ViewerIntent.LeaveEditor, intents.last())

        edit { copy(draft = "port=1\n", saveError = UiMessage.ConnectionError(ErrorKind.CHARACTER_NOT_IN_ENCODING, "😀")) }
        compose.onNodeWithText("La codificación de este archivo no admite «😀».").assertIsDisplayed()

        edit { copy(prompt = EditorPromptUi.UnsavedChanges) }
        for ((label, intent) in listOf(
            "Guardar" to ViewerIntent.SaveDraft(),
            "Descartar" to ViewerIntent.DiscardDraft,
            "Seguir editando" to ViewerIntent.KeepEditing,
        )) {
            compose.onNodeWithText(label).performClick()
            assertEquals(intent, intents.last())
        }

        edit { copy(prompt = EditorPromptUi.RemoteConflict("412 B", 1_766_710_800_000L)) }
        compose.onNodeWithText("412 B", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Reemplazar").performClick()
        assertEquals(ViewerIntent.SaveDraft(replace = true), intents.last())
    }
}
