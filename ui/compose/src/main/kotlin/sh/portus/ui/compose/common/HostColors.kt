package sh.portus.ui.compose.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** Color a saved host was tagged with in the host editor ("emerald" | "sky" | "amber"). */
@Composable
@ReadOnlyComposable
fun hostAccentColor(key: String): Color {
    val colors = PortusThemeTokens.colors
    return when (key) {
        "sky" -> colors.info
        "amber" -> colors.warn
        else -> colors.accent
    }
}
