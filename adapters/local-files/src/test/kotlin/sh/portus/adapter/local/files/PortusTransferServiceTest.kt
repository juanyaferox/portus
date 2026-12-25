package sh.portus.adapter.local.files

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask

/** The transfer service and its bridge against Android's rules for foreground services. */
@RunWith(RobolectricTestRunner::class)
class PortusTransferServiceTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val bridge = AndroidTransferBackgroundBridge(app, failureReason = { "Error" })

    @After
    fun endTransfers() {
        bridge.onActiveTransfersChanged(emptyList())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aTransferThatEndsBeforeTheServiceStartsLeavesItToEnterTheForegroundAndStopItself() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        bridge.onActiveTransfersChanged(emptyList())

        assertNotNull(shadowOf(app).nextStartedService)
        assertNull("stopService before startForeground() crashes the app", shadowOf(app).nextStoppedService)

        val service = startedService(startId = 1)
        assertEquals(PortusTransferService.ONGOING_NOTIFICATION_ID, shadowOf(service.get()).lastForegroundNotificationId)
        assertEquals(1, shadowOf(service.get()).stopSelfId)
    }

    @Test
    fun theRunningServiceStopsItselfWhenTheLastTransferEnds() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        val service = startedService(startId = 1)
        assertFalse(shadowOf(service.get()).isStoppedBySelf)

        bridge.onActiveTransfersChanged(emptyList())
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(shadowOf(service.get()).isForegroundStopped)
        // By start id: a start already on its way keeps the service up.
        assertEquals(1, shadowOf(service.get()).stopSelfId)
        assertNull(shadowOf(app).nextStoppedService)
    }

    @Test
    fun aTransferQueuedRightAfterTheLastOneEndedKeepsTheService() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        val service = startedService(startId = 1)
        shadowOf(app).nextStartedService

        bridge.onActiveTransfersChanged(emptyList())
        bridge.onActiveTransfersChanged(listOf(task("b.txt")))
        shadowOf(Looper.getMainLooper()).idle()

        assertNotNull(shadowOf(app).nextStartedService)
        assertFalse(shadowOf(service.get()).isStoppedBySelf)
    }

    private fun startedService(startId: Int): ServiceController<PortusTransferService> =
        Robolectric.buildService(PortusTransferService::class.java).create().startCommand(0, startId)

    private fun task(
        name: String,
        state: TransferState = TransferState.Running(bytesTransferred = 25L, totalBytes = 100L, bytesPerSecond = 0L),
        purpose: TransferPurpose = TransferPurpose.DOWNLOAD,
    ) = TransferTask(
        id = TransferId(name),
        hostId = HostId("h1"),
        hostName = "nas",
        remotePath = RemotePath.of("/srv/$name"),
        fileName = name,
        purpose = purpose,
        state = state,
        createdAtEpochMillis = 1L,
    )
}
