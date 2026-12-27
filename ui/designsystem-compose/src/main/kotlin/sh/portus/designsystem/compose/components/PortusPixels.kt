package sh.portus.designsystem.compose.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import kotlin.math.ceil

/*
 * The square pixel of the app icon and the Doto counters, used as marks: a countdown that goes dark
 * from the right and a 5×5 glyph that names a toast's tone (bottom messages), and a light that runs
 * along the four while something is under way (opening a folder, refreshing it).
 */

private const val COUNTDOWN_PIXELS = 4
private val CountdownPixel = 4.dp
private val CountdownGap = 2.dp
private val GlyphPixel = 2.2.dp
private val GlyphGap = 0.6.dp
private const val GLYPH_SIDE = 5
private const val RUN_STEP_MILLIS = 140
private val PullModuleHeight = 28.dp
private val PixelRow = DpSize(CountdownPixel * COUNTDOWN_PIXELS + CountdownGap * (COUNTDOWN_PIXELS - 1), CountdownPixel)

/** Lit pixels for the share of the window left, rounded up: they go dark one by one from the right. */
internal fun countdownLit(remaining: Float, pixels: Int = COUNTDOWN_PIXELS): Int =
    ceil(remaining.coerceIn(0f, 1f) * pixels).toInt()

/** Four pixels that go dark as [remaining] (1 → 0, read at draw time only) runs out. Decoration. */
@Composable
internal fun PortusCountdownPixels(remaining: () -> Float, ink: Color) {
    Canvas(Modifier.size(PixelRow)) {
        val lit = countdownLit(remaining())
        drawPixelRow(ink) { i -> if (i < lit) 1f else 0.2f }
    }
}

private fun DrawScope.drawPixelRow(ink: Color, alphaOf: (Int) -> Float) {
    val px = CountdownPixel.toPx()
    val pitch = px + CountdownGap.toPx()
    val corner = CornerRadius(0.5.dp.toPx())
    repeat(COUNTDOWN_PIXELS) { i ->
        drawRoundRect(
            color = ink.copy(alpha = alphaOf(i)),
            topLeft = Offset(i * pitch, 0f),
            size = Size(px, px),
            cornerRadius = corner,
        )
    }
}

/** The four pixels with a light running along them, over and over: something is under way. */
@Composable
fun PortusRunningPixels(modifier: Modifier = Modifier) {
    val ink = PortusThemeTokens.colors.accent
    val run by rememberInfiniteTransition(label = "pixels").animateFloat(
        initialValue = 0f,
        targetValue = COUNTDOWN_PIXELS.toFloat(),
        animationSpec = infiniteRepeatable(tween(RUN_STEP_MILLIS * COUNTDOWN_PIXELS, easing = LinearEasing)),
        label = "run",
    )
    Canvas(modifier.size(PixelRow)) {
        val at = run.toInt().coerceAtMost(COUNTDOWN_PIXELS - 1)
        // The pixel it has just left is still going out.
        drawPixelRow(ink) { i -> if (i == at) 1f else if (i == at - 1) 0.5f else 0.2f }
    }
}

/**
 * What pulling a listing down brings out: a small module like a toast, whose pixels light one by one
 * with [pulled] (0..1; all four: letting go refreshes) and then run while it is [refreshing].
 */
@Composable
fun PortusPullPixels(pulled: () -> Float, refreshing: Boolean, modifier: Modifier = Modifier) {
    val colors = PortusThemeTokens.colors
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .offset { IntOffset(0, lerp(-PullModuleHeight, 12.dp, pulled().coerceIn(0f, 1f)).roundToPx()) }
            .graphicsLayer { alpha = pulled().coerceIn(0f, 1f) }
            .shadow(6.dp, shape)
            .background(colors.surfaceElevated, shape)
            .border(1.dp, colors.textPrimary.copy(alpha = 0.08f), shape)
            .height(PullModuleHeight)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (refreshing) {
            PortusRunningPixels()
        } else {
            Canvas(Modifier.size(PixelRow)) {
                val lit = (pulled() * COUNTDOWN_PIXELS).toInt()
                drawPixelRow(colors.accent) { i -> if (i < lit) 1f else 0.2f }
            }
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
