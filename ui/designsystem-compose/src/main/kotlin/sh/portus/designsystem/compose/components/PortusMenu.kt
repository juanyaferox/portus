package sh.portus.designsystem.compose.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

private val MenuShape = RoundedCornerShape(24.dp)
private val MenuItemShape = RoundedCornerShape(18.dp)

/**
 * The look of every Portus menu, in the dock's language: a raised surface with full rounding, a
 * 6 dp inset and a black shadow, an optional micro-label [title], and pill-shaped items.
 */
@Composable
fun PortusMenuSurface(
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .widthIn(min = 208.dp, max = 288.dp)
            .shadow(elevation = 20.dp, shape = MenuShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(MenuShape)
            .background(PortusThemeTokens.colors.surfaceElevated)
            .padding(6.dp),
    ) {
        if (title != null) {
            PortusMicroLabel(text = title, modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 6.dp))
        }
        content()
    }
}

/**
 * One menu option: a 48 dp pill with an optional icon. [selected] marks the current choice in the
 * signal colour with a dot; [danger] is for destructive actions.
 */
@Composable
fun PortusMenuItem(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = PortusThemeTokens.colors
    val ink = when {
        danger -> colors.danger
        selected -> colors.accent
        else -> colors.textPrimary
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .portusPressable(MenuItemShape, onClick = onClick, enabled = enabled)
            .clip(MenuItemShape)
            .background(if (selected) colors.accent.copy(alpha = 0.10f) else Color.Transparent)
            .padding(horizontal = 14.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (danger || selected) ink else colors.textMuted,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = label,
            fontFamily = InstrumentSansFamily,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = ink,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Spacer(Modifier.width(10.dp))
            Box(Modifier.size(6.dp).background(colors.accent, CircleShape))
        }
    }
}

/** Separates groups of options, like the dotted dividers elsewhere. */
@Composable
fun PortusMenuDivider() {
    PortusDottedDivider(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
}

/** A dropdown that opens from its anchor and shows a [PortusMenuSurface]. */
@Composable
fun PortusMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    offset: DpOffset = DpOffset(0.dp, 6.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        offset = offset,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier,
    ) {
        PortusMenuSurface(title = title, modifier = Modifier.padding(horizontal = 8.dp), content = content)
    }
}
