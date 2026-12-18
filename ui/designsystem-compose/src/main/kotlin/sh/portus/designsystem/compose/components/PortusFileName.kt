package sh.portus.designsystem.compose.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/**
 * What a [PortusFileName] printed, line by line ("\n" between lines); a faded stretch is marked
 * "[fade]" just before the pinned extension. Lets tests check the layout rules.
 */
val PrintedFileName = SemanticsPropertyKey<String>("PrintedFileName")
private var SemanticsPropertyReceiver.printedFileName by PrintedFileName

/** How a name is laid out: one line, two lines, or a last line that fades before its pinned end. */
internal data class NameLayout(val lines: List<AnnotatedString>, val fadedHead: AnnotatedString?, val pinnedTail: AnnotatedString?) {
    val printed: String
        get() = (lines.map { it.text } + listOfNotNull(fadedHead?.let { it.text + "[fade]" + pinnedTail?.text.orEmpty() }))
            .joinToString("\n")
}

/**
 * A file or folder name as Portus prints it within [maxLines]:
 * 1. It stays on one line if it fits.
 * 2. Otherwise the line is classed as snake_case, kebab-case, camelCase/PascalCase or none, and
 *    it breaks at the first "_", "-" or capital found going left from the last character that
 *    fits (no case: where the width ends), unless that leaves the first line under
 *    [MIN_FIRST_LINE_RATIO] of the second, which breaks at the width too. The extension is
 *    never split.
 * 3. If what is left still does not fit its line, its end fades out and the extension (or a
 *    folder's "/") stays pinned and visible at the right.
 * A folder's "/" counts in every width: it is measured with the name and never sits alone.
 * With [reserveLines] it always takes [maxLines] lines, anchored to the bottom.
 */
@Composable
fun PortusFileName(
    fullName: String,
    isDirectory: Boolean,
    style: TextStyle,
    maxLines: Int,
    modifier: Modifier = Modifier,
    isSymlink: Boolean = false,
    primaryInk: Color = PortusThemeTokens.colors.textPrimary,
    mutedInk: Color = PortusThemeTokens.colors.textDim,
    slashColor: Color = PortusThemeTokens.colors.accent,
    reserveLines: Boolean = false,
) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(contentAlignment = Alignment.BottomStart, modifier = modifier) {
        val width = constraints.maxWidth.toFloat()
        val styled = styledFileName(fullName, isDirectory, isSymlink, primaryInk, mutedInk, slashColor)
        val tailStart = if (isDirectory) fullName.length else splitFileExtension(fullName).first.length
        val layout = remember(styled, width, style, maxLines, isDirectory) {
            layoutFileName(styled, tailStart, width, maxLines, isDirectory) { text ->
                measurer.measure(text, style, softWrap = false, maxLines = 1).size.width.toFloat()
            }
        }
        if (reserveLines) {
            Text(text = "", style = style, minLines = maxLines, modifier = Modifier.clearAndSetSemantics {})
        }
        Column(
            modifier = Modifier.clearAndSetSemantics {
                text = AnnotatedString(styled.text)
                printedFileName = layout.printed
            },
        ) {
            layout.lines.forEach { line -> Text(text = line, style = style, maxLines = 1, softWrap = false) }
            if (layout.fadedHead != null) {
                Row {
                    Text(
                        text = layout.fadedHead,
                        style = style,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.weight(1f, fill = false).fadeOutEnd(),
                    )
                    layout.pinnedTail?.let { Text(text = it, style = style, maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}

/** Fades the last 22 dp of the content to transparent. */
private fun Modifier.fadeOutEnd(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fade = 22.dp.toPx().coerceAtMost(size.width)
        drawRect(
            brush = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - fade, endX = size.width),
            blendMode = BlendMode.DstIn,
        )
    }

/**
 * A case break is kept only if the first line is at least this fraction of the second line's
 * width; a shorter first line ("my_" over a full line) looks lopsided, so the name breaks at the
 * width instead.
 */
internal const val MIN_FIRST_LINE_RATIO = 0.5f

/**
 * The layout rule behind [PortusFileName]. [tailStart] is where the part that must stay visible
 * begins (the extension, or a folder's "/"); [widthOf] measures one unwrapped line.
 */
internal fun layoutFileName(
    styled: AnnotatedString,
    tailStart: Int,
    width: Float,
    maxLines: Int,
    isDirectory: Boolean = false,
    widthOf: (AnnotatedString) -> Float,
): NameLayout {
    if (widthOf(styled) <= width) return NameLayout(listOf(styled), null, null)
    val tail = styled.subSequence(tailStart, styled.length)
    if (maxLines <= 1) return NameLayout(emptyList(), styled.subSequence(0, tailStart), tail)

    // Characters of the first line that fit the width.
    var low = 1
    var high = styled.length
    var fit = 1
    while (low <= high) {
        val mid = (low + high) / 2
        if (widthOf(styled.subSequence(0, mid)) <= width) {
            fit = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    // A folder's "/" is measured with its name and never ends up alone on the last line.
    val lastBreak = if (isDirectory && tailStart > 1) tailStart - 1 else tailStart
    val widthBreak = minOf(fit, lastBreak).coerceAtLeast(1)
    var breakAt = widthBreak
    if (widthBreak < tailStart) {
        val head = styled.text.substring(0, tailStart)
        breakBefore(head, widthBreak)?.let { caseBreak ->
            // The second line prints at most one full width (it fades past that).
            val firstWidth = widthOf(styled.subSequence(0, caseBreak))
            val secondWidth = minOf(widthOf(styled.subSequence(caseBreak, styled.length)), width)
            if (firstWidth >= MIN_FIRST_LINE_RATIO * secondWidth) breakAt = caseBreak
        }
    }
    val line1 = styled.subSequence(0, breakAt)
    val rest = styled.subSequence(breakAt, styled.length)
    if (widthOf(rest) <= width) return NameLayout(listOf(line1, rest), null, null)
    return NameLayout(listOf(line1), styled.subSequence(breakAt, maxOf(breakAt, tailStart)), tail)
}

private enum class NameCase { SNAKE, KEBAB, CAMEL, NONE }

private fun classify(name: String): NameCase = when {
    '_' in name -> NameCase.SNAKE
    '-' in name -> NameCase.KEBAB
    name.zipWithNext().any { (a, b) -> (a.isLowerCase() || a.isDigit()) && b.isUpperCase() } -> NameCase.CAMEL
    else -> NameCase.NONE
}

/**
 * Going left from [limit] (the first character that does not fit), the index to break before:
 * after the nearest "_" (snake) or "-" (kebab), or before the nearest capital (camel/Pascal).
 * Null when the name has no case or no break point on the line.
 */
private fun breakBefore(head: String, limit: Int): Int? {
    val case = classify(head)
    for (i in limit downTo 1) {
        val prev = head[i - 1]
        val at = head.getOrNull(i)
        val ok = when (case) {
            NameCase.SNAKE -> prev == '_'
            NameCase.KEBAB -> prev == '-'
            NameCase.CAMEL -> at != null && at.isUpperCase() && (prev.isLowerCase() || prev.isDigit())
            NameCase.NONE -> false
        }
        if (ok && i < head.length) return i
    }
    return null
}
