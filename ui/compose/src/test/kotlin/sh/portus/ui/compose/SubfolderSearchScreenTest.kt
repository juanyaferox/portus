package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.portusBackdrop
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.FileItemUi
import sh.portus.presentation.browser.SessionTabUi
import sh.portus.presentation.browser.SubfolderSearchUi
import sh.portus.presentation.common.FileVisualKind
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.browser.BrowserScreen
import java.io.File

/** Looking for a name in the open folder and below. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class SubfolderSearchScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(BrowserState())
    private val intents = mutableListOf<BrowserIntent>()

    private fun show(style: PortusThemeStyle, initial: BrowserState) {
        state = initial
        compose.setContent {
            PortusTheme(style = style, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().portusBackdrop()) {
                    BrowserScreen(state, TransfersState(), onIntent = { intents += it }, onTransfersIntent = {}, onGoToHosts = {})
                }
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

    private fun item(path: String, size: String, subfolder: String? = null, directory: Boolean = false): FileItemUi {
        val name = path.substringAfterLast('/')
        return FileItemUi(
            path = path, fullName = name, displayName = name.substringBeforeLast('.'),
            kind = if (directory) FileVisualKind.FOLDER else FileVisualKind.DOCUMENT,
            extensionBadge = name.substringAfterLast('.', "").uppercase().ifEmpty { null },
            isDirectory = directory, isSymlink = false, symlinkTarget = null, isHidden = false,
            sizeFormatted = size, sizeBytes = 1_000, octalPermissions = "644", rwxPermissions = "rw-r--r--", modeBits = 420,
            owner = "ana", group = "staff", modifiedAtEpochMillis = 1_700_000_000_000L, isSelected = false, subfolder = subfolder,
        )
    }

    private val here = listOf(item("/srv/factura-luz.pdf", "84 KB"))
    private val found = here + listOf(
        item("/srv/2024/facturas", "DIR", subfolder = "2024", directory = true),
        item("/srv/2024/facturas/factura-agua.pdf", "61 KB", subfolder = "2024/facturas"),
        item("/srv/casa/reforma/presupuestos/cocina/factura-encimera-definitiva-firmada.pdf", "1.2 MB", subfolder = "casa/reforma/presupuestos/cocina"),
    )
    private val filtering = BrowserState(
        tabs = listOf(SessionTabUi("h", "servidor1", isConnected = true, isActive = true, accentKey = "emerald")),
        activeHostId = "h",
        currentPath = "/srv",
        searchOpen = true,
        searchQuery = "factura",
        items = here,
        totalCount = here.size,
    )

    @Test
    fun aNameIsLookedForBelowTooWhenAsked() {
        show(PortusThemeStyle.CARBON, filtering)
        capture("search-before")
        compose.onNodeWithText("Buscar también en subcarpetas").performClick()
        compose.onNode(hasSetTextAction()).performImeAction()
        assertEquals(listOf<BrowserIntent>(BrowserIntent.SearchSubfolders, BrowserIntent.SearchSubfolders), intents.toList())

        // In a grid too, what is found is a list: a cell cannot say where the file is.
        state = filtering.copy(items = found, totalCount = found.size, gridColumns = 3, subfolderSearch = SubfolderSearchUi(isRunning = true))
        compose.onNodeWithText("Buscar también en subcarpetas").assertDoesNotExist()
        compose.onNodeWithText("2024/facturas", useUnmergedTree = true).assertIsDisplayed()
        capture("search-running")
        intents.clear()
        compose.onNodeWithText("PARAR").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf<BrowserIntent>(BrowserIntent.StopSubfolderSearch), intents.toList())

        state = state.copy(subfolderSearch = SubfolderSearchUi(isRunning = false, unreadableFolders = 2))
        compose.onNodeWithText("SIN MIRAR 2 CARPETAS CERRADAS").assertIsDisplayed()
        compose.onNodeWithText("PARAR").assertDoesNotExist()
        state = state.copy(subfolderSearch = SubfolderSearchUi(isRunning = false, isCut = true))
        compose.onNodeWithText("HAY MÁS: ESCRIBE ALGO MÁS DEL NOMBRE").assertIsDisplayed()

        state = filtering.copy(items = emptyList(), totalCount = 0, subfolderSearch = SubfolderSearchUi(isRunning = true))
        compose.onNodeWithText("nada todavía", ignoreCase = true).assertIsDisplayed()
        capture("search-empty")
    }

    @Test
    fun whatIsFoundReadsInTheLightThemeToo() {
        show(
            PortusThemeStyle.LIGHT,
            filtering.copy(items = found, totalCount = found.size, subfolderSearch = SubfolderSearchUi(isRunning = false, unreadableFolders = 2)),
        )
        capture("search-claro")
    }
}
