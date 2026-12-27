package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.PortusFileTile
import sh.portus.designsystem.compose.components.PrintedFileName
import sh.portus.designsystem.compose.components.portusBackdrop
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.browser.BreadcrumbSegmentUi
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.FileItemUi
import sh.portus.presentation.browser.SessionTabUi
import sh.portus.presentation.common.DensityVariant
import sh.portus.presentation.common.FileVisualKind
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.browser.BrowserScreen

/**
 * Every combination of the "Vista del explorador" and "Filas y celdas" settings, in the list and
 * at every grid width, over the files that push a row or a cell the hardest: four-digit numbers,
 * long names, the longest sizes, symlinks, photos, a PDF page, hidden files. In every row and cell,
 * no two pieces (number, type, check, glyph, tag, name, size, date, permissions) may overlap,
 * none may leave its cell and none may be cut.
 *
 * The window is tall so the whole sample fits on screen without scrolling between checks.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h2200dp-xxhdpi") // the S24 Ultra's 384 dp width, made tall
class CellSettingsOverlapTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun listRowsKeepTheirPiecesApart() = sweep(columns = 1)
    @Test fun twoColumnCellsKeepTheirPiecesApart() = sweep(columns = 2)
    @Test fun threeColumnCellsKeepTheirPiecesApart() = sweep(columns = 3)
    @Test fun fourColumnCellsKeepTheirPiecesApart() = sweep(columns = 4)
    @Test fun fiveColumnCellsKeepTheirPiecesApart() = sweep(columns = 5)
    @Test fun sixColumnCellsKeepTheirPiecesApart() = sweep(columns = 6)

    @Test fun listRowsKeepTheirPiecesApartWithLargeText() = sweep(columns = 1, fontScale = LargeText)
    @Test fun twoColumnCellsKeepTheirPiecesApartWithLargeText() = sweep(columns = 2, fontScale = LargeText)
    @Test fun threeColumnCellsKeepTheirPiecesApartWithLargeText() = sweep(columns = 3, fontScale = LargeText)
    @Test fun fourColumnCellsKeepTheirPiecesApartWithLargeText() = sweep(columns = 4, fontScale = LargeText)
    @Test fun fiveColumnCellsKeepTheirPiecesApartWithLargeText() = sweep(columns = 5, fontScale = LargeText)
    @Test fun sixColumnCellsKeepTheirPiecesApartWithLargeText() = sweep(columns = 6, fontScale = LargeText)

    /** Android enlarges small letters more than big ones, so a glyph cannot just be divided by the font scale. */
    @Test
    @Config(fontScale = 2f)
    fun aGlyphIsAPictureOfTheSameSizeInAnyFontSize() {
        compose.setContent {
            PortusTheme {
                PortusFileTile(
                    index = 1, fullName = "nginx", isDirectory = true, isSymlink = false, isHidden = false, typeLabel = null,
                    meta = emptyList(), columns = 3, isSelected = false, onClick = {}, onLongClick = {}, spoken = "nginx", selecting = false,
                )
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText("/"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        with(layouts.single().layoutInput) { assertEquals(48f, with(density) { style.fontSize.toDp().value }, 0.5f) }
    }

    /** One set of settings. */
    private data class Combo(
        val numbered: Boolean,
        val size: Boolean,
        val permissions: Boolean,
        val badge: Boolean,
        val thumbnails: Boolean,
        val density: DensityVariant,
        val selected: Boolean,
    ) {
        override fun toString() = listOf(
            if (numbered) "numerado" else "sin números",
            if (size) "tamaño" else "sin tamaño",
            if (permissions) "permisos" else "sin permisos",
            if (badge) "insignia" else "sin insignia",
            if (thumbnails) "miniaturas" else "sin miniaturas",
            density.name.lowercase(),
            if (selected) "seleccionados" else "sin seleccionar",
        ).joinToString(", ")
    }

    private fun combos(): List<Combo> = buildList {
        for (numbered in listOf(true, false)) for (size in listOf(true, false)) for (permissions in listOf(true, false))
            for (badge in listOf(true, false)) for (thumbnails in listOf(true, false))
                for (density in DensityVariant.entries) for (selected in listOf(false, true))
                    add(Combo(numbered, size, permissions, badge, thumbnails, density, selected))
    }

    /** A piece of a row or cell: what it says and where it is drawn. */
    private class Piece(val label: String, val bounds: Rect, val layout: TextLayoutResult?)

    private fun sweep(columns: Int, fontScale: Float = 1f) {
        val thumbs = Thumbs(photo = photo(), screenshot = screenshot(), pdfPage = pdfPage())
        val first = combos().first()
        var state by mutableStateOf(stateFor(columns, first, thumbs))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                    Box(Modifier.fillMaxSize().portusBackdrop()) {
                        BrowserScreen(
                            state = state,
                            transfers = TransfersState(),
                            onIntent = {},
                            onTransfersIntent = {},
                            onGoToHosts = {},
                        )
                    }
                }
            }
        }
        // The sample sits after a thousand other files, so rows and cells carry four-digit numbers.
        goToTheEnd(state.items.lastIndex)
        waitForThumbnails()

        val problems = linkedMapOf<String, MutableList<Combo>>()
        val captured = mutableSetOf<String>()
        for (combo in combos()) {
            compose.runOnIdle { state = stateFor(columns, combo, thumbs) }
            goToTheEnd(state.items.lastIndex)
            val found = problemsOnScreen(columns) + missingSettings(columns, combo)
            for (problem in found) {
                problems.getOrPut(problem) { mutableListOf() } += combo
                val kind = problem.substringBefore(':')
                if (captured.add(kind)) capture("overlap-${columns}col-x$fontScale-${captured.size}")
            }
        }
        if (problems.isNotEmpty()) {
            val report = problems.entries.joinToString("\n") { (problem, list) ->
                "· $problem\n    en ${list.size} de ${combos().size} combinaciones, p. ej. ${list.first()}"
            }
            fail("${if (columns == 1) "Lista" else "$columns columnas"} (texto x$fontScale): ${problems.size} problemas\n$report")
        }
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
    }

    /**
     * Shows the end of the folder. Twice: taller rows, or the header changing for a selection,
     * move the end again while the first scroll settles.
     */
    private fun goToTheEnd(lastIndex: Int) {
        settle()
        repeat(2) {
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(lastIndex)
            settle()
        }
    }

    /** Thumbnails decode on a background thread, which the test clock does not wait for. */
    private fun waitForThumbnails() {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
            val cells = cellsOnScreen()
            // A photo with its thumbnail shows no type glyph.
            cells.filterKeys { it.startsWith("IMG_") || it.startsWith("Screenshot") }
                .values.all { pieces -> pieces.none { it.label in setOf("JPG", "PNG") } }
        }
        repeat(10) {
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(20)
            compose.waitForIdle()
        }
    }

    /** Every sample row or cell on screen, by file name, with its pieces. */
    private fun cellsOnScreen(): Map<String, List<Piece>> {
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val cells = linkedMapOf<String, List<Piece>>()
        fun visit(node: SemanticsNode) {
            val nameNode = node.children.firstNotNullOfOrNull { findName(it) }
            if (node.config.contains(SemanticsActions.OnClick) && nameNode != null && node.children.none { hasClickableWithName(it) }) {
                val name = plainName(nameNode.config[SemanticsProperties.Text].joinToString { it.text })
                // A row or cell half under an edge is not judged: its pieces are clipped there.
                val whole = node.boundsInRoot.height >= node.size.height - 1f && node.boundsInRoot.width >= node.size.width - 1f
                if (name in SampleNames && whole) cells[name] = piecesOf(node)
                return
            }
            node.children.forEach(::visit)
        }
        visit(root)
        return cells
    }

    /** A printed name without a folder's "/" or a link's arrow. */
    private fun plainName(printed: String) = printed.removeSuffix(" ↗").removeSuffix("/")

    private fun findName(node: SemanticsNode): SemanticsNode? =
        if (node.config.contains(PrintedFileName)) node else node.children.firstNotNullOfOrNull(::findName)

    private fun hasClickableWithName(node: SemanticsNode): Boolean =
        (node.config.contains(SemanticsActions.OnClick) && findName(node) != null) || node.children.any(::hasClickableWithName)

    private fun piecesOf(cell: SemanticsNode): List<Piece> {
        val pieces = mutableListOf(Piece(CellLabel, cell.boundsInRoot, null))
        fun visit(node: SemanticsNode) {
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            val label = text?.takeIf { it.isNotEmpty() } ?: description
            if (label != null && node.boundsInRoot.width > 0f && node.boundsInRoot.height > 0f) {
                val results = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                pieces += Piece(label, node.boundsInRoot, results.firstOrNull())
            }
            // A component that speaks for its children (the file name) is one piece.
            if (!node.config.isClearingSemantics) node.children.forEach(::visit)
        }
        cell.children.forEach(::visit)
        return pieces
    }

    /**
     * Settings that are on but show nowhere: a folder's mode and a file's size, wherever a row or
     * cell has a line for them (the list and 2-4 columns, numbered or not).
     */
    private fun missingSettings(columns: Int, combo: Combo): List<String> {
        if (columns > 4) return emptyList()
        val cells = cellsOnScreen()
        fun shows(name: String, value: String) = cells[name]?.any { value in it.label } != false
        return buildList {
            if (combo.permissions && !shows("nginx", "755")) add("no se ven los permisos: nginx (755)")
            if (combo.size && !shows("Makefile", "1023 B")) add("no se ve el tamaño: Makefile (1023 B)")
        }
    }

    /** What is wrong on screen, one line per problem, in words a person can act on. */
    private fun problemsOnScreen(columns: Int): List<String> {
        val cells = cellsOnScreen()
        val problems = mutableListOf<String>()
        val missing = SampleNames - cells.keys
        if (missing.isNotEmpty()) problems += "fuera de pantalla: ${missing.sorted()}"
        val tolerance = 0.5f
        val dp = compose.density.density
        for ((name, all) in cells) {
            val cell = all.first().bounds
            val pieces = all.drop(1)
            for (piece in pieces) {
                val b = piece.bounds
                if (b.left < cell.left - tolerance || b.top < cell.top - tolerance || b.right > cell.right + tolerance || b.bottom > cell.bottom + tolerance) {
                    problems += "se sale de la celda: «${piece.label}» en $name"
                }
                piece.layout?.let { layout ->
                    // Cut: more lines than it may show, a line wider than its box, or its baseline
                    // below it (a font's empty descent may fall outside; its letters may not).
                    val widest = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) - layout.getLineLeft(it) } ?: 0f
                    when {
                        // Only a link's target, which has no bound, may be shortened.
                        (0 until layout.lineCount).any(layout::isLineEllipsized) -> if (!piece.label.startsWith("→ ")) {
                            problems += "texto con puntos suspensivos: «${piece.label}» en $name"
                        }
                        layout.multiParagraph.didExceedMaxLines || widest > b.width + 1f || layout.lastBaseline > b.height + 1f ->
                            problems += "texto cortado: «${piece.label}» en $name"
                    }
                }
            }
            for (i in pieces.indices) for (j in i + 1 until pieces.size) {
                val a = pieces[i]
                val b = pieces[j]
                val overlap = a.bounds.intersect(b.bounds)
                if (overlap.width > tolerance && overlap.height > tolerance) {
                    problems += "se pisan: «${a.label}» y «${b.label}» en $name"
                }
            }
            // A row's name keeps at least as much room as what the row shows at its right.
            if (columns == 1) {
                val namePiece = pieces.firstOrNull { plainName(it.label) == name }
                val meta = namePiece?.let { n -> pieces.filter { it.bounds.left > n.bounds.left + 1f }.minByOrNull { it.bounds.left } }
                val room = if (namePiece == null) 0f else (meta?.bounds?.left ?: cell.right) - namePiece.bounds.left
                if (namePiece == null || (meta != null && room < meta.bounds.width)) {
                    problems += "nombre sin sitio: $name (${(room / dp).toInt()} dp)"
                }
            }
        }
        return problems.distinct()
    }

    /** Saves the sample's rows or cells as drawn, for a person to look at. */
    private fun capture(name: String) {
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val cells = cellsOnScreen().values.map { it.first().bounds }
        val top = (cells.minOfOrNull { it.top } ?: 0f).toInt().coerceIn(0, bitmap.height - 1)
        val bottom = (cells.maxOfOrNull { it.bottom } ?: bitmap.height.toFloat()).toInt().coerceIn(top + 1, bitmap.height)
        val crop = Bitmap.createBitmap(bitmap, 0, top, bitmap.width, bottom - top)
        val dir = File("build/overlap").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private class Thumbs(val photo: String, val screenshot: String, val pdfPage: String)

    private fun thumbFile(name: String, width: Int, height: Int, draw: Canvas.() -> Unit): String {
        val file = File(File(compose.activity.cacheDir, "overlap_thumbs").apply { mkdirs() }, "$name.webp")
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).draw()
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file.absolutePath
    }

    private fun photo() = thumbFile("photo", 320, 240) {
        drawColor(android.graphics.Color.rgb(30, 64, 175))
        drawCircle(250f, 160f, 30f, Paint().apply { color = android.graphics.Color.rgb(251, 191, 36) })
    }

    private fun screenshot() = thumbFile("screenshot", 180, 400) {
        drawColor(android.graphics.Color.WHITE)
        drawRect(0f, 0f, 180f, 40f, Paint().apply { color = android.graphics.Color.rgb(16, 185, 129) })
    }

    private fun pdfPage() = thumbFile("pdf", 240, 340) {
        drawColor(android.graphics.Color.WHITE)
        val ink = Paint().apply { color = android.graphics.Color.DKGRAY }
        for (line in 0 until 14) drawRect(20f, 30f + line * 20f, 220f - (line % 3) * 30f, 38f + line * 20f, ink)
    }

    private fun stateFor(columns: Int, combo: Combo, thumbs: Thumbs): BrowserState {
        val items = (fillers + sample(thumbs)).map { item ->
            item.copy(
                isSelected = combo.selected,
                thumbnailPath = item.thumbnailPath.takeIf { combo.thumbnails },
            )
        }
        return BrowserState(
            tabs = listOf(SessionTabUi("1", "nas-casa", isConnected = true, isActive = true)),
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
            showSize = combo.size,
            showPermissions = combo.permissions,
            showExtensionBadge = combo.badge,
            showItemIndex = combo.numbered,
            density = combo.density,
            thumbnailsEnabled = combo.thumbnails,
            selectionMode = combo.selected,
            selectedPaths = if (combo.selected) items.map { it.path }.toSet() else emptySet(),
        )
    }

    private companion object {
        /** Android's largest font size. */
        const val LargeText = 2f

        const val CellLabel = "(celda)"


        fun item(
            name: String,
            kind: FileVisualKind,
            badge: String? = null,
            dir: Boolean = false,
            size: String = "4 KB",
            mode: String = if (dir) "755" else "644",
            symlinkTarget: String? = null,
            thumbnail: String? = null,
        ) = FileItemUi(
            path = "/srv/$name",
            fullName = name,
            displayName = name,
            kind = kind,
            extensionBadge = badge,
            isDirectory = dir,
            isSymlink = symlinkTarget != null,
            symlinkTarget = symlinkTarget,
            isHidden = name.startsWith("."),
            // As the store formats it: a symlink shows its target where a size would go.
            sizeFormatted = when {
                symlinkTarget != null -> "→ $symlinkTarget"
                dir -> "DIR"
                else -> size
            },
            sizeBytes = 4096,
            octalPermissions = mode,
            rwxPermissions = "rw-r--r--",
            modeBits = 0x1A4,
            owner = "ferox",
            group = "ops",
            modifiedAtEpochMillis = 1_765_000_000_000,
            isSelected = false,
            thumbnailPath = thumbnail,
        )

        val fillers = (1..990).map { item("relleno_$it.txt", FileVisualKind.DOCUMENT, badge = "TXT") }

        fun sample(thumbs: Thumbs) = listOf(
            item("nginx", FileVisualKind.FOLDER, dir = true),
            item("System Volume Information", FileVisualKind.FOLDER, dir = true, mode = "1777"),
            item("media", FileVisualKind.FOLDER, dir = true, symlinkTarget = "/mnt/almacen/media/peliculas"),
            item("index.html", FileVisualKind.CODE, badge = "HTML", size = "1023 KB"),
            item("docker-compose.override.yml", FileVisualKind.CONFIG, badge = "YML", size = "99.9 MB"),
            item("Makefile", FileVisualKind.BINARY, size = "1023 B"),
            item(".env", FileVisualKind.SECRET, badge = "ENV", size = "220 B", mode = "600"),
            item("current.log", FileVisualKind.LOG, badge = "LOG", symlinkTarget = "/var/log/portus/2026-12-18.log"),
            item("backup.tar.gz", FileVisualKind.ARCHIVE, badge = "TGZ", size = "1023 MB"),
            item("IMG_20261218_120000.jpg", FileVisualKind.IMAGE, badge = "JPG", size = "8.4 MB", thumbnail = thumbs.photo),
            item("Screenshot_20261218.png", FileVisualKind.IMAGE, badge = "PNG", size = "912 KB", thumbnail = thumbs.screenshot),
            item("factura_2026_diciembre.pdf", FileVisualKind.DOCUMENT, badge = "PDF", size = "2.3 MB", thumbnail = thumbs.pdfPage),
        )

        val SampleNames = sample(Thumbs("", "", "")).map { it.fullName }.toSet()
    }
}
