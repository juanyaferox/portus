package sh.portus.designsystem.compose.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** What a toast reports: drives its signal colour (accent, info, warning or danger). */
enum class ToastTone {
    SUCCESS,
    INFO,
    WARNING,
    ERROR,
}

/**
 * Hardware-instrument feedback pill: elevated warm graphite surface with circular tinted icon badge,
 * zero Material border outline. Tapping dismisses it.
 */
@Composable
fun PortusToast(
    message: String,
    icon: ImageVector,
    tone: ToastTone,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = PortusThemeTokens.colors
    val tint = when (tone) {
        ToastTone.SUCCESS -> colors.accent
        ToastTone.INFO -> colors.info
        ToastTone.WARNING -> colors.warn
        ToastTone.ERROR -> colors.danger
    }
    val shape = RoundedCornerShape(24.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .shadow(elevation = 16.dp, shape = shape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(shape)
            .background(colors.surfaceElevated)
            .clickable(enabled = onDismiss != null) { onDismiss?.invoke() }
            .padding(start = 10.dp, end = if (actionLabel != null) 6.dp else 16.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .background(tint.copy(alpha = 0.16f), CircleShape),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = message,
            fontFamily = InstrumentSansFamily,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary,
            fontSize = 14.sp,
            lineHeight = 19.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(actionLabel, color = tint, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
        }
    }
}
