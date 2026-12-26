package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.presentation.hosts.HostsState
import sh.portus.presentation.transfers.PendingShareUi
import sh.portus.ui.compose.hosts.HostsScreen

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h832dp-xxhdpi")
class PendingShareBannerTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun whatWasSharedAndWhatToDoReadWhole() {
        val shared = PendingShareUi(List(3) { "content://$it" }, listOf("factura_marzo_2026.pdf", "captura.png", "notas.txt"), "4.8 MB")
        compose.setContent { PortusTheme { HostsScreen(HostsState(), onIntent = {}, pendingShare = shared) } }
        listOf("3 archivos compartidos", "carpeta").forEach { text ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertFalse("«$text» is cut", layouts.single().let { it.isLineEllipsized(it.lineCount - 1) })
        }
    }
}
