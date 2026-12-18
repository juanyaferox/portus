package sh.portus.designsystem.compose.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/**
 * How every Portus control answers a press: it sinks to [pressedScale] with a short spring and its
 * [shape] lifts one tone. Put it before the element's clip and background so both move together.
 */
fun Modifier.portusPressFeedback(
    interactionSource: InteractionSource,
    shape: Shape,
    pressedScale: Float = 0.96f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium),
        label = "press-scale",
    )
    val lift by animateColorAsState(
        targetValue = PortusThemeTokens.colors.textPrimary.copy(alpha = if (pressed) 0.10f else 0f),
        label = "press-lift",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.drawWithContent {
        drawContent()
        if (lift.alpha > 0f) drawOutline(shape.createOutline(size, layoutDirection, this), lift)
    }
}

/** A clickable with [portusPressFeedback] instead of the platform ripple. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.portusPressable(
    shape: Shape,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    role: Role = Role.Button,
    pressedScale: Float = 0.96f,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    portusPressFeedback(interaction, shape, pressedScale)
        .combinedClickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = role,
            onLongClick = onLongClick,
            onClick = onClick,
        )
}
