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
import androidx.compose.ui.platform.LocalDensity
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
 *    fits. A space always comes first. A line with no case breaks where letters meet digits or
 *    after an inner dot, else between syllables. A break that leaves the first line under
 *    [MIN_FIRST_LINE_RATIO] of the second is dropped; then a line with a space still breaks at
 *    it (words stay whole), and otherwise the line breaks at the width, moved back to the nearest
 *    syllable unless the width already sits on a clean edge. The extension is never split.
 * 3. If what is left still does not fit its line, its end fades out and the extension (or a
 *    folder's "/") stays pinned and visible at the right, in smaller letters if the phone's font
 *    size makes it wider than the line.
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
        fun widthOf(text: AnnotatedString, style: TextStyle) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width.toFloat()
        if (reserveLines) {
            Text(text = "", style = style, minLines = maxLines, modifier = Modifier.clearAndSetSemantics {})
        }
        // Large letters in a narrow cell: the name comes down to the size at which its extension fits.
        val fontScale = LocalDensity.current.fontScale
        val style = remember(styled, width, style, fontScale) {
            val tail = if (fontScale > 1f) widthOf(styled.subSequence(tailStart, styled.length), style) else 0f
            if (tail > width) style.copy(fontSize = style.fontSize * (width / tail * 0.97f)) else style
        }
        val layout = remember(styled, width, style, maxLines, isDirectory) {
            layoutFileName(styled, tailStart, width, maxLines, isDirectory) { widthOf(it, style) }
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
        // A smart break must leave the first line at least MIN_FIRST_LINE_RATIO of the second,
        // which prints at most one full width (it fades past that).
        fun balanced(at: Int) = widthOf(styled.subSequence(0, at)) >=
            MIN_FIRST_LINE_RATIO * minOf(widthOf(styled.subSequence(at, styled.length)), width)
        val space = spaceBreak(head, widthBreak)
        val case = classify(head.substring(0, widthBreak))
        val smart = listOfNotNull(space) + if (case != NameCase.NONE) {
            listOfNotNull(caseBreak(head, widthBreak, case))
        } else {
            listOfNotNull(naturalBreak(head, widthBreak), syllableBreak(head, widthBreak))
        }
        breakAt = smart.firstOrNull(::balanced)
            // With a space on the line, never split a word: a short first line reads better.
            ?: space
            // Otherwise the width, moved back to a syllable unless it already sits on a clean edge.
            ?: widthBreak.takeIf { cleanEdge(head, it) }
            ?: syllableBreaks(head).lastOrNull { it <= widthBreak && balanced(it) }
            ?: widthBreak
    }
    val line1 = styled.subSequence(0, breakAt)
    val rest = styled.subSequence(breakAt, styled.length)
    if (widthOf(rest) <= width) return NameLayout(listOf(line1, rest), null, null)
    return NameLayout(listOf(line1), styled.subSequence(breakAt, maxOf(breakAt, tailStart)), tail)
}

private enum class NameCase { SNAKE, KEBAB, CAMEL, NONE }

private fun classify(line: String): NameCase = when {
    '_' in line -> NameCase.SNAKE
    '-' in line -> NameCase.KEBAB
    line.zipWithNext().any { (a, b) -> (a.isLowerCase() || a.isDigit()) && b.isUpperCase() } -> NameCase.CAMEL
    else -> NameCase.NONE
}

/**
 * Going left from [limit] (the first character that does not fit), the index to break before:
 * after the nearest "_" (snake) or "-" (kebab), or before the nearest capital (camel/Pascal).
 */
private fun caseBreak(head: String, limit: Int, case: NameCase): Int? = (limit downTo 1).firstOrNull { i ->
    val prev = head[i - 1]
    val at = head.getOrNull(i) ?: return@firstOrNull false
    when (case) {
        NameCase.SNAKE -> prev == '_'
        NameCase.KEBAB -> prev == '-'
        NameCase.CAMEL -> at.isUpperCase() && (prev.isLowerCase() || prev.isDigit())
        NameCase.NONE -> false
    }
}

/** Going left from [limit]: just after the nearest space. */
private fun spaceBreak(head: String, limit: Int): Int? =
    (limit downTo 1).firstOrNull { it < head.length && head[it - 1] == ' ' }

/** True when breaking before [at] does not cut a word: next to a separator, a digit edge or a capital. */
private fun cleanEdge(head: String, at: Int): Boolean {
    val prev = head.getOrNull(at - 1) ?: return true
    val next = head.getOrNull(at) ?: return true
    return prev in " _-." || next in " _-." || prev in BREAK_AFTER ||
        (prev.isDigit() != next.isDigit() && (prev.isLetterOrDigit() && next.isLetterOrDigit())) ||
        (prev.isLowerCase() && next.isUpperCase())
}

/** Punctuation after which a name may break naturally (an inner dot too, see [naturalBreak]). */
private const val BREAK_AFTER = ":,;+@#~)]}"

/**
 * Going left from [limit]: where letters meet digits (numbers stay whole), after an inner dot or
 * after punctuation such as ":" or "+".
 */
private fun naturalBreak(head: String, limit: Int): Int? = (limit downTo 1).firstOrNull { i ->
    val prev = head[i - 1]
    val at = head.getOrNull(i) ?: return@firstOrNull false
    (prev.isLetter() && at.isDigit()) || (prev.isDigit() && at.isLetter()) ||
        (prev == '.' && i > 1) || prev in BREAK_AFTER || at in "([{"
}

/** Going left from [limit]: the nearest break between syllables (see [syllableBreaks]). */
private fun syllableBreak(head: String, limit: Int): Int? = syllableBreaks(head).lastOrNull { it <= limit }

/** Consonant pairs that open a syllable together ("pre·sen·ta", "pho·to·gra·phy"). */
private val INSEPARABLE = setOf(
    "bl", "br", "cl", "cr", "dr", "fl", "fr", "gl", "gr", "kl", "kr", "pl", "pr", "tr",
    "ch", "ll", "rr", "th", "sh", "ph", "wh",
)

/** Consonant pairs that close the syllable before them ("pock·et", "sing·er"). */
private val CLOSING = setOf("ck", "ng")

/**
 * Indexes where [text] may break between syllables: a light heuristic for Spanish and English,
 * not a dictionary. Inside each run of letters, between two vowel groups: one consonant goes to
 * the next syllable (pre·sen); two split (con·fi) unless they open a syllable together (pho·to·gra)
 * or close the previous one (pock·et); with three, the last two stay together if they open a
 * syllable (con·tra), else the first two stay (ins·ta). Each side keeps at least two letters.
 */
internal fun syllableBreaks(text: String): List<Int> {
    val breaks = mutableListOf<Int>()
    var runStart = 0
    while (runStart < text.length) {
        if (!text[runStart].isLetter()) {
            runStart++
            continue
        }
        var runEnd = runStart
        while (runEnd < text.length && text[runEnd].isLetter()) runEnd++
        val word = text.substring(runStart, runEnd).lowercase()
        nucleusGaps(word).forEach { (gapStart, gapEnd) ->
            val consonants = word.substring(gapStart, gapEnd)
            val at = when {
                consonants.length == 1 -> gapStart
                consonants.length == 2 && consonants in INSEPARABLE -> gapStart
                consonants.length == 2 && consonants in CLOSING -> gapEnd
                consonants.length == 2 -> gapStart + 1
                consonants.length == 3 && consonants.substring(1) in INSEPARABLE -> gapStart + 1
                consonants.length == 3 -> gapStart + 2
                consonants.length >= 4 -> gapStart + 2
                else -> null
            }
            if (at != null && at >= 2 && word.length - at >= 2) breaks += runStart + at
        }
        runStart = runEnd
    }
    return breaks
}

/** The consonant stretches [start, end) lying between two vowel groups of [word]. */
private fun nucleusGaps(word: String): List<Pair<Int, Int>> {
    fun vowel(i: Int): Boolean {
        val c = word[i]
        if (c in "aeiouáéíóúü") return true
        // "y" sounds as a vowel after a consonant and before a consonant or the end (photography).
        return c == 'y' && i > 0 && word[i - 1] !in "aeiouáéíóúü" && (i == word.lastIndex || word[i + 1] !in "aeiouáéíóúü")
    }
    val gaps = mutableListOf<Pair<Int, Int>>()
    var lastVowelEnd = -1
    var i = 0
    while (i < word.length) {
        if (vowel(i)) {
            if (lastVowelEnd in 1 until i) gaps += lastVowelEnd to i
            while (i < word.length && vowel(i)) i++
            lastVowelEnd = i
        } else {
            i++
        }
    }
    return gaps
}
