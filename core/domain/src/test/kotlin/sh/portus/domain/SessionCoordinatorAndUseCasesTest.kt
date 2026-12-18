package sh.portus.domain

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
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
            engine, hostRepo, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher),
        )
        val manageHosts = ManageHostsService(hostRepo, bookmarks, vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)
        val browser = BrowseRemoteService(coordinator)
        val mutate = MutateRemoteNodeService(coordinator)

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
        assertEquals(DomainResult.ok(1), chmodded)
        val renamed = mutate.rename(profile.id, RemotePath.of("/srv/ssl"), "certs")
        assertEquals(DomainResult.ok(RemotePath.of("/srv/certs")), renamed)
        val copied = mutate.copyAll(profile.id, listOf(RemotePath.of("/srv/nginx.conf")), RemotePath.of("/srv/certs"))
        assertEquals(DomainResult.ok(1), copied)
        val deleted = mutate.deleteAll(profile.id, listOf(RemotePath.of("/srv/certs")))
        assertEquals(DomainResult.ok(1), deleted)

        // Deleting host must purge its stored password from SecretVault
        manageHosts.deleteHost(profile.id)
        assertNull(hostRepo.getById(profile.id))
        assertTrue(vault.snapshot().isEmpty())
    }
}
