package sh.portus.adapter.local.files

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AndroidLocalFileGatewayTest {

    @Test
    fun writeToCacheSanitizesNameAndWritesFullPayload() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = AndroidLocalFileGateway(context)
        val payload = "server { listen 80; }".encodeToByteArray()

        val result = gateway.writeToCache(
            fileName = "../../etc/nginx.conf",
            mimeType = "text/plain",
            chunks = flowOf(payload),
        )

        assertTrue(result is DomainResult.Success)
        val ref = (result as DomainResult.Success).value
        assertEquals("nginx.conf", ref.fileName)
        assertEquals(payload.size.toLong(), ref.sizeBytes)
        val file = File(ref.absolutePath)
        assertTrue(file.exists())
        assertEquals("server { listen 80; }", file.readText())
    }

    @Test
    fun writeRandomAccessToCacheSupportsConcurrentOutOfOrderWritesAndCleansUpOnFailure() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = AndroidLocalFileGateway(context)
        assertTrue(gateway.supportsRandomAccessWrite)

        val totalSize = 4 * 64 * 1024
        val expected = ByteArray(totalSize) { ((it * 29) and 0xFF).toByte() }

        val result = gateway.writeRandomAccessToCache(
            fileName = "parallel.bin",
            mimeType = "application/octet-stream",
        ) { sink ->
            // Write 4 non-overlapping quarters concurrently in reverse order
            (3 downTo 0).map { quarter ->
                async(Dispatchers.IO) {
                    val start = quarter * 64 * 1024
                    sink.writeAt(start.toLong(), expected, start, 64 * 1024)
                }
            }.awaitAll()
            DomainResult.ok(totalSize.toLong())
        }

        assertTrue(result is DomainResult.Success)
        val ref = (result as DomainResult.Success).value
        assertEquals(totalSize.toLong(), ref.sizeBytes)
        assertArrayEquals(expected, File(ref.absolutePath).readBytes())

        // Verify failed random-access write cleans up temp files and does not create final output
        val failRes = gateway.writeRandomAccessToCache(
            fileName = "broken.bin",
            mimeType = "application/octet-stream",
        ) { sink ->
            sink.writeAt(0L, byteArrayOf(1, 2, 3), 0, 3)
            DomainResult.err(SftpError.Cancelled)
        }
        assertTrue(failRes is DomainResult.Failure && failRes.error is SftpError.Cancelled)
        val cacheDir = File(context.cacheDir, AndroidLocalFileGateway.PREVIEW_CACHE_DIR)
        assertFalse(File(cacheDir, "broken.bin").exists())
        assertTrue(cacheDir.listFiles().orEmpty().none { it.name.startsWith(".part-") })
    }

    @Test
    fun prunePreviewCacheEvictsOldFilesBeyondLimitAndKeepsCurrent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = AndroidLocalFileGateway(context)
        val dir = File(context.cacheDir, "test_prune_${System.nanoTime()}").apply { mkdirs() }
        try {
            val now = System.currentTimeMillis()
            val oldFile = File(dir, "old.pdf").apply {
                writeBytes(ByteArray(4096))
                setLastModified(now - 60L * 60 * 1000) // 1h ago
            }
            val stalePart = File(dir, ".part-123-aborted.bin").apply {
                writeBytes(ByteArray(1024))
                setLastModified(now - 60L * 60 * 1000)
            }
            val currentFile = File(dir, "current.mp4").apply {
                writeBytes(ByteArray(4096))
                setLastModified(now)
            }

            gateway.prunePreviewCache(
                cacheDir = dir,
                keepFile = currentFile,
                maxTotalBytes = 5000L,
                recentGraceMillis = 10L * 60 * 1000,
                nowMillis = now,
            )

            assertFalse(oldFile.exists())
            assertFalse(stalePart.exists())
            assertTrue(currentFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aFailedLocalSaveIsWordedByItsCauseAndNamesOnlyTheFile() {
        val full = java.io.IOException(
            "write failed for /data/user/0/sh.portus/files/backup.tar.gz",
            java.io.IOException("ENOSPC (No space left on device)"),
        )
        assertEquals(
            SftpError.Failed(FailureReason.LOCAL_STORAGE_FULL, "backup.tar.gz"),
            full.toLocalSaveError("backup.tar.gz"),
        )

        val other = java.io.IOException("EROFS: read-only file system, open '/tmp/foto.jpg'")
        assertEquals(
            SftpError.Failed(FailureReason.LOCAL_SAVE_FAILED, "foto.jpg"),
            other.toLocalSaveError("foto.jpg"),
        )
    }

    @Test
    fun ongoingNotificationUsesOpenIconForPreviewOnlyAndDownloadIconForDownloads() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val previewNotif = PortusTransferService.buildOngoingNotification(
            context,
            PortusTransferService.OngoingSummary(
                title = "Abriendo video.mp4",
                content = "12 MB / 40 MB (30%) · caché temporal",
                progressPercent = 30,
                indeterminate = false,
                activeCount = 1,
                isPreviewOnly = true,
            ),
        )
        val downloadNotif = PortusTransferService.buildOngoingNotification(
            context,
            PortusTransferService.OngoingSummary(
                title = "Descargando backup.tar.gz",
                content = "12 MB / 40 MB (30%)",
                progressPercent = 30,
                indeterminate = false,
                activeCount = 1,
                isPreviewOnly = false,
            ),
        )

        assertEquals(R.drawable.ic_portus_notif_open, previewNotif.smallIcon.resId)
        assertEquals(R.drawable.ic_portus_notif_download, downloadNotif.smallIcon.resId)
    }

    @Test
    fun previewCompletionNotificationIsSkippedInForegroundAndCancelledOnFileOpen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = shadowOf(nm)
        nm.cancelAll()

        val bridge = AndroidTransferBackgroundBridge(context, openApp = Intent(), failureReason = { "" })
        val localFile = LocalFileRef(
            absolutePath = File(context.cacheDir, "sftp_preview/doc.pdf").absolutePath,
            fileName = "doc.pdf",
            mimeType = "application/pdf",
            sizeBytes = 2048L,
        )
        val previewTask = TransferTask(
            id = TransferId("tx-1"),
            hostId = HostId("h1"),
            hostName = "nas",
            remotePath = RemotePath.of("/doc.pdf"),
            fileName = "doc.pdf",
            purpose = TransferPurpose.OPEN_PREVIEW,
            state = TransferState.Completed(localFile),
            createdAtEpochMillis = 1L,
        )

        // Foreground: opening immediately should NOT leave a lingering notification
        bridge.setAppInForeground(true)
        bridge.onTransferCompleted(previewTask, localFile)
        assertEquals(0, shadowNm.allNotifications.size)

        // Background: notification IS posted with open icon, then cleared when file is opened
        bridge.setAppInForeground(false)
        bridge.onTransferCompleted(previewTask, localFile)
        assertEquals(1, shadowNm.allNotifications.size)
        assertEquals(R.drawable.ic_portus_notif_open, shadowNm.allNotifications.first().smallIcon.resId)

        bridge.onLocalFileOpened(localFile.absolutePath)
        assertEquals(0, shadowNm.allNotifications.size)
    }
}
