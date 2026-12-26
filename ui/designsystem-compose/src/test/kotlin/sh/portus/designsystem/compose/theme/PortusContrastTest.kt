package sh.portus.designsystem.compose.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Test

/** WCAG 2.1 contrast of the tokens on the four themes, with every accent. */
class PortusContrastTest {

    @Test
    fun `text reads on every surface it is written on`() = assertNone(
        palettes { p ->
            val surfaces = listOf(p.canvas, p.surface, p.surfaceElevated)
            val inks = mapOf(
                "textPrimary" to p.textPrimary,
                "textMuted" to p.textMuted,
                "textDim" to p.textDim,
                "accent" to p.accent,
                "info" to p.info,
                "warn" to p.warn,
                "danger" to p.danger,
            )
            inks.map { (name, ink) -> name to surfaces.minOf { contrast(ink, it) } } +
                ("onAccent on accent" to contrast(p.onAccent, p.accent)) +
                ("selected dock key" to contrast(p.canvas, p.textPrimary)) +
                ("danger dock key" to contrast(p.danger, p.dangerSoft.compositeOver(p.surface)))
        }.filter { (_, ratio) -> ratio < 4.5 },
    )

    @Test
    fun `the text viewer colours read on the canvas`() = assertNone(
        palettes { p ->
            mapOf(
                "comment" to p.syntaxComment,
                "string" to p.syntaxString,
                "number" to p.syntaxNumber,
                "key" to p.syntaxKey,
                "keyword" to p.syntaxKeyword,
                "literal" to p.syntaxLiteral,
                "variable" to p.syntaxVariable,
                "section" to p.syntaxSection,
            ).map { (name, ink) -> name to contrast(ink, p.canvas) }
        }.filter { (_, ratio) -> ratio < 4.5 },
    )

    /** An accent of the owner's choice must not read as a warning, an error or a notice. */
    @Test
    fun `accents do not look like the state colours next to them`() = assertNone(
        PortusThemeStyle.entries.flatMap { style ->
            fun gap(accent: PortusAccent, state: (PortusColors) -> Color): Double =
                portusPalette(style, accent).let { distance(it.accent, state(it)) }
            listOf(
                "$style CYAN/info" to gap(PortusAccent.CYAN) { it.info },
                "$style AMBER/warn" to gap(PortusAccent.AMBER) { it.warn },
                "$style AMBER/danger" to gap(PortusAccent.AMBER) { it.danger },
                "$style ROSE/danger" to gap(PortusAccent.ROSE) { it.danger },
            )
        }.filter { (_, gap) -> gap < 0.05 },
    )

    private fun palettes(pairs: (PortusColors) -> List<Pair<String, Double>>): List<Pair<String, Double>> =
        PortusThemeStyle.entries.flatMap { style ->
            PortusAccent.entries.flatMap { accent ->
                pairs(portusPalette(style, accent)).map { (name, value) -> "$style/$accent $name" to value }
            }
        }

    private fun assertNone(failures: List<Pair<String, Double>>) =
        assertEquals("", failures.joinToString("\n") { (name, value) -> "$name ${"%.3f".format(value)}" })

    private fun contrast(a: Color, b: Color): Double {
        val (la, lb) = a.luminance().toDouble() to b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** Perceptual distance (OKLab): about 0.02 is the least the eye can tell apart. */
    private fun distance(a: Color, b: Color): Double {
        val (x, y) = a.convert(ColorSpaces.Oklab) to b.convert(ColorSpaces.Oklab)
        val (l, m, s) = Triple(x.red - y.red, x.green - y.green, x.blue - y.blue)
        return sqrt((l * l + m * m + s * s).toDouble())
    }
}
