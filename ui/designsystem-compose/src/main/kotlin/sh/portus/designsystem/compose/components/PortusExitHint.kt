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
import sh.portus.designsystem.compose.theme.PortusThemeTokens

private const val COUNTDOWN_PIXELS = 4
private val PixelSize = 4.dp
private val PixelGap = 2.dp

/**
 * The "back again to leave" hint: the message capsule inverted (ink on canvas, like the active dock
 * key), so it reads as a call to act rather than news, with four square pixels (the Doto / app-icon
 * pixel) that go dark one by one as the window to confirm runs out. [remaining] is the share of
 * that window left, 1 → 0, read at draw time only. The pixels are decoration.
 */
@Composable
fun PortusExitHint(
    visible: Boolean,
    message: String,
    remaining: () -> Float,
    modifier: Modifier = Modifier,
) {
    PortusMessageSlot(value = message.takeIf { visible }, modifier = modifier) { text ->
        val colors = PortusThemeTokens.colors
        PortusMessageCapsule(
            message = text,
            container = colors.textPrimary,
            ink = colors.canvas,
            trailing = { CountdownPixels(remaining = remaining, ink = colors.canvas) },
        )
    }
}

/** Lit pixels = the share of the window left, rounded up; they go dark from the right. */
@Composable
private fun CountdownPixels(remaining: () -> Float, ink: Color) {
    val width = PixelSize * COUNTDOWN_PIXELS + PixelGap * (COUNTDOWN_PIXELS - 1)
    Canvas(Modifier.size(width = width, height = PixelSize)) {
        val lit = ceil(remaining().coerceIn(0f, 1f) * COUNTDOWN_PIXELS).toInt()
        val px = PixelSize.toPx()
        val pitch = px + PixelGap.toPx()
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
