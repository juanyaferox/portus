package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage
import sh.portus.ui.compose.common.PortusToastHost
import sh.portus.ui.compose.common.ALERT_TOAST_MILLIS
import sh.portus.ui.compose.common.TOAST_MILLIS
import sh.portus.ui.compose.common.ToastController
import sh.portus.ui.compose.common.toSpanishText

/** The toast slot as the user meets it: one at a time, and every toast goes by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class ToastsTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val toasts = ToastController()
    private val created = UiMessage.FolderCreated("backups")
    private val renamed = UiMessage.Renamed("nginx.conf", "nginx.conf.bak")
    private val unreachable = UiMessage.ConnectionError(ErrorKind.UNREACHABLE, "10.8.0.5")

    private fun launch() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                Box(Modifier.fillMaxSize()) {
                    PortusToastHost(toasts, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        settle()
    }

    private fun show(message: UiMessage) {
        compose.runOnUiThread { toasts.show(message) }
        settle()
    }

    /** Lets Compose see the state change first, then runs [millis] of frames. */
    private fun settle(millis: Long = 400) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    private fun shown(message: UiMessage): Boolean =
        compose.onAllNodes(hasText(message.toSpanishText())).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aConfirmationGoesByItselfAfterAFewSeconds() {
        launch()
        show(created)
        assertTrue(shown(created))

        settle(TOAST_MILLIS + 400)
        assertFalse(shown(created))
    }

    @Test
    fun itsCountdownRunsDownOverItsTime() {
        launch()
        show(created)
        val toast = toasts.current!!
        settle(TOAST_MILLIS / 2 - 400)
        assertTrue("half way, about half is left (${toast.remaining})", toast.remaining in 0.4f..0.6f)

        settle(TOAST_MILLIS / 2 + 400)
        assertEquals(0f, toast.remaining)
        assertFalse(shown(created))
    }

    @Test
    fun theNewestReplacesTheOneShowing() {
        launch()
        show(created)
        show(renamed)
        assertTrue(shown(renamed))
        assertFalse("one toast at a time", shown(created))
    }

    @Test
    fun theSameMessageAgainGetsItsFullTimeAgain() {
        launch()
        show(created)
        settle(TOAST_MILLIS - 1_000)
        show(created)
        settle(2_000)
        assertTrue(shown(created))
    }

    @Test
    fun anErrorAlsoGoesByItselfButStaysLongerToBeRead() {
        launch()
        show(unreachable)
        settle(TOAST_MILLIS + 400)
        assertTrue("an error outlasts a confirmation", shown(unreachable))

        settle(ALERT_TOAST_MILLIS - TOAST_MILLIS)
        assertFalse("no toast waits to be closed", shown(unreachable))
    }

    @Test
    fun tappingAnErrorClosesItAtOnce() {
        launch()
        show(unreachable)
        compose.onNodeWithText(unreachable.toSpanishText()).performClick()
        settle()
        assertFalse(shown(unreachable))
    }

    @Test
    fun tappingAConfirmationClosesItAtOnce() {
        launch()
        show(created)
        compose.onNodeWithText(created.toSpanishText()).performClick()
        settle()
        assertFalse(shown(created))
    }

    @Test
    fun aDismissMeantForAnOlderToastLeavesTheNewOne() {
        launch()
        show(created)
        val older = toasts.current
        show(renamed)
        compose.runOnUiThread { toasts.dismiss(older) }
        settle()
        assertTrue(shown(renamed))
    }

    @Test
    @Config(sdk = [34])
    fun fromAndroid13OnWhatWasCopiedIsLeftToTheSystem() {
        toasts.show(UiMessage.PathCopied)
        toasts.show(UiMessage.CopiedToClipboard("notas.txt"))
        assertNull(toasts.current)
    }

    @Test
    @Config(sdk = [29])
    fun beforeAndroid13ItIsSaidHere() {
        toasts.show(UiMessage.PathCopied)
        assertEquals("Ruta copiada", toasts.current!!.message.toSpanishText())
    }
}
