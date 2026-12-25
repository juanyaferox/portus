package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import sh.portus.designsystem.compose.components.portusBackdrop
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.browser.BrowserDialogUi
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.transfers.ConflictChoice
import sh.portus.presentation.transfers.NameConflictUi
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.browser.BrowserScreen
import sh.portus.ui.compose.transfers.NameConflictDialog
import java.io.File

/** What the user sees when a name is already taken on the server. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class TakenNameDialogsTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val sent = mutableListOf<BrowserIntent>()

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().portusBackdrop()) { content() }
            }
        }
        compose.waitForIdle()
    }

    private fun showRename(dialog: BrowserDialogUi.Rename) = show {
        BrowserScreen(
            state = BrowserState(activeHostId = "h1", currentPath = "/srv", dialog = dialog),
            transfers = TransfersState(),
            onIntent = { sent += it },
            onTransfersIntent = {},
            onGoToHosts = {},
        )
    }

    /** The dialog is a window of its own: it is captured alone. */
    private fun captureDialog(name: String) {
        val root = ShadowDialog.getLatestDialog().window!!.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val rename = BrowserDialogUi.Rename("/srv/informe.pdf", "informe.pdf", "informe final.pdf")

    @Test
    fun aTakenNameIsToldUnderTheFieldAndCanBeCorrected() {
        showRename(rename.copy(error = UiMessage.ValidationError(ValidationReason.NAME_TAKEN)))
        captureDialog("rename-name-taken")
        compose.onNodeWithText("Ya hay un elemento con ese nombre").assertIsDisplayed()
        compose.onNodeWithText("informe final.pdf").assertIsDisplayed()
        compose.onNode(hasText("Renombrar") and hasClickAction()).assertIsEnabled().performClick()
        assertEquals(listOf<BrowserIntent>(BrowserIntent.ConfirmDialog), sent.toList())
    }

    @Test
    fun aNameOnItsWayIsNotSentTwice() {
        showRename(rename.copy(isSending = true))
        compose.onNode(hasText("Renombrar") and hasClickAction()).assertIsNotEnabled()
    }

    private val choices = mutableListOf<ConflictChoice>()

    private fun showConflict(conflict: NameConflictUi, isUpload: Boolean) = show {
        NameConflictDialog(conflict, isUpload = isUpload, onChoice = { choices += it }, onDismiss = {})
    }

    @Test
    fun pastingOverTakenNamesOffersReplaceKeepBothAndSkip() {
        showConflict(NameConflictUi("/srv/fotos", listOf("playa.jpg", "2024"), totalCount = 3, directoryConflicts = 1), isUpload = false)
        captureDialog("paste-conflict")
        compose.onNodeWithText("2 de 3 elementos tienen el mismo nombre que otros que ya están en la carpeta:").assertIsDisplayed()
        compose.onNodeWithText("Las carpetas no se reemplazan: lo nuevo se guarda con otro nombre.").assertIsDisplayed()
        compose.onNodeWithText("Reemplazar").performClick()
        compose.onNodeWithText("Mantener ambos").performClick()
        compose.onNodeWithText("Pega solo los que no existen").performClick()
        assertEquals(ConflictChoice.entries, choices.toList())
    }

    @Test
    fun replaceIsNotOfferedWhenOnlyFoldersClash() {
        showConflict(NameConflictUi("/srv", listOf("fotos"), totalCount = 1, directoryConflicts = 1), isUpload = false)
        captureDialog("paste-conflict-folder")
        compose.onNodeWithText("Mantener ambos").assertIsDisplayed()
        compose.onNodeWithText("Reemplazar").assertDoesNotExist()
    }

    @Test
    fun uploadsAskWithTheSameDialog() {
        showConflict(NameConflictUi("/srv", listOf("a.txt", "b.txt"), totalCount = 2, directoryConflicts = 0), isUpload = true)
        captureDialog("upload-conflict")
        compose.onNodeWithText("2 ya existen en el servidor").assertIsDisplayed()
        compose.onNodeWithText("Cancelar subida").assertIsDisplayed()
        compose.onNodeWithText("Sube solo los que no existen").assertIsDisplayed()
    }
}
