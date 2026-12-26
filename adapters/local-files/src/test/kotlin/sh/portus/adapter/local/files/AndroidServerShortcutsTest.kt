package sh.portus.adapter.local.files

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AndroidServerShortcutsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val shortcutManager: ShortcutManager = context.getSystemService(ShortcutManager::class.java)

    private var alias = ComponentName(context.packageName, "sh.portus.app.LauncherEmerald")
    private val shortcuts = AndroidServerShortcuts(context, { alias }, ::intentTo)

    private fun intentTo(id: HostId): Intent = Intent("open").setPackage(context.packageName).putExtra("host", id.value)

    private fun server(id: String, used: Boolean = true, led: String = "emerald") = HostProfile(
        id = HostId(id),
        name = "server $id",
        address = HostAddress("192.0.2.1", 22),
        username = "demo",
        authMethod = AuthMethod.Password("secret"),
        accentColorKey = led,
        lastConnectedAtEpochMillis = 1L.takeIf { used },
    )

    private fun offered() = shortcutManager.dynamicShortcuts.sortedBy { it.rank }

    @Test
    fun offersTheFourLastUsedForTheIconEnabledNow() = runTest {
        val servers = listOf("5", "4", "3", "2", "1").map { server(it) }
        shortcuts.publish(servers)
        assertEquals(listOf("server 5", "server 4", "server 3", "server 2"), offered().map { it.shortLabel.toString() })
        assertEquals("5", offered().first().intent?.getStringExtra("host"))
        assertTrue(offered().all { it.activity == alias })

        alias = ComponentName(context.packageName, "sh.portus.app.LauncherCyan")
        shortcuts.publish(servers)
        assertTrue(offered().size == 4 && offered().all { it.activity == alias })
    }

    @Test
    fun aServerNeverConnectedToIsNotOffered() = runTest {
        shortcuts.publish(listOf(server("1"), server("2", used = false)))
        assertEquals(listOf("server 1"), offered().map { it.shortLabel.toString() })
    }

    @Test
    fun theShortcutPinnedForADeletedServerStopsWorking() = runTest {
        Shadows.shadowOf(shortcutManager).setIsRequestPinShortcutSupported(true)
        fun pin(id: String) = shortcutManager.requestPinShortcut(
            ShortcutInfo.Builder(context, AndroidServerShortcuts.shortcutId(HostId(id)))
                .setShortLabel(id).setActivity(alias).setIntent(intentTo(HostId(id))).build(),
            null,
        )
        pin("kept")
        pin("gone")
        shortcuts.publish(listOf(server("kept", used = false)))

        // Android refuses to pin again a shortcut that was disabled.
        assertTrue(runCatching { pin("gone") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(pin("kept"))
    }

    @Test
    fun theTileCarriesTheLedOfItsServer() {
        fun ledOf(key: String) = shortcuts.serverTile(key).let { it.getPixel(it.width * 70 / 108, it.height / 2) }
        assertEquals(listOf(0xFFD4FF3A, 0xFF85E3D0, 0xFFFFB020).map { it.toInt() }, listOf("emerald", "sky", "amber").map(::ledOf))
    }
}
