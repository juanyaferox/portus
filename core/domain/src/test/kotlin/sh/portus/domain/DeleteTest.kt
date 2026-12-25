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
import sh.portus.domain.model.DeleteReport
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.SessionCoordinator

/** «Eliminar»: what is gone from the server when it ends, whatever happened on the way. */
class DeleteTest {

    private class Harness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val fs = FakeRemoteFileSystem(
            listOf("/", "/srv", "/srv/a", "/srv/a/dentro", "/srv/b", "/srv/c")
                .map { RemotePath.of(it) }.associateWith { FakeSftpSession.dirNode(it) },
        )
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        val mutate = MutateRemoteNodeService(coordinator, hosts, MutableStateFlow(emptyList()))
        var hostId: HostId = HostId("unset")

        suspend fun connect() {
            hostId = (ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
                .saveHost(SaveHostRequest(name = "nas", host = "192.0.2.5", username = "ferox", auth = AuthInput.Password("pw")))
                as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.5", 22, engine.serverFingerprint, 1L))
            assertTrue(coordinator.connect(hostId) is DomainResult.Success)
        }

        /** The server answers the deletion of [path] with [error]. */
        fun failDeleting(path: String, error: SftpError) {
            var pending = true
            fs.deleteGate = { deleting ->
                if (pending && deleting == RemotePath.of(path)) {
                    pending = false
                    engine.lastSession!!.failNextWith = error
                }
            }
        }

        suspend fun delete(vararg names: String) = mutate.deleteAll(hostId, paths(*names))
        fun paths(vararg names: String) = names.map { RemotePath.of("/srv/$it") }
        fun left() = fs.nodes.keys.filter { it.parent() == RemotePath.of("/srv") && it != RemotePath.of("/srv") }.map { it.name }
    }

    @Test
    fun `What is no longer there counts as deleted, and the rest goes too`() = runTest {
        val h = Harness(this)
        h.connect()
        assertEquals(DeleteReport(h.paths("a", "b")), h.delete("a", "b"))

        assertEquals(DeleteReport(h.paths("a", "b", "c")), h.delete("a", "b", "c"))
        assertEquals(emptyList<String>(), h.left())
    }

    @Test
    fun `A refusal half way tells what was deleted before it and why the rest is still there`() = runTest {
        val h = Harness(this)
        h.connect()
        val denied = SftpError.PermissionDenied(RemotePath.of("/srv/b"))
        h.failDeleting("/srv/b", denied)

        assertEquals(DeleteReport(h.paths("a"), denied), h.delete("a", "b", "c"))
        assertEquals(listOf("b", "c"), h.left())
    }

    @Test
    fun `A refusal of the first one leaves everything there`() = runTest {
        val h = Harness(this)
        h.connect()
        val denied = SftpError.PermissionDenied(RemotePath.of("/srv/a"))
        h.failDeleting("/srv/a", denied)

        assertEquals(DeleteReport(emptyList(), denied), h.delete("a", "b"))
        assertEquals(listOf("a", "b", "c"), h.left())
    }

    @Test
    fun `A link dropped half way carries on after reconnecting, counting what had gone already`() = runTest {
        val h = Harness(this)
        h.connect()
        h.failDeleting("/srv/b", SftpError.Disconnected("connection reset"))

        assertEquals(DeleteReport(h.paths("a", "b", "c")), h.delete("a", "b", "c"))
        assertEquals(emptyList<String>(), h.left())
        assertEquals(2, h.engine.connectCalls)
    }

    @Test
    fun `A link lost for good half way still tells what had been deleted`() = runTest {
        val h = Harness(this)
        h.connect()
        h.failDeleting("/srv/b", SftpError.Disconnected("connection reset"))
        h.engine.reachable = false

        assertEquals(DeleteReport(h.paths("a"), SftpError.Unreachable("192.0.2.5", 22)), h.delete("a", "b", "c"))
        assertEquals(listOf("b", "c"), h.left())
    }
}
