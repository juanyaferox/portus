package sh.portus.domain

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TreeSize
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.SessionCoordinator

/** «Calcular»: what folders take, with everything inside them, and what is left on the disk. */
class FolderSizeTest {

    private val fs = FakeRemoteFileSystem()
    private lateinit var engine: FakeSftpEngine
    private lateinit var browse: BrowseRemoteService

    private suspend fun TestScope.connect(): HostId {
        for (folder in listOf("/", "/srv", "/srv/fotos", "/srv/fotos/2024", "/srv/fotos/2024/enero", "/srv/vacia")) folder(folder)
        file("/srv/leeme.txt", 10)
        file("/srv/fotos/portada.jpg", 1_000)
        file("/srv/fotos/2024/a.jpg", 20_000)
        file("/srv/fotos/2024/enero/b.jpg", 300_000)

        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler))
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), dispatchers, FakeLastSessionStore())
        browse = BrowseRemoteService(coordinator)
        val saved = ManageHostsService(hosts, bookmarks, vault, coordinator, SequentialIdGenerator())
            .saveHost(SaveHostRequest(name = "nas", host = "nas.example", username = "ana", auth = AuthInput.Password("pw")))
        knownHosts.trust(KnownHost("nas.example", 22, engine.serverFingerprint, 1L))
        return (saved as DomainResult.Success).value.id.also { coordinator.connect(it) }
    }

    private fun folder(path: String) = RemotePath.of(path).let { fs.nodes[it] = FakeSftpSession.dirNode(it) }
    private fun file(path: String, bytes: Long) = RemotePath.of(path).let { fs.nodes[it] = FakeSftpSession.fileNode(it, bytes) }
    private fun linkToFolder(path: String, target: String) = RemotePath.of(path).let {
        fs.nodes[it] = RemoteNode.Symlink(it.name, it, target, isDirectoryTarget = true, 9, PosixPermissions(511), "ana", "ana", 1L)
    }

    private fun nodes(vararg paths: String) = paths.map { fs.nodes.getValue(RemotePath.of(it)) }

    @Test
    fun `A selection takes its files and all there is in its folders, counted as it goes`() = runTest {
        val host = connect()
        val seen = mutableListOf<TreeSize>()

        val total = browse.measure(host, nodes("/srv/leeme.txt", "/srv/fotos", "/srv/vacia")) { seen += it }

        assertEquals(DomainResult.ok(TreeSize(files = 4, bytes = 321_010)), total)
        assertEquals(listOf(10L, 1_010L, 1_010L, 21_010L, 321_010L), seen.map { it.bytes })
    }

    @Test
    fun `Links inside are not followed, but one that is asked for is`() = runTest {
        val host = connect()
        linkToFolder("/srv/fotos/arriba", target = "/srv")
        assertEquals(DomainResult.ok(TreeSize(files = 3, bytes = 321_000)), browse.measure(host, nodes("/srv/fotos")) {})

        linkToFolder("/srv/atajo", target = "/srv/vacia")
        file("/srv/atajo/dentro.txt", 5)
        assertEquals(DomainResult.ok(TreeSize(files = 1, bytes = 5)), browse.measure(host, nodes("/srv/atajo")) {})
    }

    @Test
    fun `What the server will not list is left out and told, and the rest still counts`() = runTest {
        val host = connect()
        fs.unreadable[RemotePath.of("/srv/fotos/2024")] = SftpError.PermissionDenied()
        assertEquals(DomainResult.ok(TreeSize(files = 1, bytes = 1_000, unreadableFolders = 1)), browse.measure(host, nodes("/srv/fotos")) {})
    }

    @Test
    fun `The kernel's folders are left out`() = runTest {
        val host = connect()
        folder("/proc")
        file("/proc/kcore", 140_737_471_590_400)
        assertEquals(DomainResult.ok(TreeSize(files = 4, bytes = 321_010)), browse.measure(host, nodes("/")) {})
    }

    @Test
    fun `A dropped connection starts the count again instead of adding twice`() = runTest {
        val host = connect()
        var drops = 1
        fs.listGate = { path ->
            if (path.name == "enero" && drops-- > 0) engine.lastSession!!.failNextWith = SftpError.Disconnected("pipe broken")
        }
        assertEquals(DomainResult.ok(TreeSize(files = 3, bytes = 321_000)), browse.measure(host, nodes("/srv/fotos")) {})
    }

    @Test
    fun `Cancelling the count lists no more folders`() = runTest {
        val host = connect()
        val listed = mutableListOf<String>()
        fs.listGate = { path ->
            listed += path.name
            if (path.name == "2024") awaitCancellation()
        }
        val counting = launch { browse.measure(host, nodes("/srv/fotos")) {} }
        advanceUntilIdle()
        counting.cancelAndJoin()
        assertEquals(listOf("fotos", "2024"), listed)
    }

    @Test
    fun `The free space is what the server says, and unknown when it says nothing`() = runTest {
        val host = connect()
        assertNull(browse.freeBytes(host, RemotePath.of("/srv")))
        fs.freeBytes = 5_000
        assertEquals(5_000L, browse.freeBytes(host, RemotePath.of("/srv")))
        assertNull(browse.freeBytes(HostId("not-connected"), RemotePath.of("/srv")))
    }
}
