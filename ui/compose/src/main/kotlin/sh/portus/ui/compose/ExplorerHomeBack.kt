package sh.portus.ui.compose

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import sh.portus.designsystem.compose.components.PortusExitHint

/** How long, after a first back on the explorer, a second one leaves the app. */
internal const val EXIT_WINDOW_MILLIS = 2_000L
internal const val EXIT_HINT_TEXT = "Vuelve a pulsar atrás para salir"

/** Whether the exit is armed, and how much of its window is left (1 → 0) for the hint's countdown. */
@Stable
internal class ExitGuard {
    var armed by mutableStateOf(false)
    var remaining by mutableFloatStateOf(1f)
}

/**
 * System back between screens. The explorer is home: from any other screen, back goes to it, never
 * to the screen seen before. On the explorer (once it has nothing of its own left to undo: selection,
 * search, folders — its handlers are registered later, so they come first) the first back arms the
 * exit and the second one within [EXIT_WINDOW_MILLIS] is left to the system, which leaves the app.
 *
 * Call it before composing the screens, so their own back handlers take precedence over this one.
 */
@Composable
internal fun rememberExplorerHomeBack(
    onExplorer: Boolean,
    onGoToExplorer: () -> Unit,
    onExitArmed: () -> Unit = {},
): ExitGuard {
    val guard = remember { ExitGuard() }
    val latestOnExitArmed by rememberUpdatedState(onExitArmed)

    LaunchedEffect(guard.armed, onExplorer) {
        if (!guard.armed) return@LaunchedEffect
        if (!onExplorer) {
            guard.armed = false
            return@LaunchedEffect
        }
        latestOnExitArmed()
        // Frame time, not an animation: the window keeps its length even with system animations off.
        val start = withFrameMillis { it }
        do {
            val elapsed = withFrameMillis { it } - start
            guard.remaining = (1f - elapsed.toFloat() / EXIT_WINDOW_MILLIS).coerceAtLeast(0f)
        } while (elapsed < EXIT_WINDOW_MILLIS)
        guard.armed = false
    }

    BackHandler(enabled = !(onExplorer && guard.armed)) {
        if (onExplorer) {
            guard.remaining = 1f
            guard.armed = true
        } else {
            onGoToExplorer()
        }
    }
    return guard
}

/** The hint for [guard], drawn where the root places it (above the dock). */
@Composable
internal fun ExitHint(guard: ExitGuard, modifier: Modifier = Modifier) {
    PortusExitHint(
        visible = guard.armed,
        message = EXIT_HINT_TEXT,
        remaining = { guard.remaining },
        modifier = modifier,
    )
}
