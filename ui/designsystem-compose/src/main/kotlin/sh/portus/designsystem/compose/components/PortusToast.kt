package sh.portus.designsystem.compose.components

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** What a toast reports: drives the colour and the shape of its pixel mark. */
enum class ToastTone {
    SUCCESS,
    INFO,
    WARNING,
    ERROR,
}

/** Toasts are modules with short corners, squarer than the exit hint's capsule. */
private val ToastShape = RoundedCornerShape(12.dp)

/**
 * A toast («Píxel»): a module with short corners on the raised surface, a faint hairline and a soft
 * shadow. Before the text, the tone's 5×5 pixel mark in its colour (a check for done, an i for
 * news, ! for a warning, × for an error); after it, the four countdown pixels of the exit hint,
 * which go dark as [remaining] (1 → 0, read at draw time only) runs out. The text says what
 * happened; both marks are decoration. Every toast goes by itself; tapping it closes it sooner.
 */
@Composable
fun PortusToast(
    message: String,
    tone: ToastTone,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    remaining: () -> Float = { 1f },
) {
    val colors = PortusThemeTokens.colors
    val signal = when (tone) {
        ToastTone.SUCCESS -> colors.accent
        ToastTone.INFO -> colors.info
        ToastTone.WARNING -> colors.warn
        ToastTone.ERROR -> colors.danger
    }
    PortusMessageCapsule(
        message = message,
        container = colors.surfaceElevated,
        ink = colors.textPrimary,
        shape = ToastShape,
        modifier = modifier
            .shadow(elevation = 6.dp, shape = ToastShape, ambientColor = Color.Black, spotColor = Color.Black)
            .border(1.dp, colors.textPrimary.copy(alpha = 0.08f), ToastShape)
            .portusPressable(ToastShape, onClick = onDismiss, pressedScale = 0.97f)
            .semantics {
                dismiss {
                    onDismiss()
                    true
                }
            },
        leading = { PortusPixelGlyph(rows = tone.glyph(), color = signal) },
        trailing = { PortusCountdownPixels(remaining = remaining, ink = colors.textMuted) },
    )
}
