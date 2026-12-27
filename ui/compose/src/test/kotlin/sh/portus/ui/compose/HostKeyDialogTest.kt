package sh.portus.ui.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.common.TofuPromptUi
import sh.portus.ui.compose.hosts.TofuVerificationDialog

/** The host key dialogs on the smallest phone (captures under build/screenshots). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class HostKeyDialogTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val log = mutableListOf<String>()
    private val newKey = TofuPromptUi(
        hostId = "nas", hostName = "NAS", host = "192.0.2.5", port = 22,
        algorithm = "ssh-ed25519", sha256 = "SHA256:" + "Jk3p9tVb2mQx7RzWc5NfLd8HsGa1YeUo4KiTvB6wXqE",
    )
    private val changedKey = newKey.copy(
        isKeyChanged = true, expectedAlgorithm = "ecdsa-sha2-nistp256", expectedSha256 = "SHA256:" + "0aZ8yXc7WvB6uTn5SmRq4PlKo3JhIg2FeEd1DcCbBaA",
    )

    private fun show(prompt: TofuPromptUi) {
        compose.setContent {
            PortusTheme(style = PortusThemeStyle.CARBON, accent = PortusAccent.EMERALD) {
                TofuVerificationDialog(
                    prompt = prompt,
                    onTrust = { log += "confía" },
                    onDismiss = { log += "fuera" },
                    onCopyFingerprint = { log += "copia $it" },
                )
            }
        }
        compose.waitForIdle()
    }

    /** The dialog is another window than the activity's. */
    private fun capture(name: String) {
        val root = ShadowDialog.getLatestDialog().window!!.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun aNewKeyCanBeCopiedAndCheckedOnTheServer() {
        show(newKey)
        capture("dialog-host-key-new")
        compose.onNodeWithText("ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub").performScrollTo().assertIsDisplayed()

        compose.onNodeWithContentDescription("Copiar huella").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Huella copiada").assertExists()
        compose.onNodeWithText("Confiar y conectar").performClick()
        assertEquals(listOf("copia ${newKey.sha256}", "confía"), log)
    }

    @Test
    fun aChangedKeyShowsBothAndNotConnectingComesFirst() {
        show(changedKey)
        capture("dialog-host-key-changed")
        for (text in listOf("ecdsa-sha2-nistp256", changedKey.expectedSha256!!, "ssh-ed25519", changedKey.sha256)) {
            compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        }

        val safe = compose.onNodeWithText("No conectar")
        val risky = compose.onNodeWithText("Confiar en la nueva")
        assertTrue("the safe answer is on top", safe.getUnclippedBoundsInRoot().bottom <= risky.getUnclippedBoundsInRoot().top)
        safe.performClick()
        assertEquals(listOf("fuera"), log)
    }

    @Test
    fun withBigLettersBothAnswersStayInSight() {
        RuntimeEnvironment.setFontScale(1.5f)
        compose.activityRule.scenario.recreate()
        show(changedKey)
        capture("dialog-host-key-changed-font15")
        compose.onNodeWithText("No conectar").assertIsDisplayed()
        compose.onNodeWithText("Confiar en la nueva").assertIsDisplayed()
    }
}
