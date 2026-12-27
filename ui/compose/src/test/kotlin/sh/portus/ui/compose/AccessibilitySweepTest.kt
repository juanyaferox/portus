package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.PortusProgressBar
import sh.portus.designsystem.compose.components.PortusSheet
import sh.portus.designsystem.compose.components.PrintedFileName
import sh.portus.designsystem.compose.components.portusBackdrop
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.presentation.browser.BookmarkItemUi
import sh.portus.presentation.browser.BookmarksSheetUi
import sh.portus.presentation.browser.BreadcrumbSegmentUi
import sh.portus.presentation.browser.BrowserDialogUi
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.ChmodEditorUi
import sh.portus.presentation.browser.ClipItemUi
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.browser.ClipboardUi
import sh.portus.presentation.browser.FileItemUi
import sh.portus.presentation.browser.FolderSizeUi
import sh.portus.presentation.browser.HostPickUi
import sh.portus.presentation.browser.SelectionThumbnails
import sh.portus.presentation.browser.SessionLinkUi
import sh.portus.presentation.browser.SessionTabUi
import sh.portus.presentation.browser.SubfolderSearchUi
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.FileVisualKind
import sh.portus.presentation.common.TofuPromptUi
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.hosts.BookmarkChipUi
import sh.portus.presentation.hosts.DisconnectConfirmUi
import sh.portus.presentation.hosts.HostAccess
import sh.portus.presentation.hosts.HostCardStatus
import sh.portus.presentation.hosts.HostCardUi
import sh.portus.presentation.hosts.HostEditorFormUi
import sh.portus.presentation.hosts.HostsState
import sh.portus.presentation.lock.LockState
import sh.portus.presentation.settings.KnownHostItemUi
import sh.portus.presentation.settings.SettingsState
import sh.portus.presentation.transfers.CancelAllConfirmUi
import sh.portus.presentation.transfers.NameConflictUi
import sh.portus.presentation.transfers.NoRoomUi
import sh.portus.presentation.transfers.PendingShareUi
import sh.portus.presentation.transfers.TransferDirectionUi
import sh.portus.presentation.transfers.TransferItemUi
import sh.portus.presentation.transfers.TransferStatusUi
import sh.portus.presentation.transfers.TransfersState
import sh.portus.presentation.viewer.EditorPromptUi
import sh.portus.presentation.viewer.MediaKind
import sh.portus.presentation.viewer.SyntaxLanguage
import sh.portus.presentation.viewer.TextEditorUi
import sh.portus.presentation.viewer.TextLineUi
import sh.portus.presentation.viewer.TextMatchUi
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerWindow
import sh.portus.ui.compose.browser.BrowserAddBar
import sh.portus.ui.compose.browser.BrowserPasteSheet
import sh.portus.ui.compose.browser.BrowserScreen
import sh.portus.ui.compose.browser.BrowserSelectionActionBar
import sh.portus.ui.compose.common.PortusToastHost
import sh.portus.ui.compose.common.ToastController
import sh.portus.ui.compose.common.formatCompactDate
import sh.portus.ui.compose.hosts.HostsScreen
import sh.portus.ui.compose.hosts.TofuVerificationDialog
import sh.portus.ui.compose.lock.LockScreen
import sh.portus.ui.compose.settings.SettingsScreen
import sh.portus.ui.compose.transfers.CancelAllTransfersDialog
import sh.portus.ui.compose.transfers.NameConflictDialog
import sh.portus.ui.compose.transfers.NoRoomDialog
import sh.portus.ui.compose.transfers.TransfersSheetContent
import sh.portus.ui.compose.viewer.ViewerScreen

/**
 * Walks every screen, sheet, dialog and menu of the app on a small phone (360×640 dp), at the normal
 * font size and at Android's largest one (200 %, which grows small letters more than big ones), and
 * checks what someone who cannot see it well, or taps with difficulty, needs from it:
 * - Everything that can be tapped reacts in 48×48 dp, and no two of them share a spot.
 * - Everything that can be tapped says what it is, once, and tells its state.
 * - No text is cut or drawn over another, and every control can be scrolled into sight.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "es-w360dp-h640dp-xhdpi")
class AccessibilitySweepTest {

    /** Android's «Quitar animaciones» gives Compose a duration scale of 0. */
    private var animationsOff = false
    private val motion = object : MotionDurationScale {
        override val scaleFactor get() = if (animationsOff) 0f else 1f
    }

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(effectContext = motion)

    @Test
    fun atTheNormalFontSize() = sweep("x1")

    @Test
    @Config(fontScale = 2f)
    fun atTheLargestFontSize() = sweep("x2")

    @Test
    fun aFileIsOneSentenceWithItsStateAndItsLongPressAmongItsActions() {
        val now = System.currentTimeMillis()
        val today = "hoy a las " + formatCompactDate(now)
        fun at(state: BrowserState) = state.copy(items = state.items.map { it.copy(modifiedAtEpochMillis = now) })
        val intents = mutableListOf<BrowserIntent>()
        var state by mutableStateOf(at(folder()))
        compose.setContent {
            PortusTheme { BrowserScreen(state, TransfersState(), onIntent = { intents += it }, onTransfersIntent = {}, onGoToHosts = {}) }
        }
        val sentences = listOf(
            "nginx, carpeta, permisos 755, $today",
            "backup.tar.gz, archivo, 1,2 gigas, $today",
            "app.log, enlace a /var/log/app/current.log, $today",
        )
        for (columns in listOf(1, 3)) {
            state = at(folder()).copy(gridColumns = columns)
            compose.waitForIdle()
            for (sentence in sentences) {
                val row = compose.onNodeWithContentDescription(sentence).fetchSemanticsNode().config
                assertNull(row.getOrNull(SemanticsProperties.Selected))
                assertEquals("Seleccionar", row[SemanticsActions.OnLongClick].label)
                assertEquals(listOf("Seleccionar"), row[SemanticsActions.CustomActions].map { it.label })
            }
            intents.clear()
            compose.runOnUiThread { compose.onNodeWithContentDescription(sentences[0]).fetchSemanticsNode().config[SemanticsActions.CustomActions].single().action() }
            assertEquals(listOf<BrowserIntent>(BrowserIntent.LongPressItem("/srv/nginx")), intents)

            state = state.copy(selectionMode = true, selectedPaths = setOf("/srv/nginx"), items = state.items.map { it.copy(isSelected = it.fullName == "nginx") })
            compose.onNodeWithContentDescription(sentences[0]).assertIsSelected()
            compose.onNodeWithContentDescription(sentences[1]).assertIsNotSelected()
        }
    }

    @Test
    fun aQuickAccessOffersItsLongPressAmongItsActions() {
        val bookmarked = host("1", "nas-casa", HostCardStatus.Connected, bookmarks = listOf(BookmarkChipUi("b1", "", "/var/log/nginx")))
        compose.setContent { PortusTheme { Hosts(HostsState(hosts = listOf(bookmarked), isLoading = false)) } }
        val row = compose.onNodeWithText("/var/log/nginx").fetchSemanticsNode().config
        assertEquals("Borrar", row[SemanticsActions.OnLongClick].label)
        compose.runOnUiThread { row[SemanticsActions.CustomActions].single { it.label == "Borrar" }.action() }
        compose.onNodeWithText("¿Borrar este acceso rápido?").assertExists()
    }

    @Test
    fun whatGoesWrongIsAnnouncedOnce() {
        val announced = mapOf(
            "editor-nuevo" to "Escribe la dirección del servidor",
            "nueva-carpeta" to "Ya hay algo llamado «nginx» ahí",
            "bloqueo" to "No se reconoce la huella",
            "visor-error" to "No se pudo abrir el archivo",
            "visor-foto-error" to "No se pudo cargar la imagen",
            "editor-texto" to "Se perdió la conexión",
            "aviso" to "Se perdió la conexión con nas-casa",
            // A toast comes with these two, and says it.
            "sin-permiso" to null,
            "conexion-perdida" to null,
        )
        eachOf(screens().filter { it.name in announced }) { screen ->
            val regions = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).fetchSemanticsNodes()
            val expected = announced[screen.name]
            assertEquals("${screen.name}: ${regions.map { it.label }}", if (expected == null) 0 else 1, regions.size)
            if (expected != null) assertTrue("${screen.name}: ${regions.single().label}", regions.single().label.startsWith(expected))
        }
    }

    @Test
    fun withAnimationsOffEverythingIsInItsPlaceAtOnce() {
        animationsOff = true
        val moving = mutableListOf<String>()
        // Not animations: the bar of a notice is a clock, and a photo shows when it has been read.
        val still = screens().filter { it.name !in setOf("aviso", "visor-foto") }
        // What was tapped stays lit 150 ms, or a quick tap would not be seen; everything else takes longer to arrive.
        eachOf(still, wait = { repeat(12) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() } }) { screen ->
            val atOnce = screenshot()
            compose.mainClock.advanceTimeBy(1000) // As long as a cursor takes to blink.
            if (!atOnce.sameAs(screenshot())) moving += screen.name
        }
        assertEquals(emptyList<String>(), moving)
    }

    @Test
    fun aWaitWithNoKnownEndStillShowsWithAnimationsOff() {
        animationsOff = true
        compose.setContent {
            PortusTheme { PortusProgressBar(progress = null, color = Color.Red, trackColor = Color.Black, height = 40.dp) }
        }
        compose.waitForIdle()
        val picture = screenshot()
        val lit = (0 until picture.width).count { picture.getPixel(it, 40) == Color.Red.toArgb() }
        assertTrue("$lit of ${picture.width} px lit", lit in picture.width / 10..picture.width * 9 / 10)
    }

    @Test
    fun whatOnlyShowsAnotherThingTellsWhatATapOnItDoes() {
        val tapped = mapOf("lista" to "nas-casa", "aviso" to "Se perdió la conexión con nas-casa")
        val said = mutableListOf<String?>()
        eachOf(screens().filter { it.name in tapped }) { screen ->
            said += compose.onNodeWithText(tapped.getValue(screen.name), substring = true).fetchSemanticsNode().config[SemanticsActions.OnClick].label
        }
        assertEquals(listOf("Cambiar de servidor", "Cerrar"), said)
    }

    /** Tab goes down the screen and lights what it is on, as a finger does. */
    @Test
    fun aKeyboardLightsTheControlItIsOn() {
        val dark = mutableListOf<String>()
        val walked = setOf("servidores", "lista", "cuadricula-3", "seleccion", "ajustes", "visor-texto", "bloqueo")
        eachOf(screens().filter { it.name in walked }) { screen ->
            val decor = compose.activity.window.decorView
            compose.runOnUiThread { decor.requestFocusFromTouch() }
            repeat(20) {
                settle()
                val control = compose.onNode(isFocused()).fetchSemanticsNode()
                val on = screenshot()
                compose.runOnUiThread {
                    decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))
                    decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB))
                }
                settle()
                val after = compose.onAllNodes(SemanticsMatcher("the one it was on") { it.id == control.id }).fetchSemanticsNodes().singleOrNull()
                // Unless the screen moved or there is nowhere else to go, only the light can have changed.
                val comparable = after != null && after.boundsInRoot == control.boundsInRoot && !after.config[SemanticsProperties.Focused]
                if (comparable && control.isControl && on.within(control.boundsInRoot).sameAs(screenshot().within(control.boundsInRoot))) {
                    dark += "${screen.name}: ${control.label}"
                }
            }
        }
        assertEquals(emptyList<String>(), dark.distinct())
    }

    private fun Bitmap.within(bounds: Rect): Bitmap =
        Bitmap.createBitmap(this, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())

    /** A screen as the app shows it; [open] taps what brings up its menu. */
    private class Screen(val name: String, val open: () -> Unit = {}, val content: @Composable () -> Unit)

    private fun sweep(size: String) {
        val report = StringBuilder()
        eachOf(screens()) { screen ->
            capture("$size-${screen.name}")
            val problems = problemsOf()
            if (problems.isNotEmpty()) report.appendLine("## ${screen.name}").appendLine(problems.joinToString("\n") { "  - $it" })
        }
        File("build/sweep").apply { mkdirs() }.resolve("$size.txt").writeText(report.toString())
        assertEquals("", report.toString())
    }

    private fun eachOf(screens: List<Screen>, wait: () -> Unit = ::settle, look: (Screen) -> Unit) {
        var shown by mutableStateOf(screens.first())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PortusTheme {
                key(shown.name) { Box(Modifier.fillMaxSize().portusBackdrop()) { shown.content() } }
            }
        }
        for (screen in screens) {
            compose.runOnIdle { shown = screen }
            wait()
            screen.open()
            wait()
            look(screen)
        }
    }

    private fun settle() = repeat(3) {
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
    }

    // --- What is checked ---

    /** The window on top: a sheet, a dialog and a menu are windows of their own, over the activity's. */
    private fun top(merged: Boolean): SemanticsNode =
        compose.onAllNodes(isRoot(), useUnmergedTree = !merged).fetchSemanticsNodes().last()

    private fun problemsOf(): List<String> {
        val problems = linkedSetOf<String>()
        val seen = mutableMapOf<Int, MutableSet<String>>()
        val labels = mutableMapOf<Int, String>()
        fun look() {
            val controls = top(merged = true).all().filter { it.isControl }
            controls.forEach { problems += saidBy(it) }
            // The dock floats over the content, which has to scroll clear of it.
            val (dock, content) = controls.partition { it.isInDock }
            problems += touchProblems(dock) + touchProblems(content)
            problems += textProblems()
            val end = top(merged = true).all().firstOrNull { it.isDock }?.boundsInRoot?.top ?: Float.MAX_VALUE
            for (it in controls) {
                labels[it.id] = it.label
                seen.getOrPut(it.id, ::mutableSetOf) += it.sidesInSight(if (it.isInDock) Float.MAX_VALUE else end)
            }
        }
        look()
        // Down and across everything that scrolls, a bit less than a screenful each time.
        val scrollables = top(merged = false).all().filter { it.config.contains(SemanticsActions.ScrollBy) && !it.isPager }
        for (scrollable in scrollables) {
            val sideways = scrollable.config.contains(SemanticsProperties.HorizontalScrollAxisRange)
            repeat(40) {
                val now = top(merged = false).all().firstOrNull { it.id == scrollable.id } ?: return@repeat
                val at = now.axis(sideways) ?: return@repeat
                if (at.value() >= at.maxValue()) return@repeat
                val step = (if (sideways) now.size.width else now.size.height) * 0.4f
                compose.runOnUiThread {
                    now.config[SemanticsActions.ScrollBy].action!!.invoke(if (sideways) step else 0f, if (sideways) 0f else step)
                }
                settle()
                look()
            }
        }
        problems += seen.filterValues { it.size < 4 }.map { (id, sides) -> "no se alcanza entero: «${labels[id]}», solo $sides" }
        return problems.toList()
    }

    private fun SemanticsNode.axis(sideways: Boolean) = config.getOrNull(
        if (sideways) SemanticsProperties.HorizontalScrollAxisRange else SemanticsProperties.VerticalScrollAxisRange,
    )

    private val SemanticsNode.isPager: Boolean
        get() = config.contains(SemanticsActions.PageRight) || config.contains(SemanticsActions.PageLeft)

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    private val SemanticsNode.isControl: Boolean
        get() = config.contains(SemanticsActions.OnClick) && !config.contains(SemanticsProperties.EditableText)

    private val SemanticsNode.isWhole: Boolean
        get() = boundsInRoot.width >= size.width - 1f && boundsInRoot.height >= size.height - 1f && !boundsInRoot.isEmpty

    /** A control longer than the screen is reached too when each of its ends comes into sight. */
    private fun SemanticsNode.sidesInSight(bottomOfSight: Float): List<String> = boundsInRoot.let { seen ->
        if (seen.isEmpty) return emptyList()
        listOfNotNull(
            "izquierda".takeIf { seen.left <= positionInRoot.x + 1f },
            "arriba".takeIf { seen.top <= positionInRoot.y + 1f },
            "derecha".takeIf { seen.right >= positionInRoot.x + size.width - 1f },
            "abajo".takeIf { seen.bottom >= positionInRoot.y + size.height - 1f && seen.bottom <= bottomOfSight + 1f },
        )
    }

    private val SemanticsNode.isDock: Boolean get() = config.getOrNull(SemanticsProperties.TestTag) == DOCK

    private val SemanticsNode.isInDock: Boolean get() = generateSequence(this) { it.parent }.any { it.isDock }

    /** Android's own dark veil behind a sheet: all the window, and it closes the sheet. */
    private val SemanticsNode.isScrim: Boolean get() = boundsInRoot == generateSequence(this) { it.parent }.last().boundsInRoot

    private val SemanticsNode.descriptions get() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    private val SemanticsNode.texts get() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.filter { it.isNotBlank() }
    private val SemanticsNode.label: String get() = (descriptions + texts).joinToString(", ").ifEmpty { "(sin nombre)" }

    private fun saidBy(control: SemanticsNode): List<String> = buildList {
        val config = control.config
        if (control.label == "(sin nombre)") add("control sin nombre: en ${control.boundsInRoot}")
        // One that says everything itself keeps its text only for tests and copying.
        if (!config.isClearingSemantics) for (description in control.descriptions) for (text in control.texts) {
            if (description.contains(text, ignoreCase = true)) add("se dice dos veces: «$description» y «$text»")
        }
        val state = when (config.getOrNull(SemanticsProperties.Role)) {
            Role.Tab, Role.RadioButton -> SemanticsProperties.Selected
            Role.Checkbox, Role.Switch -> SemanticsProperties.ToggleableState
            else -> null
        }
        if (state != null && !config.contains(state)) add("no dice su estado: «${control.label}»")
    }

    private fun touchProblems(controls: List<SemanticsNode>): List<String> = buildList {
        val minimum = 48 * compose.density.density - 1f
        val whole = controls.filter { it.isWhole && !it.isScrim }
        for (control in whole) {
            val touch = control.touchBoundsInRoot
            if (touch.width < minimum || touch.height < minimum) add("reacciona en menos de 48 dp: «${control.label}» ${touch.inDp()}")
        }
        for (i in whole.indices) for (j in i + 1 until whole.size) {
            val (a, b) = whole[i] to whole[j]
            if (a.holds(b) || b.holds(a) || a.label in PathWords || b.label in PathWords) continue
            val shared = a.touchBoundsInRoot.intersect(b.touchBoundsInRoot)
            if (minOf(shared.width, shared.height) > NEIGHBOURS * compose.density.density) add("comparten sitio: «${a.label}» y «${b.label}» ${shared.inDp()}")
        }
    }

    private fun CharSequence.wordAt(at: Int): String {
        val start = (at downTo 1).firstOrNull { this[it - 1].isWhitespace() } ?: 0
        val end = (at until length).firstOrNull { this[it].isWhitespace() } ?: length
        return substring(start, end)
    }

    private fun SemanticsNode.holds(other: SemanticsNode): Boolean = generateSequence(other.parent) { it.parent }.any { it.id == id }

    private fun Rect.inDp(): String = compose.density.density.let { "${(width / it).toInt()}×${(height / it).toInt()}" }

    /** Every text on screen as drawn, except those a component draws and speaks for itself. */
    private fun textProblems(): List<String> = buildList {
        class Drawn(val text: String, val bounds: Rect, val inDock: Boolean)
        val drawn = mutableListOf<Drawn>()
        fun visit(node: SemanticsNode) {
            val name = node.config.getOrNull(PrintedFileName)
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            if (name != null) {
                drawn += Drawn(text.orEmpty(), node.boundsInRoot, node.isInDock)
                // A long name fades, but its extension, drawn last, is whole.
                val end = node.all().last()
                val layouts = mutableListOf<TextLayoutResult>()
                end.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                if (!name.endsWith("[fade]") && layouts.any { it.getLineRight(0) > end.size.width + 1f }) add("extensión cortada: «$text»")
                return
            }
            if (!text.isNullOrBlank() && node.isWhole && node.config.contains(SemanticsActions.GetTextLayoutResult)) {
                drawn += Drawn(text, node.boundsInRoot, node.isInDock)
                val layouts = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                layouts.firstOrNull()?.let { layout ->
                    val widest = (0 until layout.lineCount).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) }
                    val cut = (0 until layout.lineCount).any(layout::isLineEllipsized) || layout.multiParagraph.didExceedMaxLines ||
                        widest > node.size.width + 1f || layout.lastBaseline > node.size.height + 1f
                    // A name shortened by its middle keeps its extension.
                    val keepsItsEnds = layout.layoutInput.overflow == TextOverflow.MiddleEllipsis
                    if (cut && !keepsItsEnds && !text.contains(Endless)) add("texto cortado: «$text»")
                    // A word broken in two for lack of room.
                    val source = layout.layoutInput.text
                    (1 until layout.lineCount).map { layout.getLineStart(it) }
                        .filter { it in 1 until source.length && source[it - 1].isLetter() && source[it].isLetter() }
                        .filterNot { source.wordAt(it).contains(NotAWord) }
                        .forEach { _ -> add("palabra partida: «$text»") }
                }
            }
            node.children.forEach(::visit)
        }
        visit(top(merged = false))
        val visible = drawn.filter { it.bounds.width > 1f && it.bounds.height > 1f }
        for (i in visible.indices) for (j in i + 1 until visible.size) {
            if (visible[i].inDock != visible[j].inDock) continue
            val shared = visible[i].bounds.intersect(visible[j].bounds)
            if (shared.width > 1f && shared.height > 1f) add("se pisan: «${visible[i].text}» y «${visible[j].text}» ${shared.inDp()}")
        }
    }

    /** What a person would see, windows on top included, to look at by eye. */
    private fun capture(name: String) {
        val bitmap = screenshot()
        File("build/sweep").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun screenshot(): Bitmap {
        val decor = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for (view in windows()) {
            val at = IntArray(2).also(view::getLocationOnScreen)
            canvas.save()
            canvas.translate(at[0].toFloat(), at[1].toFloat())
            view.draw(canvas)
            canvas.restore()
        }
        return bitmap
    }

    /** The view of every window, the ones on top last. */
    private fun windows(): List<View> {
        val manager = Class.forName("android.view.WindowManagerGlobal")
        val views = manager.getDeclaredField("mViews").apply { isAccessible = true }
        return (views.get(manager.getMethod("getInstance").invoke(null)) as List<*>).map { it as View }
    }

    // --- The screens ---

    private fun tap(label: String) = { compose.onNodeWithContentDescription(label).performClick(); Unit }

    private fun screens(): List<Screen> = hostScreens() + explorerScreens() + sheetsAndDialogs() + viewerScreens() + listOf(
        Screen("ajustes") { Settings(SettingsState(knownHosts = KnownHosts)) },
        Screen("ajustes-bloqueo") { Settings(SettingsState(appLockEnabled = true)) },
        Screen("bloqueo") { LockScreen(LockState(lockEnabled = true, isLocked = true, lastError = "No se reconoce la huella"), {}, {}) },
        Screen("aviso") {
            val toasts = ToastController().apply { show(UiMessage.ConnectionLost("nas-casa")) }
            PortusToastHost(toasts, Modifier.padding(16.dp))
        },
    )

    @Composable
    private fun Settings(state: SettingsState) = WithDock(PortusTab.SETTINGS) {
        SettingsScreen(state = state, onIntent = {}, deviceAuthAvailable = true, onToggleAppLock = {}, appVersion = "1.0.0")
    }

    private fun hostScreens(): List<Screen> {
        val hosts = HostsState(
            hosts = listOf(
                host("1", "nas-casa", HostCardStatus.Connected, bookmarks = listOf(BookmarkChipUi("b1", "logs de nginx", "/var/log/nginx"))),
                host("2", "Servidor del trabajo", HostCardStatus.Lost, access = HostAccess.SSH_KEY),
                host("3", "pi", HostCardStatus.Idle, access = HostAccess.NONE, bookmarks = listOf(BookmarkChipUi("b2", "", "/etc"))),
            ),
            activeSessionCount = 1,
            isLoading = false,
        )
        return listOf(
            Screen("servidores") { Hosts(hosts) },
            Screen("servidores-conectando") { Hosts(hosts.copy(hosts = listOf(host("1", "nas-casa", HostCardStatus.Connecting)))) },
            Screen("servidores-vacio") { Hosts(HostsState(isLoading = false)) },
            Screen("servidores-menu", open = tap("Opciones de nas-casa")) { Hosts(hosts) },
            Screen("editor-nuevo") { Hosts(hosts.copy(editor = HostEditorFormUi(validationError = ValidationReason.EMPTY_HOST))) },
            Screen("editor-clave") {
                Hosts(hosts.copy(editor = HostEditorFormUi(editingHostId = "1", name = "nas-casa", host = "nas.example", access = HostAccess.SSH_KEY)))
            },
            Screen("editor-descartar") { Hosts(hosts.copy(editor = HostEditorFormUi(name = "nas", confirmingDiscard = true))) },
            Screen("borrar-servidor") { Hosts(hosts.copy(deletingHost = hosts.hosts.first())) },
            Screen("desconectar") { Hosts(hosts.copy(disconnectConfirm = DisconnectConfirmUi("1", "nas-casa", 2))) },
            Screen("huella-ssh") { TofuVerificationDialog(Tofu, {}, {}, {}) },
            Screen("huella-ssh-cambiada") {
                TofuVerificationDialog(Tofu.copy(isKeyChanged = true, expectedAlgorithm = "ssh-ed25519", expectedSha256 = "SHA256:9f8e7d6c5b4a"), {}, {}, {})
            },
        )
    }

    @Composable
    private fun Hosts(state: HostsState) = WithDock(PortusTab.HOSTS) { HostsScreen(state = state, onIntent = {}) }

    private fun explorerScreens(): List<Screen> {
        val list = folder()
        val selected = setOf("/srv/docker-compose.override.yml", "/srv/nginx")
        val selecting = list.copy(
            selectionMode = true,
            selectedPaths = selected,
            items = list.items.map { it.copy(isSelected = it.path in selected) },
            selectionThumbnails = SelectionThumbnails.REMOVE,
        )
        return listOf(
            Screen("lista") { Explorer(list) },
            Screen("lista-sin-numeros") { Explorer(list.copy(showItemIndex = false, showDotfiles = false, hiddenCount = 3)) },
            Screen("cuadricula-2") { Explorer(list.copy(gridColumns = 2)) },
            Screen("cuadricula-3") { Explorer(list.copy(gridColumns = 3)) },
            Screen("cuadricula-4") { Explorer(list.copy(gridColumns = 4)) },
            Screen("cuadricula-6") { Explorer(list.copy(gridColumns = 6)) },
            Screen("seleccion") { Explorer(selecting) },
            Screen("seleccion-cuadricula") { Explorer(selecting.copy(gridColumns = 3)) },
            Screen("seleccion-mas", open = { compose.onNodeWithText("MÁS").performClick() }) {
                Explorer(selecting.copy(selectedPaths = setOf("/srv/nginx")))
            },
            Screen("barra-mas") { Explorer(list.copy(addBarOpen = true)) },
            Screen("barra-mas-menu", open = { compose.onNodeWithText("MÁS").performClick() }) { Explorer(list.copy(addBarOpen = true)) },
            Screen("filtro") { Explorer(list.copy(searchOpen = true, searchQuery = "log")) },
            Screen("subcarpetas") {
                Explorer(
                    list.copy(
                        searchOpen = true,
                        searchQuery = "log",
                        subfolderSearch = SubfolderSearchUi(isRunning = true),
                        items = list.items.map { it.copy(subfolder = "2024/enero") },
                    ),
                )
            },
            Screen("subcarpetas-cortada") {
                Explorer(list.copy(searchOpen = true, searchQuery = "log", subfolderSearch = SubfolderSearchUi(isRunning = false, isCut = true)))
            },
            Screen("subcarpetas-sin-mirar") {
                Explorer(list.copy(searchOpen = true, searchQuery = "log", subfolderSearch = SubfolderSearchUi(isRunning = false, unreadableFolders = 2)))
            },
            Screen("varias-sesiones") {
                Explorer(
                    list.copy(
                        tabs = listOf(
                            SessionTabUi("1", "nas-casa", isConnected = true, isActive = true),
                            SessionTabUi("2", "pi", isConnected = false, isActive = false),
                            SessionTabUi("3", "trabajo", isConnected = true, isActive = false),
                        ),
                    ),
                    Transfers,
                )
            },
            Screen("menu", open = tap("Más acciones")) { Explorer(list.copy(defaultPath = "/", freeBytes = 52_000_000_000)) },
            Screen("orden", open = { compose.onNodeWithText("NOMBRE").performClick() }) { Explorer(list) },
            Screen("trabajando") {
                Explorer(list.copy(activeOperation = "Borrando 3 elementos…", currentPath = "/srv/www/public_html", breadcrumbs = DeepPath), Transfers)
            },
            Screen("compartir") { Explorer(list, TransfersState(pendingShare = Shared)) },
            Screen("vacia") { Explorer(list.copy(items = emptyList(), totalCount = 0)) },
            Screen("sin-permiso") {
                Explorer(list.copy(items = emptyList(), totalCount = 0, errorMessage = UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "/srv")))
            },
            Screen("sin-sesion") { Explorer(BrowserState(), Transfers.copy(pendingShare = Shared)) },
            Screen("conexion-perdida") {
                Explorer(list.copy(link = SessionLinkUi.Lost(UiMessage.ConnectionError(ErrorKind.UNREACHABLE, "nas-casa"))))
            },
        )
    }

    @Composable
    private fun Explorer(state: BrowserState, transfers: TransfersState = TransfersState()) = WithDock(
        tab = PortusTab.BROWSER,
        state = state,
        badge = transfers.activeCount,
    ) {
        BrowserScreen(state = state, transfers = transfers, onIntent = {}, onTransfersIntent = {}, onGoToHosts = {})
    }

    /** A screen over the floating dock, as the root of the app lays them out. */
    @Composable
    private fun WithDock(tab: PortusTab, state: BrowserState = BrowserState(), badge: Int = 0, screen: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            screen()
            PortusBottomDock(
                activeTab = tab,
                transferBadge = badge,
                mode = dockModeOf(tab, state.canBrowse, state.selectionMode, state.addBarOpen),
                showPlusKey = tab == PortusTab.BROWSER && state.canBrowse,
                onSelectTab = {},
                onPlusClick = {},
                selectionActions = {
                    BrowserSelectionActionBar(
                        selectedCount = state.selectedCount,
                        selectedPaths = state.selectedPaths.toList(),
                        onIntent = {},
                        selectionThumbnails = state.selectionThumbnails,
                    )
                },
                addActions = { BrowserAddBar(state, {}, { _, _ -> }, { _, _ -> }) },
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).testTag(DOCK),
            )
        }
    }

    private fun sheetsAndDialogs(): List<Screen> {
        val list = folder()
        val names = listOf("docker-compose.override.yml", "nginx", "backup.tar.gz", "Makefile", "app.log")
        fun dialog(name: String, dialog: BrowserDialogUi) = Screen(name) { Explorer(list.copy(dialog = dialog)) }
        return listOf(
            Screen("inspector") { Explorer(list.copy(inspector = Inspector)) },
            Screen("inspector-carpeta") {
                Explorer(list.copy(inspector = Inspector.copy(hasFolders = true, folderSize = null, title = "nginx")))
            },
            Screen("inspector-lote") {
                Explorer(
                    list.copy(
                        inspector = Inspector.copy(
                            isSingleItem = false,
                            title = "5 elementos",
                            hasFolders = true,
                            folderSize = FolderSizeUi("1.2 GB", files = 5321, unreadableFolders = 2, isCounting = false),
                            directoryOctalDisplay = "755",
                        ),
                    ),
                )
            },
            Screen("elegir-servidor") {
                Explorer(
                    list.copy(
                        hostPicker = listOf(
                            HostPickUi("1", "nas-casa", "ana@nas.example:22", "emerald", isConnected = true),
                            HostPickUi("2", "Servidor del trabajo", "ana@trabajo.example:2222", "sky", isConnected = false),
                        ),
                    ),
                )
            },
            Screen("elegir-servidor-vacio") { Explorer(list.copy(hostPicker = emptyList())) },
            Screen("accesos-rapidos") {
                Explorer(
                    list.copy(
                        bookmarksSheet = BookmarksSheetUi(
                            hostName = "nas-casa",
                            bookmarks = listOf(
                                BookmarkItemUi("1", "logs de nginx", "/var/log/nginx", isCurrent = false),
                                BookmarkItemUi("2", "", "/srv", isCurrent = true),
                            ),
                            currentPath = "/srv",
                            currentIsBookmarked = false,
                        ),
                    ),
                )
            },
            Screen("accesos-rapidos-vacio") {
                Explorer(list.copy(bookmarksSheet = BookmarksSheetUi("nas-casa", emptyList(), "/srv", currentIsBookmarked = false)))
            },
            Screen("pegar") {
                BrowserPasteSheet(list.copy(clipboard = Clipboard, pasteSheetOpen = true, freeBytes = 1_000)) {}
            },
            Screen("pegar-otro-servidor") {
                BrowserPasteSheet(list.copy(clipboard = Clipboard.copy(sourceHostId = "2", mode = ClipboardMode.MOVE), pasteSheetOpen = true)) {}
            },
            Screen("descargas") { TransfersSheet(Transfers) },
            Screen("descargas-vacio") { TransfersSheet(TransfersState()) },
            dialog("nueva-carpeta", BrowserDialogUi.CreateFolder("nginx", error = UiMessage.ConnectionError(ErrorKind.ALREADY_EXISTS, "nginx"))),
            dialog("ir-a-ruta", BrowserDialogUi.EditPath("/srv/www/public_html")),
            dialog("guardar-acceso", BrowserDialogUi.AddBookmark("/srv/www/public_html", "")),
            dialog("borrar-uno", BrowserDialogUi.DeleteConfirm(listOf("/srv/nginx"), listOf("nginx"), hasFolders = true)),
            dialog("borrar-varios", BrowserDialogUi.DeleteConfirm(names.map { "/srv/$it" }, names, hasFolders = true)),
            dialog("cerrar-sesion", BrowserDialogUi.ConfirmDisconnect("1", "nas-casa", 2)),
            Screen("cancelar-todo") { CancelAllTransfersDialog(CancelAllConfirmUi(3, "512 MB"), {}, {}) },
            Screen("no-cabe") { NoRoomDialog(NoRoomUi("/srv/www", "12.4 GB", "3.1 GB"), {}, {}) },
            Screen("ya-existe") { NameConflictDialog(NameConflictUi("/srv/www", names, totalCount = 9, directoryConflicts = 1), isUpload = true, {}, {}) },
        )
    }

    @Composable
    private fun TransfersSheet(state: TransfersState) = PortusSheet(state, onDismissRequest = {}) { TransfersSheetContent(it, onIntent = {}) }

    private fun viewerScreens(): List<Screen> {
        val text = ViewerContentUi.Text(
            hostId = "1",
            remotePath = "/srv/docker-compose.override.yml",
            fileName = "docker-compose.override.yml",
            isLoading = false,
            lines = (1..60).map { TextLineUi(it, "  linea_$it: \"valor con espacios\" # comentario") },
            language = SyntaxLanguage.YAML,
            sizeLabel = "2.1 KB",
            canEdit = true,
        )
        val photo = ViewerContentUi.Media("1", "/srv/foto.jpg", "foto.jpg", MediaKind.IMAGE, "8.4 MB", "image/jpeg")
        val cut = UiMessage.ConnectionError(ErrorKind.DISCONNECTED, "nas-casa")
        fun viewer(name: String, content: ViewerContentUi, open: () -> Unit = {}) =
            Screen(name, open) { ViewerScreen(content, onIntent = {}, scrollRequests = emptyFlow()) }
        return listOf(
            viewer("visor-texto", text),
            viewer("visor-texto-menu", text, open = tap("Más acciones")),
            viewer(
                "visor-texto-buscar",
                text.copy(searchOpen = true, searchQuery = "linea", matches = List(60) { TextMatchUi(it, 2, 7) }, currentMatch = 11),
            ),
            viewer("visor-final", text.copy(windowLabel = "Últimos 256 KB de 230 MB", window = ViewerWindow.TAIL, canSwitchWindow = true)),
            viewer("visor-error", text.copy(lines = emptyList(), error = cut)),
            viewer("visor-binario", text.copy(lines = emptyList(), isBinary = true)),
            viewer("visor-vacio", text.copy(lines = emptyList())),
            viewer("editor-texto", text.copy(editor = TextEditorUi(original = "uno\ndos\ntres", draft = "uno\ndos\ncuatro", saveError = cut))),
            viewer("editor-texto-sin-guardar", text.copy(editor = TextEditorUi("uno", "dos", prompt = EditorPromptUi.UnsavedChanges))),
            viewer(
                "editor-texto-conflicto",
                text.copy(editor = TextEditorUi("uno", "dos", prompt = EditorPromptUi.RemoteConflict("3 KB", 1_765_000_000_000))),
            ),
            viewer("visor-foto", photo.copy(localPath = picture())),
            viewer("visor-foto-bajando", photo.copy(progress = 0.4f, progressLabel = "3.4 MB de 8.4 MB")),
            viewer("visor-foto-error", photo.copy(error = cut)),
        )
    }

    private fun picture(): String {
        val file = File(compose.activity.cacheDir, "sweep-photo.png")
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(android.graphics.Color.rgb(30, 64, 175))
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file.absolutePath
    }

    private companion object {
        const val DOCK = "dock"

        /** Digits and arrows of one same group stand closer than 48 dp: their edges may touch up to here. */
        const val NEIGHBOURS = 8

        /** The words of the path go one after another in a line; a tap goes to the nearest. */
        val PathWords = setOf("/", "srv", "www")

        /** What has no end to fit: a link's target, a path, an address, a fingerprint. */
        val Endless = Regex("(^|· )(→ |/\\S|SHA256:)|\\S@\\S")
        val NotAWord = Regex("[./:_@]")

        fun host(
            id: String,
            name: String,
            status: HostCardStatus,
            access: HostAccess = HostAccess.PASSWORD,
            bookmarks: List<BookmarkChipUi> = emptyList(),
        ) = HostCardUi(
            id = id,
            name = name,
            initials = name.take(1),
            addressDisplay = "ana@$id.example:22",
            username = "ana",
            accentKey = "emerald",
            access = access,
            status = status,
            initialPath = "/srv/www",
            bookmarks = bookmarks,
            lastConnectedAtEpochMillis = 1_765_000_000_000,
        )

        fun item(name: String, kind: FileVisualKind, badge: String? = null, dir: Boolean = false, size: String = "4 KB", target: String? = null) =
            FileItemUi(
                path = "/srv/$name",
                fullName = name,
                displayName = name,
                kind = kind,
                extensionBadge = badge,
                isDirectory = dir,
                isSymlink = target != null,
                symlinkTarget = target,
                isHidden = name.startsWith("."),
                sizeFormatted = target?.let { "→ $it" } ?: if (dir) "DIR" else size,
                sizeBytes = 4096,
                octalPermissions = if (dir) "755" else "644",
                rwxPermissions = "rw-r--r--",
                modeBits = 0x1A4,
                owner = "ana",
                group = "ops",
                modifiedAtEpochMillis = 1_765_000_000_000,
                isSelected = false,
            )

        fun folder(): BrowserState {
            val items = listOf(
                item("nginx", FileVisualKind.FOLDER, dir = true),
                item("System Volume Information", FileVisualKind.FOLDER, dir = true),
                item("docker-compose.override.yml", FileVisualKind.CONFIG, badge = "YML", size = "2.1 KB"),
                item("backup.tar.gz", FileVisualKind.ARCHIVE, badge = "TGZ", size = "1.2 GB"),
                item("Makefile", FileVisualKind.BINARY, size = "1023 B"),
                item("app.log", FileVisualKind.LOG, badge = "LOG", target = "/var/log/app/current.log"),
                item("foto.jpg", FileVisualKind.IMAGE, badge = "JPG", size = "8.4 MB"),
                item(".env", FileVisualKind.SECRET, badge = "ENV", size = "220 B"),
            )
            return BrowserState(
                tabs = listOf(SessionTabUi("1", "nas-casa", isConnected = true, isActive = true)),
                activeHostId = "1",
                currentPath = "/srv",
                defaultPath = "/srv",
                breadcrumbs = listOf(BreadcrumbSegmentUi("/", "/", isCurrent = false), BreadcrumbSegmentUi("srv", "/srv", isCurrent = true)),
                items = items,
                totalCount = items.size,
            )
        }

        val DeepPath = listOf("/" to "/", "srv" to "/srv", "www" to "/srv/www", "public_html" to "/srv/www/public_html")
            .mapIndexed { i, (label, path) -> BreadcrumbSegmentUi(label, path, isCurrent = i == 3) }

        val Shared = PendingShareUi(refs = listOf("a", "b"), fileNames = listOf("informe_trimestral_2026.pdf", "b.pdf"), totalSizeLabel = "3.2 MB")

        val Clipboard = ClipboardUi(
            sourceHostId = "1",
            paths = listOf("/a/backup.tar.gz", "/a/nginx"),
            mode = ClipboardMode.COPY,
            items = listOf(ClipItemUi("backup.tar.gz", 1_300_000_000, false), ClipItemUi("nginx", -1, true)),
            sourceHostName = "trabajo",
        )

        val KnownHosts = listOf(KnownHostItemUi("nas.example", 22, "ssh-ed25519", "SHA256:3nXg9qLkWvY1c0m2pQz7sT5uR8aB4dE6fH", 1_765_000_000_000))

        val Tofu = TofuPromptUi("1", "nas-casa", "nas.example", 22, "ssh-ed25519", "SHA256:3nXg9qLkWvY1c0m2pQz7sT5uR8aB4dE6fH")

        val Inspector = ChmodEditorUi(
            targetPaths = listOf("/srv/docker-compose.override.yml"),
            title = "docker-compose.override.yml",
            pathSubtitle = "/srv/docker-compose.override.yml",
            sizeFormatted = "1023.9 KB",
            ownerDisplay = "ana:ops",
            modifiedAtEpochMillis = 1_765_000_000_000,
            modeBits = 0x1A4,
            octalDisplay = "644",
            rwxDisplay = "rw-r--r--",
            isSingleItem = true,
        )

        val Transfers: TransfersState = run {
            fun transfer(id: String, name: String, status: TransferStatusUi, detail: String, progress: Float?) = TransferItemUi(
                id = id,
                fileName = name,
                hostName = "nas-casa",
                direction = if (id == "4") TransferDirectionUi.UPLOAD else TransferDirectionUi.DOWNLOAD,
                status = status,
                progressFraction = progress,
                detailText = detail,
                canOpen = status == TransferStatusUi.COMPLETED,
                canShare = status == TransferStatusUi.COMPLETED,
                canPause = status == TransferStatusUi.RUNNING || status == TransferStatusUi.QUEUED,
                canResume = status == TransferStatusUi.PAUSED,
                canRetry = status == TransferStatusUi.FAILED,
                canCancel = status != TransferStatusUi.COMPLETED && status != TransferStatusUi.FAILED,
            )
            TransfersState(
                items = listOf(
                    transfer("1", "backup.tar.gz", TransferStatusUi.RUNNING, "512 MB / 1.2 GB (42%)", 0.42f),
                    transfer("2", "IMG_20261218_120000.jpg", TransferStatusUi.QUEUED, "En espera", null),
                    transfer("3", "docker-compose.override.yml", TransferStatusUi.PAUSED, "En pausa · 1 GB / 3.9 GB", 0.26f),
                    transfer("4", "deploy.sh", TransferStatusUi.COMPLETED, "2 KB · nas-casa:/srv", 1f),
                    transfer("5", "secret.key", TransferStatusUi.FAILED, "Sin permiso en esa carpeta", null),
                ),
                activeCount = 2,
                pausedCount = 1,
                finishedCount = 2,
                summary = "2 descargas · 42% · 38 MB/s",
                summaryProgress = 0.42f,
                heroTitle = "Descargando de nas-casa",
                speedLabel = "38 MB/s",
                etaLabel = "00:18",
                transferredLabel = "512 MB / 1.2 GB",
                destinationLabel = "Descargas/Portus",
            )
        }
    }
}
