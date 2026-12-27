package sh.portus.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.SessionCoordinator

/** «Archivo vacío»: a new empty file in the folder, named by the user. */
class CreateFileTest {

    @Test
    fun `An empty file is created in the folder, and never over one that is there`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val nodes = linkedMapOf(
            RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT),
            RemotePath.of("/srv") to FakeSftpSession.dirNode(RemotePath.of("/srv")),
            RemotePath.of("/srv/README.md") to FakeSftpSession.fileNode(RemotePath.of("/srv/README.md"), sizeBytes = 120),
        )
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), nodes) })
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        val manageHosts = ManageHostsService(hosts, bookmarks, vault, coordinator, SequentialIdGenerator())
        val mutate = MutateRemoteNodeService(coordinator, hosts, MutableStateFlow(emptyList()))
        val id = (manageHosts.saveHost(
            SaveHostRequest(name = "nas", host = "10.8.0.5", username = "ferox", auth = AuthInput.Password("pw")),
        ) as DomainResult.Success).value.id
        knownHosts.trust(KnownHost("10.8.0.5", 22, engine.serverFingerprint, 1L))
        coordinator.connect(id)
        val srv = RemotePath.of("/srv")

        assertEquals(DomainResult.ok(RemotePath.of("/srv/.env")), mutate.createFile(id, srv, "  .env  "), "trimmed, dotfiles allowed")
        val made = engine.lastSession!!.nodes[RemotePath.of("/srv/.env")]
        assertTrue(made is RemoteNode.File && made.sizeBytes == 0L, "an empty file: $made")

        assertEquals(DomainResult.err(SftpError.AlreadyExists(RemotePath.of("/srv/README.md"))), mutate.createFile(id, srv, "README.md"))
        assertEquals(120L, engine.lastSession!!.nodes[RemotePath.of("/srv/README.md")]!!.sizeBytes, "left as it was")

        listOf("", "   ", "a/b", ".", "..").forEach { bad ->
            assertEquals(DomainResult.err(SftpError.InvalidPath(bad)), mutate.createFile(id, srv, bad), "«$bad» is no name")
        }
    }
}
