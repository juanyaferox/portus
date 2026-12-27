package sh.portus.ui.compose

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import sh.portus.designsystem.compose.components.PortusMotion
import sh.portus.designsystem.compose.icons.PortusIcons

/** The app's screens, in the dock's order, which is also the order a swipe walks them in. */
internal enum class PortusTab(
    val label: String,
    val icon: ImageVector,
) {
    HOSTS("Servidores", PortusIcons.Server),
    BROWSER("Explorar", PortusIcons.FolderOutline),
    SETTINGS("Ajustes", PortusIcons.Settings),
}

/** Which screen is shown is the pager's page: one place, moved by a swipe or by [show]. */
@Composable
internal fun rememberTabPages(initial: PortusTab = PortusTab.HOSTS): PagerState =
    rememberPagerState(initialPage = initial.ordinal) { PortusTab.entries.size }

/** The screen shown, or the one a swipe or a jump is heading to (so the dock lights it at once). */
internal val PagerState.tab: PortusTab
    get() = PortusTab.entries[targetPage]

/** Goes to [tab] the way a swipe would, past the screens in between. */
internal suspend fun PagerState.show(tab: PortusTab) {
    animateScrollToPage(tab.ordinal, animationSpec = PortusMotion.arrive())
}

/**
 * The screens side by side: a swipe moves to the neighbour, without wrapping at the ends. While
 * [swipeEnabled] is false (selecting in the explorer, a viewer or the lock on top) only [show] moves.
 */
@Composable
internal fun PortusTabPager(
    pages: PagerState,
    swipeEnabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (PortusTab) -> Unit,
) {
    HorizontalPager(
        state = pages,
        modifier = modifier,
        userScrollEnabled = swipeEnabled,
        verticalAlignment = Alignment.Top,
        key = { PortusTab.entries[it] },
    ) { page ->
        content(PortusTab.entries[page])
    }
}
