package sh.portus.designsystem.compose.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/*
 * The square pixel of the app icon and the Doto counters, used as marks in bottom messages:
 * a countdown that goes dark from the right, and a 5×5 glyph that names a toast's tone.
 */

private const val COUNTDOWN_PIXELS = 4
private val CountdownPixel = 4.dp
private val CountdownGap = 2.dp
private val GlyphPixel = 2.2.dp
private val GlyphGap = 0.6.dp
private const val GLYPH_SIDE = 5

/** Lit pixels for the share of the window left, rounded up: they go dark one by one from the right. */
internal fun countdownLit(remaining: Float, pixels: Int = COUNTDOWN_PIXELS): Int =
    ceil(remaining.coerceIn(0f, 1f) * pixels).toInt()

/** Four pixels that go dark as [remaining] (1 → 0, read at draw time only) runs out. Decoration. */
@Composable
internal fun PortusCountdownPixels(remaining: () -> Float, ink: Color) {
    val width = CountdownPixel * COUNTDOWN_PIXELS + CountdownGap * (COUNTDOWN_PIXELS - 1)
    Canvas(Modifier.size(width = width, height = CountdownPixel)) {
        val lit = countdownLit(remaining())
        val px = CountdownPixel.toPx()
        val pitch = px + CountdownGap.toPx()
        val corner = CornerRadius(0.5.dp.toPx())
        repeat(COUNTDOWN_PIXELS) { i ->
            drawRoundRect(
                color = if (i < lit) ink else ink.copy(alpha = 0.2f),
                topLeft = Offset(i * pitch, 0f),
                size = Size(px, px),
                cornerRadius = corner,
            )
        }
    }
}

/** The 5×5 mark of each tone (`#` lit): a check, an i, an exclamation mark and a cross. */
internal fun ToastTone.glyph(): List<String> = when (this) {
    ToastTone.SUCCESS -> listOf(".....", "....#", "...#.", "#.#..", ".#...")
    ToastTone.INFO -> listOf("..#..", ".....", "..#..", "..#..", "..#..")
    ToastTone.WARNING -> listOf("..#..", "..#..", "..#..", ".....", "..#..")
    ToastTone.ERROR -> listOf("#...#", ".#.#.", "..#..", ".#.#.", "#...#")
}

/** Draws [rows] as square pixels in [color]. Decoration: the text says what happened. */
@Composable
internal fun PortusPixelGlyph(rows: List<String>, color: Color) {
    val side = GlyphPixel * GLYPH_SIDE + GlyphGap * (GLYPH_SIDE - 1)
    Canvas(Modifier.size(side)) {
        val px = GlyphPixel.toPx()
        val pitch = px + GlyphGap.toPx()
        val corner = CornerRadius(0.4.dp.toPx())
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, cell ->
                if (cell == '#') {
                    drawRoundRect(color, Offset(x * pitch, y * pitch), Size(px, px), corner)
                }
            }
        }
    }
}
