package sh.portus.designsystem.compose.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import sh.portus.designsystem.compose.theme.PortusThemeTokens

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
            trailing = { PortusCountdownPixels(remaining = remaining, ink = colors.canvas) },
        )
    }
}
