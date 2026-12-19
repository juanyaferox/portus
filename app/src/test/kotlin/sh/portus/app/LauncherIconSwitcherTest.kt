package sh.portus.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.domain.model.AccentColor

/** Plain [Application]: the switcher needs no Koin graph, and PortusApplication would start one per test. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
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
    }

    @Test
    fun onlyTheChosenAccentStaysInTheLauncher() {
        AccentColor.entries.forEach { accent ->
            switcher.show(accent)
            assertEquals("after choosing $accent", listOf(switcher.aliasOf(accent).className), launcherEntries())
        }
        switcher.show(AccentColor.EMERALD)
        assertEquals(listOf(switcher.aliasOf(AccentColor.EMERALD).className), launcherEntries())
    }

    private fun launcherEntries(): List<String> {
        val launcher = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.packageName)
        return packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.name }
    }
}
