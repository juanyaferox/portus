package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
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
import sh.portus.ui.compose.browser.AddBarActions
import java.io.File

/**
 * The floating dock as [PortusAppRoot] drives it: the tabs with the «+» key beside them, the «+» bar
 * in the same capsule (its «×» where the «+» was), and the selection actions.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class BottomDockTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var mode by mutableStateOf(DockMode.TABS)
    private var onExplorer by mutableStateOf(true)
    private val calls = mutableListOf<String>()

    private fun launch() {
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().portusBackdrop()) {
                    PortusBottomDock(
                        activeTab = if (onExplorer) PortusTab.BROWSER else PortusTab.HOSTS,
                        transferBadge = 0,
                        mode = mode,
                        showPlusKey = onExplorer,
                        onSelectTab = { calls += it.name },
                        onPlusClick = {
                            calls += "+"
                            mode = DockMode.ADD
                        },
                        selectionActions = { Text("acciones de selección") },
                        addActions = {
                            AddBarActions(
                                canPaste = false,
                                onUploadFiles = {},
                                onNewFolder = {},
                                onPaste = {},
                                onUploadFolder = {},
                                onNewFile = {},
                                onClose = {
                                    calls += "×"
                                    mode = DockMode.TABS
                                },
                            )
                        },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                    )
                }
            }
        }
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun thePlusKeyTurnsTheDockIntoTheBarAndTheCrossTurnsItBack() {
        launch()
        capture("dock-plus")
        compose.onNodeWithContentDescription("Explorar").assertIsDisplayed()

        compose.onNodeWithContentDescription("Añadir aquí").assertIsDisplayed().performClick()
        settle()
        capture("dock-add-bar")
        compose.onNodeWithText("SUBIR").assertIsDisplayed()
        compose.onNodeWithText("CARPETA").assertIsDisplayed()
        compose.onNodeWithText("PEGAR").assertIsDisplayed()
        compose.onNodeWithText("MÁS").assertIsDisplayed()
        // The bar holds the whole dock: no tabs and no second «+» beside it.
        compose.onNodeWithContentDescription("Explorar").assertDoesNotExist()
        compose.onNodeWithContentDescription("Añadir aquí").assertDoesNotExist()

        compose.onNodeWithContentDescription("Cerrar").performClick()
        settle()
        compose.onNodeWithText("SUBIR").assertDoesNotExist()
        compose.onNodeWithContentDescription("Explorar").assertIsDisplayed()
        compose.onNodeWithContentDescription("Añadir aquí").assertIsDisplayed()
        assertEquals(listOf("+", "×"), calls.toList())
    }

    @Test
    fun whileSelectingTheDockHoldsTheSelectionAndThePlusKeyIsGone() {
        launch()
        mode = DockMode.SELECTION
        settle()
        compose.onNodeWithText("acciones de selección").assertIsDisplayed()
        compose.onNodeWithContentDescription("Añadir aquí").assertDoesNotExist()
        compose.onNodeWithContentDescription("Explorar").assertDoesNotExist()
    }

    @Test
    fun awayFromTheExplorerThereIsNoPlusKey() {
        launch()
        onExplorer = false
        settle()
        compose.onNodeWithContentDescription("Añadir aquí").assertDoesNotExist()
        compose.onNodeWithContentDescription("Servidores").assertIsDisplayed().performClick()
        assertEquals(listOf("HOSTS"), calls.toList())
    }

    @Test
    fun theDockFollowsTheExplorerOnlyWhileItIsOnScreen() {
        val explorer = PortusTab.BROWSER
        assertEquals(DockMode.TABS, dockModeOf(explorer, canBrowse = true, selectionMode = false, addBarOpen = false))
        assertEquals(DockMode.ADD, dockModeOf(explorer, canBrowse = true, selectionMode = false, addBarOpen = true))
        assertEquals(DockMode.SELECTION, dockModeOf(explorer, canBrowse = true, selectionMode = true, addBarOpen = false))
        // Selection wins should both ever be set.
        assertEquals(DockMode.SELECTION, dockModeOf(explorer, canBrowse = true, selectionMode = true, addBarOpen = true))
        // The link dropped with the bar open: nothing can be added, the tabs come back.
        assertEquals(DockMode.TABS, dockModeOf(explorer, canBrowse = false, selectionMode = false, addBarOpen = true))
        for (other in listOf(PortusTab.HOSTS, PortusTab.SETTINGS)) {
            assertEquals(DockMode.TABS, dockModeOf(other, canBrowse = true, selectionMode = true, addBarOpen = true))
        }
    }
}
