package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.presentation.browser.BrowserDialogUi
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.SessionLinkUi
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.browser.BrowserScreen

/** Before deleting, the dialog says what goes and that it does not come back. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class DeleteDialogTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun ask(vararg names: String, hasFolders: Boolean) {
        val dialog = BrowserDialogUi.DeleteConfirm(names.map { "/srv/$it" }, names.toList(), hasFolders)
        val state = BrowserState(activeHostId = "nas", currentPath = "/srv", link = SessionLinkUi.Connected, dialog = dialog)
        compose.setContent {
            PortusTheme { BrowserScreen(state, TransfersState(), onIntent = {}, onTransfersIntent = {}, onGoToHosts = {}) }
        }
    }

    @Test
    fun oneFileIsNamedInTheTitle() {
        ask("notas.txt", hasFolders = false)
        compose.onNodeWithText("¿Borrar «notas.txt»?").assertExists()
        compose.onNodeWithText("No se puede deshacer.").assertExists()
        compose.onAllNodesWithText("notas.txt").assertCountEquals(0)
    }

    @Test
    fun severalAreListedAndTheirFoldersGoWhole() {
        ask("fotos", "notas.txt", hasFolders = true)
        compose.onNodeWithText("¿Borrar 2 elementos?").assertExists()
        compose.onNodeWithText("fotos").assertExists()
        compose.onNodeWithText("Las carpetas se borran con todo lo que tienen dentro. No se puede deshacer.").assertExists()
    }
}
