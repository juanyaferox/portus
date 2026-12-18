package sh.portus.designsystem.compose.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Flat progress bar used for transfers: one continuous track, no Material 3 gap or end dot, which
 * read as a second bar at 3–4 dp. `progress == null` draws the indeterminate variant.
 */
@Composable
fun PortusProgressBar(
    progress: Float?,
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
) {
    val barModifier = modifier.fillMaxWidth().height(height)
    if (progress != null) {
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = barModifier,
            color = color,
            trackColor = trackColor,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    } else {
        LinearProgressIndicator(
            modifier = barModifier,
            color = color,
            trackColor = trackColor,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
        )
    }
}

/**
 * Fades the start/end of a horizontally scrolling row while there is more content that way, so a
 * clipped chip or pill reads as "scroll for more" instead of a layout bug. Apply it before
 * `horizontalScroll(state)` so it works in viewport coordinates.
 */
/**
 * Dissolves scrolled content over the top [edge] of a list or grid, so rows and cells fade out
 * before they reach whatever divides them from the header above. Only while scrolled.
 */
fun Modifier.topFadingEdge(state: androidx.compose.foundation.gestures.ScrollableState, edge: Dp = 28.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val height = edge.toPx().coerceAtMost(size.height / 3f)
        if (height > 0f && state.canScrollBackward) {
            drawRect(
                brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = height),
                topLeft = Offset.Zero,
                size = Size(size.width, height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

fun Modifier.horizontalFadingEdges(state: ScrollState, edge: Dp = 20.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val width = edge.toPx().coerceAtMost(size.width / 3f)
        if (width <= 0f) return@drawWithContent
        if (state.value > 0) {
            drawRect(
                brush = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = width),
                topLeft = Offset.Zero,
                size = Size(width, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
        if (state.value < state.maxValue) {
            drawRect(
                brush = Brush.horizontalGradient(
                    listOf(Color.Black, Color.Transparent),
                    startX = size.width - width,
                    endX = size.width,
                ),
                topLeft = Offset(size.width - width, 0f),
                size = Size(width, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }
