package sh.portus.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
import sh.portus.domain.contract.FakeServerShortcuts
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
import sh.portus.domain.port.outbound.ServerShortcutEntry
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.SessionCoordinator

@OptIn(ExperimentalCoroutinesApi::class)
class ServerShortcutsTest {

    @Test
    fun `Shortcuts publish up to four most recently connected servers and update on rename, color change and delete`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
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
        val browse = BrowseRemoteService(coordinator)

        suspend fun addHost(name: String, host: String, accent: String = "emerald"): HostId {
            val saved = manageHosts.saveHost(
                SaveHostRequest(
                    name = name,
                    host = host,
                    username = "demo",
                    auth = AuthInput.Password("pw"),
                    accentColorKey = accent,
                ),
            ) as DomainResult.Success
            knownHosts.trust(KnownHost(host, 22, engine.serverFingerprint, 1L))
            return saved.value.id
        }

        val h1 = addHost("Alpha", "192.0.2.1", "emerald")
        val h2 = addHost("Beta", "192.0.2.2", "sky")
        val h3 = addHost("Gamma", "192.0.2.3", "amber")
        val h4 = addHost("Delta", "192.0.2.4", "emerald")
        val h5 = addHost("Epsilon", "192.0.2.5", "sky")

        // Never-connected hosts do not appear yet.
        assertEquals(emptyList<ServerShortcutEntry>(), shortcuts.current)

        // Connect in order h1..h5; only the 4 most recent stay published, newest first.
        listOf(h1, h2, h3, h4, h5).forEachIndexed { idx, id ->
            clock.currentMillis = (idx + 1) * 1_000L
            assertEquals(true, coordinator.connect(id).isSuccess)
        }
        assertEquals(
            listOf(
                ServerShortcutEntry(h5, "Epsilon", "sky"),
                ServerShortcutEntry(h4, "Delta", "emerald"),
                ServerShortcutEntry(h3, "Gamma", "amber"),
                ServerShortcutEntry(h2, "Beta", "sky"),
            ),
            shortcuts.current,
        )

        // Browsing records the last folder even after disconnecting.
        assertEquals(true, browse.listDirectory(h5, RemotePath.of("/srv")).isSuccess)
        coordinator.disconnect(h5)
        assertEquals(RemotePath.of("/srv"), coordinator.lastPathOf(h5))

        // Renaming and changing accent updates the published shortcut in place.
        manageHosts.saveHost(
            SaveHostRequest(
                existingId = h4,
                name = "NAS Casa",
                host = "192.0.2.4",
                username = "demo",
                auth = AuthInput.Password(null),
                accentColorKey = "amber",
            ),
        )
        assertEquals(
            listOf(
                ServerShortcutEntry(h5, "Epsilon", "sky"),
                ServerShortcutEntry(h4, "NAS Casa", "amber"),
                ServerShortcutEntry(h3, "Gamma", "amber"),
                ServerShortcutEntry(h2, "Beta", "sky"),
            ),
            shortcuts.current,
        )

        // Deleting a host disables its pinned shortcut, clears its remembered path, and backfills h1.
        manageHosts.deleteHost(h5)
        assertEquals(listOf(h5), shortcuts.disabledDeleted)
        assertNull(coordinator.lastPathOf(h5))
        assertEquals(
            listOf(
                ServerShortcutEntry(h4, "NAS Casa", "amber"),
                ServerShortcutEntry(h3, "Gamma", "amber"),
                ServerShortcutEntry(h2, "Beta", "sky"),
                ServerShortcutEntry(h1, "Alpha", "emerald"),
            ),
            shortcuts.current,
        )
    }
}
