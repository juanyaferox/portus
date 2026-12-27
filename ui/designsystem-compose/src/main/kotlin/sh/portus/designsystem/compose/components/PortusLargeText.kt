package sh.portus.designsystem.compose.components

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

/**
 * Whether the phone's font size is so large that what sits side by side (a name and its key) reads
 * better one under the other, and a line may need a second one.
 */
val isLargeText: Boolean @Composable get() = LocalDensity.current.fontScale >= 1.3f

/** The size a letter of [this] has at the phone's normal font size, for what sits in a box of fixed size. */
@Composable
fun TextUnit.fixed(): TextUnit = with(LocalDensity.current) { value.dp.toSp() }

/**
 * For a text whose room does not grow with the letters (a key's label, one of three figures in a
 * row): it grows with the phone's font size as far as it still fits whole, without splitting a word,
 * and is never smaller than at the normal size, where this does nothing. [fontSize] is the text's.
 */
@Composable
fun growsToFit(fontSize: TextUnit): TextAutoSize? = if (LocalDensity.current.fontScale > 1f) GrowsToFit(fontSize) else null

private data class GrowsToFit(private val fontSize: TextUnit) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        fun at(px: Int) = performLayout(constraints, text, px.toFloat().toSp())
        var smallest = fontSize.value.dp.roundToPx()
        var largest = fontSize.roundToPx()
        // A name without spaces may have to be split at any size.
        val alwaysSplit = at(smallest).splitsAWord()
        fun fits(px: Int) = at(px).let { !it.hasVisualOverflow && !it.runsPast(constraints.maxWidth) && (alwaysSplit || !it.splitsAWord()) }
        if (fits(largest)) return fontSize
        while (largest - smallest > 1) {
            val middle = (smallest + largest) / 2
            if (fits(middle)) smallest = middle else largest = middle
        }
        return smallest.toFloat().toSp()
    }

    /** A single word may be drawn past its room without counting as overflow. */
    private fun TextLayoutResult.runsPast(width: Int): Boolean = (0 until lineCount).any { getLineRight(it) - getLineLeft(it) > width + 0.5f }

    private fun TextLayoutResult.splitsAWord(): Boolean {
        val text = layoutInput.text
        return (1 until lineCount).any { line ->
            val start = getLineStart(line)
            start in 1 until text.length && text[start - 1].isLetterOrDigit() && text[start].isLetterOrDigit()
        }
    }
}
