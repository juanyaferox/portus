package sh.portus.designsystem.compose.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** Every dock key is this size, so tabs, actions and the upload key line up. */
val DockKeySize = 52.dp

/**
 * What the floating dock covers at the bottom of a screen: the 64 dp capsule plus its 16 dp margin.
 * A list leaves this under its last item, plus the same gap it has at the top.
 */
val DockClearance = 80.dp

/**
 * The floating capsule every bottom control lives in: navigation, selection actions and the
 * upload key share its 64 dp height, 6 dp inset, full rounding and black shadow.
 */
@Composable
fun PortusDockCapsule(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .shadow(elevation = 20.dp, shape = CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(CircleShape)
            .background(PortusThemeTokens.colors.surface)
            .padding(6.dp),
        content = content,
    )
}

/** A round dock key: a tab ([selected] inverts it) or the signal key ([signal]). [contentDescription] also says what [badge] counts. */
@Composable
fun PortusDockKey(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    signal: Boolean = false,
    badge: String? = null,
    role: Role = Role.Button,
) {
    val colors = PortusThemeTokens.colors
    val fill = when {
        signal -> colors.accent
        selected -> colors.textPrimary
        else -> Color.Transparent
    }
    val ink = when {
        signal -> colors.onAccent
        selected -> colors.canvas
        else -> colors.textMuted
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(DockKeySize)
            .portusPressable(CircleShape, onClick = onClick, role = role)
            .clip(CircleShape)
            .background(fill)
            .then(if (role == Role.Tab) Modifier.semantics { this.selected = selected } else Modifier),
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, tint = ink, modifier = Modifier.size(21.dp))
        if (badge != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-6).dp, y = 6.dp)
                    .size(16.dp)
                    .background(colors.accent, CircleShape)
                    .clearAndSetSemantics {},
            ) {
                Text(text = badge, fontSize = 8.5.sp.fixed(), lineHeight = 22.sp.fixed(), fontWeight = FontWeight.Bold, color = colors.onAccent)
            }
        }
    }
}

/** A labelled action key that shares the dock's height; [danger] tints it for destructive actions. */
@Composable
fun PortusDockAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val colors = PortusThemeTokens.colors
    val ink = if (danger) colors.danger else colors.textPrimary
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(DockKeySize)
            .alpha(if (enabled) 1f else 0.35f)
            .portusPressable(CircleShape, onClick = onClick, enabled = enabled)
            .clip(CircleShape)
            .background(if (danger) colors.dangerSoft else Color.Transparent),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = ink, modifier = Modifier.size(19.dp))
        Spacer(Modifier.height(3.dp))
        PortusMicroLabel(text = label, color = if (danger) colors.danger else colors.textMuted, tight = true)
    }
}
