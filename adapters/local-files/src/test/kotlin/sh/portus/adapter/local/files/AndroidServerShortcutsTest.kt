package sh.portus.adapter.local.files

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Color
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
import sh.portus.domain.model.HostId
import sh.portus.domain.port.outbound.ServerShortcutEntry

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AndroidServerShortcutsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val shortcutManager: ShortcutManager = context.getSystemService(ShortcutManager::class.java)

    private fun testIntent(hostId: HostId): Intent =
        Intent("sh.portus.action.OPEN_HOST")
            .setPackage(context.packageName)
            .putExtra("host_id", hostId.value)

    @Test
    fun publishesUpToFourDynamicShortcutsInOrderForCurrentLauncherAlias() = runTest {
        var activeAlias = ComponentName(context.packageName, "sh.portus.app.LauncherEmerald")
        val adapter = AndroidServerShortcuts(
            context = context,
            launcherActivity = { activeAlias },
            launchIntent = ::testIntent,
        )

        val entries = listOf(
            ServerShortcutEntry(HostId("h5"), "Epsilon", "sky"),
            ServerShortcutEntry(HostId("h4"), "Delta", "emerald"),
            ServerShortcutEntry(HostId("h3"), "Gamma", "amber"),
            ServerShortcutEntry(HostId("h2"), "Beta", "sky"),
            ServerShortcutEntry(HostId("h1"), "Alpha", "emerald"),
        )
        adapter.publish(entries)

        val published = shortcutManager.dynamicShortcuts.sortedBy { it.rank }
        assertEquals(4, published.size)
        assertEquals(listOf("Epsilon", "Delta", "Gamma", "Beta"), published.map { it.shortLabel.toString() })
        assertEquals(listOf("h5", "h4", "h3", "h2"), published.map { it.intent?.getStringExtra("host_id") })
        assertTrue(published.all { it.activity == activeAlias })

        // Switching the launcher icon alias and republishing binds shortcuts to the new alias.
        activeAlias = ComponentName(context.packageName, "sh.portus.app.LauncherCyan")
        adapter.publish(entries)
        val afterSwitch = shortcutManager.dynamicShortcuts.sortedBy { it.rank }
        assertEquals(4, afterSwitch.size)
        assertTrue(afterSwitch.all { it.activity == activeAlias })
    }

    @Test
    fun serverTileIconPaintsHostLedColourOnInstrumentCanvas() {
        val alias = ComponentName(context.packageName, "sh.portus.app.LauncherEmerald")
        val adapter = AndroidServerShortcuts(context, { alias }, ::testIntent)

        val emeraldBmp = adapter.renderServerTileBitmap("emerald")
        val skyBmp = adapter.renderServerTileBitmap("sky")
        val amberBmp = adapter.renderServerTileBitmap("amber")

        assertEquals(Color.parseColor("#D4FF3A"), emeraldBmp.getPixel(70, 54))
        assertEquals(Color.parseColor("#85E3D0"), skyBmp.getPixel(70, 54))
        assertEquals(Color.parseColor("#FFB020"), amberBmp.getPixel(70, 54))
        assertEquals(Color.parseColor("#0B0B0A"), emeraldBmp.getPixel(0, 0))
    }

    @Test
    fun disablingDeletedHostMovesPinnedShortcutOutOfActiveSet() = runTest {
        val alias = ComponentName(context.packageName, "sh.portus.app.LauncherEmerald")
        val adapter = AndroidServerShortcuts(
            context = context,
            launcherActivity = { alias },
            launchIntent = ::testIntent,
        )
        val id = AndroidServerShortcuts.shortcutId(HostId("h9"))
        Shadows.shadowOf(shortcutManager).setIsRequestPinShortcutSupported(true)
        val pinned = ShortcutInfo.Builder(context, id)
            .setShortLabel("Viejo")
            .setActivity(alias)
            .setIntent(testIntent(HostId("h9")))
            .build()
        assertTrue(shortcutManager.requestPinShortcut(pinned, null))

        adapter.disableDeleted(HostId("h9"))

        // Android / ShadowShortcutManager rejects re-pinning a shortcut that has been disabled.
        val rejected = runCatching { shortcutManager.requestPinShortcut(pinned, null) }.exceptionOrNull()
        assertTrue(
            "Expected IllegalArgumentException for disabled shortcut, got $rejected",
            rejected is IllegalArgumentException && rejected.message?.contains("disabled") == true,
        )
        assertTrue(AndroidServerShortcuts.DISABLED_DELETED_MESSAGE.isNotBlank())
    }
}
