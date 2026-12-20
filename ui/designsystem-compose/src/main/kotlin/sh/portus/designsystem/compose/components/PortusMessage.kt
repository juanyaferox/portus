package sh.portus.designsystem.compose.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.theme.InstrumentSansFamily

/** Every bottom message (toasts, the exit hint) has this shape: full rounding at one line. */
internal val MessageShape = RoundedCornerShape(22.dp)

/**
 * The one place a bottom message comes and goes. It arrives with [PortusMotion.arrive] (fade, a
 * rise of half its height, 94 % scale) and leaves faster; a newer [value] replaces the one showing
 * the same way, so there is never more than one. Messages stay centred on their bottom edge.
 */
@Composable
fun <T : Any> PortusMessageSlot(
    value: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = value,
        modifier = modifier,
        contentAlignment = Alignment.BottomCenter,
        transitionSpec = {
            val enter = fadeIn(PortusMotion.arrive()) +
                slideInVertically(PortusMotion.arrive()) { it / 2 } +
                scaleIn(PortusMotion.arrive(), initialScale = 0.94f)
            val exit = fadeOut(PortusMotion.leave()) + scaleOut(PortusMotion.leave(), targetScale = 0.97f)
            (enter togetherWith exit).using(SizeTransform(clip = false) { _, _ -> snap() })
        },
        label = "message",
    ) { shown ->
        if (shown != null) content(shown)
    }
}

/**
 * The module every bottom message is drawn in ([shape]: the capsule for the exit hint, short
 * corners for toasts): as wide as its text (up to 340 dp), 44 dp tall at one line, Instrument
 * Sans 13 sp medium, optional pieces before and after the text. Screen readers
 * hear it once when it appears (polite live region), and it never takes focus.
 */
@Composable
internal fun PortusMessageCapsule(
    message: String,
    container: Color,
    ink: Color,
    modifier: Modifier = Modifier,
    shape: Shape = MessageShape,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .widthIn(max = 340.dp)
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(container)
            .padding(start = if (leading != null) 16.dp else 18.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Text(
            text = message,
            fontFamily = InstrumentSansFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = ink,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}
