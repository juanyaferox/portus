package sh.portus.designsystem.compose.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** What a toast reports: drives its signal dot (accent, info, warning or danger). */
enum class ToastTone {
    SUCCESS,
    INFO,
    WARNING,
    ERROR,
}

/**
 * A toast: the message capsule on the raised surface, as wide as its text, with a 6 dp signal dot
 * in the tone's colour before it (the text says what happened; the dot only echoes it). No icon
 * badge, a faint hairline and a soft shadow. Tapping it closes it; [closable] adds a close mark for
 * messages that wait to be closed (errors).
 */
@Composable
fun PortusToast(
    message: String,
    tone: ToastTone,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    closable: Boolean = false,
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
        modifier = modifier
            .shadow(elevation = 6.dp, shape = MessageShape, ambientColor = Color.Black, spotColor = Color.Black)
            .border(1.dp, colors.textPrimary.copy(alpha = 0.08f), MessageShape)
            .portusPressable(MessageShape, onClick = onDismiss, pressedScale = 0.97f)
            .semantics {
                dismiss {
                    onDismiss()
                    true
                }
            },
        leading = { Box(Modifier.size(6.dp).background(signal, CircleShape)) },
        trailing = if (closable) {
            {
                Icon(
                    imageVector = PortusIcons.Close,
                    contentDescription = "Cerrar aviso",
                    tint = colors.textMuted,
                    modifier = Modifier.size(14.dp),
                )
            }
        } else {
            null
        },
    )
}
