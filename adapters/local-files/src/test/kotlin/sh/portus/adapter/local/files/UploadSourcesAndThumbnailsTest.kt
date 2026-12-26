package sh.portus.adapter.local.files

import android.app.NotificationManager
import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class UploadSourcesAndThumbnailsTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun fileSourcesAreDescribedAndReadPositionallyForResumableUploads() = runTest {
        val payload = ByteArray(300_000) { (it % 251).toByte() }
        val file = File(context.cacheDir, "upload-src.bin").apply {
            writeBytes(payload)
            setLastModified(1_626_340_830_000L)
        }
        val gateway = AndroidLocalSourceGateway(context)
        val ref = Uri.fromFile(file).toString()

        val described = gateway.describe(listOf(ref, Uri.fromFile(File(context.cacheDir, "missing.bin")).toString()))
        assertEquals(1, described.size)
        assertEquals("upload-src.bin", described.single().displayName)
        assertEquals(payload.size.toLong(), described.single().sizeBytes)

        val opened = gateway.open(ref)
        assertTrue(opened is DomainResult.Success)
        val source = (opened as DomainResult.Success).value
        assertEquals(payload.size.toLong(), source.sizeBytes)
        assertEquals(1_626_340_830_000L, source.modifiedAtEpochMillis)
        assertTrue(source.isSeekable)

        // Read the tail first, then the head: positional reads are order independent (resume support).
        val tail = ByteArray(1000)
        assertEquals(1000, source.readAt(payload.size - 1000L, tail, 0, 1000))
        assertArrayEquals(payload.copyOfRange(payload.size - 1000, payload.size), tail)
        val head = ByteArray(4096)
        assertEquals(4096, source.readAt(0L, head, 0, 4096))
        assertArrayEquals(payload.copyOfRange(0, 4096), head)
        assertEquals(-1, source.readAt(payload.size.toLong(), head, 0, 10))
        source.close()
    }

    @Test
    fun sequentialSourcesCanSkipAheadButNeverRewind() {
        val data = ByteArray(10_000) { it.toByte() }
        val source = SequentialUploadSource(ByteArrayInputStream(data), data.size.toLong())
        assertFalse(source.isSeekable)

        val buffer = ByteArray(100)
        assertEquals(100, source.readAt(5_000L, buffer, 0, 100))
        assertArrayEquals(data.copyOfRange(5_000, 5_100), buffer)
        try {
            source.readAt(0L, buffer, 0, 10)
            fail("Rewinding a forward-only source must fail")
        } catch (expected: IOException) {
            // ok
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thumbnailsAreDownscaledCachedAndPrunedByAge() = runTest {
        val store = AndroidThumbnailStore(context, shortSidePx = 200, maxCacheBytes = Long.MAX_VALUE)
        val original = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(Color.rgb(34, 197, 94))
        }
        val png = java.io.ByteArrayOutputStream().also { original.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        assertNull(store.lookup("k1"))
        val stored = store.store("k1") { out ->
            out.write(png)
            DomainResult.ok(png.size.toLong())
        }
        assertTrue("store must succeed: $stored", stored is DomainResult.Success)
        val path = (stored as DomainResult.Success).value
        assertEquals(path, store.lookup("k1"))

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        assertTrue("short side must be <= 200, was ${bounds.outWidth}x${bounds.outHeight}", minOf(bounds.outWidth, bounds.outHeight) <= 200)
        assertTrue("aspect ratio is kept", bounds.outWidth > bounds.outHeight)

        // Garbage input never leaves a thumbnail behind.
        val broken = store.store("k2") { out ->
            out.write(byteArrayOf(1, 2, 3))
            DomainResult.ok(3L)
        }
        assertTrue(broken is DomainResult.Failure)
        assertNull(store.lookup("k2"))

        // LRU pruning keeps the newest thumbnail.
        val tinyBudget = AndroidThumbnailStore(context, shortSidePx = 200, maxCacheBytes = 1L)
        File(path).setLastModified(System.currentTimeMillis() - 60_000L)
        val second = tinyBudget.store("k3") { out ->
            out.write(png)
            DomainResult.ok(png.size.toLong())
        }
        assertTrue(second is DomainResult.Success)
        assertNotNull(tinyBudget.lookup("k3"))
        assertNull("oldest thumbnail evicted", tinyBudget.lookup("k1"))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pdfThumbnailsRenderFirstPageAsWebpAndHandleEncryptedOrCorruptFiles() = runTest {
        // 1. Verify page scaling across portrait, landscape, tiny, and degenerate pages.
        assertEquals(200 to 283, AndroidThumbnailStore.thumbnailSizeFor(595, 842, shortSide = 200))
        assertEquals(356 to 200, AndroidThumbnailStore.thumbnailSizeFor(1920, 1080, shortSide = 200))
        assertEquals(72 to 100, AndroidThumbnailStore.thumbnailSizeFor(72, 100, shortSide = 200))

        // 2. Verify PDF pipeline end-to-end: magic header gate, rendering, WebP compression, caching & cleanup.
        //    (Robolectric stubs native PDFium PdfRenderer to 0 pages on host JVM, so inject a deterministic renderer.)
        var rendererInvocations = 0
        val store = AndroidThumbnailStore(
            context = context,
            shortSidePx = 200,
            maxCacheBytes = Long.MAX_VALUE,
            pdfPageRenderer = { file, sizeFor ->
                rendererInvocations++
                val content = file.readText()
                if (content.contains("ENCRYPTED")) throw SecurityException("password required")
                if (content.contains("CORRUPT")) return@AndroidThumbnailStore null
                val (w, h) = sizeFor(595, 842)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                    Canvas(this).drawColor(Color.WHITE)
                }
            },
        )

        val validPdf = minimalPortraitPdfBytes(widthPt = 595, heightPt = 842)
        assertNull(store.lookup("pdf-ok"))
        val stored = store.store("pdf-ok", ThumbnailKind.PDF) { out ->
            out.write(validPdf)
            DomainResult.ok(validPdf.size.toLong())
        }
        assertTrue("pdf store must succeed: $stored", stored is DomainResult.Success)
        val path = (stored as DomainResult.Success).value
        assertEquals(path, store.lookup("pdf-ok"))
        assertEquals(1, rendererInvocations)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        assertEquals(200, bounds.outWidth)
        assertEquals(283, bounds.outHeight)

        // Non-PDF garbage is rejected by header check before ever touching PdfRenderer.
        val notPdf = store.store("pdf-garbage", ThumbnailKind.PDF) { out ->
            out.write("not a pdf at all".toByteArray())
            DomainResult.ok(16L)
        }
        assertTrue(notPdf is DomainResult.Failure)
        assertNull(store.lookup("pdf-garbage"))
        assertEquals("header check must skip PdfRenderer on non-PDF bytes", 1, rendererInvocations)

        // Leading preamble before %PDF- within first 1024 bytes is valid per ISO 32000-1.
        val preamblePdf = ("   \n".toByteArray() + validPdf)
        val storedPreamble = store.store("pdf-preamble", ThumbnailKind.PDF) { out ->
            out.write(preamblePdf)
            DomainResult.ok(preamblePdf.size.toLong())
        }
        assertTrue(storedPreamble is DomainResult.Success)

        // Password-protected PDFs (SecurityException) fail cleanly without leaving cached or temp files.
        val encrypted = store.store("pdf-locked", ThumbnailKind.PDF) { out ->
            val bytes = "%PDF-1.7\n%ENCRYPTED".toByteArray()
            out.write(bytes)
            DomainResult.ok(bytes.size.toLong())
        }
        assertTrue(encrypted is DomainResult.Failure)
        assertNull(store.lookup("pdf-locked"))

        // Corrupt PDFs return Failure without leaving cached files behind.
        val broken = store.store("pdf-corrupt", ThumbnailKind.PDF) { out ->
            val bytes = "%PDF-1.7\n%CORRUPT".toByteArray()
            out.write(bytes)
            DomainResult.ok(bytes.size.toLong())
        }
        assertTrue(broken is DomainResult.Failure)
        assertNull(store.lookup("pdf-corrupt"))

        // No temporary .src-* or .tmp-* files left behind in thumbs directory.
        val thumbsDir = File(context.cacheDir, AndroidThumbnailStore.THUMBS_DIR)
        assertTrue(thumbsDir.listFiles().orEmpty().none { it.name.startsWith(".src-") || it.name.startsWith(".tmp-") })
    }

    @Test
    fun thumbnailsKeepEnoughPixelsOnTheShortSideToFillACell() {
        // A cell crops the picture to fill itself, so the short side is what ends up on screen.
        assertEquals(683 to 512, AndroidThumbnailStore.thumbnailSizeFor(4000, 3000))
        assertEquals(512 to 910, AndroidThumbnailStore.thumbnailSizeFor(3000, 5333))
        // A panorama is capped on its long side, not shrunk to a sliver.
        assertEquals(1536 to 256, AndroidThumbnailStore.thumbnailSizeFor(6000, 1000))
        // A small picture is never blown up, and an A4 page keeps its proportions.
        assertEquals(300 to 200, AndroidThumbnailStore.thumbnailSizeFor(300, 200))
        assertEquals(512 to 725, AndroidThumbnailStore.thumbnailSizeFor(595, 842))
        assertEquals(1 to 1, AndroidThumbnailStore.thumbnailSizeFor(0, 0))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aPhotoThumbnailIsStoredAtThatSizeAndOldSmallOnesAreDropped() = runTest {
        // Thumbnails cached by older versions were 320 px on the long side: they must not be reused.
        val legacy = File(context.cacheDir, "thumbs").apply { mkdirs() }
        File(legacy, "k-old.webp").writeBytes(byteArrayOf(1, 2, 3))
        val store = AndroidThumbnailStore(context, maxCacheBytes = Long.MAX_VALUE)
        val photo = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(Color.rgb(30, 64, 175))
        }
        val png = java.io.ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        val stored = store.store("big") { out ->
            out.write(png)
            DomainResult.ok(png.size.toLong())
        }

        val path = (stored as DomainResult.Success).value
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        assertEquals(683, bounds.outWidth)
        assertEquals(512, bounds.outHeight)
        assertNull(store.lookup("k-old"))
        assertFalse("the old 320 px cache is deleted", legacy.exists())
    }

    /** Builds a valid, minimal single-page PDF 1.4 document with exact byte xref offsets. */
    private fun minimalPortraitPdfBytes(widthPt: Int, heightPt: Int): ByteArray {
        val stream = "0.06 0.72 0.50 rg 20 ${heightPt - 90} ${widthPt - 40} 70 re f\n"
        val objects = listOf(
            "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
            "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $widthPt $heightPt] /Contents 4 0 R >>\nendobj\n",
            "4 0 obj\n<< /Length ${stream.length} >>\nstream\n${stream}endstream\nendobj\n",
        )
        val sb = StringBuilder("%PDF-1.4\n")
        val offsets = ArrayList<Int>(objects.size)
        for (obj in objects) {
            offsets += sb.length
            sb.append(obj)
        }
        val xrefStart = sb.length
        sb.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (off in offsets) {
            sb.append("%010d 00000 n \n".format(off))
        }
        sb.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")
        return sb.toString().toByteArray(Charsets.US_ASCII)
    }

    @Test
    fun uploadNotificationsUseTheUploadIconAndOnlyAppearInBackground() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()
        val shadowNm = shadowOf(nm)

        val ongoing = PortusTransferService.buildOngoingNotification(
            context,
            PortusTransferService.OngoingSummary(
                title = "Subiendo foto.jpg",
                content = "2 MB / 8 MB (25%)",
                progressPercent = 25,
                indeterminate = false,
                activeCount = 1,
                isUploadOnly = true,
            ),
        )
        assertEquals(R.drawable.ic_portus_notif_upload, ongoing.smallIcon.resId)

        val waiting = PortusTransferService.buildOngoingNotification(
            context,
            PortusTransferService.OngoingSummary(activeCount = 1, isWaitingOnly = true),
        )
        assertEquals(R.drawable.ic_portus_notif_retry, waiting.smallIcon.resId)

        val bridge = AndroidTransferBackgroundBridge(context, failureReason = { "" })
        val task = TransferTask(
            id = TransferId("up-1"),
            hostId = HostId("h1"),
            hostName = "nas",
            remotePath = RemotePath.of("/srv/foto.jpg"),
            fileName = "foto.jpg",
            purpose = TransferPurpose.UPLOAD,
            state = TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/foto.jpg"), 10L)),
            createdAtEpochMillis = 1L,
        )
        bridge.setAppInForeground(true)
        bridge.onUploadCompleted(task, RemotePath.of("/srv/foto.jpg"))
        assertEquals(0, shadowNm.allNotifications.size)

        bridge.setAppInForeground(false)
        bridge.onUploadCompleted(task, RemotePath.of("/srv/foto.jpg"))
        assertEquals(1, shadowNm.allNotifications.size)
    }

    @Test
    fun aFailedTransferNotificationSaysWhyInTheAppsOwnWords() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()
        val raw = "java.io.IOException: write failed: ENOSPC (No space left on device)"
        val bridge = AndroidTransferBackgroundBridge(context, failureReason = { "No queda espacio en el móvil." })
        val task = TransferTask(
            id = TransferId("down-1"),
            hostId = HostId("h1"),
            hostName = "nas",
            remotePath = RemotePath.of("/srv/video.mp4"),
            fileName = "video.mp4",
            purpose = TransferPurpose.DOWNLOAD,
            state = TransferState.Failed(SftpError.Unknown(raw)),
            createdAtEpochMillis = 1L,
        )

        bridge.onTransferFailed(task, SftpError.Unknown(raw))

        val shown = shadowOf(nm).allNotifications.single()
        assertEquals("No se pudo descargar video.mp4", shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("No queda espacio en el móvil.", shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    fun aFolderUploadPublishesOneProgressAndOneCompletionNotification() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()
        val bridge = AndroidTransferBackgroundBridge(context, failureReason = { "Error" })
        bridge.setAppInForeground(false)

        val walking = TransferTask(
            id = TransferId("up-dir"),
            hostId = HostId("h1"),
            hostName = "nas",
            remotePath = RemotePath.of("/srv/fotos"),
            fileName = "fotos",
            purpose = TransferPurpose.UPLOAD,
            state = TransferState.Running(bytesTransferred = 512L * 1024, totalBytes = 1024L * 1024, bytesPerSecond = 0L),
            createdAtEpochMillis = 1L,
            folderFiles = FolderFiles(found = 3, done = 1, failed = 0, listed = false),
        )
        bridge.onActiveTransfersChanged(listOf(walking))
        val walkingSummary = PortusTransferService.currentSummary.get()
        assertEquals("Subiendo fotos/", walkingSummary.title)
        assertTrue(walkingSummary.indeterminate)
        assertTrue(walkingSummary.content, walkingSummary.content.contains("1 de 3+ archivos"))

        val listed = walking.copy(folderFiles = FolderFiles(found = 3, done = 2, failed = 0, listed = true))
        bridge.onActiveTransfersChanged(listOf(listed))
        val listedSummary = PortusTransferService.currentSummary.get()
        assertFalse(listedSummary.indeterminate)
        assertEquals(50, listedSummary.progressPercent)
        assertTrue(listedSummary.content, listedSummary.content.contains("2 de 3 archivos"))

        bridge.onActiveTransfersChanged(emptyList())
        val completed = listed.copy(
            state = TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/fotos"), 1024L * 1024)),
            folderFiles = FolderFiles(found = 3, done = 3, failed = 0, listed = true),
        )
        bridge.onUploadCompleted(completed, RemotePath.of("/srv/fotos"))
        val doneNotif = shadowOf(nm).allNotifications.single()
        assertEquals("Carpeta subida", doneNotif.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("fotos/ (3 archivos) → nas:/srv", doneNotif.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }
}
