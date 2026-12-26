package sh.portus.ui.compose

import sh.portus.designsystem.compose.components.portusBackdrop
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import sh.portus.designsystem.compose.components.portusMenuBackdropSource
import sh.portus.designsystem.compose.components.PortusMenuSurface
import sh.portus.designsystem.compose.components.PortusMenuItem
import sh.portus.designsystem.compose.components.PortusMenuBackdrop
import sh.portus.designsystem.compose.components.LocalPortusMenuBackdrop
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import sh.portus.presentation.browser.SelectionThumbnails
import sh.portus.presentation.settings.SettingsIntent
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.text.TextLayoutResult
import sh.portus.designsystem.compose.icons.PortusIcons
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.PortusBottomFade
import sh.portus.designsystem.compose.components.DockClearance
import sh.portus.designsystem.compose.components.PortusDockCapsule
import sh.portus.designsystem.compose.components.PortusDockKey
import sh.portus.designsystem.compose.components.PortusExitHint
import sh.portus.designsystem.compose.components.PortusSheetBody
import sh.portus.designsystem.compose.components.PrintedFileName
import sh.portus.designsystem.compose.components.PortusToast
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.browser.BreadcrumbSegmentUi
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.FileItemUi
import sh.portus.presentation.browser.SessionLinkUi
import sh.portus.presentation.browser.SessionTabUi
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.FileVisualKind
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.hosts.BookmarkChipUi
import sh.portus.presentation.hosts.HostAccess
import sh.portus.presentation.hosts.HostCardStatus
import sh.portus.presentation.hosts.HostCardUi
import sh.portus.presentation.hosts.HostsIntent
import sh.portus.presentation.hosts.HostsState
import sh.portus.presentation.lock.LockState
import sh.portus.presentation.settings.KnownHostItemUi
import sh.portus.presentation.settings.SettingsState
import sh.portus.presentation.transfers.PendingShareUi
import sh.portus.presentation.transfers.TransferDirectionUi
import sh.portus.presentation.transfers.TransferItemUi
import sh.portus.presentation.transfers.TransferStatusUi
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersState
import sh.portus.presentation.viewer.MediaKind
import sh.portus.presentation.viewer.SyntaxLanguage
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerStore
import sh.portus.ui.compose.browser.BrowserScreen
import sh.portus.ui.compose.browser.BrowserSelectionActionBar
import sh.portus.ui.compose.common.toSpanishText
import sh.portus.ui.compose.common.toastTone
import sh.portus.ui.compose.hosts.HostsScreen
import sh.portus.ui.compose.lock.LockScreen
import sh.portus.ui.compose.settings.SettingsScreen
import sh.portus.ui.compose.transfers.TransfersSheetContent
import sh.portus.ui.compose.viewer.ViewerScreen

/**
 * Renders every Portus Instrument screen headless (Robolectric native graphics) to catch
 * layout/measure regressions and writes PNG captures to build/screenshots for visual review.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi") // Galaxy S24 Ultra at its default FHD+ / 384 dp width
class ScreensRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun render(
        name: String,
        style: PortusThemeStyle = PortusThemeStyle.CARBON,
        fontScale: Float = 1f,
        content: @Composable () -> Unit,
    ) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale)) {
                PortusTheme(style = style, accent = PortusAccent.EMERALD) {
                    Box(Modifier.fillMaxSize().portusBackdrop()) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        capture(name)
    }

    private fun capture(name: String) {
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun browserInstrumentListDefault() {
        render("browser-list") {
            BrowserScreen(
                state = sampleBrowser(columns = 1),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNodeWithText("srv").assertIsDisplayed()
        compose.onNodeWithContentDescription("Vista en lista").assertIsDisplayed()
        compose.onNodeWithText("conf.d/").assertExists()
        compose.onNodeWithText("docker-compose.yml").assertExists()
    }

    @Test
    fun theListingFollowsThePhotoTheViewerShowsOnTop() {
        var columns by mutableStateOf(1)
        var viewed by mutableStateOf<String?>(null)
        val photo = sampleBrowser(columns = 1).items.first { it.fullName == "photo.jpg" }
        val photos = List(60) { photo.copy(path = "/srv/f$it.jpg", fullName = "f$it.jpg", displayName = "f$it.jpg") }
        render("browser-viewed-photo") {
            BrowserScreen(
                state = sampleBrowser(columns).copy(items = photos, totalCount = photos.size),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
                viewedPath = viewed,
            )
        }
        fun settle() = repeat(3) {
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
        }
        for (layout in listOf(1, 3)) {
            viewed = null
            columns = layout
            settle()
            compose.onNodeWithText("f50.jpg").assertDoesNotExist()
            viewed = "/srv/f50.jpg"
            settle()
            compose.onNodeWithText("f50.jpg").assertIsDisplayed()
        }
    }

    @Test
    fun theExplorerMenuAlwaysOffersDownloadsEvenWithAnEmptyQueue() {
        val transfersIntents = mutableListOf<TransfersIntent>()
        render("browser-more-menu") {
            BrowserScreen(
                state = sampleBrowser(columns = 1),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = { transfersIntents += it },
                onGoToHosts = {},
            )
        }
        compose.onNodeWithContentDescription("Más acciones").performClick()
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("Descargas").assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(listOf<TransfersIntent>(TransfersIntent.OpenSheet), transfersIntents)
    }

    @Test
    fun theExplorerMenuLeavesCreatingAndUploadingToThePlusBar() {
        render("browser-more-menu-no-create") {
            BrowserScreen(
                state = sampleBrowser(columns = 1),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNodeWithContentDescription("Más acciones").performClick()
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("Accesos rápidos").assertIsDisplayed()
        compose.onNodeWithText("Nueva carpeta").assertDoesNotExist()
        compose.onNodeWithText("Subir archivos").assertDoesNotExist()
    }

    @Test
    fun whatIsOnTheClipboardWaitsBehindPegarNotInABannerAtTheTop() {
        val folder = sampleBrowser(columns = 1)
        render("browser-clipboard-no-banner") {
            BrowserScreen(
                state = folder.copy(
                    clipboard = sh.portus.presentation.browser.ClipboardUi(
                        sourceHostId = folder.activeHostId!!,
                        paths = listOf("/srv/app.log"),
                        mode = sh.portus.presentation.browser.ClipboardMode.COPY,
                    ),
                ),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("1 elemento para copiar aquí").assertDoesNotExist()
    }

    private fun pressBackWithTheBarOpen(canNavigateBack: Boolean): List<sh.portus.presentation.browser.BrowserIntent> {
        val intents = mutableListOf<sh.portus.presentation.browser.BrowserIntent>()
        render("browser-add-bar-back") {
            BrowserScreen(
                state = sampleBrowser(columns = 1).copy(addBarOpen = true, canNavigateBack = canNavigateBack),
                transfers = TransfersState(),
                onIntent = { intents += it },
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        return intents
    }

    @Test
    fun backClosesThePlusBarBeforeLeavingTheFolder() {
        assertEquals(
            listOf<sh.portus.presentation.browser.BrowserIntent>(sh.portus.presentation.browser.BrowserIntent.CloseAddBar),
            pressBackWithTheBarOpen(canNavigateBack = true),
        )
    }

    @Test
    fun backClosesThePlusBarEvenAtTheTopFolder() {
        assertEquals(
            listOf<sh.portus.presentation.browser.BrowserIntent>(sh.portus.presentation.browser.BrowserIntent.CloseAddBar),
            pressBackWithTheBarOpen(canNavigateBack = false),
        )
    }

    @Test
    fun upButtonSitsWithThePathAndClimbsToTheParentEvenWithNoHistory() {
        val intents = mutableListOf<sh.portus.presentation.browser.BrowserIntent>()
        render("browser-up") {
            BrowserScreen(
                state = sampleBrowser(columns = 1).copy(
                    currentPath = "/home/ferox",
                    canNavigateBack = false,
                    breadcrumbs = listOf(
                        BreadcrumbSegmentUi("/", "/", isCurrent = false),
                        BreadcrumbSegmentUi("home", "/home", isCurrent = false),
                        BreadcrumbSegmentUi("ferox", "/home/ferox", isCurrent = true),
                    ),
                ),
                transfers = TransfersState(),
                onIntent = { intents += it },
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNodeWithContentDescription("Carpeta superior").assertIsDisplayed().assertIsEnabled().performClick()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(listOf<Any>(sh.portus.presentation.browser.BrowserIntent.NavigateUp), intents.toList())
    }

    @Test
    fun upButtonStaysInPlaceButDisabledAtTheRoot() {
        val intents = mutableListOf<sh.portus.presentation.browser.BrowserIntent>()
        render("browser-up-root") {
            BrowserScreen(
                state = sampleBrowser(columns = 1).copy(
                    currentPath = "/",
                    canNavigateBack = true,
                    breadcrumbs = listOf(BreadcrumbSegmentUi("/", "/", isCurrent = true)),
                ),
                transfers = TransfersState(),
                onIntent = { intents += it },
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNodeWithContentDescription("Carpeta superior").assertIsDisplayed().assertIsNotEnabled().performClick()
        compose.mainClock.advanceTimeBy(300)
        assertTrue("a disabled up button sends nothing and shows nothing", intents.isEmpty())
    }

    @Test
    fun browserInstrumentListLargeFontScale() {
        render("browser-list-large-font", fontScale = 1.35f) {
            BrowserScreen(
                state = sampleBrowser(columns = 1),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNodeWithText("srv").assertIsDisplayed()
        compose.onNodeWithText("conf.d/").assertExists()
        // A name too long for its one-line row fades before its extension, which stays.
        assertEquals("docker-compose[fade].yml", printed("docker-compose.yml"))
    }

    @Test
    fun browserSelectionInvertedWithActionDock() {
        val base = sampleBrowser(columns = 1)
        val selectedState = base.copy(
            selectionMode = true,
            selectedPaths = setOf("/srv/app.log"),
            items = base.items.map { it.copy(isSelected = it.path == "/srv/app.log") },
        )
        render("browser-selection") {
            Box(Modifier.fillMaxSize()) {
                BrowserScreen(
                    state = selectedState,
                    transfers = TransfersState(),
                    onIntent = {},
                    onTransfersIntent = {},
                    onGoToHosts = {},
                )
                PortusBottomFade(height = 132.dp, modifier = Modifier.align(Alignment.BottomCenter))
                PortusDockCapsule(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                ) {
                    BrowserSelectionActionBar(
                        selectedCount = 1,
                        selectedPaths = listOf("/srv/app.log"),
                        singleSelectedItem = selectedState.items.first { it.path == "/srv/app.log" },
                        onIntent = {},
                    )
                }
            }
        }
        // "01" is both the selection counter and the first row's index.
        compose.onAllNodesWithText("01", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("SELECCIONADO").assertIsDisplayed()
        // Path "/srv" reads "/ srv": the root slash is its own separator.
        compose.onAllNodesWithText(" / ").assertCountEquals(0)
        compose.onNodeWithText("TODO").assertIsDisplayed()
        compose.onNodeWithContentDescription("Salir de la selección").assertExists()
        compose.onNodeWithText("BAJAR").assertIsDisplayed()
        compose.onNodeWithText("BORRAR").assertIsDisplayed()
        compose.onNodeWithText("MÁS").performClick()
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        compose.onNodeWithText("Abrir con otra app").assertIsDisplayed()
        compose.onNodeWithText("Renombrar").assertIsDisplayed()
    }

    @Test
    fun exitHintSitsAboveTheDockDark() = renderExitHint(PortusThemeStyle.CARBON)

    @Test
    fun exitHintSitsAboveTheDockLight() = renderExitHint(PortusThemeStyle.LIGHT)

    private fun renderExitHint(style: PortusThemeStyle) {
        render("exit-hint-${style.name.lowercase()}", style = style) {
            Box(Modifier.fillMaxSize()) {
                BrowserScreen(
                    state = sampleBrowser(columns = 1),
                    transfers = TransfersState(),
                    onIntent = {},
                    onTransfersIntent = {},
                    onGoToHosts = {},
                )
                PortusBottomFade(height = DockClearance + 16.dp, modifier = Modifier.align(Alignment.BottomCenter))
                PortusDockCapsule(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, bottom = 16.dp),
                ) {
                    PortusDockKey(icon = PortusIcons.Server, contentDescription = "Servidores", onClick = {})
                    PortusDockKey(icon = PortusIcons.FolderOutline, contentDescription = "Explorar", onClick = {}, selected = true)
                    PortusDockKey(icon = PortusIcons.Settings, contentDescription = "Ajustes", onClick = {})
                }
                PortusExitHint(
                    visible = true,
                    message = EXIT_HINT_TEXT,
                    remaining = { 0.6f },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = DockClearance + 12.dp),
                )
            }
        }
        compose.onNodeWithText(EXIT_HINT_TEXT).assertIsDisplayed()
    }

    @Test
    fun browserGridWithTransferStripAndSharedFilesBanner() {
        render("browser-grid") {
            BrowserScreen(
                state = sampleBrowser(columns = 4),
                transfers = sampleTransfers().copy(
                    pendingShare = PendingShareUi(listOf("content://a", "content://b"), listOf("IMG_2026.jpg", "notas.txt"), "3.4 MB"),
                ),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNodeWithText("docker-compose.yml").assertExists()
        compose.onNodeWithText("Subir aquí").assertExists()
        compose.onNodeWithContentDescription("Vista en 4 columnas").assertExists()
        // Grid cells read like list rows: an index, and folders show their mode, not "DIR".
        compose.onNodeWithText("01", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("DIR", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("755", useUnmergedTree = true).assertCountEquals(3)
    }

    @Test
    fun browserGridWithPdfAndPhotoThumbnails() {
        val cacheDir = File(compose.activity.cacheDir, "test_thumbs").apply { mkdirs() }
        val pdfThumbFile = File(cacheDir, "factura.webp").apply {
            val bmp = Bitmap.createBitmap(226, 320, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(android.graphics.Color.WHITE)
            val accentPaint = android.graphics.Paint().apply { color = android.graphics.Color.rgb(16, 185, 129) }
            val linePaint = android.graphics.Paint().apply { color = android.graphics.Color.rgb(51, 65, 85) }
            val mutedPaint = android.graphics.Paint().apply { color = android.graphics.Color.rgb(148, 163, 184) }
            canvas.drawRect(0f, 0f, 226f, 44f, accentPaint)
            canvas.drawRect(18f, 64f, 160f, 78f, linePaint)
            for (row in 0..8) {
                val y = 98f + row * 22f
                canvas.drawRect(18f, y, if (row % 3 == 2) 150f else 204f, y + 8f, mutedPaint)
            }
            outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        val photoThumbFile = File(cacheDir, "photo.webp").apply {
            val bmp = Bitmap.createBitmap(240, 180, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(android.graphics.Color.rgb(30, 64, 175))
            val sunPaint = android.graphics.Paint().apply { color = android.graphics.Color.rgb(251, 191, 36) }
            canvas.drawCircle(170f, 52f, 26f, sunPaint)
            outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }

        val base = sampleBrowser(columns = 4)
        val enriched = base.items.map {
            if (it.fullName == "photo.jpg") it.copy(thumbnailPath = photoThumbFile.absolutePath) else it
        } + FileItemUi(
            path = "/srv/factura_2026.pdf",
            fullName = "factura_2026.pdf",
            displayName = "factura_2026.pdf",
            kind = FileVisualKind.DOCUMENT,
            extensionBadge = "PDF",
            isDirectory = false,
            isSymlink = false,
            symlinkTarget = null,
            isHidden = false,
            sizeFormatted = "420 KB",
            sizeBytes = 430_080,
            octalPermissions = "644",
            rwxPermissions = "rw-r--r--",
            modeBits = 0x1A4,
            owner = "ferox",
            group = "ops",
            modifiedAtEpochMillis = 1_765_000_000_000,
            isSelected = false,
            thumbnailPath = pdfThumbFile.absolutePath,
        )

        compose.mainClock.autoAdvance = false
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize()) {
                    BrowserScreen(
                        state = base.copy(items = enriched, totalCount = enriched.size),
                        transfers = sampleTransfers(),
                        onIntent = {},
                        onTransfersIntent = {},
                        onGoToHosts = {},
                    )
                }
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
            compose.onAllNodesWithText("JPG", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "browser-pdf-thumbnails.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

        compose.onNodeWithText("factura_2026.pdf").assertExists()
        compose.onNodeWithText("PDF", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("JPG", useUnmergedTree = true).assertCountEquals(0)
    }

    /** Height of the grid cell or list row that shows [name]. */
    private fun heightOf(name: String): Float =
        compose.onNode(hasText(name, substring = true) or hasContentDescription(name))
            .fetchSemanticsNode().boundsInRoot.height

    /** What the file name component printed for [name], line by line. */
    private fun printed(name: String): String =
        compose.onNode(hasText(name) and !hasClickAction(), useUnmergedTree = true).fetchSemanticsNode().config[PrintedFileName]

    @Test
    fun fileNamesBreakAtTheirCaseAndKeepTheExtension() {
        val base = sampleBrowser(columns = 4)
        val file = base.items.first { it.fullName == "deploy.sh" }
        val names = listOf(
            "docker-compose.yml", "backup_2026_final.zip", "my_backup_file_v2.tar.gz",
            "PortusAppRootScreen.kt", "abcdefghijklmnopqrstuvwxyz.txt",
        )
        val folder = base.items.first { it.fullName == "nginx" }
        val folders = listOf("System Volume Information", "3D Objects", "t3-notification")
        val items = names.map { file.copy(path = "/srv/$it", fullName = it, displayName = it) } +
            folders.map { folder.copy(path = "/srv/$it", fullName = it, displayName = it) }
        render("browser-grid-names") {
            BrowserScreen(
                state = base.copy(items = items, totalCount = items.size),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        // kebab-case breaks after the hyphen, snake_case after an underscore, PascalCase before a capital.
        assertEquals("docker-", printed("docker-compose.yml").lines().first())
        assertEquals("backup_", printed("backup_2026_final.zip").lines().first())
        // A case break that leaves the first line under half the second is ignored: break at the width.
        val myBackup = printed("my_backup_file_v2.tar.gz").lines().first()
        assertTrue("first line '$myBackup' should not be the lopsided 'my_'", myBackup != "my_" && myBackup.startsWith("my_back"))
        assertTrue(printed("PortusAppRootScreen.kt").lines()[1].first().isUpperCase())
        // A space comes first and keeps words whole; the folder's "/" stays with the name.
        assertEquals("System ", printed("System Volume Information/").lines().first())
        assertEquals("3D \nObjects/", printed("3D Objects/"))
        // No case: breaks where the width ends; what does not fit fades before the extension.
        assertTrue(printed("abcdefghijklmnopqrstuvwxyz.txt").contains("[fade]"))
        for (name in names) assertTrue("$name keeps its extension", printed(name).endsWith(name.substringAfter('.').let { "." + it }) || printed(name).endsWith(".tar.gz"))
    }

    private fun topOf(name: String): Float =
        compose.onNode(hasText(name, substring = true)).fetchSemanticsNode().boundsInRoot.top

    private fun gridWithLongNameAndSelection(columns: Int): BrowserState {
        val base = sampleBrowser(columns)
        val long = base.items.first { it.fullName == "docker-compose.yml" }.copy(
            path = "/srv/docker-compose.override.yml",
            fullName = "docker-compose.override.yml",
            displayName = "docker-compose.override.yml",
        )
        val items = (base.items + long).map { it.copy(isSelected = it.path == "/srv/app.log") }
        return base.copy(items = items, totalCount = items.size, selectionMode = true, selectedPaths = setOf("/srv/app.log"))
    }

    /**
     * A blue sky with a low sun, saved where the browser reads thumbnails from. The sun stays off
     * the middle column and the top band that the fade tests sample.
     */
    private fun photoThumb(): String {
        val file = File(File(compose.activity.cacheDir, "test_thumbs").apply { mkdirs() }, "sky.webp")
        val bmp = Bitmap.createBitmap(240, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(android.graphics.Color.rgb(30, 64, 175))
        canvas.drawCircle(196f, 120f, 22f, android.graphics.Paint().apply { color = android.graphics.Color.rgb(251, 191, 36) })
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file.absolutePath
    }

    /** Renders [state] and waits until the photo's thumbnail has replaced its "JPG" glyph. */
    private fun renderWithPhoto(name: String, state: BrowserState) {
        render(name) {
            BrowserScreen(
                state = state,
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
            compose.onAllNodesWithText("JPG", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("jpg").fetchSemanticsNodes().isEmpty()
        }
        // Decoding the thumbnail and preparing a grid cell's poster happen on background threads,
        // which the test clock does not wait for: give them real time.
        repeat(20) {
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(25)
            compose.waitForIdle()
        }
    }

    private fun withPhoto(state: BrowserState): BrowserState {
        val thumb = photoThumb()
        return state.copy(items = state.items.map { if (it.fullName == "photo.jpg") it.copy(thumbnailPath = thumb) else it })
    }

    @Test
    fun aPhotoBleedsWithoutMakingItsCellTaller() {
        renderWithPhoto("browser-grid-photo", withPhoto(sampleBrowser(columns = 4)))
        // photo.jpg shares its row with backup.tar.gz, deploy.sh and app.log.
        assertEquals(heightOf("app.log"), heightOf("photo.jpg"), 0.5f)
        assertEquals(topOf("app.log"), topOf("photo.jpg"), 0.5f)
    }

    /** The screen as drawn, to read pixels from. */
    private fun drawnScreen(): Bitmap {
        val root = compose.activity.window.decorView
        return Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    /** How much bluer than red a pixel is: the test photo is a blue sky, the app's surfaces are grey. */
    private fun Bitmap.blueness(x: Float, y: Float): Int {
        val c = getPixel(x.toInt(), y.toInt())
        return android.graphics.Color.blue(c) - android.graphics.Color.red(c)
    }

    private fun nameBounds(name: String) =
        compose.onAllNodes(hasText(name) and !hasClickAction(), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot

    /** The photo starts solid, ends gone, and never changes by much between two samples: a fade, not a cut. */
    private fun assertFadesOut(profile: List<Int>) {
        assertTrue("starts on the photo: $profile", profile.first() > 100)
        assertTrue("ends clear of it: $profile", profile.last() < 15)
        val steepest = profile.zipWithNext { a, b -> kotlin.math.abs(a - b) }.max()
        assertTrue("no abrupt edge (steepest step $steepest): $profile", steepest < 30)
    }

    /** A plain photo of one colour, saved where the browser reads thumbnails from. */
    private fun plainPhoto(name: String, color: Int): String {
        val file = File(File(compose.activity.cacheDir, "test_thumbs").apply { mkdirs() }, "$name.webp")
        val bmp = Bitmap.createBitmap(240, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file.absolutePath
    }

    /** WCAG relative luminance of a drawn pixel. */
    private fun luminanceOf(color: Int): Float {
        fun lin(c: Int) = (c / 255f).let { if (it <= 0.04045f) it / 12.92f else Math.pow(((it + 0.055f) / 1.055f).toDouble(), 2.4).toFloat() }
        return 0.2126f * lin(android.graphics.Color.red(color)) + 0.7152f * lin(android.graphics.Color.green(color)) + 0.0722f * lin(android.graphics.Color.blue(color))
    }

    /**
     * The contrast a text gets on screen: inside its box most pixels are background (their
     * median), and its strokes are the pixels furthest from that.
     */
    private fun Bitmap.textContrast(box: androidx.compose.ui.geometry.Rect): Float {
        val lums = buildList {
            for (y in box.top.toInt() until box.bottom.toInt()) for (x in box.left.toInt() until box.right.toInt()) add(luminanceOf(getPixel(x, y)))
        }
        val background = lums.sorted()[lums.size / 2]
        val ink = lums.maxBy { kotlin.math.abs(it - background) }
        return (maxOf(ink, background) + 0.05f) / (minOf(ink, background) + 0.05f)
    }

    @Test
    fun aPhotoSitsInAWindowAndItsTextsOnTheCell() {
        val base = sampleBrowser(columns = 4).copy(showItemIndex = false)
        val blue = plainPhoto("blue", android.graphics.Color.rgb(30, 64, 175))
        renderWithPhoto("browser-grid-photo-window", base.copy(items = base.items.map { if (it.fullName == "photo.jpg") it.copy(thumbnailPath = blue) else it }))
        val screen = drawnScreen()
        val cell = compose.onNode(hasText("photo.jpg", substring = true)).fetchSemanticsNode().boundsInRoot
        val size = nameBounds("8.4 MB")
        val name = nameBounds("photo.jpg")
        val dp = compose.density.density
        // The photo shows in a window between the size and the name...
        val windowMiddle = (size.bottom + name.top) / 2
        assertTrue("photo in the window", screen.blueness(cell.center.x, windowMiddle) > 100)
        // ...and nowhere else: the texts and the cell's edges stay on the cell's own background.
        for ((what, x, y) in listOf(
            Triple("beside the size", cell.right - 16 * dp, size.center.y),
            Triple("at the top edge", cell.center.x, cell.top + 3 * dp),
            Triple("left of the window", cell.left + 4 * dp, windowMiddle),
            Triple("in the name block", cell.center.x, name.bottom - 2 * dp),
            Triple("at the bottom edge", cell.center.x, cell.bottom - 3 * dp),
        )) {
            assertTrue("no photo $what", screen.blueness(x, y) < 10)
        }
    }

    @Test
    fun aPhotoWindowLeavesTheSameGapToItsSizeAndToItsName() = assertWindowGapsMatch(columns = 4, numbered = false)

    @Test
    fun aPhotoWindowLeavesTheSameGapToItsNumberAndToItsName() = assertWindowGapsMatch(columns = 4, numbered = true)

    @Test
    fun aPhotoWindowLeavesTheSameGapAtTwoColumns() = assertWindowGapsMatch(columns = 2, numbered = false)

    /**
     * Around a photo's window the cell's own background shows as much between the window and the
     * ink of the line above it (the size, or the number) as between the window and its name's ink,
     * whether the name takes one line or two.
     */
    private fun assertWindowGapsMatch(columns: Int, numbered: Boolean) {
        val base = sampleBrowser(columns).copy(showItemIndex = numbered)
        val blue = plainPhoto("blue", android.graphics.Color.rgb(30, 64, 175))
        val shotName = "Screenshot_20261218-174512.png"
        val photo = base.items.first { it.fullName == "photo.jpg" }.copy(thumbnailPath = blue)
        val shot = photo.copy(path = "/srv/$shotName", fullName = shotName, displayName = shotName, sizeFormatted = "5.2 MB")
        // First, so they are on screen even at two columns.
        val items = listOf(photo, shot) + base.items.filter { it.fullName != "photo.jpg" }
        renderWithPhoto("browser-grid-photo-gaps-$columns" + if (numbered) "-numbered" else "", base.copy(items = items, totalCount = items.size))
        capture("browser-grid-photo-gaps-$columns" + if (numbered) "-numbered" else "")
        val screen = drawnScreen()
        val dp = compose.density.density
        for (name in listOf("photo.jpg", shotName)) {
            val cell = compose.onNode(hasText(name, substring = true)).fetchSemanticsNode().boundsInRoot
            val x = cell.center.x
            val windowRows = (cell.top.toInt() until cell.bottom.toInt()).filter { screen.blueness(x, it.toFloat()) > 100 }
            val windowTop = windowRows.first()
            val windowBottom = windowRows.last()
            val background = luminanceOf(screen.getPixel((cell.left + 3 * dp).toInt(), windowTop))
            fun hasInk(y: Int) = ((cell.left + 4 * dp).toInt() until (cell.right - 4 * dp).toInt()).any { px ->
                val c = screen.getPixel(px, y)
                kotlin.math.abs(luminanceOf(c) - background) > 0.02f && screen.blueness(px.toFloat(), y.toFloat()) < 15
            }
            val inkAbove = (cell.top.toInt() + (4 * dp).toInt() until windowTop).last { hasInk(it) }
            val inkBelow = (windowBottom + 1 until cell.bottom.toInt()).first { hasInk(it) }
            val above = (windowTop - inkAbove - 1) / dp
            val below = (inkBelow - windowBottom - 1) / dp
            assertTrue("'$name' leaves room around its window: above $above dp, below $below dp", above >= 4 && below >= 4)
            assertEquals("'$name' gap above ($above dp) and below ($below dp) its window", above, below, 1f)
        }
    }

    @Test
    fun aTallPictureIsCroppedFromItsTop() {
        // A phone screenshot: its header (red, top 40%) says what it is; the rest is a blue list.
        val file = File(File(compose.activity.cacheDir, "test_thumbs").apply { mkdirs() }, "tall.webp")
        val bmp = Bitmap.createBitmap(512, 1109, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(android.graphics.Color.rgb(30, 64, 175))
            drawRect(0f, 0f, 512f, 444f, android.graphics.Paint().apply { color = android.graphics.Color.rgb(200, 30, 30) })
        }
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val base = sampleBrowser(columns = 4).copy(showItemIndex = false)
        renderWithPhoto("browser-grid-photo-tall", base.copy(items = base.items.map { if (it.fullName == "photo.jpg") it.copy(thumbnailPath = file.absolutePath) else it }))
        val screen = drawnScreen()
        val cell = compose.onNode(hasText("photo.jpg", substring = true)).fetchSemanticsNode().boundsInRoot
        val windowMiddle = (nameBounds("8.4 MB").bottom + nameBounds("photo.jpg").top) / 2
        // Cropped around its centre the window would show the blue list; from the top it shows the red header.
        val middle = screen.getPixel(cell.center.x.toInt(), windowMiddle.toInt())
        assertTrue("middle of the window is ${Integer.toHexString(middle)}", android.graphics.Color.red(middle) > 150 && android.graphics.Color.blue(middle) < 80)
    }

    @Test
    fun theNameAndSizeStayLegibleOverAWhiteOrABlackPhoto() {
        val base = sampleBrowser(columns = 4).copy(showItemIndex = false)
        val white = plainPhoto("white", android.graphics.Color.WHITE)
        val black = plainPhoto("black", android.graphics.Color.BLACK)
        renderWithPhoto(
            "browser-grid-photo-contrast",
            base.copy(items = base.items.map {
                when (it.fullName) {
                    "photo.jpg" -> it.copy(thumbnailPath = white)
                    "app.log" -> it.copy(thumbnailPath = black)
                    else -> it
                }
            }),
        )
        val screen = drawnScreen()
        for (text in listOf("photo.jpg", "8.4 MB", "app.log", "230 MB")) {
            val contrast = screen.textContrast(nameBounds(text))
            assertTrue("'$text' contrast $contrast", contrast >= 4.5f)
        }
    }

    @Test
    fun aListPhotoRunsUnderTheNameAndFadesOut() {
        renderWithPhoto("browser-list-photo-fade", withPhoto(sampleBrowser(columns = 1)))
        val screen = drawnScreen()
        val row = compose.onNode(hasText("photo.jpg", substring = true)).fetchSemanticsNode().boundsInRoot
        val dp = compose.density.density
        // Along the top of the row, clear of the text, from inside the pill's rounded corner.
        val pillLeft = row.left + 10 * dp
        val y = row.top + 7 * dp
        val profile = (4..50).map { screen.blueness(pillLeft + it * 2 * dp, y) }
        assertFadesOut(profile)
        val nameLeft = nameBounds("photo.jpg").left
        assertTrue("it runs under the start of the name", screen.blueness(nameLeft + 6 * dp, y) > 40)
    }

    @Test
    fun aPhotoAlongAListRowLeavesTheNameWhereItWas() {
        renderWithPhoto("browser-list-photo", withPhoto(sampleBrowser(columns = 1)))
        assertEquals(nameBounds("app.log").left, nameBounds("photo.jpg").left, 0.5f)
        assertEquals(heightOf("app.log"), heightOf("photo.jpg"), 0.5f)
    }

    @Test
    fun gridCellsShareOneHeightAtFourColumns() = assertGridCellsShareOneHeight(columns = 4)

    @Test
    fun gridCellsShareOneHeightAtSixColumns() = assertGridCellsShareOneHeight(columns = 6)

    /** Whatever the name length or selection, every cell in the grid has the same height. */
    private fun assertGridCellsShareOneHeight(columns: Int) {
        render("browser-grid-even-$columns") {
            BrowserScreen(
                state = gridWithLongNameAndSelection(columns),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        val reference = heightOf("conf.d/")
        for (name in listOf("nginx/", "docker-compose.yml", "backup.tar.gz", "deploy.sh", "app.log")) {
            assertEquals("cell '$name' at $columns columns", reference, heightOf(name), 0.5f)
        }
        // The extension is never hidden, at any density.
        assertTrue(printed("docker-compose.override.yml").endsWith(".yml"))
        assertEquals("long name at $columns columns", reference, heightOf("docker-compose.override.yml"), 0.5f)
    }

    @Test
    fun enteringSelectionKeepsEveryRowInPlace() {
        val normal = sampleBrowser(columns = 1)
        var state by mutableStateOf(normal)
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                BrowserScreen(
                    state = state,
                    transfers = TransfersState(),
                    onIntent = {},
                    onTransfersIntent = {},
                    onGoToHosts = {},
                )
            }
        }
        compose.waitForIdle()
        val rows = listOf("conf.d/", "docker-compose.yml", "app.log", "README.md")
        val before = rows.associateWith(::topOf)

        compose.runOnIdle {
            state = normal.copy(
                selectionMode = true,
                selectedPaths = setOf("/srv/app.log"),
                items = normal.items.map { it.copy(isSelected = it.path == "/srv/app.log") },
            )
        }
        compose.waitForIdle()

        for (row in rows) assertEquals("row '$row' moved", before.getValue(row), topOf(row), 0.5f)
        compose.onNodeWithText("SELECCIONADO").assertIsDisplayed()
        compose.onNodeWithText("TODO").assertIsDisplayed()
        compose.onNodeWithContentDescription("Salir de la selección").assertIsDisplayed()
    }

    @Test
    fun listEndsAboveTheDockWithTheSameGapItHasAtTheTop() {
        render("browser-list-end") {
            BrowserScreen(
                state = sampleBrowser(columns = 1),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        val list = compose.onNode(hasScrollToIndexAction())
        val top = list.fetchSemanticsNode().boundsInRoot
        val firstGap = compose.onNode(hasText("conf.d/")).fetchSemanticsNode().boundsInRoot.top - top.top
        list.performScrollToIndex(10)
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        val lastGap = list.fetchSemanticsNode().boundsInRoot.bottom -
            compose.onNode(hasText("README.md")).fetchSemanticsNode().boundsInRoot.bottom
        val dock = with(compose.density) { DockClearance.toPx() }
        // Below the last row: room for the dock, then the same gap the first row has above it.
        assertEquals(firstGap, lastGap - dock, 1.5f)
    }

    @Test
    fun scrolledGridDissolvesBeforeTheControlStrip() {
        render("browser-grid-scrolled") {
            BrowserScreen(
                state = sampleBrowser(columns = 3),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        capture("browser-grid-scrolled")
        compose.onNodeWithContentDescription("Vista en 3 columnas").assertIsDisplayed()
    }

    @Test
    fun gridWithoutNumberingDropsTheIndexButStillMarksSelection() {
        val base = sampleBrowser(columns = 4)
        render("browser-grid-no-index") {
            BrowserScreen(
                state = base.copy(
                    showItemIndex = false,
                    selectionMode = true,
                    selectedPaths = setOf("/srv/app.log"),
                    items = base.items.map { it.copy(isSelected = it.path == "/srv/app.log") },
                ),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        // Only the selection counter reads "01": no cell carries an index.
        compose.onAllNodesWithText("01", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("02", useUnmergedTree = true).assertCountEquals(0)
        // Files show their size on top, folders their mode; the selected cell keeps its size.
        compose.onNode(hasText("app.log") and hasAnyDescendant(hasText("230 MB")), useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Seleccionado", useUnmergedTree = true).assertExists()
        // The bottom line moved up: the three folders still show their mode.
        compose.onAllNodesWithText("755", substring = true, useUnmergedTree = true).assertCountEquals(3)
    }

    @Test
    fun listWithoutNumberingShowsTheTypeInstead() {
        render("browser-list-no-index") {
            BrowserScreen(
                state = sampleBrowser(columns = 1).copy(showItemIndex = false),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onAllNodesWithText("01", useUnmergedTree = true).assertCountEquals(0)
        compose.onNode(hasText("docker-compose.yml") and hasAnyDescendant(hasText("yml")), useUnmergedTree = true).assertExists()
    }

    @Test
    fun browserDenseGridKeepsOnlyGlyphAndName() {
        render("browser-grid-6col") {
            BrowserScreen(
                state = sampleBrowser(columns = 6),
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNodeWithContentDescription("Vista en 6 columnas").assertExists()
        // Too long for its lines: the rest fades, the extension stays at the end.
        assertTrue(printed("docker-compose.yml").endsWith(".yml"))
        // At six columns a cell has room for its glyph and name only: no index, no metadata.
        compose.onAllNodesWithText("01", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("755", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun browserTwoColumnsInSelectionModeLight() {
        render("browser-2col-selection-light", style = PortusThemeStyle.LIGHT) {
            BrowserScreen(
                state = sampleBrowser(columns = 2).let { s ->
                    s.copy(
                        selectionMode = true,
                        selectedPaths = setOf("/srv/nginx"),
                        items = s.items.map { it.copy(isSelected = it.path == "/srv/nginx") },
                    )
                },
                transfers = TransfersState(),
                onIntent = {},
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        // "01" is both the selection counter and the first cell's index.
        compose.onAllNodesWithText("01", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithContentDescription("Seleccionado", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TODO").assertIsDisplayed()
        compose.onNodeWithContentDescription("Salir de la selección").assertExists()
    }

    @Test
    fun transferQueueShowsEveryState() {
        render("transfers-sheet") {
            Box(Modifier.fillMaxSize().background(PortusThemeTokens.colors.canvas), contentAlignment = Alignment.BottomCenter) {
                PortusSheetBody { TransfersSheetContent(state = sampleTransfers(), onIntent = {}) }
            }
        }
        compose.onNodeWithText("42").assertIsDisplayed()
        compose.onNodeWithText("Pausar").assertExists()
        compose.onNodeWithText("Cancelar").assertExists()
        compose.onNodeWithText("LIMPIAR").assertIsDisplayed()
        compose.onNodeWithText("Conexión perdida · reintento 2/8 · 41%").assertExists()
        compose.onAllNodesWithContentDescription("Quitar de la lista", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun textViewerHighlightsYamlAndSearchMatches() {
        val yaml = """
            # docker compose para el NAS
            services:
              nginx:
                image: "nginx:1.27"   # pinned
                ports:
                  - "443:443"
                environment:
                  TZ: Europe/Madrid
                  DEBUG: false
                restart: unless-stopped
        """.trimIndent()
        val lines = ViewerStore.splitDisplayLines(yaml)
        val matches = ViewerStore.computeMatches(lines, "nginx")
        render("viewer-yaml") {
            ViewerScreen(
                content = ViewerContentUi.Text(
                    hostId = "h1",
                    remotePath = "/srv/compose.yml",
                    fileName = "compose.yml",
                    isLoading = false,
                    lines = lines,
                    language = SyntaxLanguage.YAML,
                    sizeLabel = "312 B",
                    searchOpen = true,
                    searchQuery = "nginx",
                    matches = matches,
                    currentMatch = 1,
                ),
                onIntent = {},
                scrollRequests = emptyFlow(),
            )
        }
        compose.onNodeWithText("2/2").assertExists()
    }

    @Test
    fun textViewerShowsTailOfLogsWithoutWrapping() {
        val log = (1..40).joinToString("\n") { i ->
            val level = when (i % 7) { 0 -> "ERROR"; 3 -> "WARN"; else -> "INFO" }
            "2026-12-15 10:${(i % 60).toString().padStart(2, '0')}:00 $level [worker-$i] request /api/v1/files?path=/srv/data/$i served in ${i * 3}ms"
        }
        render("viewer-log-nowrap") {
            ViewerScreen(
                content = ViewerContentUi.Text(
                    hostId = "h1",
                    remotePath = "/var/log/portus/app.log",
                    fileName = "app.log",
                    isLoading = false,
                    lines = ViewerStore.splitDisplayLines(log),
                    language = SyntaxLanguage.LOG,
                    sizeLabel = "230 MB",
                    windowLabel = "Últimos 1 MB de 230 MB",
                    canSwitchWindow = true,
                    window = sh.portus.presentation.viewer.ViewerWindow.TAIL,
                    wrapLines = false,
                ),
                onIntent = {},
                scrollRequests = emptyFlow(),
            )
        }
        compose.onNodeWithText("Ver inicio").assertExists()
    }

    @Test
    fun imageViewerLoadingState() {
        render("viewer-image-loading") {
            ViewerScreen(
                content = ViewerContentUi.Media(
                    hostId = "h1",
                    remotePath = "/srv/photos/IMG_2041.jpg",
                    fileName = "IMG_2041.jpg",
                    kind = MediaKind.IMAGE,
                    sizeLabel = "8.4 MB",
                    mimeType = "image/jpeg",
                    progress = 0.42f,
                    progressLabel = "3.5 MB / 8.4 MB · 12 MB/s",
                ),
                onIntent = {},
                scrollRequests = emptyFlow(),
            )
        }
        compose.onNodeWithText("3.5 MB / 8.4 MB · 12 MB/s").assertExists()
    }

    @Test
    fun settingsShowsPersonalizationSections() {
        render("settings", style = PortusThemeStyle.SLATE) {
            SettingsScreen(
                state = SettingsState(
                    knownHosts = listOf(KnownHostItemUi("10.8.0.5", 22, "ssh-ed25519", "SHA256:q2T0…", 1L)),
                ),
                onIntent = {},
                deviceAuthAvailable = true,
                onToggleAppLock = {},
                appVersion = "0.4.0",
            )
        }
        compose.onNodeWithText("Ajustes").assertIsDisplayed()
        compose.onNodeWithText("Elementos por fila").assertExists()
    }

    @Test
    fun settingsLetImagesOrPdfsDropTheirThumbnails() {
        val intents = mutableListOf<SettingsIntent>()
        render("settings-thumbnails") {
            SettingsScreen(
                state = SettingsState(pdfThumbnails = false),
                onIntent = { intents += it },
                deviceAuthAvailable = true,
                onToggleAppLock = {},
                appVersion = "0.4.0",
            )
        }
        // Scrolling waits for frames: let the clock run meanwhile.
        compose.mainClock.autoAdvance = true
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("PDF"))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Imágenes").performClick()
        compose.onNodeWithText("PDF").performClick()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(
            listOf<Any>(SettingsIntent.SetImageThumbnails(false), SettingsIntent.SetPdfThumbnails(true)),
            intents.toList(),
        )
    }

    /**
     * A menu panel over a red stripe, beside the content it was opened over (a popup is another
     * window, which a capture of this one would miss). Returns the red of the panel over the stripe.
     */
    private fun menuPanelRedOverAStripe(name: String): Int {
        val backdrop = PortusMenuBackdrop()
        render(name) {
            CompositionLocalProvider(LocalPortusMenuBackdrop provides backdrop) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().portusMenuBackdropSource(backdrop)) {
                        Box(Modifier.offset(x = 150.dp).size(width = 40.dp, height = 800.dp).background(Color.Red))
                    }
                    PortusMenuSurface(Modifier.offset(x = 100.dp, y = 200.dp)) {
                        PortusMenuItem("Nueva carpeta", onClick = {})
                        PortusMenuItem("Subir archivos", onClick = {})
                    }
                }
            }
        }
        val dp = compose.density.density
        val screen = drawnScreen()
        // Beside "Nueva carpeta"'s text, inside the panel: over the stripe, and well left of it.
        val overStripe = screen.getPixel((170 * dp).toInt(), (206 * dp).toInt())
        val beside = screen.getPixel((112 * dp).toInt(), (206 * dp).toInt())
        assertTrue("away from the stripe the panel shows no red: ${Integer.toHexString(beside)}", android.graphics.Color.red(beside) < 60)
        return android.graphics.Color.red(overStripe)
    }

    @Test
    @Config(sdk = [34])
    fun aMenuIsAcrylicOverWhatIsRightBehindIt() {
        // Its own copy of what lies behind it, lined up, shows through a 50 % tint (the blur
        // itself is not drawn by the test renderer): half the stripe's red, half the panel's.
        val red = menuPanelRedOverAStripe("menu-acrylic")
        val halfAndHalf = (255 + 0x1F) / 2 // the stripe's red and Carbon's elevated surface, 0x1F1F1C
        assertEquals("the stripe shows through half the panel: red $red", halfAndHalf.toFloat(), red.toFloat(), 8f)
    }

    @Test
    fun aMenuIsAsWideAsItsLongestOptionWithEvenMarginsOnBothSides() {
        render("menu-fit") {
            Box(Modifier.fillMaxSize()) {
                PortusMenuSurface(Modifier.offset(x = 24.dp, y = 200.dp).testTag("menu")) {
                    PortusMenuItem("Nueva carpeta", onClick = {}, icon = PortusIcons.FolderPlus)
                    PortusMenuItem("Sesiones y servidores", onClick = {}, icon = PortusIcons.Server)
                }
            }
        }
        val dp = compose.density.density
        val panel = compose.onNodeWithTag("menu").fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithText("Sesiones y servidores", useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val lastLetter = label.boundsInRoot.left + layouts.single().getLineRight(0)
        // The icon (18 dp) and its gap (12 dp) sit between the panel's left edge and the label.
        val beforeIcon = (label.boundsInRoot.left - panel.left) / dp - 18 - 12
        val afterLabel = (panel.right - lastLetter) / dp
        assertEquals("left $beforeIcon dp, right $afterLabel dp", beforeIcon, afterLabel, 1f)
    }

    @Test
    fun aMenuOfOneWordOptionsStillKeepsAMinimumWidth() {
        render("menu-short") {
            Box(Modifier.fillMaxSize()) {
                PortusMenuSurface(Modifier.offset(x = 24.dp, y = 200.dp).testTag("menu")) {
                    PortusMenuItem("Editar", onClick = {}, icon = PortusIcons.Edit)
                    PortusMenuItem("Borrar", onClick = {}, icon = PortusIcons.Trash, danger = true)
                }
            }
        }
        val panel = compose.onNodeWithTag("menu").fetchSemanticsNode().boundsInRoot
        assertEquals(144f, panel.width / compose.density.density, 0.5f)
    }

    @Test
    fun withoutBlurAMenuStaysNearlyOpaque() {
        // Before Android 12 nothing can be blurred: the panel hides what is behind it instead.
        val red = menuPanelRedOverAStripe("menu-opaque")
        assertTrue("the stripe hardly shows: red $red", red < 55)
    }

    @Test
    fun theSelectionMenuRemovesOrBringsBackThumbnails() {
        val intents = mutableListOf<sh.portus.presentation.browser.BrowserIntent>()
        var offer by mutableStateOf<SelectionThumbnails?>(SelectionThumbnails.REMOVE)
        val paths = listOf("/srv/photo.jpg", "/srv/app.log")
        render("browser-selection-thumbnails") {
            BrowserSelectionActionBar(
                selectedCount = 2,
                selectedPaths = paths,
                selectionThumbnails = offer,
                onIntent = { intents += it },
            )
        }
        fun openMore() {
            compose.onNodeWithText("MÁS").performClick()
            compose.mainClock.advanceTimeBy(300)
            compose.waitForIdle()
        }
        openMore()
        compose.onNodeWithText("Quitar miniatura").assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(300)

        offer = SelectionThumbnails.RESTORE
        openMore()
        compose.onNodeWithText("Mostrar miniatura").assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(300)

        offer = null
        openMore()
        compose.onAllNodesWithText("Quitar miniatura").assertCountEquals(0)
        compose.onAllNodesWithText("Mostrar miniatura").assertCountEquals(0)
        assertEquals(
            listOf<Any>(
                sh.portus.presentation.browser.BrowserIntent.SetThumbnailsHidden(paths, hidden = true),
                sh.portus.presentation.browser.BrowserIntent.SetThumbnailsHidden(paths, hidden = false),
            ),
            intents.toList(),
        )
    }

    @Test
    @Config(qualifiers = "w384dp-h2600dp-mdpi")
    fun settingsFullLength() {
        render("settings-full", style = PortusThemeStyle.CARBON) {
            SettingsScreen(
                state = SettingsState(
                    knownHosts = listOf(KnownHostItemUi("10.8.0.5", 22, "ssh-ed25519", "SHA256:q2T0…", 1L)),
                ),
                onIntent = {},
                deviceAuthAvailable = true,
                onToggleAppLock = {},
                appVersion = "0.4.0",
            )
        }
        compose.onNodeWithText("Elementos por fila").assertExists()
    }

    @Test
    fun hostsWithBookmarks() {
        render("hosts") {
            HostsScreen(
                state = HostsState(
                    hosts = listOf(
                        HostCardUi(
                            id = "1", name = "PC", initials = "PC", addressDisplay = "ferox@servidor1.example.org:2222",
                            username = "ferox", accentKey = "emerald", access = HostAccess.PASSWORD, status = HostCardStatus.Idle,
                            initialPath = "~/portus",
                            bookmarks = listOf(
                                BookmarkChipUi("b1", "portus", "~/portus"),
                                BookmarkChipUi("b2", "dev", "~/dev"),
                            ),
                            lastConnectedAtEpochMillis = System.currentTimeMillis() - 7_200_000L,
                        ),
                        HostCardUi(
                            id = "2", name = "nas-casa", initials = "NC", addressDisplay = "ferox@10.8.0.5:22",
                            username = "ferox", accentKey = "amber", access = HostAccess.SSH_KEY, status = HostCardStatus.Connected,
                            initialPath = "/srv", bookmarks = emptyList(),
                            lastConnectedAtEpochMillis = System.currentTimeMillis(),
                        ),
                    ),
                    activeSessionCount = 1,
                    isLoading = false,
                ),
                onIntent = {},
            )
        }
        compose.onNodeWithText("PORTUS").assertIsDisplayed()
        // "02" is both the server counter and the quick-access count.
        compose.onAllNodesWithText("02").assertCountEquals(2)
        compose.onNodeWithText("SERVIDORES").assertIsDisplayed()
        compose.onNodeWithText("01").assertExists()
        compose.onNodeWithText("PC").assertExists()
        compose.onNodeWithText("nas-casa").assertExists()
    }

    @Test
    fun hostWhoseConnectionWasLostOffersToReconnect() {
        val intents = mutableListOf<HostsIntent>()
        render("hosts-lost") {
            HostsScreen(
                state = HostsState(
                    hosts = listOf(
                        HostCardUi(
                            id = "1", name = "PC", initials = "PC", addressDisplay = "ferox@servidor1.example.org:2222",
                            username = "ferox", accentKey = "emerald", access = HostAccess.PASSWORD, status = HostCardStatus.Lost,
                            initialPath = "~/portus", bookmarks = emptyList(),
                            lastConnectedAtEpochMillis = System.currentTimeMillis() - 600_000L,
                        ),
                    ),
                    activeSessionCount = 0,
                    isLoading = false,
                ),
                onIntent = { intents += it },
            )
        }
        compose.onNodeWithText("CONEXIÓN PERDIDA").assertIsDisplayed()
        compose.onNodeWithText("RECONECTAR").assertIsDisplayed()
        compose.onNodeWithContentDescription("Reconectar a PC").assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(listOf<Any>(HostsIntent.Connect("1")), intents.toList())
    }

    @Test
    fun lastHostTheUserDisconnectedOffersToReconnectWithoutAWarning() {
        val intents = mutableListOf<HostsIntent>()
        render("hosts-closed") {
            HostsScreen(
                state = HostsState(
                    hosts = listOf(
                        HostCardUi(
                            id = "1", name = "PC", initials = "PC", addressDisplay = "ferox@servidor1.example.org:2222",
                            username = "ferox", accentKey = "emerald", access = HostAccess.PASSWORD, status = HostCardStatus.Closed,
                            initialPath = "~/portus", bookmarks = emptyList(),
                            lastConnectedAtEpochMillis = System.currentTimeMillis() - 600_000L,
                        ),
                    ),
                    activeSessionCount = 0,
                    isLoading = false,
                ),
                onIntent = { intents += it },
            )
        }
        compose.onNodeWithText("SIN CONEXIÓN").assertIsDisplayed()
        compose.onNodeWithText("CONEXIÓN PERDIDA").assertDoesNotExist()
        compose.onNodeWithText("RECONECTAR").assertIsDisplayed()
        compose.onNodeWithContentDescription("Reconectar a PC").assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(listOf<Any>(HostsIntent.Connect("1")), intents.toList())
    }

    @Test
    fun explorerWithoutItsConnectionListsNothingAndOffersToReconnect() {
        val intents = mutableListOf<sh.portus.presentation.browser.BrowserIntent>()
        render("browser-lost") {
            BrowserScreen(
                // Even with a folder still in the state, nothing of it may show.
                state = sampleBrowser(columns = 1).let { base ->
                    base.copy(
                        tabs = base.tabs.map { it.copy(isConnected = false) },
                        link = SessionLinkUi.Lost(UiMessage.ConnectionError(ErrorKind.UNREACHABLE, "10.8.0.5:22")),
                    )
                },
                transfers = TransfersState(),
                onIntent = { intents += it },
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
        compose.onNodeWithText("CONEXIÓN PERDIDA").assertIsDisplayed()
        compose.onNodeWithText("conf.d/").assertDoesNotExist()
        compose.onNodeWithContentDescription("Vista en lista").assertDoesNotExist()
        compose.onNodeWithContentDescription("Buscar").assertDoesNotExist()
        compose.onNodeWithText("Reconectar").assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(listOf<Any>(sh.portus.presentation.browser.BrowserIntent.Reconnect), intents.toList())
    }

    @Test
    @Config(qualifiers = "w832dp-h384dp-xxhdpi")
    fun hostsLandscapeLayout() {
        render("hosts-landscape") {
            HostsScreen(
                state = HostsState(
                    hosts = listOf(
                        HostCardUi(
                            id = "1", name = "PC", initials = "PC", addressDisplay = "ferox@servidor1.example.org:2222",
                            username = "ferox", accentKey = "emerald", access = HostAccess.PASSWORD, status = HostCardStatus.Idle,
                            initialPath = "~/portus", bookmarks = emptyList(),
                        ),
                    ),
                    activeSessionCount = 0,
                    isLoading = false,
                ),
                onIntent = {},
            )
        }
        compose.onNodeWithText("PORTUS").assertIsDisplayed()
        compose.onNodeWithText("PC").assertExists()
    }

    @Test
    fun toastsForEachToneDark() = renderToasts(PortusThemeStyle.CARBON)

    @Test
    fun toastsForEachToneLight() = renderToasts(PortusThemeStyle.LIGHT)

    private fun renderToasts(style: PortusThemeStyle) {
        val messages = listOf(
            UiMessage.FolderCreated("backups"),
            UiMessage.TransfersFinished(isUpload = true, done = 3, failed = 0, destination = "/srv/fotos"),
            UiMessage.UploadsSkipped(2),
            UiMessage.ConnectionError(ErrorKind.UNREACHABLE, "10.8.0.5"),
            UiMessage.Renamed("nginx.conf", "nginx.conf.bak"),
        )
        render("toasts-${style.name.lowercase()}", style = style) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 24.dp),
            ) {
                messages.forEach { m ->
                    PortusToast(
                        message = m.toSpanishText(),
                        tone = m.toastTone(),
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Carpeta «backups» creada").assertExists()
        compose.onAllNodesWithContentDescription("Cerrar aviso").assertCountEquals(0)
    }

    @Test
    fun lockScreen() {
        render("lock") {
            LockScreen(state = LockState(lockEnabled = true, isLocked = true), onUnlockRequest = {}, onExitApp = {})
        }
        compose.onNodeWithText("Bloqueado").assertExists()
        compose.onNodeWithText("PORTUS ESTÁ BLOQUEADO").assertExists()
    }

    private fun sampleBrowser(columns: Int): BrowserState {
        fun item(
            name: String,
            kind: FileVisualKind,
            dir: Boolean = false,
            badge: String? = null,
            size: String = "4 KB",
            mode: String = "644",
        ) = FileItemUi(
            path = "/srv/$name",
            fullName = name,
            displayName = name,
            kind = kind,
            extensionBadge = badge,
            isDirectory = dir,
            isSymlink = false,
            symlinkTarget = null,
            isHidden = name.startsWith("."),
            sizeFormatted = if (dir) "DIR" else size,
            sizeBytes = 4096,
            octalPermissions = if (dir) "755" else mode,
            rwxPermissions = "rw-r--r--",
            modeBits = 0x1A4,
            owner = "ferox",
            group = "ops",
            modifiedAtEpochMillis = 1_765_000_000_000,
            isSelected = false,
        )
        val items = listOf(
            item("conf.d", FileVisualKind.FOLDER, dir = true),
            item("nginx", FileVisualKind.FOLDER, dir = true),
            item("portus", FileVisualKind.FOLDER, dir = true),
            item("docker-compose.yml", FileVisualKind.CONFIG, badge = "YML", size = "2.1 KB"),
            item("backup.tar.gz", FileVisualKind.ARCHIVE, badge = "TGZ", size = "1.2 GB"),
            item("deploy.sh", FileVisualKind.EXECUTABLE, badge = "SH", mode = "755"),
            item("app.log", FileVisualKind.LOG, badge = "LOG", size = "230 MB"),
            item("photo.jpg", FileVisualKind.IMAGE, badge = "JPG", size = "8.4 MB"),
            item("movie.mkv", FileVisualKind.VIDEO, badge = "MKV", size = "3.9 GB"),
            item(".env", FileVisualKind.SECRET, badge = "ENV", mode = "600"),
            item("README.md", FileVisualKind.DOCUMENT, badge = "MD"),
        )
        return BrowserState(
            tabs = listOf(
                SessionTabUi("1", "nas-casa", isConnected = true, isActive = true, accentKey = "emerald"),
            ),
            activeHostId = "1",
            currentPath = "/srv",
            defaultPath = "/srv",
            breadcrumbs = listOf(
                BreadcrumbSegmentUi("/", "/", isCurrent = false),
                BreadcrumbSegmentUi("srv", "/srv", isCurrent = true),
            ),
            items = items,
            totalCount = items.size,
            gridColumns = columns,
        )
    }

    private fun sampleTransfers(): TransfersState {
        fun t(
            id: String,
            name: String,
            direction: TransferDirectionUi,
            status: TransferStatusUi,
            detail: String,
            progress: Float?,
        ) = TransferItemUi(
            id = id,
            fileName = name,
            hostName = "nas-casa",
            direction = direction,
            status = status,
            progressFraction = progress,
            detailText = detail,
            canOpen = status == TransferStatusUi.COMPLETED,
            canShare = status == TransferStatusUi.COMPLETED && direction != TransferDirectionUi.UPLOAD,
            canPause = status == TransferStatusUi.RUNNING || status == TransferStatusUi.QUEUED || status == TransferStatusUi.RETRYING,
            canResume = status == TransferStatusUi.PAUSED,
            canRetry = status == TransferStatusUi.FAILED || status == TransferStatusUi.CANCELLED,
            canCancel = status != TransferStatusUi.COMPLETED && status != TransferStatusUi.FAILED && status != TransferStatusUi.CANCELLED,
        )
        val items = listOf(
            t("1", "backup.tar.gz", TransferDirectionUi.DOWNLOAD, TransferStatusUi.RUNNING, "512 MB / 1.2 GB (42%) · 38 MB/s · ~18 s", 0.42f),
            t("2", "IMG_2026.jpg", TransferDirectionUi.UPLOAD, TransferStatusUi.RETRYING, "Conexión perdida · reintento 2/8 · 41%", 0.41f),
            t("3", "movie.mkv", TransferDirectionUi.DOWNLOAD, TransferStatusUi.PAUSED, "En pausa · 1 GB / 3.9 GB", 0.26f),
            t("4", "deploy.sh", TransferDirectionUi.UPLOAD, TransferStatusUi.COMPLETED, "2 KB · nas-casa:/srv", 1f),
            t("5", "secret.key", TransferDirectionUi.DOWNLOAD, TransferStatusUi.FAILED, "Sin permiso en esa carpeta", null),
        )
        return TransfersState(
            items = items,
            activeCount = 2,
            pausedCount = 1,
            finishedCount = 2,
            summary = "1 descarga · 1 subida · 42% · 38 MB/s",
            summaryProgress = 0.42f,
            heroTitle = "Descargando de nas-casa",
            speedLabel = "38 MB/s",
            etaLabel = "00:18",
            transferredLabel = "512 MB / 1.2 GB",
            destinationLabel = "Descargas/Portus",
            maxConcurrent = 3,
        )
    }
}
