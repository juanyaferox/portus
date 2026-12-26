package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.components.DialogTone
import sh.portus.designsystem.compose.components.PortusDialogPanel
import sh.portus.designsystem.compose.components.PortusDialogText
import sh.portus.designsystem.compose.components.PortusSheetBody
import sh.portus.designsystem.compose.components.PortusTextField
import sh.portus.designsystem.compose.components.portusBackdrop
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.browser.BookmarkItemUi
import sh.portus.presentation.browser.BookmarksSheetUi
import sh.portus.presentation.browser.HostPickUi
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.hosts.HostAccess
import sh.portus.presentation.hosts.HostEditorFormUi
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.browser.BookmarksSheetContent
import sh.portus.ui.compose.browser.HostPickerContent
import sh.portus.ui.compose.common.toSpanishText
import sh.portus.ui.compose.hosts.HostEditorSheetContent
import sh.portus.presentation.hosts.HostsIntent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import sh.portus.ui.compose.transfers.TransfersSheetContent

/**
 * The Instrument field, dialog and sheet as the user meets them: a long path reads to its end, a
 * late echo never rewinds typing, and every sheet and dialog renders in the app's language
 * (captures under build/screenshots).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class InstrumentFormsTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val longPath = "/home/ferox/projects/portus/app/src/main/kotlin/sh/portus/LAST"

    private fun show(style: PortusThemeStyle = PortusThemeStyle.CARBON, content: @Composable () -> Unit) {
        compose.setContent {
            PortusTheme(style = style, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize().portusBackdrop()) { content() }
            }
        }
        compose.waitForIdle()
    }

    /** The editable box itself (the field's modifier also holds its label). */
    private fun field() = compose.onNode(hasSetTextAction())

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun aLongPathScrollsToItsLastCharacterAndBack() {
        val scroll = ScrollState(0)
        show {
            Box(Modifier.padding(24.dp)) {
                PortusTextField(
                    value = longPath,
                    onValueChange = {},
                    label = "Ruta POSIX",
                    scrollState = scroll,
                    modifier = Modifier.width(280.dp),
                )
            }
        }
        field().performClick()
        repeat(4) { field().performTouchInput { swipeLeft() } }
        compose.waitForIdle()
        assertTrue("the path is wider than the field", scroll.maxValue > 0)
        assertEquals("swiping left reaches the last character", scroll.maxValue, scroll.value)

        repeat(4) { field().performTouchInput { swipeRight() } }
        compose.waitForIdle()
        assertEquals("swiping right comes back to the first", 0, scroll.value)
    }

    @Test
    fun aLateEchoNeverRewindsWhatIsBeingTyped() {
        var value by mutableStateOf("")
        val sent = mutableListOf<String>()
        show {
            PortusTextField(
                value = value,
                onValueChange = { sent += it },
                label = "Nombre",
            )
        }
        field().performTextInput("a")
        field().performTextInput("b")
        compose.waitForIdle()
        assertEquals(listOf("a", "ab"), sent)

        value = "a" // the presenter catches up one edit late
        compose.waitForIdle()
        field().assertTextEquals("ab")

        value = "ab"
        compose.waitForIdle()
        field().assertTextEquals("ab")

        value = "backups" // a value the presenter sets on its own replaces the text
        compose.waitForIdle()
        field().assertTextEquals("backups")
    }

    @Test
    fun goToPathDialog() {
        show {
            Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                PortusDialogPanel(title = "Ir a ruta remota", onDismiss = {}, confirmLabel = "Ir") {
                    PortusTextField(
                        value = longPath,
                        onValueChange = {},
                        label = "Ruta POSIX",
                        placeholder = "/var/log",
                        containerColor = PortusThemeTokens.colors.canvas,
                    )
                }
            }
        }
        capture("dialog-go-to-path")
        compose.onNodeWithText("Ir a ruta remota").assertExists()
    }

    @Test
    fun deleteDialogStacksLongLabels() {
        show {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize().padding(20.dp),
            ) {
                PortusDialogPanel(
                    eyebrow = "servidor remoto",
                    title = "¿Borrar 3 elementos?",
                    onDismiss = {},
                    confirmLabel = "Borrar",
                    tone = DialogTone.DANGER,
                ) {
                    PortusDialogText("Se borran para siempre del servidor: no van a ninguna papelera.")
                }
                PortusDialogPanel(
                    title = "¿Cerrar la sesión con PC?",
                    onDismiss = {},
                    confirmLabel = "Cerrar y cancelar",
                    dismissLabel = "Seguir conectado",
                    tone = DialogTone.DANGER,
                ) {
                    PortusDialogText("Hay 2 descargas o subidas en curso con este servidor. Si cierras la sesión, se cancelarán.")
                }
            }
        }
        capture("dialog-confirm")
        compose.onNodeWithText("Seguir conectado").assertExists()
        compose.onNodeWithText("Cerrar y cancelar").assertExists()
    }

    @Test
    fun newServerSheet() = renderEditor("sheet-host-new", HostEditorFormUi(port = "22"))

    @Test
    fun editServerSheetWithAnError() = renderEditor(
        "sheet-host-edit-error",
        HostEditorFormUi(
            editingHostId = "pc",
            name = "PC",
            host = "",
            port = "2222",
            username = "ferox",
            initialPath = "/home/ferox",
            validationError = ValidationReason.EMPTY_HOST,
        ),
    )

    @Test
    fun newServerSheetLight() = renderEditor("sheet-host-new-light", HostEditorFormUi(), PortusThemeStyle.LIGHT)

    private fun renderEditor(name: String, form: HostEditorFormUi, style: PortusThemeStyle = PortusThemeStyle.CARBON) {
        show(style) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                PortusSheetBody { HostEditorSheetContent(form = form, onIntent = {}) }
            }
        }
        capture(name)
        compose.onNodeWithText("USUARIO LINUX").assertExists()
        compose.onNodeWithText("LED").assertExists()
        form.validationError?.let { reason ->
            // The address message is printed once, under the row of host and port.
            compose.onAllNodesWithText(reason.toSpanishText()).assertCountEquals(1)
        }
    }

    private fun renderEditorWith(form: HostEditorFormUi, intents: MutableList<HostsIntent>) {
        show {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                PortusSheetBody { HostEditorSheetContent(form = form, onIntent = { intents += it }) }
            }
        }
        compose.onNodeWithText("Copiar en el servidor").performScrollTo()
    }

    private val savedServer = HostEditorFormUi(editingHostId = "nas", name = "NAS", host = "10.8.0.4", username = "ferox")

    @Test
    fun anotherAddressAsksForThePasswordAgain() {
        val moved = savedServer.copy(host = "192.0.2.9", saved = savedServer, validationError = ValidationReason.RETYPE_PASSWORD)
        renderEditor("sheet-host-edit-password-again", moved)
        compose.onNodeWithText("Vacío = mantener la guardada").assertDoesNotExist()
    }

    @Test
    fun anotherAddressAsksForThePassphraseAgain() {
        val saved = savedServer.copy(access = HostAccess.SSH_KEY, hasSavedPassphrase = true)
        val moved = saved.copy(host = "192.0.2.9", saved = saved, validationError = ValidationReason.RETYPE_PASSPHRASE)
        renderEditor("sheet-host-edit-passphrase-again", moved)
        compose.onNodeWithText("Opcional").assertDoesNotExist()
    }

    @Test
    fun turningOnCopyOnTheServerAsksForTheCheck() {
        val intents = mutableListOf<HostsIntent>()
        renderEditorWith(savedServer, intents)
        compose.onNodeWithText("Solo para servidores sin copia por SFTP").assertIsDisplayed()

        compose.onNodeWithText("Copiar en el servidor").performClick()
        assertEquals(listOf<HostsIntent>(HostsIntent.SetCopyOnServer(true)), intents.toList())
    }

    @Test
    fun copyOnTheServerOnSaysSoAndTurnsOff() {
        val intents = mutableListOf<HostsIntent>()
        renderEditorWith(savedServer.copy(copyOnServer = true), intents)
        capture("sheet-host-edit-copy-on-server")
        compose.onNodeWithText("Usa cp si el servidor no copia por SFTP").assertIsDisplayed()

        compose.onNodeWithText("Copiar en el servidor").assertIsOn().performClick()
        assertEquals(listOf<HostsIntent>(HostsIntent.SetCopyOnServer(false)), intents.toList())
    }

    @Test
    fun whileCheckingTheSwitchWaits() {
        val intents = mutableListOf<HostsIntent>()
        renderEditorWith(savedServer.copy(checkingServerCopy = true), intents)
        compose.onNodeWithText("Comprobando que el servidor deja usar cp…").assertIsDisplayed()

        compose.onNodeWithText("Copiar en el servidor").performClick()
        assertTrue("nothing while the check runs: $intents", intents.isEmpty())
    }

    @Test
    fun aPathOverADialogKeepsItsCapitals() {
        show {
            PortusDialogPanel(title = "Hay un archivo igual", eyebrow = "/srv/Fotos/2026", confirmLabel = "Seguir", onConfirm = {}, onDismiss = {}) {}
        }
        compose.onNodeWithText("/srv/Fotos/2026").assertExists()
    }

    @Test
    fun serversSheet() {
        show {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                PortusSheetBody {
                    HostPickerContent(
                        hosts = listOf(
                            HostPickUi("pc", "PC", "ferox@servidor1.example.org:2222", "emerald", isConnected = true),
                            HostPickUi("nas", "NAS", "admin@10.8.0.4:22", "sky", isConnected = false),
                        ),
                        onIntent = {},
                        onManageHosts = {},
                    )
                }
            }
        }
        capture("sheet-servers")
        compose.onNodeWithText("Servidores").assertExists()
    }

    @Test
    fun emptyBookmarksSheet() {
        show {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                PortusSheetBody {
                    BookmarksSheetContent(
                        sheet = BookmarksSheetUi("PC", emptyList(), "/home/ferox", currentIsBookmarked = false),
                        onIntent = {},
                    )
                }
            }
        }
        capture("sheet-bookmarks-empty")
        compose.onNodeWithText("SIN ACCESOS RÁPIDOS").assertExists()
        compose.onNodeWithText("Guardar esta ruta").assertExists()
    }

    @Test
    fun bookmarksSheet() {
        show {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                PortusSheetBody {
                    BookmarksSheetContent(
                        sheet = BookmarksSheetUi(
                            "PC",
                            listOf(
                                BookmarkItemUi("1", "nginx", "/etc/nginx", isCurrent = false),
                                BookmarkItemUi("2", "logs", "/var/log", isCurrent = true),
                            ),
                            "/var/log",
                            currentIsBookmarked = true,
                        ),
                        onIntent = {},
                    )
                }
            }
        }
        capture("sheet-bookmarks")
        compose.onNodeWithText("/etc/nginx").assertExists()
    }

    @Test
    fun emptyDownloadsSheet() {
        show {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                PortusSheetBody { TransfersSheetContent(state = TransfersState(), onIntent = {}) }
            }
        }
        capture("sheet-downloads-empty")
        compose.onNodeWithText("SIN DESCARGAS").assertExists()
    }
}
