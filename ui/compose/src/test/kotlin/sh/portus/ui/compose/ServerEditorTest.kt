package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Parcel
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import sh.portus.designsystem.compose.components.PortusSheetBody
import sh.portus.designsystem.compose.components.portusBackdrop
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.hosts.HostAccess
import sh.portus.presentation.hosts.HostCardStatus
import sh.portus.presentation.hosts.HostCardUi
import sh.portus.presentation.hosts.HostEditorFormUi
import sh.portus.presentation.hosts.HostsIntent
import sh.portus.presentation.hosts.HostsState
import sh.portus.ui.compose.common.toSpanishText
import sh.portus.ui.compose.hosts.HostEditorSheetContent
import sh.portus.ui.compose.hosts.HostsScreen

/** The server form on the smallest phone and with big letters (captures under build/screenshots). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class ServerEditorTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val intents = mutableListOf<HostsIntent>()
    private var form by mutableStateOf(HostEditorFormUi(name = "NAS", host = "192.0.2.5", username = "ana"))
    private var fontScale by mutableFloatStateOf(1f)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                    Box(Modifier.fillMaxSize().portusBackdrop(), contentAlignment = Alignment.BottomCenter) { content() }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun showEditor() = show { PortusSheetBody { HostEditorSheetContent(form = form, onIntent = { intents += it }) } }

    private fun capture(name: String, root: View = compose.activity.window.decorView) {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Not all its letters fit in the one line it has. */
    private fun SemanticsNodeInteraction.isCut(): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().let { it.getLineEnd(0) < it.layoutInput.text.length }
    }

    @Test
    fun theThreeWaysInAreReadWholeAtAnyLetterSize() {
        showEditor()
        for (scale in (100..150 step 5).map { it / 100f }) {
            fontScale = scale
            compose.waitForIdle()
            for (label in listOf("Contraseña", "Clave SSH", "Sin contraseña")) {
                assertFalse("«$label» is cut at $scale", compose.onNodeWithText(label).isCut())
            }
        }
        capture("editor-access-font15")
    }

    /** What the keyboard leaves of a 640 dp screen. */
    private val besideTheKeyboard = 340.dp

    @Test
    fun theSaveKeysAreAlwaysInSight() {
        form = form.copy(access = HostAccess.SSH_KEY)
        var height by mutableStateOf(640.dp)
        show { Box(Modifier.height(height)) { PortusSheetBody { HostEditorSheetContent(form = form, onIntent = {}) } } }
        for (space in listOf(640.dp, besideTheKeyboard)) {
            for (scale in listOf(1f, 1.5f)) {
                height = space
                fontScale = scale
                compose.waitForIdle()
                for (label in listOf("Guardar", "Conectar")) {
                    compose.onNodeWithText(label).assertIsDisplayed()
                    assertFalse("«$label» is cut at $scale", compose.onNodeWithText(label).isCut())
                }
                capture("editor-360x${space.value.toInt()}-font${(scale * 10).toInt()}")
            }
        }
    }

    @Test
    fun savingWithAnErrorOutOfSightGoesToItEachTime() {
        show {
            Box(Modifier.height(besideTheKeyboard)) {
                PortusSheetBody {
                    HostEditorSheetContent(form = form, onIntent = { if (it is HostsIntent.SaveEditor) form = form.copy(validationError = ValidationReason.EMPTY_NAME) })
                }
            }
        }
        repeat(2) {
            compose.onNodeWithText("Copiar en el servidor").performScrollTo()
            compose.onNodeWithText("NOMBRE VISIBLE").assertIsNotDisplayed()
            compose.onNodeWithText("Guardar").performClick()
            compose.onNodeWithText(ValidationReason.EMPTY_NAME.toSpanishText()).assertIsDisplayed()
        }

        // One further down than what shows: the key's, under a field of its own.
        form = form.copy(access = HostAccess.SSH_KEY, validationError = ValidationReason.MISSING_SSH_KEY)
        compose.onNodeWithText(ValidationReason.MISSING_SSH_KEY.toSpanishText()).assertIsDisplayed()
    }

    /** Every way out of the sheet but its keys: a tap outside, a swipe down and the system's back. */
    private val waysOut = mapOf<String, () -> Unit>(
        "outside" to { compose.onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick) },
        "swipe" to { compose.onNodeWithText("Nuevo servidor").performTouchInput { swipe(center, center.copy(y = center.y + 1_500f), 150) } },
        "back" to { compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() } },
    )

    @Test
    fun leavingWithSomethingTypedKeepsTheSheetAndAsks() {
        val typed = form
        form = HostEditorFormUi()
        show { HostsScreen(state = HostsState(editor = form, isLoading = false), onIntent = { intents += it }) }
        form = typed
        compose.waitForIdle()
        for ((way, leave) in waysOut) {
            intents.clear()
            leave()
            compose.waitForIdle()
            assertEquals(way, setOf<HostsIntent>(HostsIntent.LeaveEditor), intents.toSet())
            compose.onNodeWithText("Guardar").assertIsDisplayed()
        }

        form = form.copy(confirmingDiscard = true)
        compose.waitForIdle()
        compose.onNodeWithText("¿Descartar lo escrito?").assertIsDisplayed()
        capture("dialog-discard-editor", ShadowDialog.getLatestDialog().window!!.decorView)
        intents.clear()
        compose.onNodeWithText("Seguir editando").performClick()
        compose.onNodeWithText("Descartar").performClick()
        assertEquals(listOf(HostsIntent.KeepEditing, HostsIntent.DismissEditor), intents.toList())
    }

    @Test
    fun leavingWithNothingTypedJustCloses() {
        form = HostEditorFormUi()
        var open by mutableStateOf(true)
        show { HostsScreen(state = HostsState(editor = form.takeIf { open }, isLoading = false), onIntent = { intents += it; open = false }) }
        for ((way, leave) in waysOut) {
            intents.clear()
            open = true
            compose.waitForIdle()
            leave()
            compose.waitForIdle()
            assertEquals(way, listOf<HostsIntent>(HostsIntent.LeaveEditor), intents.toList())
            compose.onNodeWithText("Guardar").assertDoesNotExist()
        }
    }

    @Test
    fun theServersMenuDuplicatesIt() {
        val nas = HostCardUi(
            id = "nas", name = "NAS", initials = "NA", addressDisplay = "ana@192.0.2.5:22", username = "ana", accentKey = "emerald",
            access = HostAccess.NONE, status = HostCardStatus.Idle, initialPath = null, bookmarks = emptyList(),
        )
        show { HostsScreen(state = HostsState(hosts = listOf(nas), isLoading = false), onIntent = { intents += it }) }
        capture("hosts-access-none")
        compose.onNodeWithContentDescription("Opciones de NAS").performClick()
        compose.onNodeWithText("Duplicar").performClick()
        assertEquals(listOf<HostsIntent>(HostsIntent.DuplicateHost("nas")), intents.toList())
    }

    @Test
    fun aPrivateKeyCanBePickedFromAFile() {
        var picks = 0
        form = form.copy(access = HostAccess.SSH_KEY, validationError = ValidationReason.KEY_IS_PUBLIC)
        show { PortusSheetBody { HostEditorSheetContent(form = form, onIntent = {}, onPickKeyFile = { picks++ }) } }
        compose.onNodeWithText("ELEGIR FICHERO").performScrollTo().performClick()
        assertEquals(1, picks)
        compose.onNodeWithText("Es la clave pública; elige la privada, sin .pub").assertExists()
        capture("editor-key-is-public")
    }

    /** Android keeps the state of a stopped app outside it: the picker is one way of stopping. */
    @Test
    fun whatIsTypedNeverGoesIntoTheStateAndroidKeeps() {
        form = form.copy(access = HostAccess.SSH_KEY, sshPrivateKey = "the private key", sshPassphrase = "the passphrase")
        showEditor()
        val kept = Bundle()
        compose.runOnUiThread { InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(compose.activity, kept) }
        val parcel = Parcel.obtain().apply { writeBundle(kept) }
        val bytes = parcel.marshall().also { parcel.recycle() }
        for (secret in listOf(form.sshPrivateKey, form.sshPassphrase)) {
            for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE)) {
                assertFalse("«$secret» is in the saved state", String(bytes, Charsets.ISO_8859_1).contains(String(secret.toByteArray(charset), Charsets.ISO_8859_1)))
            }
        }
    }

    @Test
    fun withoutPasswordThereIsNothingToTypeButWhyItWorks() {
        showEditor()
        compose.onNodeWithText("Sin contraseña").performScrollTo().performClick()
        assertEquals(listOf<HostsIntent>(HostsIntent.SetAccess(HostAccess.NONE)), intents.toList())

        form = form.copy(access = HostAccess.NONE)
        compose.waitForIdle()
        compose.onNodeWithText("Sin contraseña").assertIsSelected()
        compose.onNodeWithText("CONTRASEÑA LINUX").assertDoesNotExist()
        compose.onNodeWithText("El servidor te reconoce por la red, como con Tailscale SSH.").assertExists()
        capture("editor-access-none")
    }
}
