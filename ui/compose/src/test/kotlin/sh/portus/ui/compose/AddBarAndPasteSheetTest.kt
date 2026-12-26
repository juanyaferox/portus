package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.PortusDockCapsule
import sh.portus.designsystem.compose.components.portusBackdrop
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.browser.ClipboardUi
import sh.portus.presentation.browser.PasteSheetUi
import sh.portus.presentation.browser.SessionTabUi
import sh.portus.ui.compose.browser.AddBarActions
import sh.portus.ui.compose.browser.BrowserAddBar
import sh.portus.ui.compose.browser.BrowserPasteSheet
import sh.portus.ui.compose.browser.PasteSheetContent
import java.io.File

/** The «+» bar in the dock and the sheet «Pegar» opens, as the user sees and uses them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class AddBarAndPasteSheetTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private fun show(content: @Composable BoxScope.() -> Unit) {
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().portusBackdrop()) { content() }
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

    private fun showBar(canPaste: Boolean) = show {
        PortusDockCapsule(Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth()) {
            AddBarActions(
                canPaste = canPaste,
                onUploadFiles = { calls += "subir" },
                onNewFolder = { calls += "carpeta" },
                onPaste = { calls += "pegar" },
                onUploadFolder = { calls += "subir carpeta" },
                onNewFile = { calls += "archivo vacío" },
                onClose = { calls += "cerrar" },
            )
        }
    }

    @Test
    fun theBarOffersWhatCanBeAddedAndEachKeyDoesItsThing() {
        showBar(canPaste = true)
        capture("add-bar")
        compose.onNodeWithText("SUBIR").performClick()
        compose.onNodeWithText("CARPETA").performClick()
        compose.onNodeWithText("PEGAR").performClick()
        compose.onNodeWithContentDescription("Cerrar").performClick()
        assertEquals(listOf("subir", "carpeta", "pegar", "cerrar"), calls.toList())
    }

    @Test
    fun pegarStaysInItsPlaceButOffWhenThereIsNothingToPaste() {
        showBar(canPaste = false)
        compose.onNodeWithText("PEGAR").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("PEGAR").performClick()
        assertEquals(emptyList<String>(), calls.toList())
    }

    @Test
    fun masOpensSubirCarpetaAndArchivoVacio() {
        showBar(canPaste = true)
        compose.onNodeWithText("MÁS").performClick()
        compose.waitForIdle()
        capture("add-bar-more")
        compose.onNodeWithText("Subir carpeta").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("MÁS").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Archivo vacío").performClick()
        assertEquals(listOf("subir carpeta", "archivo vacío"), calls.toList())
    }

    private val copySheet = PasteSheetUi(
        isMove = false,
        count = 2,
        destination = "nas-casa:/srv/fotos",
        names = "app.log · photo.jpg",
        total = "238 MB",
    )

    @Test
    fun theSheetSaysWhatWillBePastedWhereAndHowMuch() {
        show {
            Box(Modifier.align(Alignment.BottomCenter)) {
                PasteSheetContent(sheet = copySheet, onPaste = { calls += "pegar aquí" }, onDiscard = { calls += "descartar" }, onClose = { calls += "cerrar" })
            }
        }
        capture("paste-sheet")
        compose.onNodeWithText("Copiar 2 elementos").assertIsDisplayed()
        compose.onNodeWithText("a nas-casa:/srv/fotos").assertIsDisplayed()
        compose.onNodeWithText("238 MB").assertIsDisplayed()
        compose.onNodeWithText("app.log · photo.jpg").assertIsDisplayed()

        compose.onNodeWithText("Pegar aquí").performClick()
        compose.onNodeWithText("Descartar").performClick()
        compose.onNodeWithContentDescription("Cerrar sin pegar").performClick()
        assertEquals(listOf("pegar aquí", "descartar", "cerrar"), calls.toList())
    }

    @Test
    fun aMoveSaysMover() {
        show { PasteSheetContent(sheet = copySheet.copy(isMove = true, count = 1, names = "app.log"), onPaste = {}, onDiscard = {}, onClose = {}) }
        compose.onNodeWithText("Mover 1 elemento").assertIsDisplayed()
    }

    @Test
    fun fromAnotherServerItSaysItGoesThroughThePhoneAndThatWhatWasCutStays() {
        var sheet by mutableStateOf(copySheet.copy(throughPhoneFrom = "pc"))
        show { PasteSheetContent(sheet = sheet, onPaste = {}, onDiscard = {}, onClose = {}) }
        compose.onNodeWithText("Desde pc · Pasa por el móvil").assertIsDisplayed()

        sheet = sheet.copy(originalStays = true)
        compose.waitForIdle()
        compose.onNodeWithText("Copiar 2 elementos").assertIsDisplayed()
        compose.onNodeWithText("Se copia: el original se queda en pc", substring = true).assertIsDisplayed()
    }

    // --- Wired to the explorer: each key asks the BrowserStore for its step ---

    private val intents = mutableListOf<BrowserIntent>()

    private val connected = BrowserState(
        tabs = listOf(SessionTabUi(hostId = "h1", hostName = "nas-casa", isConnected = true, isActive = true)),
        activeHostId = "h1",
        currentPath = "/srv/fotos",
        addBarOpen = true,
    )

    private val copiedHere = ClipboardUi(sourceHostId = "h1", paths = listOf("/srv/app.log"), mode = ClipboardMode.COPY)

    private var wired by mutableStateOf(connected)

    private fun showWiredBar(state: BrowserState) {
        wired = state
        show {
            PortusDockCapsule(Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth()) {
                BrowserAddBar(
                    state = wired,
                    onIntent = { intents += it },
                    onPickFiles = { host, folder -> calls += "archivos $host:$folder" },
                    onPickFolder = { host, folder -> calls += "carpeta $host:$folder" },
                )
            }
        }
    }

    private fun pickFromMas(item: String) {
        compose.onNodeWithText("MÁS").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(item).performClick()
        compose.waitForIdle()
    }

    @Test
    fun eachKeyOfTheBarAsksTheExplorerForItsStep() {
        showWiredBar(connected.copy(clipboard = copiedHere))
        compose.onNodeWithText("CARPETA").performClick()
        compose.onNodeWithText("PEGAR").performClick()
        pickFromMas("Archivo vacío")
        compose.onNodeWithContentDescription("Cerrar").performClick()
        assertEquals(
            listOf(BrowserIntent.OpenCreateFolder, BrowserIntent.OpenPasteSheet, BrowserIntent.OpenCreateFile, BrowserIntent.CloseAddBar),
            intents.toList(),
        )
        assertEquals(emptyList<String>(), calls.toList())
    }

    @Test
    fun theUploadKeysCloseTheBarAndOpenThePickerForThisFolder() {
        showWiredBar(connected)
        compose.onNodeWithText("SUBIR").performClick()
        pickFromMas("Subir carpeta")
        assertEquals(listOf(BrowserIntent.CloseAddBar, BrowserIntent.CloseAddBar), intents.toList())
        assertEquals(listOf("archivos h1:/srv/fotos", "carpeta h1:/srv/fotos"), calls.toList())
    }

    @Test
    fun pegarIsOnForWhatWasCopiedOnAnyServerAndNotWhilePasting() {
        showWiredBar(connected)
        compose.onNodeWithText("PEGAR").assertIsNotEnabled()

        wired = connected.copy(clipboard = copiedHere.copy(sourceHostId = "otro"))
        compose.waitForIdle()
        compose.onNodeWithText("PEGAR").assertIsEnabled()

        wired = connected.copy(clipboard = copiedHere, isMutating = true)
        compose.waitForIdle()
        compose.onNodeWithText("PEGAR").assertIsNotEnabled()

        wired = connected.copy(clipboard = copiedHere)
        compose.waitForIdle()
        compose.onNodeWithText("PEGAR").assertIsEnabled()
    }

    @Test
    fun thePasteSheetPastesDiscardsOrJustClosesKeepingTheClipboard() {
        wired = connected.copy(addBarOpen = false, clipboard = copiedHere, pasteSheetOpen = true)
        show { BrowserPasteSheet(state = wired, onIntent = { intents += it }) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.onNodeWithText("Copiar 1 elemento").assertIsDisplayed()
        compose.onNodeWithText("a nas-casa:/srv/fotos").assertIsDisplayed()

        compose.onNodeWithText("Pegar aquí").performClick()
        compose.onNodeWithText("Descartar").performClick()
        compose.onNodeWithContentDescription("Cerrar sin pegar").performClick()
        assertEquals(
            listOf(BrowserIntent.PasteClipboard, BrowserIntent.CancelClipboard, BrowserIntent.DismissPasteSheet),
            intents.toList(),
        )
    }

    @Test
    fun theSheetOnlyComesUpWhenPegarWasPressed() {
        wired = connected.copy(addBarOpen = false, clipboard = copiedHere, pasteSheetOpen = false)
        show { BrowserPasteSheet(state = wired, onIntent = { intents += it }) }
        compose.onNodeWithText("Pegar aquí").assertDoesNotExist()

        wired = wired.copy(pasteSheetOpen = true)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.onNodeWithText("Pegar aquí").assertIsDisplayed()
    }
}
