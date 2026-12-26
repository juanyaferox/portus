package sh.portus.ui.compose.viewer

import android.text.InputType
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import sh.portus.designsystem.compose.components.DialogTone
import sh.portus.designsystem.compose.components.PortusCircleButton
import sh.portus.designsystem.compose.components.PortusDialog
import sh.portus.designsystem.compose.components.PortusDialogText
import sh.portus.designsystem.compose.components.PortusDottedDivider
import sh.portus.designsystem.compose.components.PortusFieldError
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.viewer.EditorPromptUi
import sh.portus.presentation.viewer.TextEditorUi
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.ui.compose.common.formatTimestamp
import sh.portus.ui.compose.common.toSpanishText

/** The text of the viewer turned into a field: same type, same numbers, and open where it was being read. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TextEditor(
    content: ViewerContentUi.Text,
    editor: TextEditorUi,
    onIntent: (ViewerIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val field = remember { TextFieldState(editor.draft, TextRange(editor.cursor)) }
    val currentOnIntent by rememberUpdatedState(onIntent)
    val tellDraft = { currentOnIntent(ViewerIntent.UpdateDraft(field.text.toString(), field.selection.end)) }
    LaunchedEffect(field) { snapshotFlow { field.text to field.selection }.drop(1).collect { tellDraft() } }

    // The last key may still be on its way to the draft.
    val save = { tellDraft(); onIntent(ViewerIntent.SaveDraft()) }
    val leave = { tellDraft(); onIntent(ViewerIntent.LeaveEditor) }
    BackHandler(onBack = leave)

    Column(modifier = modifier.fillMaxSize().imePadding()) {
        ViewerHeader(
            fileName = content.fileName,
            detail = when {
                editor.isSaving -> "Guardando…"
                editor.hasChanges -> "Sin guardar"
                else -> content.remotePath
            },
            detailColor = if (editor.hasChanges) colors.accent else colors.textMuted,
            backLabel = "Dejar de editar",
            onBack = leave,
        ) {
            val undo = field.undoState
            PortusCircleButton(PortusIcons.Undo, "Deshacer", undo::undo, enabled = undo.canUndo && !editor.isSaving)
            PortusCircleButton(PortusIcons.Redo, "Rehacer", undo::redo, enabled = undo.canRedo && !editor.isSaving)
            PortusCircleButton(
                icon = PortusIcons.Check,
                contentDescription = "Guardar",
                onClick = save,
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                enabled = editor.hasChanges && !editor.isSaving,
            )
        }
        PortusDottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
        editor.saveError?.let { PortusFieldError(it.toSpanishText(), Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) }
        EditorField(field, content, readOnly = editor.isSaving)
    }

    when (val prompt = editor.prompt) {
        EditorPromptUi.UnsavedChanges -> UnsavedChangesDialog(onIntent)
        is EditorPromptUi.RemoteConflict -> RemoteConflictDialog(prompt, onIntent)
        null -> Unit
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun EditorField(field: TextFieldState, content: ViewerContentUi.Text, readOnly: Boolean) {
    val colors = PortusThemeTokens.colors
    val textStyle = PortusThemeTokens.mono.viewer.copy(
        fontSize = PortusThemeTokens.mono.viewer.fontSize * content.fontScale,
        lineHeight = PortusThemeTokens.mono.viewer.lineHeight * content.fontScale,
        color = colors.textPrimary,
    )
    val scroll = rememberScrollState()
    val focus = remember { FocusRequester() }
    var layout by remember { mutableStateOf<() -> TextLayoutResult?>({ null }) }

    LaunchedEffect(Unit) {
        val rows = snapshotFlow { layout() }.filterNotNull().first()
        var lineStart = 0
        repeat(field.text.take(field.selection.end).count { it == '\n' }) {
            lineStart = rows.layoutInput.text.indexOf('\n', lineStart) + 1
        }
        scroll.scrollTo(rows.getLineTop(rows.getLineForOffset(lineStart)).toInt())
        focus.requestFocus()
    }

    InterceptPlatformTextInput(
        // Nothing the keyboard knows is a word of a configuration file.
        interceptor = { request, next ->
            next.startInputMethod(
                PlatformTextInputMethodRequest { info ->
                    request.createInputConnection(info).also { info.inputType = info.inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
                },
            )
        },
    ) {
        Row(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
            if (content.showLineNumbers) {
                LineNumbers({ layout() }, scroll, textStyle.copy(color = colors.textDim), lineCount = field.text.count { it == '\n' } + 1)
            } else {
                Spacer(Modifier.width(UNNUMBERED_START))
            }
            BoxWithConstraints(modifier = Modifier.weight(1f)) {
                BasicTextField(
                    state = field,
                    readOnly = readOnly,
                    textStyle = textStyle,
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
                    onTextLayout = { layout = it },
                    cursorBrush = SolidColor(colors.accent),
                    outputTransformation = tabsAsSpaces,
                    scrollState = scroll,
                    modifier = Modifier
                        .then(if (content.wrapLines) Modifier else Modifier.horizontalScroll(rememberScrollState()).widthIn(min = maxWidth))
                        .fillMaxHeight()
                        .fillMaxWidth()
                        .padding(end = LINE_END)
                        .focusRequester(focus),
                )
            }
        }
    }
}

/** Every one shown wide takes time from every key; a file with more has them narrow. */
private const val MAX_WIDE_TABS = 500

/** Shows the tabs as wide as the viewer does: a text field draws them narrower than a letter. */
private val tabsAsSpaces = OutputTransformation {
    if (asCharSequence().count { it == '\t' } <= MAX_WIDE_TABS) {
        for (index in length - 1 downTo 0) if (charAt(index) == '\t') replace(index, index + 1, "    ")
    }
}

/** The number of every line of the file next to the row where it starts, whether the lines are wrapped or not. */
@Composable
private fun LineNumbers(layout: () -> TextLayoutResult?, scroll: ScrollState, style: TextStyle, lineCount: Int) {
    val measurer = rememberTextMeasurer()
    val digit = remember(style) { measurer.measure("0", style).size.width }
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val width = with(LocalDensity.current) { (digit * (lineCount.toString().length + 1) + gap).toDp() }
    Canvas(modifier = Modifier.width(width).fillMaxHeight().clipToBounds()) {
        val rows = layout() ?: return@Canvas
        for ((row, number) in rows.numberedRows(scroll.value.toFloat(), scroll.value + size.height)) {
            val label = measurer.measure(number.toString(), style)
            val top = rows.getLineBaseline(row) - label.firstBaseline - scroll.value
            drawText(label, topLeft = Offset(size.width - gap - label.size.width, top))
        }
    }
}

/** The rows between [top] and [bottom] where a line of the file starts, with its number; the rest are of a wrapped line. */
internal fun TextLayoutResult.numberedRows(top: Float, bottom: Float): Map<Int, Int> {
    val text = layoutInput.text
    val rows = getLineForVerticalPosition(top)..getLineForVerticalPosition(bottom)
    val starts = rows.filter { row -> getLineStart(row).let { it == 0 || text[it - 1] == '\n' } }
    val first = starts.firstOrNull() ?: return emptyMap()
    val number = 1 + (0 until getLineStart(first)).count { text[it] == '\n' }
    return starts.withIndex().associate { (index, row) -> row to number + index }
}

@Composable
private fun UnsavedChangesDialog(onIntent: (ViewerIntent) -> Unit) {
    val colors = PortusThemeTokens.colors
    PortusDialog(
        onDismissRequest = { onIntent(ViewerIntent.KeepEditing) },
        title = "Hay cambios sin guardar",
        dismissLabel = "Seguir editando",
    ) {
        PortusPillButton(
            label = "Guardar",
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            onClick = { onIntent(ViewerIntent.SaveDraft()) },
            modifier = Modifier.fillMaxWidth(),
        )
        PortusPillButton(
            label = "Descartar",
            containerColor = Color.Transparent,
            contentColor = colors.danger,
            borderColor = colors.danger.copy(alpha = 0.45f),
            onClick = { onIntent(ViewerIntent.DiscardDraft) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun RemoteConflictDialog(conflict: EditorPromptUi.RemoteConflict, onIntent: (ViewerIntent) -> Unit) {
    PortusDialog(
        onDismissRequest = { onIntent(ViewerIntent.KeepEditing) },
        title = "El archivo cambió en el servidor",
        confirmLabel = "Reemplazar",
        onConfirm = { onIntent(ViewerIntent.SaveDraft(replace = true)) },
        dismissLabel = "Seguir editando",
        tone = DialogTone.DANGER,
    ) {
        PortusDialogText(
            "Alguien guardó otra versión mientras editabas (${formatTimestamp(conflict.modifiedAtEpochMillis)}, " +
                "${conflict.sizeLabel}). Si la reemplazas, se pierde.",
        )
    }
}
