package sh.portus.adapter.local.files

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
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
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.RetryReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import java.time.Duration

/** The transfer service and its bridge against Android's rules for foreground services. */
@RunWith(RobolectricTestRunner::class)
class PortusTransferServiceTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val openApp = Intent().setClassName(app, "sh.portus.example.MainActivity")
    private val bridge = AndroidTransferBackgroundBridge(app, openApp, failureReason = { "Error" })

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

    @Test
    fun aChangeOfStateRightAfterAProgressTickIsShownAMomentLater() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        bridge.onActiveTransfersChanged(listOf(task("a.txt", waitingForNetwork)))

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals("Sin red · se reanudará al volver la conexión", ongoing()?.text)
    }

    @Test
    fun aLateUpdateNeverBringsBackTheNotificationOfAFinishedTransfer() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        bridge.onActiveTransfersChanged(listOf(task("a.txt", waitingForNetwork)))
        bridge.onActiveTransfersChanged(emptyList())

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertNull(ongoing())
    }

    @Test
    fun theCpuStaysAwakeWhileATransferMovesOrWaitsToRetryAndNoLonger() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        assertTrue(cpuAwake())

        bridge.onActiveTransfersChanged(listOf(task("a.txt", waitingForNetwork)))
        assertTrue(cpuAwake())

        bridge.onActiveTransfersChanged(emptyList())
        assertFalse(cpuAwake())
    }

    @Test
    fun theCpuIsLetGoAfterALongSilenceEvenIfNobodySaysTheTransferEnded() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        // Waiting for the network says nothing for up to 10 minutes.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(11))
        assertTrue(cpuAwake())

        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(11))
        assertTrue("every update renews it", cpuAwake())

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        assertFalse(cpuAwake())
    }

    @Test
    fun aTapOnAnyTransferNotificationOpensTheAppByItsActivity() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        assertEquals(openApp.component, ongoing()?.tapTarget)
        bridge.onActiveTransfersChanged(emptyList())

        bridge.onTransferFailed(task("a.txt", TransferState.Failed(SftpError.Unknown("x"))), SftpError.Unknown("x"))
        assertEquals(openApp.component, shadowOf(notifications).allNotifications.single().tapTarget)
        notifications.cancelAll()

        val uploaded = TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/b.txt"), 1L))
        bridge.onUploadCompleted(task("b.txt", uploaded, TransferPurpose.UPLOAD), RemotePath.of("/srv/b.txt"))
        assertEquals(openApp.component, shadowOf(notifications).allNotifications.single().tapTarget)
    }

    @Test
    fun pausarComesFirstAndCancelarOnlyTakesWhatIsActive() {
        bindActions()
        bridge.onActiveTransfersChanged(listOf(task("a.txt"), task("b.txt")), pausedTasks = listOf(task("c.txt", paused)))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        bridge.onActiveTransfersChanged(listOf(task("a.txt"), task("b.txt")), pausedTasks = listOf(task("c.txt", paused)))

        val shown = ongoing()!!
        assertEquals(listOf("Pausar", "Cancelar"), shown.actions.map { it.title.toString() })

        shown.press("Cancelar")
        assertEquals(listOf("cancel a.txt", "cancel b.txt"), pressed)
    }

    @Test
    fun oncePausedTheNotificationOffersToResume() {
        bindActions()
        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        startedService(startId = 1).get().let { shadowOf(it).lastForegroundNotification.press("Pausar") }
        assertEquals(listOf("pause a.txt"), pressed)

        bridge.onActiveTransfersChanged(emptyList(), pausedTasks = listOf(task("a.txt", paused)))
        val shown = pausedNotification()!!
        assertEquals("Transferencia en pausa", shown.title)
        assertEquals("a.txt", shown.text)
        assertEquals(listOf("Reanudar"), shown.actions.map { it.title.toString() })
        shown.press("Reanudar")
        assertEquals(listOf("pause a.txt", "resume a.txt"), pressed)

        bridge.onActiveTransfersChanged(listOf(task("a.txt")))
        assertNull(pausedNotification())
    }

    @Test
    fun aDismissedPauseNotificationDoesNotComeBackUnlessSomethingElseIsPaused() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt"), task("b.txt")))
        bridge.onActiveTransfersChanged(emptyList(), pausedTasks = listOf(task("a.txt", paused)))
        notifications.cancelAll()

        bridge.onActiveTransfersChanged(emptyList(), pausedTasks = listOf(task("a.txt", paused)))
        assertNull(pausedNotification())

        bridge.onActiveTransfersChanged(emptyList(), pausedTasks = listOf(task("a.txt", paused), task("b.txt", paused)))
        assertEquals("2 transferencias en pausa", pausedNotification()?.title)

        bridge.onActiveTransfersChanged(emptyList())
        assertNull(pausedNotification())
    }

    @Test
    fun aFileBeingOpenedCanOnlyBeCancelled() {
        bridge.onActiveTransfersChanged(listOf(task("a.txt", purpose = TransferPurpose.OPEN_PREVIEW)))
        val shown = shadowOf(startedService(startId = 1).get()).lastForegroundNotification

        assertEquals(listOf("Cancelar"), shown.actions.map { it.title.toString() })
    }

    private val pressed = mutableListOf<String>()

    private fun bindActions() = bridge.bindActions(
        pause = { pressed += "pause ${it.value}" },
        resume = { pressed += "resume ${it.value}" },
        cancel = { pressed += "cancel ${it.value}" },
    )

    private fun Notification.press(label: String) {
        val intent = shadowOf(actions.single { it.title == label }.actionIntent).savedIntent
        TransferActionReceiver().onReceive(app, intent)
    }

    private val paused = TransferState.Paused(bytesTransferred = 25L, totalBytes = 100L)

    private fun pausedNotification(): Notification? =
        shadowOf(notifications).getNotification(PortusTransferService.PAUSED_NOTIFICATION_ID)

    private val Notification.tapTarget: ComponentName?
        get() = contentIntent?.let { shadowOf(it).savedIntent.component }

    private fun cpuAwake(): Boolean = ShadowPowerManager.getLatestWakeLock()?.isHeld == true

    private val waitingForNetwork = TransferState.Retrying(
        attempt = 1,
        maxAttempts = 8,
        nextAttemptAtEpochMillis = 0L,
        reason = RetryReason.WAITING_FOR_NETWORK,
        bytesTransferred = 25L,
        totalBytes = 100L,
    )

    private fun startedService(startId: Int): ServiceController<PortusTransferService> =
        Robolectric.buildService(PortusTransferService::class.java).create().startCommand(0, startId)

    private fun ongoing(): Notification? =
        shadowOf(notifications).getNotification(PortusTransferService.ONGOING_NOTIFICATION_ID)

    private val Notification.title: String get() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private val Notification.text: String get() = extras.getCharSequence(Notification.EXTRA_TEXT).toString()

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
