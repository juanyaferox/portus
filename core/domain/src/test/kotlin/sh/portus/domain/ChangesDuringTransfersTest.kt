package sh.portus.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.BusyItem
import sh.portus.domain.model.DeleteReport
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.PasteReport
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.RetryReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.SessionCoordinator

/** What a transfer still under way is using can not be deleted, renamed or moved until it is cancelled. */
class ChangesDuringTransfersTest {

    private class Harness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val fs = FakeRemoteFileSystem(
            listOf("/", "/srv", "/srv/fotos", "/srv/fotos/2026", "/srv/fotos-viejas", "/srv/docs", "/srv/otros")
                .map { RemotePath.of(it) }.associateWith { FakeSftpSession.dirNode(it) },
        ).apply { putFile(RemotePath.of("/srv/video.mp4"), ByteArray(10)) }
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        val transfers = MutableStateFlow<List<TransferTask>>(emptyList())
        val mutate = MutateRemoteNodeService(coordinator, hosts, transfers)
        var hostId: HostId = HostId("unset")

        suspend fun connect() {
            hostId = (ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
                .saveHost(SaveHostRequest(name = "nas", host = "192.0.2.5", username = "ferox", auth = AuthInput.Password("pw")))
                as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.5", 22, engine.serverFingerprint, 1L))
            assertTrue(coordinator.connect(hostId) is DomainResult.Success)
        }

        fun transfer(
            path: String,
            purpose: TransferPurpose,
            state: TransferState = TransferState.Running(1L, 10L, 1L),
            wholeFolder: Boolean = false,
            host: HostId = hostId,
        ) {
            transfers.value = listOf(
                TransferTask(
                    id = TransferId("tx"),
                    hostId = host,
                    hostName = "nas",
                    remotePath = RemotePath.of(path),
                    fileName = path.substringAfterLast('/'),
                    purpose = purpose,
                    state = state,
                    createdAtEpochMillis = 0L,
                    isArchive = wholeFolder && purpose == TransferPurpose.DOWNLOAD,
                    folderFiles = if (wholeFolder && purpose == TransferPurpose.UPLOAD) FolderFiles() else null,
                ),
            )
        }

        suspend fun delete(vararg paths: String) = mutate.deleteAll(hostId, paths.map { RemotePath.of(it) })

        /** Checks that deleting [paths] is refused because of [busy] and that the server is left alone. */
        suspend fun assertRefused(vararg paths: String, busy: List<BusyItem>) {
            val before = fs.nodes.keys.toList()
            assertEquals(DeleteReport(emptyList(), SftpError.TransferInProgress(busy)), delete(*paths), "${transfers.value}")
            assertEquals(before, fs.nodes.keys.toList())
        }

        suspend fun assertDeleted(vararg paths: String) {
            assertEquals(DeleteReport(paths.map { RemotePath.of(it) }), delete(*paths), "${transfers.value}")
        }
    }

    private val upload = TransferPurpose.UPLOAD
    private val download = TransferPurpose.DOWNLOAD

    @Test
    fun `A folder going up or down whole can not be deleted, nor anything inside it, nor what holds it`() = runTest {
        val h = Harness(this)
        h.connect()
        for (purpose in listOf(upload, download)) {
            h.transfer("/srv/fotos", purpose, wholeFolder = true)
            h.assertRefused("/srv/fotos", busy = listOf(BusyItem("fotos", purpose == upload)))
            h.assertRefused("/srv/fotos/2026", busy = listOf(BusyItem("2026", purpose == upload)))
            h.assertRefused("/srv", busy = listOf(BusyItem("srv", purpose == upload)))
        }
    }

    @Test
    fun `A file going up or down blocks itself and the folders that hold it, and nothing else`() = runTest {
        val h = Harness(this)
        h.connect()
        h.transfer("/srv/video.mp4", download)
        h.assertRefused("/srv/video.mp4", busy = listOf(BusyItem("video.mp4", isUpload = false)))

        h.transfer("/srv/fotos/2026/a.jpg", upload)
        h.assertRefused("/srv/fotos", busy = listOf(BusyItem("fotos", isUpload = true)))
        h.assertDeleted("/srv/docs", "/srv/video.mp4")
    }

    @Test
    fun `One busy item among several stops them all, and every busy one is named`() = runTest {
        val h = Harness(this)
        h.connect()
        h.transfer("/srv/fotos", upload, wholeFolder = true)
        h.assertRefused("/srv/docs", "/srv/fotos", "/srv/otros", busy = listOf(BusyItem("fotos", isUpload = true)))

        val uploading = h.transfers.value
        h.transfer("/srv/video.mp4", download)
        h.transfers.value += uploading
        h.assertRefused(
            "/srv/docs", "/srv/fotos", "/srv/video.mp4",
            busy = listOf(BusyItem("fotos", isUpload = true), BusyItem("video.mp4", isUpload = false)),
        )
    }

    @Test
    fun `A name that only starts the same is another folder`() = runTest {
        val h = Harness(this)
        h.connect()
        h.transfer("/srv/fotos", upload, wholeFolder = true)
        h.assertDeleted("/srv/fotos-viejas")

        h.fs.nodes[RemotePath.of("/srv/fot")] = FakeSftpSession.dirNode(RemotePath.of("/srv/fot"))
        h.assertDeleted("/srv/fot")
    }

    @Test
    fun `A transfer blocks for as long as it has work left, waiting and paused included`() = runTest {
        val h = Harness(this)
        h.connect()
        val live = listOf(
            TransferState.Queued,
            TransferState.Preparing(3, 100L),
            TransferState.Running(1L, 10L, 1L),
            TransferState.Retrying(1, 8, 0L, RetryReason.CONNECTION_LOST, 1L, 10L),
            TransferState.Retrying(1, 8, 0L, RetryReason.WAITING_FOR_NETWORK, 1L, 10L),
            TransferState.Paused(1L, 10L),
        )
        for (state in live) {
            h.transfer("/srv/fotos", upload, state, wholeFolder = true)
            h.assertRefused("/srv/fotos", busy = listOf(BusyItem("fotos", isUpload = true)))
        }
    }

    @Test
    fun `A transfer that ended, one of another server and a preview do not block`() = runTest {
        val over = listOf(
            TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/fotos"), 10L)),
            TransferState.Failed(SftpError.Unknown("x")),
            TransferState.Cancelled,
        )
        for (state in over) {
            val h = Harness(this)
            h.connect()
            h.transfer("/srv/fotos", upload, state, wholeFolder = true)
            h.assertDeleted("/srv/fotos")
        }
        val h = Harness(this)
        h.connect()
        h.transfer("/srv/fotos", upload, wholeFolder = true, host = HostId("other"))
        h.assertDeleted("/srv/fotos")
        h.transfer("/srv/video.mp4", TransferPurpose.OPEN_PREVIEW)
        h.assertDeleted("/srv/video.mp4")
    }

    @Test
    fun `What a transfer is using can not be renamed or moved either`() = runTest {
        val h = Harness(this)
        h.connect()
        h.transfer("/srv/fotos/2026", download, wholeFolder = true)
        val before = h.fs.nodes.keys.toList()
        val refused = SftpError.TransferInProgress(listOf(BusyItem("fotos", isUpload = false)))
        val fotos = RemotePath.of("/srv/fotos")
        val docs = RemotePath.of("/srv/docs")

        val otros = RemotePath.of("/srv/otros")
        assertEquals(DomainResult.err(refused), h.mutate.rename(h.hostId, fotos, "album"))
        assertEquals(DomainResult.err(refused), h.mutate.findPasteConflicts(h.hostId, listOf(docs, fotos), otros, moving = true))
        assertEquals(PasteReport(emptyList(), refused), h.mutate.moveAll(h.hostId, listOf(docs, fotos), otros))
        assertEquals(before, h.fs.nodes.keys.toList())

        h.transfers.value = emptyList()
        assertEquals(PasteReport(listOf(docs, fotos)), h.mutate.moveAll(h.hostId, listOf(docs, fotos), otros))
    }
}
