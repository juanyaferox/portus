package sh.portus.designsystem.compose.components

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

private val MenuShape = RoundedCornerShape(24.dp)
private val MenuItemShape = RoundedCornerShape(18.dp)

/**
 * The look of every Portus menu, in the dock's language: full rounding, a 6 dp inset, an optional
 * micro-label [title] and pill-shaped items, on an acrylic panel with a hairline of light: what lies
 * right behind it (as [portusMenuBackdropSource] recorded it) blurred under a 50 % tint, while the
 * rest of the screen stays sharp. Without blur (before Android 12, or with nothing recorded) the
 * panel is nearly opaque instead, so nothing behind it competes with the options. The panel is as
 * wide as its longest option, which leaves the same margin after its text as before its icon.
 */
@Composable
fun PortusMenuSurface(
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val backdrop = LocalPortusMenuBackdrop.current
    val source = backdrop.layer.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
    val blurred = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    Column(
        modifier = modifier
            .widthIn(min = MenuMinWidth, max = MenuMaxWidth)
            .width(IntrinsicSize.Max)
            .onGloballyPositioned { origin = it.positionOnScreen() }
            .clip(MenuShape)
            .then(
                if (source == null) {
                    Modifier
                } else {
                    Modifier.drawBehind {
                        val radius = AcrylicBlur.toPx()
                        blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                        blurred.record {
                            translate(backdrop.origin.x - origin.x, backdrop.origin.y - origin.y) { drawLayer(source) }
                        }
                        drawLayer(blurred)
                    }
                },
            )
            .background(PortusThemeTokens.colors.surfaceElevated.copy(alpha = if (source == null) OpaqueTint else AcrylicTint))
            .border(1.dp, PortusThemeTokens.colors.textPrimary.copy(alpha = 0.08f), MenuShape)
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
            // Only the current choice says so: the rest may be plain actions.
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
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

/** The narrowest a menu gets, so a menu of one-word options does not shrink into a pill. */
private val MenuMinWidth = 144.dp

/** The widest a menu gets: longer options wrap. */
private val MenuMaxWidth = 288.dp

/** Room around the surface inside the popup window, so nothing at its edge gets clipped. */
private val ShadowRoom = 12.dp

/** How much an acrylic menu blurs what lies behind it. */
private val AcrylicBlur = 24.dp

/** The tint over that blur: enough to read the options, little enough to see colour through. */
private const val AcrylicTint = 0.50f

/** The tint with nothing blurred behind it. */
private const val OpaqueTint = 0.94f

/** What lies behind every menu: the app as it last drew, and where it sits on the screen. */
@Stable
class PortusMenuBackdrop {
    internal var layer: GraphicsLayer? by mutableStateOf(null)
    internal var origin: Offset by mutableStateOf(Offset.Zero)
}

val LocalPortusMenuBackdrop = staticCompositionLocalOf { PortusMenuBackdrop() }

/**
 * Records this content, as it draws, for the menus' acrylic. Apply it once, at the root of
 * everything a menu can open over; the content itself is drawn unchanged.
 */
fun Modifier.portusMenuBackdropSource(backdrop: PortusMenuBackdrop): Modifier = composed {
    val layer = rememberGraphicsLayer()
    DisposableEffect(backdrop, layer) {
        backdrop.layer = layer
        onDispose { if (backdrop.layer === layer) backdrop.layer = null }
    }
    onGloballyPositioned { backdrop.origin = it.positionOnScreen() }
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }
}

/**
 * A menu that opens below its anchor (above it if there is no room), with the surface's edge on
 * the anchor's visible edge: its right edge for an anchor in the right half, else its left edge.
 * [anchorInset] is the gap between the anchor's touch box and what is drawn (2 dp for circle
 * buttons).
 */
@Composable
fun PortusMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    anchorInset: Dp = 2.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalPortusWindowsHidden.current) return
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = expanded
    if (!visible.currentState && !visible.targetState) return
    val density = LocalDensity.current
    val position = remember(density, anchorInset) {
        with(density) { MenuPosition(ShadowRoom.roundToPx(), 6.dp.roundToPx(), anchorInset.roundToPx()) }
    }
    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = visible,
            enter = fadeIn(PortusMotion.arrive(180)) + scaleIn(PortusMotion.arrive(180), initialScale = 0.94f, transformOrigin = TransformOrigin(0.5f, 0f)),
            exit = fadeOut(PortusMotion.leave(120)) + scaleOut(PortusMotion.leave(120), targetScale = 0.97f, transformOrigin = TransformOrigin(0.5f, 0f)),
        ) {
            PortusMenuSurface(title = title, modifier = Modifier.padding(ShadowRoom).then(modifier), content = content)
        }
    }
}

/** Places a menu popup (which includes [room] on every side) against its anchor; see [PortusMenu]. */
internal class MenuPosition(private val room: Int, private val gap: Int, private val anchorInset: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val endAligned = anchorBounds.center.x > windowSize.width / 2
        val x = if (endAligned) {
            anchorBounds.right - anchorInset + room - popupContentSize.width
        } else {
            anchorBounds.left + anchorInset - room
        }
        val below = anchorBounds.bottom + gap - room
        val y = if (below + popupContentSize.height - room <= windowSize.height) {
            below
        } else {
            anchorBounds.top - gap - popupContentSize.height + room
        }
        return IntOffset(
            x.coerceIn(-room, maxOf(-room, windowSize.width - popupContentSize.width + room)),
            y.coerceAtLeast(-room),
        )
    }
}
