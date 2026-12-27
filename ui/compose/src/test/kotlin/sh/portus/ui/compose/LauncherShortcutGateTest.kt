package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherShortcutGateTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aServerAskedForFromTheIconWaitsBehindTheLockAndOpensOnce() {
        var unlocked by mutableStateOf(false)
        val requests = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val opened = mutableListOf<String>()
        compose.setContent { ServerShortcutsEffect(requests, canOpen = unlocked) { opened += it } }
        compose.waitForIdle()

        requests.tryEmit("nas")
        compose.waitForIdle()
        assertEquals(emptyList<String>(), opened)
        unlocked = true
        compose.waitForIdle()
        assertEquals(listOf("nas"), opened)

        unlocked = false
        compose.waitForIdle()
        unlocked = true
        compose.waitForIdle()
        assertEquals("unlocking again does not open it again", listOf("nas"), opened)
        requests.tryEmit("nas")
        compose.waitForIdle()
        assertEquals(listOf("nas", "nas"), opened)
    }
}
