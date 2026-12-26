package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.designsystem.compose.theme.portusPalette
import sh.portus.presentation.hosts.HostAccess
import sh.portus.presentation.hosts.HostCardStatus
import sh.portus.presentation.hosts.HostCardUi
import sh.portus.presentation.hosts.HostsState
import sh.portus.ui.compose.hosts.HostsScreen

/** What a server's card says with its LED, and where its «···» sits. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h1600dp-xxhdpi")
class HostCardTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(vararg statuses: HostCardStatus, tag: String = "emerald") {
        val hosts = statuses.map { status ->
            HostCardUi(
                id = status.name,
                name = status.name,
                initials = "S",
                addressDisplay = "admin@192.0.2.10:22",
                username = "admin",
                access = HostAccess.SSH_KEY,
                accentKey = tag,
                initialPath = null,
                lastConnectedAtEpochMillis = null,
                status = status,
                bookmarks = emptyList(),
            )
        }
        compose.setContent { PortusTheme { HostsScreen(HostsState(hosts = hosts), onIntent = {}) } }
        compose.waitForIdle()
    }

    /** The colour at the middle of the LED, 13 dp before the status it goes with. */
    private fun led(status: String): Color {
        val label = compose.onAllNodesWithText(status, useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        return with(compose.density) {
            Color(bitmap.getPixel((label.left - 13.dp).roundToPx(), ((label.top + label.bottom) / 2).roundToPx()))
        }
    }

    @Test
    fun theOptionsKeyStaysPutWhateverTheStatusSays() {
        show(HostCardStatus.Connected, HostCardStatus.Connecting, HostCardStatus.Lost, HostCardStatus.Idle)
        val places = listOf("Connected", "Connecting", "Lost", "Idle").map {
            compose.onNodeWithContentDescription("Opciones de $it", useUnmergedTree = true).getUnclippedBoundsInRoot().left
        }
        assertEquals(1, places.distinct().size)
    }

    @Test
    fun theLedOnlyFillsOnceConnected() {
        show(HostCardStatus.Connected, HostCardStatus.Connecting)
        val signal = portusPalette(PortusThemeStyle.CARBON).accent
        assertEquals(signal, led("CONECTADO"))
        assertNotEquals(signal, led("CONECTANDO"))
    }

    @Test
    fun anAmberServerDoesNotLookLikeALostOne() {
        show(HostCardStatus.Connected, HostCardStatus.Lost, tag = "amber")
        assertEquals(portusPalette(PortusThemeStyle.CARBON).warn, led("CONEXIÓN PERDIDA"))
        assertNotEquals(led("CONEXIÓN PERDIDA"), led("CONECTADO"))
    }
}
