package sh.portus.domain

import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeLocalSourceGateway
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.FolderUpload
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferState
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService

/** «Subir carpeta»: a folder from the phone recreated, whole, inside the folder open on the server. */
class FolderUploadTest {

    private class Harness(testScope: TestScope, maxConcurrent: Int = 3) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem(
            mapOf(
                RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT),
                RemotePath.of("/srv") to FakeSftpSession.dirNode(RemotePath.of("/srv")),
            ),
        )
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        val sources = FakeLocalSourceGateway()
        val service = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = FakeLocalFileGateway(),
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = TestDispatcherProvider(dispatcher),
            maxConcurrentTransfers = maxConcurrent,
            managerScope = scope,
            localSourceGateway = sources,
        )
        var hostId: HostId = HostId("unset")

        suspend fun connect() {
            hostId = (ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
                .saveHost(SaveHostRequest(name = "nas", host = "10.8.0.5", username = "ferox", auth = AuthInput.Password("pw")))
                as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("10.8.0.5", 22, engine.serverFingerprint, 1L))
            assertTrue(coordinator.connect(hostId) is DomainResult.Success)
        }

        fun isFolder(path: String) = fs.nodes[RemotePath.of(path)] is RemoteNode.Directory
        fun contentOf(path: String) = fs.contents[RemotePath.of(path)]
        fun close() = scope.cancel()
    }

    private fun bytes(size: Int, seed: Int) = ByteArray(size) { ((it * seed) and 0xFF).toByte() }

    @Test
    fun `The folder is made under the open one, empty subfolders too, and every file lands in its place`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val a = bytes(3_000, 3)
            val b = bytes(70_000, 5)
            val c = bytes(10, 7)
            h.sources.addFolder(
                "tree:fotos",
                "fotos",
                mapOf("a.jpg" to a, "2026/b.jpg" to b, "2026/dic/c.jpg" to c),
                emptyFolders = listOf("vacia"),
            )

            val started = h.service.uploadFolder(h.hostId, RemotePath.of("/srv"), "tree:fotos")
            val upload = (started as DomainResult.Success).value
            assertEquals(RemotePath.of("/srv/fotos"), upload.remoteFolder)
            assertEquals(3, upload.folders)
            assertEquals(3, upload.files)
            // It hands back its transfers, one per file, so whoever queued them can follow them.
            assertEquals(h.service.tasks.value.map { it.id }.toSet(), upload.transfers.toSet())
            assertEquals(3, upload.transfers.size)
            assertTrue(listOf("/srv/fotos", "/srv/fotos/2026", "/srv/fotos/2026/dic", "/srv/fotos/vacia").all(h::isFolder))

            h.scope.advanceUntilIdle()
            assertTrue(h.service.tasks.value.all { it.state is TransferState.Completed }, "${h.service.tasks.value.map { it.state }}")
            assertArrayEquals(a, h.contentOf("/srv/fotos/a.jpg"))
            assertArrayEquals(b, h.contentOf("/srv/fotos/2026/b.jpg"))
            assertArrayEquals(c, h.contentOf("/srv/fotos/2026/dic/c.jpg"))
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder of that name already there is kept, and the new one gets the next free name`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.nodes[RemotePath.of("/srv/mis.fotos")] = FakeSftpSession.dirNode(RemotePath.of("/srv/mis.fotos"))
            h.fs.nodes[RemotePath.of("/srv/mis.fotos/old.jpg")] = FakeSftpSession.fileNode(RemotePath.of("/srv/mis.fotos/old.jpg"), sizeBytes = 4)
            h.sources.addFolder("tree:mis", "mis.fotos", mapOf("new.jpg" to bytes(20, 3)))

            val started = h.service.uploadFolder(h.hostId, RemotePath.of("/srv"), "tree:mis")
            h.scope.advanceUntilIdle()

            assertEquals(RemotePath.of("/srv/mis.fotos (1)"), (started as DomainResult.Success).value.remoteFolder, "a folder keeps its dot")
            assertTrue(h.contentOf("/srv/mis.fotos (1)/new.jpg") != null)
            assertTrue(RemotePath.of("/srv/mis.fotos/new.jpg") !in h.fs.nodes, "the old folder is not touched")
            assertTrue(RemotePath.of("/srv/mis.fotos/old.jpg") in h.fs.nodes)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Files open one by one as their turn comes, never all at once, and all are closed`() = runTest {
        val h = Harness(this, maxConcurrent = 2)
        try {
            h.connect()
            h.sources.addFolder("tree:many", "many", (1..12).associate { "f$it.bin" to bytes(50_000, it) })

            h.service.uploadFolder(h.hostId, RemotePath.of("/srv"), "tree:many")
            assertEquals(0, h.sources.openCount, "nothing is opened while queuing")

            h.scope.advanceUntilIdle()
            assertEquals(12, h.service.tasks.value.count { it.state is TransferState.Completed })
            assertTrue(h.sources.mostOpenAtOnce <= 2, "at most as many open as run at once: ${h.sources.mostOpenAtOnce}")
            assertEquals(h.sources.openCount, h.sources.closeCount, "every source closed")
        } finally {
            h.close()
        }
    }

    @Test
    fun `A file gone from the phone before its turn fails alone, and the rest arrive`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.sources.addFolder("tree:docs", "docs", mapOf("a.txt" to bytes(10, 1), "b.txt" to bytes(10, 2), "c.txt" to bytes(10, 3)))

            h.service.uploadFolder(h.hostId, RemotePath.of("/srv"), "tree:docs")
            h.sources.remove("tree:docs/b.txt")
            h.scope.advanceUntilIdle()

            val states = h.service.tasks.value.associate { it.fileName to it.state }
            assertTrue(states["b.txt"] is TransferState.Failed, "$states")
            assertTrue(states["a.txt"] is TransferState.Completed && states["c.txt"] is TransferState.Completed, "$states")
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder that can not be read is reported and nothing is made on the server`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val before = h.fs.nodes.keys.toSet()

            val started = h.service.uploadFolder(h.hostId, RemotePath.of("/srv"), "tree:gone")

            assertEquals(DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE)), started)
            assertEquals(before, h.fs.nodes.keys.toSet())
            assertTrue(h.service.tasks.value.isEmpty())
        } finally {
            h.close()
        }
    }
}
