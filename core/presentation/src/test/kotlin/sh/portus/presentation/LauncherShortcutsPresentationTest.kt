package sh.portus.presentation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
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
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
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
    fun `a server asked for from the app icon opens its last folder, whatever the last session was`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val clock = FakeClock(1_000L)
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val lastSession = FakeLastSessionStore()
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
        )
        val manageHosts = ManageHostsService(
            hostRepository = hosts,
            bookmarkRepository = bookmarks,
            secretVault = vault,
            sessionCoordinator = coordinator,
            idGenerator = SequentialIdGenerator("h"),
        )
        val manageSessions = ManageSessionsService(coordinator)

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

        // The last session comes back as in any launch, but the explorer opens on the one asked for.
        store.dispatch(HostsIntent.AppEntered)
        store.dispatch(HostsIntent.OpenFromShortcut(h2.value))
        scope.advanceUntilIdle()

        assertEquals(RemotePath.of("/srv/logs"), manageSessions.observeSessions().value[h2]?.currentPath)
        assertEquals(listOf<HostsEffect>(HostsEffect.NavigateToBrowser(h2.value)), effects)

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
