package sh.portus.designsystem.compose.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import sh.portus.designsystem.compose.theme.PortusThemeTokens

private const val SOFT_BREAK = '​'

/**
 * A file or folder name as Portus prints it, fitted to [maxLines]: it wraps at its words, and if
 * it still does not fit it is shortened in the middle. A file's extension is never hidden.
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
        val width = constraints.maxWidth
        val shown = remember(fullName, isDirectory, isSymlink, width, style, maxLines) {
            fitFileName(fullName, isDirectory, maxLines) { candidate ->
                measurer.measure(
                    text = styledFileName(candidate, isDirectory, isSymlink, primaryInk, mutedInk, slashColor),
                    style = style,
                    constraints = Constraints(maxWidth = width),
                ).lineCount
            }
        }
        if (reserveLines) {
            Text(text = "", style = style, minLines = maxLines, modifier = Modifier.clearAndSetSemantics {})
        }
        val styled = styledFileName(shown, isDirectory, isSymlink, primaryInk, mutedInk, slashColor)
        val shortened = shown.replace(SOFT_BREAK.toString(), "") != fullName
        Text(
            text = styled,
            style = style,
            maxLines = maxLines,
            overflow = TextOverflow.Clip,
            // Screen readers and tests get exactly what is printed, without the soft breaks.
            modifier = Modifier.clearAndSetSemantics {
                text = AnnotatedString(styled.text.replace(SOFT_BREAK.toString(), ""))
                if (shortened) contentDescription = fullName
            },
        )
    }
}

/**
 * Picks what to print for [name] so [lineCount] stays within [maxLines]: the name with soft breaks
 * at its words, else the plain name, else the start of the name, "…" and the extension.
 */
internal fun fitFileName(name: String, isDirectory: Boolean, maxLines: Int, lineCount: (String) -> Int): String {
    val hinted = withWordBreaks(name, isDirectory)
    if (lineCount(hinted) <= maxLines) return hinted
    if (lineCount(name) <= maxLines) return name
    val (stem, extension) = if (isDirectory) name to "" else splitFileExtension(name)
    fun cut(keep: Int) = stem.take(keep).trimEnd('.', '-', '_', ' ') + "…" + extension
    var low = 1
    var high = stem.length - 1
    var best = cut(0)
    while (low <= high) {
        val keep = (low + high) / 2
        if (lineCount(cut(keep)) <= maxLines) {
            best = cut(keep)
            low = keep + 1
        } else {
            high = keep - 1
        }
    }
    return best
}

/**
 * Inserts invisible break points where a name may wrap: after "_" and inner dots, at camelCase and
 * PascalCase humps, between letters and digits, and before the extension. Hyphens and spaces
 * already allow a break. A leading dot (".env") and the extension itself are kept whole.
 */
internal fun withWordBreaks(name: String, isDirectory: Boolean): String {
    val (stem, extension) = if (isDirectory) name to "" else splitFileExtension(name)
    val out = StringBuilder()
    stem.forEachIndexed { i, c ->
        if (i > 0) {
            val prev = stem[i - 1]
            val next = stem.getOrNull(i + 1)
            val afterSeparator = prev == '_' || (prev == '.' && i > 1)
            val hump = ((prev.isLowerCase() || prev.isDigit()) && c.isUpperCase()) ||
                (prev.isUpperCase() && c.isUpperCase() && next?.isLowerCase() == true)
            val digitEdge = (prev.isLetter() && c.isDigit()) || (prev.isDigit() && c.isLetter())
            if (afterSeparator || hump || digitEdge) out.append(SOFT_BREAK)
        }
        out.append(c)
    }
    if (extension.isNotEmpty() && stem.isNotEmpty()) out.append(SOFT_BREAK)
    return out.append(extension).toString()
}
