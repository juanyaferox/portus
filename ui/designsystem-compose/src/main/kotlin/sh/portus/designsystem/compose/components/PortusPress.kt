package sh.portus.designsystem.compose.components

import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.DpSize
import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** A press always reads for at least this long, even after a quick tap inside a scrolling list. */
private const val MIN_PRESS_MILLIS = 150L

/**
 * How every Portus control answers a press: it sinks to [pressedScale] and its [shape] lifts a
 * tone (drawn [inset] inside the element), then springs back. Inside scrolling lists Compose reports a quick tap's press and release
 * almost together, so the pressed look is held for [MIN_PRESS_MILLIS] to stay visible. The same tone
 * marks the control a keyboard is on. Put it before the element's clip and background so both move
 * together.
 */
fun Modifier.portusPressFeedback(
    interactionSource: InteractionSource,
    shape: Shape,
    pressedScale: Float = 0.94f,
    inset: DpSize = DpSize.Zero,
): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val focused by interactionSource.collectIsFocusedAsState()
    val lit = pressed || focused
    LaunchedEffect(interactionSource) {
        var pressedAt = 0L
        interactionSource.interactions.collectLatest { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    pressedAt = SystemClock.uptimeMillis()
                    pressed = true
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    val held = SystemClock.uptimeMillis() - pressedAt
                    if (held < MIN_PRESS_MILLIS) delay(MIN_PRESS_MILLIS - held)
                    pressed = false
                }
            }
        }
    }
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) tween(durationMillis = 70) else spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow),
        label = "press-scale",
    )
    val lift by animateColorAsState(
        targetValue = PortusThemeTokens.colors.textPrimary.copy(alpha = if (lit) 0.16f else 0f),
        animationSpec = tween(durationMillis = if (lit) 70 else 220),
        label = "press-lift",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.drawWithContent {
        drawContent()
        if (lift.alpha > 0f) {
            val dx = inset.width.toPx()
            val dy = inset.height.toPx()
            val area = Size(size.width - 2 * dx, size.height - 2 * dy)
            translate(dx, dy) { drawOutline(shape.createOutline(area, layoutDirection, this), lift) }
        }
    }
}

/**
 * A clickable with [portusPressFeedback] instead of the platform ripple. [onClickLabel] and
 * [onLongClickLabel] tell TalkBack what each press does, when the element's own text does not.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.portusPressable(
    shape: Shape,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    role: Role = Role.Button,
    pressedScale: Float = 0.94f,
    inset: DpSize = DpSize.Zero,
    onClickLabel: String? = null,
    onLongClickLabel: String? = null,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    portusPressFeedback(interaction, shape, pressedScale, inset)
        .combinedClickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = role,
            onClickLabel = onClickLabel,
            onLongClickLabel = onLongClickLabel,
            onLongClick = onLongClick,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                onClick()
            },
        )
}
