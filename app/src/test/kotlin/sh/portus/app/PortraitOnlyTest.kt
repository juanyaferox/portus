package sh.portus.app

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Plain [Application]: reading the manifest needs no Koin graph. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PortraitOnlyTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Every launcher icon and every share opens MainActivity, so its orientation is the app's. */
    @Test
    fun theAppStaysUprightEvenWithAutoRotateOn() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, info.screenOrientation)
    }
}
