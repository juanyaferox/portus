package sh.portus.designsystem.compose.components

import androidx.compose.runtime.compositionLocalOf

/**
 * When true, components that open a window of their own ([PortusSheet], [PortusDialog],
 * [PortusMenu]) stay uncomposed so nothing can draw over a covering layer such as the app lock.
 * Whatever owns their open flag keeps it, so they come back as they were once this turns false.
 */
val LocalPortusWindowsHidden = compositionLocalOf { false }
