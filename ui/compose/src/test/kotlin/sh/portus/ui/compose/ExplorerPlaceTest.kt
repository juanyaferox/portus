package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.browser.BreadcrumbSegmentUi
import sh.portus.presentation.browser.BrowserDialogUi
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.FileItemUi
import sh.portus.presentation.browser.SessionTabUi
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.FileVisualKind
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.browser.BrowserScreen

/** The explorer keeps the user's place in every folder and answers each touch for what it was. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class ExplorerPlaceTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(BrowserState())
    private val intents = mutableListOf<BrowserIntent>()

    private fun item(folder: String, name: String, dir: Boolean) = FileItemUi(
        path = "$folder/$name",
        fullName = name,
        displayName = name,
        kind = if (dir) FileVisualKind.FOLDER else FileVisualKind.CONFIG,
        extensionBadge = null,
        isDirectory = dir,
        isSymlink = false,
        symlinkTarget = null,
        isHidden = false,
        sizeFormatted = "4 KB",
        sizeBytes = 4096,
        octalPermissions = "644",
        rwxPermissions = "rw-r--r--",
        modeBits = 0x1A4,
        owner = "ana",
        group = "ops",
        modifiedAtEpochMillis = 1_765_000_000_000,
        isSelected = false,
    )

    /** [path] open on [host], with folders for the names that end in «/». */
    private fun folder(path: String, names: List<String>, host: String = "1"): BrowserState {
        val segments = path.split('/').filter { it.isNotEmpty() }
        val items = names.map { item(path, it.removeSuffix("/"), dir = it.endsWith("/")) }
        return BrowserState(
            tabs = listOf(SessionTabUi(host, "nas", isConnected = true, isActive = true, accentKey = "emerald")),
            activeHostId = host,
            currentPath = path,
            breadcrumbs = listOf(BreadcrumbSegmentUi("/", "/", isCurrent = segments.isEmpty())) +
                segments.mapIndexed { i, s -> BreadcrumbSegmentUi(s, "/" + segments.take(i + 1).joinToString("/"), isCurrent = i == segments.lastIndex) },
            items = items,
            totalCount = items.size,
            gridColumns = 1,
        )
    }

    private val srv = folder("/srv", (10..70).map { "dir$it/" })
    private val sub = folder("/srv/dir40", (10..70).map { "file$it" })

    @Composable
    private fun Screen() {
        PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
            BrowserScreen(
                state = state,
                transfers = TransfersState(),
                onIntent = { intents += it },
                onTransfersIntent = {},
                onGoToHosts = {},
            )
        }
    }

    private fun show(first: BrowserState) {
        state = first
        compose.setContent { Screen() }
        compose.waitForIdle()
    }

    private fun goTo(next: BrowserState) {
        state = next
        pass(1_000)
    }

    /** Lets [millis] go by, no more: with the clock stopped, what comes later has not happened yet. */
    private fun pass(millis: Long) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    private fun scrollDown() {
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.4f, durationMillis = 400) }
        compose.waitForIdle()
    }

    private fun top(name: String): Float = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.top

    private fun assertGoingBackLandsWhereItWas(columns: Int) {
        show(srv.copy(gridColumns = columns))
        scrollDown()
        scrollDown()
        val place = top("dir30/")

        goTo(sub.copy(gridColumns = columns))
        compose.onNodeWithText("file10").assertIsDisplayed()
        goTo(srv.copy(gridColumns = columns))
        assertEquals(place, top("dir30/"), 1f)
    }

    @Test
    fun goingBackToAListLandsWhereItWasAndAFolderNotSeenBeforeStartsAtTheTop() = assertGoingBackLandsWhereItWas(columns = 1)

    @Test
    fun goingBackToAGridLandsWhereItWasAndAFolderNotSeenBeforeStartsAtTheTop() = assertGoingBackLandsWhereItWas(columns = 3)

    @Test
    fun theSameFolderOnAnotherServerHasItsOwnPlace() {
        show(srv)
        scrollDown()
        val place = top("dir20/")

        goTo(srv.copy(activeHostId = "2"))
        compose.onNodeWithText("dir10/").assertIsDisplayed()
        // The first server's listing is read again: nothing to show until it is.
        goTo(srv.copy(items = emptyList(), openingPath = "/srv", isLoading = true))
        goTo(srv)
        assertEquals(place, top("dir20/"), 1f)
    }

    @Test
    fun whatChangesInTheFolderDoesNotMoveIt() {
        show(srv)
        scrollDown()
        val place = top("dir20/")

        val selected = srv.items.map { if (it.fullName == "dir20") it.copy(isSelected = true) else it }
        goTo(srv.copy(items = selected, selectionMode = true, selectedPaths = setOf("/srv/dir20")))
        assertEquals("a selection", place, top("dir20/"), 1f)
        goTo(srv.copy(isRefreshing = true))
        goTo(srv.copy(items = listOf(item("/srv", "aaa", dir = false)) + srv.items))
        assertEquals("a refresh with a file more above", place, top("dir20/"), 1f)
    }

    @Test
    fun thePlaceInAFolderLeftBehindOutlivesTheActivity() {
        val restoration = StateRestorationTester(compose)
        state = srv
        restoration.setContent { Screen() }
        scrollDown()
        val place = top("dir20/")
        goTo(sub)

        restoration.emulateSavedInstanceStateRestore()
        goTo(srv)
        assertEquals(place, top("dir20/"), 1f)
    }

    @Test
    fun aSecondTapMeantForTheFolderBeforeOpensNothingInTheNewOne() {
        show(srv)
        intents.clear()
        compose.mainClock.autoAdvance = false
        state = sub
        pass(100)
        compose.onNodeWithText("file12").performClick()
        pass(100)
        assertEquals("nobody has had time to aim at it", emptyList<BrowserIntent>(), intents)

        pass(300)
        compose.onNodeWithText("file12").performClick()
        pass(100)
        assertEquals(listOf<BrowserIntent>(BrowserIntent.ClickItem("/srv/dir40/file12")), intents)
    }

    @Test
    fun aFolderThatTakesLongSaysItIsOpeningWhereItWasTapped() {
        show(srv)
        compose.mainClock.autoAdvance = false
        state = srv.copy(isLoading = true, openingPath = "/srv/dir12")
        pass(100)
        compose.onNodeWithContentDescription("Abriendo", useUnmergedTree = true).assertDoesNotExist()

        pass(150)
        val sign = compose.onNodeWithContentDescription("Abriendo", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        compose.onAllNodesWithContentDescription("Abriendo", useUnmergedTree = true).assertCountEquals(1)
        val row = compose.onNodeWithText("dir12/").fetchSemanticsNode().boundsInRoot
        assertTrue("$sign at the start of $row", sign.center.y in row.top..row.bottom && sign.right < row.left + row.width / 5)
    }

    @Test
    fun aFirstFolderThatTakesLongSaysItIsOpeningAndNothingElse() {
        show(srv)
        compose.mainClock.autoAdvance = false
        state = srv.copy(activeHostId = "2", items = emptyList(), isLoading = true, openingPath = "/srv")
        pass(600)
        compose.onNodeWithText("ABRIENDO CARPETA").assertIsDisplayed()
        compose.onNodeWithText("NO SE PUDO ABRIR").assertDoesNotExist()
        compose.onNodeWithText("0").assertDoesNotExist()
    }

    @Test
    fun aFolderAboveThatTakesLongSaysItIsOpeningOnThePath() {
        show(sub)
        compose.mainClock.autoAdvance = false
        state = sub.copy(isLoading = true, openingPath = "/srv")
        pass(250)
        val sign = compose.onNodeWithContentDescription("Abriendo", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val crumb = compose.onNodeWithText("srv", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("$sign level with $crumb", sign.center.y in crumb.top..crumb.bottom)
    }

    private fun assertPullingRefreshes() {
        intents.clear()
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.4f, endY = height * 0.9f, durationMillis = 400) }
        compose.waitForIdle()
        assertEquals(listOf<BrowserIntent>(BrowserIntent.Refresh), intents)
    }

    @Test
    fun anEmptyFolderCanBePulledToRefresh() {
        show(folder("/srv", emptyList()))
        compose.onNodeWithText("CARPETA VACÍA").assertIsDisplayed()
        assertPullingRefreshes()
    }

    @Test
    fun aFolderThatCouldNotBeReadSaysSoInsteadOfEmptyAndCanBePulledToRefresh() {
        show(folder("/srv", emptyList()).copy(errorMessage = UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "srv")))
        compose.onNodeWithText("CARPETA VACÍA").assertDoesNotExist()
        compose.onNodeWithText("00").assertDoesNotExist()
        compose.onNodeWithText("0").assertDoesNotExist()
        compose.onNodeWithText("Reintentar").assertIsDisplayed()
        assertPullingRefreshes()
    }

    @Test
    fun theSearchFieldTakesTheKeyboardAsItAppearsAndItsKeyGivesItBack() {
        state = srv
        compose.setContent {
            // Unit tests target an Android (< 9) that hands a cleared focus back to the first that can
            // take it: this, and not the field. The app targets one that leaves it cleared.
            Box(Modifier.size(1.dp).focusTarget())
            Screen()
        }
        goTo(srv.copy(searchOpen = true))
        compose.onNode(hasSetTextAction()).assertIsFocused()

        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test
    fun aSearchLeftOpenDoesNotBringTheKeyboardWhenTheExplorerComesBack() {
        show(srv.copy(searchOpen = true, searchQuery = "dir"))
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test
    @Config(sdk = [34])
    fun theLastResultsEndAboveTheKeyboard() {
        state = srv.copy(searchOpen = true, searchQuery = "dir")
        val keyboard = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 900)).build()
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(keyboard)) { Screen() }
        }
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(srv.items.lastIndex)

        val last = compose.onNodeWithText("dir70/").fetchSemanticsNode().boundsInRoot
        val screen = compose.onAllNodes(isRoot())[0].fetchSemanticsNode().boundsInRoot
        assertTrue("$last above the keyboard in $screen", last.bottom <= screen.bottom - 900)
    }

    /**
     * One finger that moves by [lead], a second one beside it; both rest [restMillis], open while
     * they drift by [drift], and lift one after the other.
     */
    private fun assertPinchingOnlyChangesTheGrid(drift: Offset, lead: Offset = Offset.Zero, restMillis: Long = 0) {
        lateinit var pages: PagerState
        state = srv.copy(gridColumns = 3)
        compose.setContent {
            pages = rememberTabPages(PortusTab.BROWSER)
            PortusTabPager(pages = pages, swipeEnabled = true, modifier = Modifier.fillMaxSize()) { tab ->
                Box(Modifier.fillMaxSize()) { if (tab == PortusTab.BROWSER) Screen() }
            }
        }
        compose.waitForIdle()

        compose.onRoot().performTouchInput {
            down(0, Offset(width * 0.4f, height * 0.45f))
            if (lead != Offset.Zero) repeat(4) { moveBy(0, lead / 4f) }
            down(1, Offset(width * 0.6f, height * 0.5f))
            advanceEventTime(restMillis)
            repeat(20) {
                updatePointerBy(0, drift / 20f)
                updatePointerBy(1, drift / 20f + Offset(0f, height * 0.01f))
                move()
            }
            up(1)
            repeat(10) {
                updatePointerBy(0, drift / 20f)
                move()
            }
            up(0)
        }
        compose.waitForIdle()

        assertEquals(PortusTab.BROWSER, pages.tab)
        assertEquals(setOf<BrowserIntent>(BrowserIntent.PinchZoomIn), intents.toSet())
        compose.onNodeWithText("dir10/").assertIsDisplayed()
    }

    @Test
    fun pinchingDownwardsDoesNotRefresh() = assertPinchingOnlyChangesTheGrid(drift = Offset(0f, 700f))

    @Test
    fun pinchingOnceOneFingerIsPullingDoesNotRefresh() =
        assertPinchingOnlyChangesTheGrid(drift = Offset(0f, 700f), lead = Offset(0f, 80f))

    @Test
    fun pinchingSidewaysDoesNotChangeTheScreen() = assertPinchingOnlyChangesTheGrid(drift = Offset(-700f, 0f))

    @Test
    fun pinchingAfterRestingBothFingersDoesNotSelect() = assertPinchingOnlyChangesTheGrid(drift = Offset.Zero, restMillis = 700)

    private fun selectedOnRenaming(name: String, isDirectory: Boolean): String {
        val dialog = BrowserDialogUi.Rename("/srv/$name", name, name, isDirectory = isDirectory)
        goTo(srv.copy(dialog = dialog))
        val field = compose.onNode(hasSetTextAction()).assertIsFocused().fetchSemanticsNode().config
        val range = field.getOrNull(SemanticsProperties.TextSelectionRange) ?: TextRange.Zero
        goTo(srv)
        return name.substring(range.min, range.max)
    }

    @Test
    fun renamingStartsWithTheNameSelectedAndNotItsExtension() {
        show(srv)
        assertEquals("informe", selectedOnRenaming("informe.pdf", isDirectory = false))
        assertEquals("copia", selectedOnRenaming("copia.tar.gz", isDirectory = false))
        assertEquals(".env", selectedOnRenaming(".env", isDirectory = false))
        assertEquals("conf.d", selectedOnRenaming("conf.d", isDirectory = true))
    }
}
