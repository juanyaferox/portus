package sh.portus.designsystem.compose.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.drop
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.JetBrainsMonoFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** What a field holds: technical values read in mono, names people give read in Instrument Sans. */
enum class FieldText { MONO, PROSE }

private val FieldShape = RoundedCornerShape(16.dp)
private const val MAX_UNECHOED = 32

/**
 * The Instrument text field. The [label] stands above the field as a micro label (it never floats
 * into the box), the box is one tonal step off what it sits on ([containerColor]: the raised
 * surface on a sheet, the canvas inside a dialog) with no outline until it has focus, when the
 * label and a hairline light up in the signal colour. [error] turns both red and is printed under
 * the box (a blank one only turns them red, for a message printed elsewhere, like under a row of
 * fields). A [placeholder] can only give an example, never the label.
 *
 * Built on the state-based text field, so a single line scrolls to its last character: a long path
 * can always be read whole. [value] and [onValueChange] work like any field; the caller's echoes
 * of what was typed are recognised, so a late one never rewinds what the user is typing.
 *
 * [secure] hides the text unless [revealed]; [lines] above 1 makes a multi-line box that grows up
 * to [lines] and scrolls inside.
 */
@Composable
fun PortusTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String?,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    text: FieldText = FieldText.MONO,
    containerColor: Color = PortusThemeTokens.colors.surface,
    error: String? = null,
    enabled: Boolean = true,
    secure: Boolean = false,
    revealed: Boolean = false,
    lines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
    inputTransformation: InputTransformation? = null,
    trailing: (@Composable () -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    /** What is selected as the field opens: nothing, with the cursor at the end (a long path shows its last folder). */
    initialSelection: TextRange = TextRange(value.length),
    scrollState: ScrollState = rememberScrollState(),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val colors = PortusThemeTokens.colors
    val state = rememberEchoAwareState(value, initialSelection, onValueChange)
    val focused by interactionSource.collectIsFocusedAsState()
    val signal = when {
        error != null -> colors.danger
        focused -> colors.accent
        else -> null
    }
    val textStyle = fieldTextStyle(text).copy(color = if (enabled) colors.textPrimary else colors.textDim)
    val decorator = TextFieldDecorator { inner ->
        Row(
            verticalAlignment = if (lines > 1) Alignment.Top else Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .background(containerColor, FieldShape)
                .then(if (signal != null) Modifier.border(1.dp, signal.copy(alpha = 0.7f), FieldShape) else Modifier)
                .padding(start = 16.dp, end = if (trailing != null) 4.dp else 16.dp),
        ) {
            Box(Modifier.weight(1f).padding(vertical = 15.dp)) {
                if (placeholder != null && state.text.isEmpty()) {
                    Text(placeholder, style = textStyle.copy(color = colors.textDim), autoSize = growsToFit(textStyle.fontSize), maxLines = lines)
                }
                inner()
            }
            // Up to the box's 52 dp, so a 48 dp touch target fits without making the field taller.
            trailing?.invoke()
        }
    }

    Column(modifier = modifier) {
        if (label != null) {
            PortusFieldLabel(label = label, color = signal ?: colors.textDim)
            Spacer(Modifier.height(8.dp))
        }
        val fieldModifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .semantics {
                (label ?: placeholder)?.let { contentDescription = it }
                if (!error.isNullOrBlank()) error(error)
            }
        val cursor = SolidColor(colors.accent)
        if (secure) {
            BasicSecureTextField(
                state = state,
                modifier = fieldModifier,
                enabled = enabled,
                inputTransformation = inputTransformation,
                textStyle = textStyle,
                keyboardOptions = keyboardOptions,
                onKeyboardAction = onKeyboardAction,
                interactionSource = interactionSource,
                cursorBrush = cursor,
                decorator = decorator,
                textObfuscationMode = if (revealed) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
            )
        } else {
            BasicTextField(
                state = state,
                modifier = fieldModifier,
                enabled = enabled,
                inputTransformation = inputTransformation,
                textStyle = textStyle,
                keyboardOptions = keyboardOptions,
                onKeyboardAction = onKeyboardAction,
                lineLimits = if (lines > 1) {
                    TextFieldLineLimits.MultiLine(minHeightInLines = minOf(3, lines), maxHeightInLines = lines)
                } else {
                    TextFieldLineLimits.SingleLine
                },
                interactionSource = interactionSource,
                cursorBrush = cursor,
                decorator = decorator,
                scrollState = scrollState,
            )
        }
        if (!error.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            PortusFieldError(error)
        }
    }
}

/** A field's error in mono and red, announced as it appears; also used under a row of fields that share one message. */
@Composable
fun PortusFieldError(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = PortusThemeTokens.mono.meta,
        color = PortusThemeTokens.colors.danger,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 4.dp),
    )
}

/** The micro label above a field, with the square pixel that lights with it. */
@Composable
fun PortusFieldLabel(label: String, color: Color = PortusThemeTokens.colors.textDim) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
        Box(Modifier.size(4.dp).background(color, RoundedCornerShape(0.5.dp)))
        Spacer(Modifier.width(8.dp))
        PortusMicroLabel(text = label, color = color)
    }
}

private fun fieldTextStyle(text: FieldText): TextStyle = when (text) {
    FieldText.MONO -> TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 14.sp, lineHeight = 20.sp)
    FieldText.PROSE -> TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    )
}

/**
 * A field state that starts at [value] with [initialSelection] and reports every edit through
 * [onValueChange]. A [value] the caller passes back is an echo when it is one of the edits sent and
 * not yet seen; anything else (a reset, a filtered value) replaces the text.
 */
@Composable
private fun rememberEchoAwareState(value: String, initialSelection: TextRange, onValueChange: (String) -> Unit): TextFieldState {
    // Not rememberTextFieldState: that one hands what is typed, passwords too, to Android with the
    // app's saved state. The caller holds [value], so nothing is lost.
    val state = remember { TextFieldState(value, initialSelection) }
    val unechoed = remember { ArrayDeque<String>() }
    val latestOnChange by rememberUpdatedState(onValueChange)
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.drop(1).collect { typed ->
            unechoed.addLast(typed)
            if (unechoed.size > MAX_UNECHOED) unechoed.removeFirst()
            latestOnChange(typed)
        }
    }
    LaunchedEffect(value) {
        val echo = unechoed.indexOf(value)
        if (echo >= 0) {
            repeat(echo + 1) { unechoed.removeFirst() }
        } else {
            unechoed.clear()
            if (value != state.text.toString()) state.setTextAndPlaceCursorAtEnd(value)
        }
    }
    return state
}

/**
 * A word-button: a signal micro label with a full 48 dp touch target and the Instrument press
 * (VER / OCULTAR inside a field's end, a small row action like «limpiar» or «revocar»).
 */
@Composable
fun PortusWordButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = PortusThemeTokens.colors.accent,
    /** What it does, when the word alone does not say on what: «Ver contraseña». */
    spoken: String = label,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .portusPressable(RoundedCornerShape(12.dp), onClick = onClick)
            .then(if (spoken != label) Modifier.clearAndSetSemantics { contentDescription = spoken } else Modifier)
            .padding(horizontal = 12.dp),
    ) {
        PortusMicroLabel(text = label, color = color)
    }
}
