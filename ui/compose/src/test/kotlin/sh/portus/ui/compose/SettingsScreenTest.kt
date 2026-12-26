package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.presentation.settings.SettingsState
import sh.portus.ui.compose.settings.SettingsScreen

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h832dp-xxhdpi")
class SettingsScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun noThemeNameIsCutOnANarrowPhone() {
        compose.setContent {
            PortusTheme { SettingsScreen(state = SettingsState(), deviceAuthAvailable = true, appVersion = "1.0.0", onIntent = {}, onToggleAppLock = {}) }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Oscuro"))
        listOf("Oscuro", "Grafito", "OLED", "Claro", "Auto").forEach { name ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertFalse("«$name» is cut", layouts.single().isLineEllipsized(0))
        }
    }
}
