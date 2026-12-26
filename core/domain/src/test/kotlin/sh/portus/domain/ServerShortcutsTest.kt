package sh.portus.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.outbound.ServerShortcuts
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ServerShortcutsService
import sh.portus.domain.service.SessionCoordinator

@OptIn(ExperimentalCoroutinesApi::class)
class ServerShortcutsTest {

    @Test
    fun `the app icon follows the servers used, renamed and deleted, and each keeps its last folder`() = runTest {
        val clock = FakeClock(1_000L)
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val store = FakeLastSessionStore()
        val srv = RemotePath.of("/srv")
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = {
                FakeSftpSession(initialNodes = listOf(RemotePath.ROOT, srv).associateWith { FakeSftpSession.dirNode(it) })
            },
        )
        val dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler))
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, clock, dispatchers, store)
        val manageHosts = ManageHostsService(hosts, bookmarks, vault, coordinator, SequentialIdGenerator("h"))
        var offered = emptyList<String>()
        val service = ServerShortcutsService(hosts, coordinator, store, ServerShortcuts { servers -> offered = servers.map { it.name } })
        backgroundScope.launch { service.keepUpToDate() }

        suspend fun save(name: String, address: String, id: HostId? = null): HostId {
            val auth = AuthInput.Password("pw".takeIf { id == null })
            val request = SaveHostRequest(existingId = id, name = name, host = address, username = "demo", auth = auth)
            knownHosts.trust(KnownHost(address, 22, engine.serverFingerprint, 1L))
            return (manageHosts.saveHost(request) as DomainResult.Success).value.id
        }

        val nas = save("nas", "192.0.2.1")
        val vps = save("vps", "192.0.2.2")
        coordinator.connect(nas)
        clock.currentMillis = 2_000L
        coordinator.connect(vps)
        runCurrent()
        assertEquals(listOf("vps", "nas"), offered)

        BrowseRemoteService(coordinator).listDirectory(vps, srv)
        runCurrent()
        coordinator.disconnect(vps)
        runCurrent()
        assertEquals(srv, coordinator.lastPathOf(vps), "it is kept after the session ends")

        save("casa", "192.0.2.1", id = nas)
        runCurrent()
        assertEquals(listOf("vps", "casa"), offered)

        manageHosts.deleteHost(vps)
        runCurrent()
        assertEquals(listOf("casa"), offered)
        assertNull(coordinator.lastPathOf(vps), "a deleted server leaves nothing behind")
    }
}
