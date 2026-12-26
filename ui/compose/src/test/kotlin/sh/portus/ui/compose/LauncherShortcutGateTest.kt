package sh.portus.ui.compose

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun shortcutWaitsBehindAppLockAndFiresOnceUnlocked() {
        var preferencesLoaded by mutableStateOf(false)
        var isLocked by mutableStateOf(false)
        val incoming = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val opened = mutableListOf<String>()
        lateinit var gate: ServerShortcutGate

        compose.setContent {
            gate = rememberServerShortcutGate(
                initialShortcutHostId = "h2",
                incomingHostShortcuts = incoming,
                preferencesLoaded = preferencesLoaded,
                isLocked = isLocked,
                onOpenShortcut = { opened += it },
            )
        }
        compose.waitForIdle()

        // Before preferences load, shortcut waits and claims the start so last-session does not fight.
        assertTrue(opened.isEmpty())
        assertTrue(gate.consumeForStart())

        // Preferences load with app lock enabled: shortcut still waits.
        preferencesLoaded = true
        isLocked = true
        compose.waitForIdle()
        assertTrue(opened.isEmpty())

        // Once unlocked, shortcut fires exactly once.
        isLocked = false
        compose.waitForIdle()
        assertEquals(listOf("h2"), opened)
        assertFalse(gate.consumeForStart())

        // A new shortcut while locked waits until unlocked again.
        isLocked = true
        compose.waitForIdle()
        incoming.tryEmit("h3")
        compose.waitForIdle()
        assertEquals(listOf("h2"), opened)
        assertTrue(gate.consumeForStart())

        isLocked = false
        compose.waitForIdle()
        assertEquals(listOf("h2", "h3"), opened)
    }
}
