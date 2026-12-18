package sh.portus.adapter.network.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidNetworkMonitorTest {

    @Test
    fun reportsTheDefaultNetworkAsOnlineOnStartup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val monitor = AndroidNetworkMonitor(context)
        assertTrue("Robolectric exposes a connected default network", monitor.status.value.isOnline)
    }
}
