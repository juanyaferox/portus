package sh.portus.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.SftpEngineContractSuite
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.ActiveSessionInfo
import sh.portus.domain.model.ChmodReport
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DeleteReport
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.PasteReport
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.map
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManageSessionsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.SessionCoordinator

class SessionCoordinatorAndUseCasesTest {

    @Test
    fun `TOFU flow prompts on unknown key, connects after trust, and blocks on changed key`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bookmarks = FakeBookmarkRepository()
        val hostRepo = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val clock = FakeClock(10_000L)
        val engine = FakeSftpEngine(
            serverFingerprint = HostKeyFingerprint("ssh-ed25519", "SHA256:hostKeyA"),
            expectedPassword = "linux-password",
            sessionFactory = { FakeSftpSession(homePath = RemotePath.of("/home/ferox")) },
        )
        val coordinator = SessionCoordinator(
            sftpEngine = engine,
            hostRepository = hostRepo,
            knownHostRepository = knownHosts,
            secretVault = vault,
            clock = clock,
            dispatchers = TestDispatcherProvider(dispatcher),
            lastSessionStore = FakeLastSessionStore(),
        )
        val manageHosts = ManageHostsService(hostRepo, bookmarks, vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)

        val saved = manageHosts.saveHost(
            SaveHostRequest(
                name = "prod-eu-01",
                host = "10.8.0.14",
                port = 22,
                username = "ferox",
                auth = AuthInput.Password("linux-password"),
            ),
        )
        val profile = (saved as DomainResult.Success).value

        // First connect -> HostKeyUnknown
        val firstAttempt = manageSessions.connect(profile.id)
        assertTrue(firstAttempt is DomainResult.Failure)
        val unknownErr = (firstAttempt as DomainResult.Failure).error as SftpError.HostKeyUnknown
        assertEquals("SHA256:hostKeyA", unknownErr.fingerprint.sha256)

        // Trust & connect -> Success at home directory
        val trustedAttempt = manageSessions.trustHostKeyAndConnect(profile.id, unknownErr.fingerprint)
        assertTrue(trustedAttempt is DomainResult.Success)
        assertEquals(RemotePath.of("/home/ferox"), (trustedAttempt as DomainResult.Success).value.currentPath)

        // Disconnect, change remote fingerprint -> HostKeyChanged
        manageSessions.disconnect(profile.id)
        engine.serverFingerprint = HostKeyFingerprint("ssh-ed25519", "SHA256:MITM_KEY")
        val changedAttempt = manageSessions.connect(profile.id)
        assertTrue(changedAttempt is DomainResult.Failure && changedAttempt.error is SftpError.HostKeyChanged)
    }

    @Test
    fun `Browser and mutate services reconnect automatically on Disconnected error and clean up secrets on host delete`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bookmarks = FakeBookmarkRepository()
        val hostRepo = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val sharedNodes = linkedMapOf(
            RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT),
            RemotePath.of("/srv") to FakeSftpSession.dirNode(RemotePath.of("/srv")),
            RemotePath.of("/srv/nginx.conf") to FakeSftpSession.fileNode(RemotePath.of("/srv/nginx.conf")),
        )
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), sharedNodes) },
        )
        val coordinator = SessionCoordinator(
            engine, hostRepo, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore(),
        )
        val manageHosts = ManageHostsService(hostRepo, bookmarks, vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)
        val browser = BrowseRemoteService(coordinator)
        val mutate = MutateRemoteNodeService(coordinator, hostRepo, MutableStateFlow(emptyList()))

        val profile = (manageHosts.saveHost(
            SaveHostRequest(
                name = "nas",
                host = "10.8.0.5",
                port = 22,
                username = "ferox",
                auth = AuthInput.Password("pw"),
                initialPath = "/srv",
            ),
        ) as DomainResult.Success).value

        manageSessions.trustHostKeyAndConnect(profile.id, engine.serverFingerprint)
        assertEquals(1, engine.connectCalls)

        // Simulate dropped TCP connection on next call -> must transparently reconnect
        engine.lastSession!!.failNextWith = SftpError.Disconnected("pipe broken")
        val listed = browser.listDirectory(profile.id, RemotePath.of("/srv"))
        assertTrue(listed is DomainResult.Success)
        assertEquals(2, engine.connectCalls)

        // Mutate: mkdir, chmod, rename, copy, delete
        val created = mutate.createDirectory(profile.id, RemotePath.of("/srv"), "ssl")
        assertTrue(created is DomainResult.Success)
        val chmodded = mutate.chmodAll(profile.id, listOf(RemotePath.of("/srv/ssl")), PosixPermissions.fromOctal("700")!!)
        assertEquals(ChmodReport(listOf(RemotePath.of("/srv/ssl"))), chmodded)
        val renamed = mutate.rename(profile.id, RemotePath.of("/srv/ssl"), "certs")
        assertEquals(DomainResult.ok(RemotePath.of("/srv/certs")), renamed)
        val copied = mutate.copyAll(profile.id, listOf(RemotePath.of("/srv/nginx.conf")), RemotePath.of("/srv/certs"))
        assertEquals(PasteReport(listOf(RemotePath.of("/srv/nginx.conf"))), copied)
        val deleted = mutate.deleteAll(profile.id, listOf(RemotePath.of("/srv/certs")))
        assertEquals(DeleteReport(listOf(RemotePath.of("/srv/certs"))), deleted)

        // Deleting host must purge its stored password from SecretVault
        manageHosts.deleteHost(profile.id)
        assertNull(hostRepo.getById(profile.id))
        assertTrue(vault.snapshot().isEmpty())
    }

    /** A coordinator whose saved hosts are all trusted, with nothing connected yet. */
    private class Rig(dispatcher: TestDispatcher) {
        private val bookmarks = FakeBookmarkRepository()
        private val hostRepo = FakeHostRepository(bookmarks)
        private val knownHosts = FakeKnownHostRepository()
        private val vault = FakeSecretVault()
        private val nodes = linkedMapOf(
            RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT),
            RemotePath.of("/srv") to FakeSftpSession.dirNode(RemotePath.of("/srv")),
        )
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), nodes) },
        )
        val lastSessions = FakeLastSessionStore()
        val coordinator = SessionCoordinator(
            engine, hostRepo, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), lastSessions,
        )
        private val manageHosts = ManageHostsService(hostRepo, bookmarks, vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)

        suspend fun saveHost(name: String, host: String): HostId {
            val profile = (manageHosts.saveHost(
                SaveHostRequest(name = name, host = host, port = 22, username = "ferox", auth = AuthInput.Password("pw")),
            ) as DomainResult.Success).value
            knownHosts.trust(KnownHost(host, 22, engine.serverFingerprint, 1L))
            return profile.id
        }

        fun statusOf(id: HostId): SessionStatus? = coordinator.sessions.value[id]?.status

        /** Every loss announced from now on. */
        fun TestScope.recordLosses(): List<ActiveSessionInfo> {
            val losses = mutableListOf<ActiveSessionInfo>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                manageSessions.observeConnectionLosses().collect { losses += it }
            }
            return losses
        }
    }

    @Test
    fun `A known server that now prefers a key of another type is still known`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saveHost("nas", "10.8.0.5")
        rig.engine.otherServerKeys = listOf(rig.engine.serverFingerprint)
        rig.engine.serverFingerprint = HostKeyFingerprint("ecdsa-sha2-nistp256", "SHA256:anotherKeyOfTheSameServer")

        assertTrue(rig.manageSessions.connect(id) is DomainResult.Success)
    }

    @Test
    fun `The fake engine asks for the trusted host key like the real one`() = runTest {
        val keys = listOf("ssh-ed25519", "ecdsa-sha2-nistp256", "ssh-rsa").map { HostKeyFingerprint(it, "SHA256:key-$it") }
        SftpEngineContractSuite.verifyTrustedKeyIsAskedFor(
            engine = FakeSftpEngine(serverFingerprint = keys.first()).apply { otherServerKeys = keys.drop(1) },
            target = ConnectionTarget(HostId("fake"), HostAddress("10.8.0.5", 22), "ferox"),
            credentials = ResolvedCredentials.Password("secret"),
            serverKeys = keys,
        )
    }

    @Test
    fun `A session whose server went down is lost, and announced once`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saveHost("nas", "10.8.0.5")
        rig.manageSessions.connect(id)
        val losses = with(rig) { recordLosses() }

        // The link still looks up, but the server answers no more and can not be reached again.
        rig.engine.lastSession!!.failNextWith = SftpError.Disconnected("connection reset")
        rig.engine.reachable = false
        rig.manageSessions.checkSessions(roundTrip = true)

        assertTrue(rig.statusOf(id) is SessionStatus.Lost, "lost: ${rig.statusOf(id)}")
        assertEquals(listOf("nas"), losses.map { it.hostName })

        // Failing again while lost is no new loss.
        rig.manageSessions.connect(id)
        assertTrue(rig.statusOf(id) is SessionStatus.Lost)
        assertEquals(1, losses.size)

        // Once the server is back, reconnecting clears it.
        rig.engine.reachable = true
        assertTrue(rig.manageSessions.connect(id) is DomainResult.Success)
        assertEquals(SessionStatus.Connected, rig.statusOf(id))
    }

    @Test
    fun `A dead link to a server that is up reconnects in place, without a loss`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saveHost("nas", "10.8.0.5")
        rig.manageSessions.connect(id)
        val losses = with(rig) { recordLosses() }

        rig.engine.lastSession!!.close()
        rig.manageSessions.checkSessions(roundTrip = false)

        assertEquals(SessionStatus.Connected, rig.statusOf(id))
        assertEquals(2, rig.engine.connectCalls)
        assertTrue(rig.engine.lastSession!!.isAlive)
        assertTrue(losses.isEmpty(), "no loss: $losses")
    }

    @Test
    fun `What was going on when the user disconnects does not bring the session back`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saveHost("nas", "192.0.2.5")
        rig.manageSessions.connect(id)
        val answer = CompletableDeferred<Unit>()
        rig.engine.lastSession!!.fs.listGate = { answer.await() }
        val listing = async { rig.coordinator.withActiveSession(id) { it.listDirectory(RemotePath.ROOT) } }
        runCurrent()

        rig.manageSessions.disconnect(id)
        answer.complete(Unit)

        assertTrue(listing.await() is DomainResult.Failure)
        assertNull(rig.statusOf(id))
        assertEquals(1, rig.engine.connectCalls)
    }

    @Test
    fun `A server closed while it connects stays closed, whether the connect works out or not`() = runTest {
        for (reachable in listOf(true, false)) {
            val rig = Rig(StandardTestDispatcher(testScheduler))
            val losses = with(rig) { recordLosses() }
            val id = rig.saveHost("nas", "192.0.2.5")
            rig.manageSessions.connect(id)
            rig.engine.lastSession!!.close()
            val answer = CompletableDeferred<Unit>()
            rig.engine.beforeAnswer = { answer.await() }
            rig.engine.reachable = reachable
            val reconnect = async { rig.manageSessions.connect(id) }
            runCurrent()
            assertEquals(SessionStatus.Connecting, rig.statusOf(id))

            rig.manageSessions.disconnect(id)
            answer.complete(Unit)

            assertEquals(DomainResult.err(SftpError.Cancelled), reconnect.await())
            assertNull(rig.statusOf(id))
            assertEquals(false, rig.coordinator.isConnected(id))
            assertEquals(false, rig.engine.lastSession!!.isAlive)
            assertEquals(LastSessionState.CLOSED_BY_USER, rig.lastSessions.observe().first()?.state)
            assertEquals(emptyList<ActiveSessionInfo>(), losses)
        }
    }

    @Test
    fun `A healthy session is left alone by the check`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saveHost("nas", "10.8.0.5")
        rig.manageSessions.connect(id)

        rig.manageSessions.checkSessions(roundTrip = true)

        assertEquals(SessionStatus.Connected, rig.statusOf(id))
        assertEquals(1, rig.engine.connectCalls)
    }

    @Test
    fun `A request that gets no reply counts as a dead link instead of hanging the check`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saveHost("nas", "10.8.0.5")
        rig.manageSessions.connect(id)

        val stuck = rig.engine.lastSession!!.apply { stalled = true }
        rig.manageSessions.checkSessions(roundTrip = true)

        assertEquals(2, rig.engine.connectCalls, "reconnected after the request timed out")
        assertEquals(SessionStatus.Connected, rig.statusOf(id))
        assertFalse(stuck.isWaiting, "nobody waits for that reply any more")
    }

    @Test
    fun `A request the engine gave up for silent counts as a dead link, though the link looks up`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saveHost("nas", "10.8.0.5")
        rig.manageSessions.connect(id)

        val silent = rig.engine.lastSession!!.apply { failNextWith = SftpError.Failed(FailureReason.SERVER_TIMED_OUT) }
        rig.manageSessions.checkSessions(roundTrip = true)

        assertEquals(2, rig.engine.connectCalls)
        assertTrue(rig.engine.lastSession !== silent)
    }

    @Test
    fun `The launch connect failing is a lost connection for a server used before, a plain failure for a new one`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val used = rig.saveHost("nas", "10.8.0.5")
        rig.manageSessions.connect(used)
        rig.manageSessions.disconnect(used)
        val fresh = rig.saveHost("vps", "10.8.0.6")
        val losses = with(rig) { recordLosses() }
        rig.engine.reachable = false

        assertTrue(rig.manageSessions.restore(used) is DomainResult.Failure)
        assertTrue(rig.manageSessions.restore(fresh) is DomainResult.Failure)

        assertTrue(rig.statusOf(used) is SessionStatus.Lost, "used before: ${rig.statusOf(used)}")
        assertTrue(rig.statusOf(fresh) is SessionStatus.Failed, "never connected: ${rig.statusOf(fresh)}")
        assertEquals(listOf("nas"), losses.map { it.hostName })
    }

    @Test
    fun `The last session follows the last server - open on connect, closed by the user on disconnect, dropped on a loss`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val nas = rig.saveHost("nas", "10.8.0.5")
        val vps = rig.saveHost("vps", "10.8.0.6")
        suspend fun last() = rig.manageSessions.observeLastSession().first()

        assertNull(last(), "nothing connected yet")
        rig.manageSessions.connect(nas)
        assertEquals(LastSession(nas, LastSessionState.OPEN), last())
        rig.manageSessions.connect(vps)
        assertEquals(LastSession(vps, LastSessionState.OPEN), last())

        rig.manageSessions.disconnect(nas)
        assertEquals(LastSession(vps, LastSessionState.OPEN), last(), "closing another server is no news")
        rig.manageSessions.disconnect(vps)
        assertEquals(LastSession(vps, LastSessionState.CLOSED_BY_USER), last())

        rig.manageSessions.connect(nas)
        rig.engine.lastSession!!.failNextWith = SftpError.Disconnected("connection reset")
        rig.engine.reachable = false
        rig.manageSessions.checkSessions(roundTrip = true)
        assertEquals(LastSession(nas, LastSessionState.DROPPED), last())

        rig.engine.reachable = true
        rig.manageSessions.connect(nas)
        assertEquals(LastSession(nas, LastSessionState.OPEN), last())
    }

    @Test
    fun `Entering the app brings back the last server if it was left open or dropped and is not up already`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val nas = rig.saveHost("nas", "10.8.0.5")
        val vps = rig.saveHost("vps", "10.8.0.6")

        assertNull(rig.manageSessions.sessionToResume(), "never connected: nothing to bring back")

        rig.lastSessions.record.value = LastSession(nas, LastSessionState.OPEN)
        assertEquals(nas, rig.manageSessions.sessionToResume())
        rig.lastSessions.record.value = LastSession(nas, LastSessionState.DROPPED)
        assertEquals(nas, rig.manageSessions.sessionToResume())
        rig.lastSessions.record.value = LastSession(nas, LastSessionState.CLOSED_BY_USER)
        assertNull(rig.manageSessions.sessionToResume(), "closed by the user stays closed")

        rig.manageSessions.connect(vps)
        assertNull(rig.manageSessions.sessionToResume(), "already connected")

        rig.lastSessions.record.value = LastSession(HostId("deleted"), LastSessionState.OPEN)
        assertNull(rig.manageSessions.sessionToResume(), "a server that is gone")
    }

    @Test
    fun `withExecuteWhereRead adds execute only on scopes that have read`() {
        assertEquals("0755", PosixPermissions.fromOctal("644")!!.withExecuteWhereRead().toOctalString())
        assertEquals("0750", PosixPermissions.fromOctal("640")!!.withExecuteWhereRead().toOctalString())
        assertEquals("0700", PosixPermissions.fromOctal("600")!!.withExecuteWhereRead().toOctalString())
        assertEquals("0555", PosixPermissions.fromOctal("444")!!.withExecuteWhereRead().toOctalString())
        assertEquals("0200", PosixPermissions.fromOctal("200")!!.withExecuteWhereRead().toOctalString())
        assertEquals("0755", PosixPermissions.fromOctal("755")!!.withExecuteWhereRead().toOctalString())
    }
}
