package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.PortusSheetBody
import sh.portus.designsystem.compose.components.portusBackdrop
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.ChmodEditorUi
import sh.portus.presentation.browser.FolderSizeUi
import sh.portus.presentation.browser.PasteSheetUi
import sh.portus.presentation.browser.SessionTabUi
import sh.portus.presentation.transfers.NoRoomUi
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.browser.BrowserScreen
import sh.portus.ui.compose.browser.FileInspectorSheetContent
import sh.portus.ui.compose.browser.PasteSheetContent
import sh.portus.ui.compose.transfers.NoRoomDialog
import java.io.File

/** What a folder takes, in the inspector, and what is left on the server's disk. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class FolderSizeAndRoomTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(style: PortusThemeStyle = PortusThemeStyle.CARBON, content: @Composable () -> Unit) {
        compose.setContent {
            PortusTheme(style = style, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().portusBackdrop(), contentAlignment = Alignment.BottomCenter) { content() }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val folder = ChmodEditorUi(
        targetPaths = listOf("/srv/fotos"),
        title = "fotos",
        pathSubtitle = "/srv/fotos",
        sizeFormatted = "DIR",
        ownerDisplay = "ana:staff",
        modifiedAtEpochMillis = 1_700_000_000_000L,
        modeBits = 493,
        octalDisplay = "755",
        rwxDisplay = "rwxr-xr-x",
        isSingleItem = true,
        hasFolders = true,
    )

    @Test
    fun theSizeOfAFolderIsCountedWhenAskedAndSaysWhatItLeavesOut() {
        var inspector by mutableStateOf(folder)
        val intents = mutableListOf<BrowserIntent>()
        show { PortusSheetBody { FileInspectorSheetContent(inspector) { intents += it } } }
        capture("inspector-folder")
        compose.onNodeWithText("Calcular").performClick()
        assertEquals(listOf<BrowserIntent>(BrowserIntent.MeasureInspected), intents.toList())

        inspector = folder.copy(folderSize = FolderSizeUi("1.2 GB", files = 3_418, unreadableFolders = 0, isCounting = true))
        compose.onNodeWithText("CALCULANDO…").assertIsDisplayed()
        compose.onNodeWithText("1.2 GB · 3418 archivos").assertIsDisplayed()

        inspector = folder.copy(folderSize = FolderSizeUi("1.4 GB", files = 1, unreadableFolders = 2, isCounting = false))
        compose.onNodeWithText("1.4 GB · 1 archivo").assertIsDisplayed()
        compose.onNodeWithText("Sin contar 2 carpetas que no se pueden abrir").assertIsDisplayed()
        capture("inspector-folder-counted")
    }

    @Test
    fun theFolderSizeReadsInTheLightThemeToo() {
        val counted = folder.copy(folderSize = FolderSizeUi("1.2 GB", files = 3_418, unreadableFolders = 0, isCounting = true))
        show(PortusThemeStyle.LIGHT) { PortusSheetBody { FileInspectorSheetContent(counted) {} } }
        capture("inspector-folder-claro")
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun onASmallPhoneTheInspectorOfAFolderScrollsToItsButtons() {
        show { PortusSheetBody { FileInspectorSheetContent(folder) {} } }
        compose.onNodeWithText("Aplicar permisos").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Cerrar inspector").assertIsDisplayed()
    }

    @Test
    fun aSelectionOfFilesKnowsItsSizeAlready() {
        val batch = folder.copy(title = "3 elementos", isSingleItem = false, hasFolders = false, sizeFormatted = "238 MB", targetPaths = listOf("/a", "/b", "/c"))
        show { PortusSheetBody { FileInspectorSheetContent(batch) {} } }
        compose.onNodeWithText("238 MB").assertIsDisplayed()
        compose.onNodeWithText("Calcular").assertDoesNotExist()
        capture("inspector-batch")
    }

    @Test
    fun theFolderMenuSaysWhatIsLeftOnItsDisk() {
        var state by mutableStateOf(
            BrowserState(
                tabs = listOf(SessionTabUi("h", "servidor1", isConnected = true, isActive = true, accentKey = "emerald")),
                activeHostId = "h",
                freeBytes = 128_849_018_880,
            ),
        )
        show { BrowserScreen(state = state, transfers = TransfersState(), onIntent = {}, onTransfersIntent = {}, onGoToHosts = {}) }
        compose.onNodeWithContentDescription("Más acciones").performClick()
        compose.onNodeWithText("LIBRE 120 GB").assertIsDisplayed()
        state = state.copy(freeBytes = null)
        compose.onNodeWithText("LIBRE", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Ir a ruta…").assertIsDisplayed()
    }

    @Test
    fun pastingOrUploadingWhatDoesNotFitSaysSoAndLetsGoOn() {
        val sheet = PasteSheetUi(
            isMove = false, count = 1, destination = "servidor1:/srv", names = "copia.tar", total = "8 GB", shortOfSpace = "1.2 GB",
        )
        var pasted = 0
        var uploaded = 0
        var asking by mutableStateOf(false)
        show {
            PortusSheetBody { PasteSheetContent(sheet, onPaste = { pasted++ }, onDiscard = {}, onClose = {}) }
            if (asking) NoRoomDialog(NoRoomUi("/srv", size = "8 GB", free = "1.2 GB"), onUpload = { uploaded++ }, onDismiss = {})
        }
        compose.onNodeWithText("No cabe: en el servidor solo hay 1.2 GB libres").assertIsDisplayed()
        capture("paste-no-room")
        compose.onNodeWithText("Pegar aquí").performClick()
        assertEquals(1, pasted)

        asking = true
        compose.onNodeWithText("Ocupa 8 GB y en ese disco solo hay 1.2 GB libres.").assertIsDisplayed()
        compose.onNodeWithText("Subir igualmente").performClick()
        assertEquals(1, uploaded)
    }
}
