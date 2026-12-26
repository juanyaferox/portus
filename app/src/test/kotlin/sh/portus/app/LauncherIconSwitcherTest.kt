package sh.portus.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.adapter.local.files.AndroidServerShortcuts
import sh.portus.domain.model.AccentColor
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile

/** Plain [Application]: the switcher needs no Koin graph, and PortusApplication would start one per test. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LauncherIconSwitcherTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val packageManager: PackageManager = context.packageManager
    private val switcher = LauncherIconSwitcher(context)

    @Test
    fun everyAccentHasALauncherAliasOfMainActivity() {
        AccentColor.entries.forEach { accent ->
            val info = packageManager.getActivityInfo(
                switcher.aliasOf(accent),
                PackageManager.MATCH_DISABLED_COMPONENTS,
            )
            assertEquals("alias of $accent", MainActivity::class.java.name, info.targetActivity)
        }
    }

    @Test
    fun aFreshInstallLaunchesFromTheEmeraldIcon() {
        assertEquals(listOf(switcher.aliasOf(AccentColor.EMERALD).className), launcherEntries())
        assertEquals(switcher.aliasOf(AccentColor.EMERALD), switcher.enabledAlias())
    }

    @Test
    fun onlyTheChosenAccentStaysInTheLauncher() {
        assertFalse("default emerald is already active", switcher.show(AccentColor.EMERALD))
        AccentColor.entries.filter { it != AccentColor.EMERALD }.forEach { accent ->
            assertTrue("switching to $accent reports change", switcher.show(accent))
            assertEquals("after choosing $accent", listOf(switcher.aliasOf(accent).className), launcherEntries())
            assertEquals(switcher.aliasOf(accent), switcher.enabledAlias())
        }
        assertTrue(switcher.show(AccentColor.EMERALD))
        assertEquals(listOf(switcher.aliasOf(AccentColor.EMERALD).className), launcherEntries())
    }

    @Test
    fun switchingAccentAndRepublishingMovesShortcutsToEnabledAlias() = runTest {
        val shortcuts = AndroidServerShortcuts(
            context = context,
            launcherActivity = { switcher.enabledAlias() },
            launchIntent = { id -> MainActivity.openHostIntent(context, id) },
        )
        val servers = listOf(
            HostProfile(
                id = HostId("h1"),
                name = "NAS",
                address = HostAddress("192.0.2.1", 22),
                username = "demo",
                authMethod = AuthMethod.Password("secret"),
                lastConnectedAtEpochMillis = 1L,
            ),
        )
        shortcuts.publish(servers)

        val manager = context.getSystemService(ShortcutManager::class.java)
        assertEquals(switcher.aliasOf(AccentColor.EMERALD), manager.dynamicShortcuts.single().activity)

        assertTrue(switcher.show(AccentColor.AMBER))
        shortcuts.publish(servers)
        assertEquals(switcher.aliasOf(AccentColor.AMBER), manager.dynamicShortcuts.single().activity)
    }

    private fun launcherEntries(): List<String> {
        val launcher = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.packageName)
        return packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.name }
    }
}
