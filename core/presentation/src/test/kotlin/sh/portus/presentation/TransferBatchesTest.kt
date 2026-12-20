package sh.portus.presentation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.toUiMessage
import sh.portus.presentation.transfers.TransferBatches

/**
 * What the user is told about the transfers one action queued: nothing while they run (a big
 * download excepted) and one notice when the last of them ends.
 */
class TransferBatchesTest {

    private val tasks = MutableStateFlow<List<TransferTask>>(emptyList())
    private val said = mutableListOf<UiMessage>()

    private val mb = 1024L * 1024L
    private val done = TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/x"), 1))
    private fun running(bytes: Long, total: Long) = TransferState.Running(bytes, total, bytesPerSecond = mb)

    private fun task(
        id: String,
        name: String,
        purpose: TransferPurpose = TransferPurpose.DOWNLOAD,
        size: Long = 1_000,
        archive: Boolean = false,
        folderFiles: FolderFiles? = null,
    ) = TransferTask(
        id = TransferId(id),
        hostId = HostId("h"),
        hostName = "nas-casa",
        remotePath = RemotePath.of("/srv/" + if (archive) name.removeSuffix(".zip") else name),
        fileName = name,
        purpose = purpose,
        state = TransferState.Queued,
        createdAtEpochMillis = 0L,
        sizeHintBytes = if (archive || folderFiles != null) -1L else size,
        isArchive = archive,
        folderFiles = folderFiles,
    )

    private fun queue(vararg queued: TransferTask) {
        tasks.value = queued.toList() + tasks.value
    }

    private fun ids(vararg id: String) = id.map(::TransferId)

    private fun TestScope.set(id: String, state: TransferState, folderFiles: FolderFiles? = null) {
        tasks.value = tasks.value.map {
            if (it.id.value == id) it.copy(state = state, folderFiles = folderFiles ?: it.folderFiles) else it
        }
        runCurrent()
    }

    private fun TestScope.batches() = TransferBatches(tasks, backgroundScope)

    // --- Uploads: never a word until they end ---

    @Test
    fun `Uploads say nothing while they run and once, when the last ends, that they arrived`() = runTest {
        queue(task("1", "a.jpg", TransferPurpose.UPLOAD), task("2", "b.jpg", TransferPurpose.UPLOAD))
        batches().followUploads(ids("1", "2"), destination = "/srv/fotos") { said += it }
        runCurrent()
        set("1", running(10, 100))
        set("1", done)
        set("2", running(50, 100))
        assertEquals(emptyList<UiMessage>(), said)

        set("2", done)
        assertEquals(listOf(UiMessage.TransfersFinished(isUpload = true, done = 2, failed = 0, destination = "/srv/fotos")), said)

        // Others coming and going later are not this batch's business.
        queue(task("3", "c.jpg", TransferPurpose.UPLOAD))
        set("3", done)
        assertEquals(1, said.size)
    }

    @Test
    fun `A single upload is named, and even a huge one says nothing until it is done`() = runTest {
        queue(task("1", "movie.mkv", TransferPurpose.UPLOAD, size = 4_000 * mb))
        batches().followUploads(ids("1"), destination = "/srv") { said += it }
        runCurrent()
        set("1", running(2_000 * mb, 4_000 * mb))
        assertEquals(emptyList<UiMessage>(), said)

        set("1", done)
        assertEquals(listOf(UiMessage.TransfersFinished(isUpload = true, done = 1, failed = 0, destination = "/srv", name = "movie.mkv")), said)
    }

    @Test
    fun `A phone folder is told as the folder, using its file count`() = runTest {
        queue(task("1", "fotos", TransferPurpose.UPLOAD, folderFiles = FolderFiles()))
        batches().followUploads(ids("1"), destination = "/srv", folderName = "fotos") { said += it }
        set("1", done, FolderFiles(found = 2, done = 2, failed = 0, listed = true))
        assertEquals(
            listOf(UiMessage.TransfersFinished(isUpload = true, done = 2, failed = 0, destination = "/srv", name = "fotos", isFolder = true)),
            said,
        )
    }

    @Test
    fun `An empty phone folder says it was created, and partial failures report file counts`() = runTest {
        queue(task("1", "vacia", TransferPurpose.UPLOAD, folderFiles = FolderFiles()))
        batches().followUploads(ids("1"), destination = "/srv", folderName = "vacia") { said += it }
        set("1", done, FolderFiles(found = 0, done = 0, failed = 0, listed = true))
        assertEquals(listOf<UiMessage>(UiMessage.FolderCreated("vacia")), said)

        said.clear()
        queue(task("2", "fotos", TransferPurpose.UPLOAD, folderFiles = FolderFiles()))
        batches().followUploads(ids("2"), destination = "/srv", folderName = "fotos") { said += it }
        set("2", TransferState.Failed(SftpError.Disconnected()), FolderFiles(found = 12, done = 10, failed = 2, listed = true))
        assertEquals(
            listOf<UiMessage>(UiMessage.TransfersFinished(isUpload = true, done = 10, failed = 2, destination = "/srv", name = "fotos", isFolder = true)),
            said,
        )
    }

    @Test
    fun `Uploads skipped because the name was taken are told with the ones that arrived`() = runTest {
        queue(task("1", "new.txt", TransferPurpose.UPLOAD))
        batches().followUploads(ids("1"), destination = "/srv", skipped = 2) { said += it }
        set("1", done)
        assertEquals(
            listOf(UiMessage.TransfersFinished(isUpload = true, done = 1, failed = 0, destination = "/srv", name = "new.txt", skipped = 2)),
            said,
        )
    }

    @Test
    fun `What the user cancelled counts for nothing, and with everything cancelled nothing is said`() = runTest {
        queue(task("1", "a.jpg", TransferPurpose.UPLOAD), task("2", "b.jpg", TransferPurpose.UPLOAD))
        batches().followUploads(ids("1", "2"), destination = "/srv") { said += it }
        set("1", TransferState.Cancelled)
        set("2", done)
        assertEquals(listOf(UiMessage.TransfersFinished(isUpload = true, done = 1, failed = 0, destination = "/srv", name = "b.jpg")), said)

        said.clear()
        queue(task("3", "c.jpg", TransferPurpose.UPLOAD))
        batches().followUploads(ids("3"), destination = "/srv") { said += it }
        set("3", TransferState.Cancelled)
        assertEquals(emptyList<UiMessage>(), said)
    }

    @Test
    fun `Some failing says how many arrived and how many did not`() = runTest {
        queue(task("1", "a.jpg", TransferPurpose.UPLOAD), task("2", "b.jpg", TransferPurpose.UPLOAD), task("3", "c.jpg", TransferPurpose.UPLOAD))
        batches().followUploads(ids("1", "2", "3"), destination = "/srv") { said += it }
        set("1", done)
        set("2", TransferState.Failed(SftpError.Disconnected()))
        set("3", done)
        assertEquals(listOf(UiMessage.TransfersFinished(isUpload = true, done = 2, failed = 1, destination = "/srv")), said)
    }

    @Test
    fun `A lone transfer that fails says why, in the error's own words`() = runTest {
        val error = SftpError.PermissionDenied(RemotePath.of("/srv/a.jpg"))
        queue(task("1", "a.jpg", TransferPurpose.UPLOAD))
        batches().followUploads(ids("1"), destination = "/srv") { said += it }
        set("1", TransferState.Failed(error))
        assertEquals(listOf<UiMessage>(error.toUiMessage()), said)
    }

    // --- Downloads: light ones only when done, big ones also while they run ---

    @Test
    fun `A light download only says it is done`() = runTest {
        queue(task("1", "app.log", size = 2 * mb))
        batches().followDownloads(ids("1"), destination = "Descargas/Portus") { said += it }
        runCurrent()
        set("1", running(1 * mb, 2 * mb))
        assertEquals(emptyList<UiMessage>(), said)

        set("1", done)
        assertEquals(
            listOf(UiMessage.TransfersFinished(isUpload = false, done = 1, failed = 0, destination = "Descargas/Portus", name = "app.log")),
            said,
        )
    }

    @Test
    fun `A big file says at once that it is under way, then that it is done`() = runTest {
        queue(task("1", "movie.mkv", size = 60 * mb))
        batches().followDownloads(ids("1"), destination = "Descargas/Portus") { said += it }
        runCurrent()
        assertEquals(
            listOf(UiMessage.DownloadUnderway(name = "movie.mkv", isFolder = false, files = 1, folders = 0, destination = "Descargas/Portus")),
            said,
        )
        set("1", running(30 * mb, 60 * mb))
        assertEquals(1, said.size, "said once")

        set("1", done)
        assertEquals(
            UiMessage.TransfersFinished(isUpload = false, done = 1, failed = 0, destination = "Descargas/Portus", name = "movie.mkv"),
            said.last(),
        )
        assertEquals(2, said.size)
    }

    @Test
    fun `A folder's zip says it is under way once its listing turns out big, and only once`() = runTest {
        queue(task("1", "conf.d.zip", archive = true))
        batches().followDownloads(ids("1"), destination = "Descargas/Portus") { said += it }
        runCurrent()
        set("1", TransferState.Preparing(itemsFound = 10, bytesFound = 1 * mb))
        assertEquals(emptyList<UiMessage>(), said, "its size is not known yet, and so far it is light")

        set("1", TransferState.Preparing(itemsFound = 200, bytesFound = 55 * mb))
        set("1", TransferState.Preparing(itemsFound = 300, bytesFound = 80 * mb))
        set("1", running(10 * mb, 80 * mb))
        assertEquals(
            listOf(UiMessage.DownloadUnderway(name = "conf.d", isFolder = true, files = 0, folders = 1, destination = "Descargas/Portus")),
            said,
        )

        set("1", done)
        assertEquals(
            UiMessage.TransfersFinished(isUpload = false, done = 1, failed = 0, destination = "Descargas/Portus", name = "conf.d.zip"),
            said.last(),
        )
    }

    @Test
    fun `A folder of very many small files counts as big too`() = runTest {
        queue(task("1", "node_modules.zip", archive = true))
        batches().followDownloads(ids("1"), destination = "Descargas/Portus") { said += it }
        set("1", TransferState.Preparing(itemsFound = 1_000, bytesFound = 5 * mb))
        assertEquals(
            listOf(UiMessage.DownloadUnderway(name = "node_modules", isFolder = true, files = 0, folders = 1, destination = "Descargas/Portus")),
            said,
        )
    }

    @Test
    fun `A light folder only says it is done`() = runTest {
        queue(task("1", "conf.d.zip", archive = true))
        batches().followDownloads(ids("1"), destination = "Descargas/Portus") { said += it }
        set("1", TransferState.Preparing(itemsFound = 12, bytesFound = 40_000))
        set("1", running(20_000, 40_000))
        set("1", done)
        assertEquals(
            listOf(UiMessage.TransfersFinished(isUpload = false, done = 1, failed = 0, destination = "Descargas/Portus", name = "conf.d.zip")),
            said,
        )
    }

    @Test
    fun `Light files that add up to a lot are big together`() = runTest {
        queue(task("1", "a.bin", size = 20 * mb), task("2", "b.bin", size = 20 * mb), task("3", "c.zip", archive = true))
        batches().followDownloads(ids("1", "2", "3"), destination = "Descargas/Portus") { said += it }
        runCurrent()
        assertEquals(emptyList<UiMessage>(), said, "40 MB so far")

        set("3", TransferState.Preparing(itemsFound = 3, bytesFound = 15 * mb))
        assertEquals(
            listOf(UiMessage.DownloadUnderway(name = null, isFolder = false, files = 2, folders = 1, destination = "Descargas/Portus")),
            said,
        )
        set("1", done)
        set("2", done)
        set("3", done)
        assertEquals(UiMessage.TransfersFinished(isUpload = false, done = 3, failed = 0, destination = "Descargas/Portus"), said.last())
    }
}
