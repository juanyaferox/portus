package sh.portus.designsystem.compose.components

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * Portus motion: things arrive with a decelerating curve and leave faster and lighter than they
 * came, so changes read as natural without slowing anyone down. Every animated change in the app
 * goes through these tokens and the helpers below.
 */
object PortusMotion {
    /** Fast out, gentle landing: for things that arrive. */
    val Arrive = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Quick start, no landing: for things that leave. */
    val Leave = CubicBezierEasing(0.3f, 0f, 1f, 1f)

    const val ENTER_MILLIS = 280
    const val EXIT_MILLIS = 140
    const val SWAP_DELAY_MILLIS = 60

    fun <T> arrive(durationMillis: Int = ENTER_MILLIS, delayMillis: Int = 0): FiniteAnimationSpec<T> =
        tween(durationMillis, delayMillis, Arrive)

    fun <T> leave(durationMillis: Int = EXIT_MILLIS): FiniteAnimationSpec<T> = tween(durationMillis, easing = Leave)

    /**
     * Inflating, 0 → 1, like a balloon: a 120 ms beat (the dock may still be shrinking back from a
     * selection), then 240 ms swelling softly to 7 % past full size and 120 ms settling back.
     */
    fun inflate(): FiniteAnimationSpec<Float> = keyframes {
        delayMillis = 120
        durationMillis = 360
        0f at 0 using FastOutSlowInEasing
        1.07f at 240 using FastOutSlowInEasing
        1f at 360
    }

    /** Deflating, 1 → 0: quick, with the leaving curve. */
    fun deflate(): FiniteAnimationSpec<Float> = tween(180, easing = Leave)
}

/**
 * Swaps whole screens or a screen's main content. [direction] says where the new content comes
 * from: 1 = forward (drill in, next tab), -1 = back, 0 = in place. The new content fades in and
 * travels a short way; the old one fades out quickly. [contentKey] decides what counts as "new".
 */
@Composable
fun <S> PortusScreenSwitch(
    targetState: S,
    modifier: Modifier = Modifier,
    label: String = "screen",
    contentKey: (S) -> Any? = { it },
    direction: (from: S, to: S) -> Int = { _, _ -> 0 },
    content: @Composable AnimatedContentScope.(S) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        contentKey = contentKey,
        contentAlignment = Alignment.TopStart,
        transitionSpec = { screenTransform(direction(initialState, targetState)) },
        label = label,
        content = content,
    )
}

private fun <S> AnimatedContentTransitionScope<S>.screenTransform(direction: Int): ContentTransform {
    val travel = if (direction == 0) {
        slideInVertically(PortusMotion.arrive(delayMillis = PortusMotion.SWAP_DELAY_MILLIS)) { it / 24 }
    } else {
        slideInHorizontally(PortusMotion.arrive(delayMillis = PortusMotion.SWAP_DELAY_MILLIS)) { width -> direction * width / 10 }
    }
    val enter = fadeIn(PortusMotion.arrive(delayMillis = PortusMotion.SWAP_DELAY_MILLIS)) + travel +
        scaleIn(PortusMotion.arrive(delayMillis = PortusMotion.SWAP_DELAY_MILLIS), initialScale = 0.985f)
    val exit = fadeOut(PortusMotion.leave()) + scaleOut(PortusMotion.leave(), targetScale = 0.99f)
    return (enter togetherWith exit).using(SizeTransform(clip = false))
}

/**
 * A piece of a screen that comes and goes (banners, strips, search): it unfolds into place as it
 * appears and leaves lightly, fading and folding away faster than it came.
 */
@Composable
fun PortusAppear(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(PortusMotion.arrive()) + expandVertically(PortusMotion.arrive(), expandFrom = Alignment.Top),
        exit = fadeOut(PortusMotion.leave()) + shrinkVertically(PortusMotion.leave(durationMillis = 180), shrinkTowards = Alignment.Top),
        content = content,
    )
}

/** A layer over the screen (viewer, lock): it settles in from slightly smaller and lifts away. */
@Composable
fun PortusOverlay(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(PortusMotion.arrive()) + scaleIn(PortusMotion.arrive(), initialScale = 0.96f),
        exit = fadeOut(PortusMotion.leave()) + scaleOut(PortusMotion.leave(), targetScale = 0.98f),
        content = content,
    )
}

/** Keeps the last non-null value so content can still draw while it animates away. */
private class LastValue<T : Any> { var value: T? = null }

/** [PortusAppear] for content built from a value that becomes null when it should go away. */
@Composable
fun <T : Any> PortusAppear(
    value: T?,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.(T) -> Unit,
) {
    val last = remember { LastValue<T>() }
    if (value != null) last.value = value
    PortusAppear(visible = value != null, modifier = modifier) { last.value?.let { content(it) } }
}

/** [PortusOverlay] for a layer built from a value that becomes null when it should go away. */
@Composable
fun <T : Any> PortusOverlay(
    value: T?,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.(T) -> Unit,
) {
    val last = remember { LastValue<T>() }
    if (value != null) last.value = value
    PortusOverlay(visible = value != null, modifier = modifier) { last.value?.let { content(it) } }
}

/**
 * A floating key that comes and goes (the upload key). It inflates: after [PortusMotion.inflate]'s
 * beat a point grows from its centre as a circle, uncovering the whole shape with a small bounce. It
 * deflates the same way back to a point, faster, when it goes (another screen, selecting).
 */
@Composable
fun PortusInflate(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = EnterTransition.None,
        exit = ExitTransition.None,
    ) {
        // AnimatedVisibility waits for this animation before it removes the content.
        val grown by transition.animateFloat(
            transitionSpec = { if (targetState == EnterExitState.Visible) PortusMotion.inflate() else PortusMotion.deflate() },
            label = "inflate",
        ) { state -> if (state == EnterExitState.Visible) 1f else 0f }
        Box(
            Modifier.graphicsLayer {
                scaleX = grown
                scaleY = grown
                // Settled (or bouncing past full size), the key draws whole, shadow included.
                clip = grown < 1f
                shape = InflatingCircle(grown)
            },
        ) { content() }
    }
}

/** A circle from the centre: [grown] 1 covers the whole box, its corners too. */
private class InflatingCircle(private val grown: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(Path().apply { addOval(Rect(center = size.center, radius = grown * size.maxDimension * 0.75f)) })
}
