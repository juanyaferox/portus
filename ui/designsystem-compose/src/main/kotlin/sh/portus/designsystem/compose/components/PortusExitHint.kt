package sh.portus.designsystem.compose.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

private const val COUNTDOWN_PIXELS = 4
private val PixelSize = 4.dp
private val PixelGap = 2.dp
private val HintShape = RoundedCornerShape(20.dp)

/**
 * The "back again to leave" hint. Not a toast: a compact capsule in ink on the canvas (the active
 * dock key's inversion), no icon badge and no shadow, with the message and four square pixels
 * (the Doto / app-icon pixel) that go dark one by one as the window to confirm runs out.
 * [remaining] is the share of that window left, 1 → 0, read at draw time only.
 * Screen readers hear the message once (polite live region); the pixels are decoration.
 */
@Composable
fun PortusExitHint(
    visible: Boolean,
    message: String,
    remaining: () -> Float,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(PortusMotion.arrive()) +
            slideInVertically(PortusMotion.arrive()) { it / 2 } +
            scaleIn(PortusMotion.arrive(), initialScale = 0.94f),
        exit = fadeOut(PortusMotion.leave()) + scaleOut(PortusMotion.leave(), targetScale = 0.97f),
    ) {
        val colors = PortusThemeTokens.colors
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .widthIn(max = 340.dp)
                .heightIn(min = 40.dp)
                .clip(HintShape)
                .background(colors.textPrimary)
                .padding(start = 18.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(
                text = message,
                fontFamily = InstrumentSansFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = colors.canvas,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(12.dp))
            CountdownPixels(remaining = remaining, ink = colors.canvas)
        }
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
