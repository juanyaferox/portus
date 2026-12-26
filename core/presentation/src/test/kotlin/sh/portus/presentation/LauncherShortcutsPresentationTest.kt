package sh.portus.presentation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeServerShortcuts
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManageSessionsService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.hosts.HostsEffect
import sh.portus.presentation.hosts.HostsIntent
import sh.portus.presentation.hosts.HostsStore

@OptIn(ExperimentalCoroutinesApi::class)
class LauncherShortcutsPresentationTest {

    @Test
    fun `Shortcut connects to host last folder, wins over last session, and deleted host reports missing`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val clock = FakeClock(1_000L)
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val lastSession = FakeLastSessionStore()
        val shortcuts = FakeServerShortcuts()
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = {
                FakeSftpSession(
                    initialNodes = mapOf(
                        RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT),
                        RemotePath.of("/srv") to FakeSftpSession.dirNode(RemotePath.of("/srv")),
                        RemotePath.of("/srv/logs") to FakeSftpSession.dirNode(RemotePath.of("/srv/logs")),
                    ),
                )
            },
        )
        val coordinator = SessionCoordinator(
            sftpEngine = engine,
            hostRepository = hosts,
            knownHostRepository = knownHosts,
            secretVault = vault,
            clock = clock,
            dispatchers = TestDispatcherProvider(dispatcher),
            lastSessionStore = lastSession,
            serverShortcuts = shortcuts,
        )
        val manageHosts = ManageHostsService(
            hostRepository = hosts,
            bookmarkRepository = bookmarks,
            secretVault = vault,
            sessionCoordinator = coordinator,
            idGenerator = SequentialIdGenerator("h"),
            serverShortcuts = shortcuts,
            lastSessionStore = lastSession,
        )
        val manageSessions = ManageSessionsService(coordinator)
        val browse = BrowseRemoteService(coordinator)

        val h1 = (manageHosts.saveHost(
            SaveHostRequest(name = "Primero", host = "192.0.2.1", username = "demo", auth = AuthInput.Password("pw")),
        ) as DomainResult.Success).value.id
        val h2 = (manageHosts.saveHost(
            SaveHostRequest(name = "Segundo", host = "192.0.2.2", username = "demo", auth = AuthInput.Password("pw")),
        ) as DomainResult.Success).value.id
        knownHosts.trust(KnownHost("192.0.2.1", 22, engine.serverFingerprint, 1L))
        knownHosts.trust(KnownHost("192.0.2.2", 22, engine.serverFingerprint, 1L))

        // Simulate previous run: h2 visited /srv/logs, then h1 was left as the open last session.
        lastSession.recordPath(h2, RemotePath.of("/srv/logs"))
        lastSession.update { LastSession(h1, LastSessionState.OPEN) }

        val store = HostsStore(manageHosts, manageSessions, scope)
        val effects = mutableListOf<HostsEffect>()
        scope.launch { store.effects.collect { effects += it } }
        scope.advanceUntilIdle()

        // Launch via shortcut for h2: last-session auto-resume of h1 must not run.
        store.dispatch(HostsIntent.AppEnteredForShortcut)
        store.dispatch(HostsIntent.OpenFromShortcut(h2.value))
        scope.advanceUntilIdle()

        assertFalse(manageSessions.observeSessions().value.containsKey(h1), "Last session h1 must not auto-resume")
        assertEquals(RemotePath.of("/srv/logs"), manageSessions.observeSessions().value[h2]?.currentPath)
        assertTrue(effects.contains(HostsEffect.NavigateToBrowser(h2.value)))

        // Visiting another folder updates the remembered path for the next cold start.
        assertTrue(browse.listDirectory(h2, RemotePath.of("/srv")).isSuccess)
        assertEquals(RemotePath.of("/srv"), manageSessions.lastPathOf(h2))

        // Stale pinned shortcut for a deleted host reports HOST_MISSING.
        effects.clear()
        store.dispatch(HostsIntent.OpenFromShortcut("deleted-host"))
        scope.advanceUntilIdle()
        assertEquals(
            listOf(HostsEffect.ShowMessage(UiMessage.ConnectionError(ErrorKind.HOST_MISSING))),
            effects,
        )

        scope.cancel()
    }
}
