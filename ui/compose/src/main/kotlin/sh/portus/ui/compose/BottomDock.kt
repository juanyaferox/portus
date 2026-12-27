package sh.portus.ui.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import sh.portus.designsystem.compose.components.PortusDockCapsule
import sh.portus.designsystem.compose.components.PortusDockKey
import sh.portus.designsystem.compose.components.PortusInflate
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.presentation.common.countLabel

/** What the floating dock holds: the tabs, the explorer's selection actions or its «+» bar. */
internal enum class DockMode { TABS, SELECTION, ADD }

/**
 * The explorer lends the dock its selection or its «+» bar only while it is on screen; with the link
 * down nothing can be added, so the tabs come back.
 */
internal fun dockModeOf(activeTab: PortusTab, canBrowse: Boolean, selectionMode: Boolean, addBarOpen: Boolean): DockMode = when {
    activeTab != PortusTab.BROWSER -> DockMode.TABS
    selectionMode -> DockMode.SELECTION
    addBarOpen && canBrowse -> DockMode.ADD
    else -> DockMode.TABS
}

/**
 * The dock never swaps components: the same capsule holds the tabs or widens to hold the selection
 * actions or the «+» bar (whose «×» lands where the «+» was). The «+» key, a sibling capsule, inflates
 * from a point when it comes and deflates when it goes (another screen, selecting, the bar open).
 */
@Composable
internal fun PortusBottomDock(
    activeTab: PortusTab,
    transferBadge: Int,
    mode: DockMode,
    showPlusKey: Boolean,
    onSelectTab: (PortusTab) -> Unit,
    onPlusClick: () -> Unit,
    selectionActions: @Composable () -> Unit,
    addActions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val fullInnerWidth = maxWidth - 12.dp
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            PortusDockCapsule {
                AnimatedContent(
                    targetState = mode,
                    transitionSpec = {
                        fadeIn(tween(durationMillis = 180, delayMillis = 90)) togetherWith
                            fadeOut(tween(durationMillis = 90)) using
                            SizeTransform(clip = true) { _, _ -> tween(durationMillis = 260) }
                    },
                    label = "dock",
                ) { shown ->
                    when (shown) {
                        DockMode.SELECTION -> Box(Modifier.width(fullInnerWidth)) { selectionActions() }
                        DockMode.ADD -> Box(Modifier.width(fullInnerWidth)) { addActions() }
                        DockMode.TABS -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PortusTab.entries.forEach { tab ->
                                PortusDockKey(
                                    icon = tab.icon,
                                    contentDescription = if (tab == PortusTab.BROWSER && transferBadge > 0) {
                                        "${tab.label}, ${countLabel(transferBadge, "transferencia en curso", "transferencias en curso")}"
                                    } else {
                                        tab.label
                                    },
                                    onClick = { onSelectTab(tab) },
                                    selected = tab == activeTab,
                                    role = Role.Tab,
                                    badge = if (tab == PortusTab.BROWSER && transferBadge > 0) {
                                        if (transferBadge > 9) "9+" else transferBadge.toString()
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            PortusInflate(visible = showPlusKey && mode == DockMode.TABS) {
                PortusDockCapsule {
                    PortusDockKey(
                        icon = PortusIcons.Plus,
                        contentDescription = "Añadir aquí",
                        onClick = onPlusClick,
                        signal = true,
                    )
                }
            }
        }
    }
}
