package sh.portus.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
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
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferState
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService

/** Saving, editing and deleting a server: its secrets always match it, and go only to its machine. */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedServerTest {

    private class Rig(dispatcher: TestDispatcher) {
        val hosts = FakeHostRepository()
        val vault = FakeSecretVault()
        val scope = TestScope(dispatcher)
        private val knownHosts = FakeKnownHostRepository()
        private val fs = FakeRemoteFileSystem()

        /** Every link opened so far, to any machine. */
        val opened = mutableListOf<FakeSftpSession>()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = {
            FakeSftpSession(RemotePath.of("/srv"), fs = fs).also { opened += it }
        })
        val coordinator = SessionCoordinator(
            engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore(),
        )
        val transfers = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = FakeLocalFileGateway(),
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = TestDispatcherProvider(dispatcher),
            managerScope = scope,
        )
        val manageHosts = ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())

        fun request(auth: AuthInput, existing: HostId? = null, host: String = "192.0.2.5", port: Int = 22) =
            SaveHostRequest(existingId = existing, name = "nas", host = host, port = port, username = "ana", auth = auth)

        suspend fun save(
            auth: AuthInput,
            existing: HostId? = null,
            host: String = "192.0.2.5",
            port: Int = 22,
        ): DomainResult<HostProfile, SftpError> = manageHosts.saveHost(request(auth, existing, host, port))

        suspend fun saved(auth: AuthInput): HostId = (save(auth) as DomainResult.Success).value.id

        suspend fun trust(vararg addresses: String) =
            addresses.forEach { knownHosts.trust(KnownHost(it, 22, engine.serverFingerprint, 1L)) }

        /** A server with an open session; the addresses the tests move it to are trusted already. */
        suspend fun connected(): HostId {
            val id = saved(AuthInput.Password("pw"))
            trust("192.0.2.5", "192.0.2.6")
            assertTrue(coordinator.connect(id).isSuccess)
            return id
        }

        /** A download caught half way, on a link that sends nothing more. */
        suspend fun startDownload(id: HostId) {
            fs.putFile(RemotePath.of("/srv/big.bin"), ByteArray(256 * 1024))
            fs.chunkGate = { _, _ -> awaitCancellation() }
            transfers.enqueueDownloads(id, listOf(RemotePath.of("/srv/big.bin")))
            scope.advanceUntilIdle()
        }

        /** What the saved server would log in with: its password, or its key and passphrase. */
        suspend fun secretsOf(id: HostId): List<String?> = when (val auth = hosts.getById(id)!!.authMethod) {
            is AuthMethod.Password -> listOf(vault.retrieve(auth.secretId))
            is AuthMethod.SshKey -> listOf(
                vault.retrieve(auth.privateKeySecretId),
                auth.passphraseSecretId?.let { vault.retrieve(it) },
            )
            AuthMethod.None -> emptyList()
        }
    }

    private val notStored = DomainResult.err(SftpError.Failed(FailureReason.SECRET_NOT_STORED))

    @Test
    fun `A password the phone can not keep fails the save, and no server without password is left`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        rig.vault.storesLeft = 0

        assertEquals(notStored, rig.save(AuthInput.Password("pw")))

        assertEquals(emptyList<HostWithBookmarks>(), rig.hosts.observeHostsWithBookmarks().first())
    }

    @Test
    fun `An edit whose passphrase can not be kept leaves the server with the key it had`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saved(AuthInput.SshKey("old key", "old phrase"))
        rig.vault.storesLeft = 1

        assertEquals(notStored, rig.save(AuthInput.SshKey("new key", "new phrase"), existing = id))

        assertEquals(listOf("old key", "old phrase"), rig.secretsOf(id))
        assertEquals(2, rig.vault.snapshot().size, "nothing half saved stays behind: ${rig.vault.snapshot()}")
    }

    @Test
    fun `Switching between password and key keeps only the secrets in use, and deleting leaves none`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saved(AuthInput.Password("pw"))

        rig.save(AuthInput.SshKey("key", "phrase"), existing = id)
        assertEquals(setOf("key", "phrase"), rig.vault.snapshot().values.toSet())
        rig.save(AuthInput.Password("pw2"), existing = id)
        assertEquals(setOf("pw2"), rig.vault.snapshot().values.toSet())
        rig.save(AuthInput.Password("pw3"), existing = id)
        assertEquals(setOf("pw3"), rig.vault.snapshot().values.toSet())
        assertEquals(listOf("pw3"), rig.secretsOf(id))

        rig.manageHosts.deleteHost(id)
        assertTrue(rig.vault.snapshot().isEmpty(), "left behind: ${rig.vault.snapshot()}")
    }

    @Test
    fun `A server without password keeps no secret, and says so when it wants one`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saved(AuthInput.Password("pw"))
        rig.trust("192.0.2.5")

        assertTrue(rig.save(AuthInput.None, existing = id).isSuccess)
        assertTrue(rig.vault.snapshot().isEmpty(), "left behind: ${rig.vault.snapshot()}")
        assertEquals(DomainResult.err(SftpError.Failed(FailureReason.PASSWORD_REQUIRED)), rig.coordinator.connect(id))

        rig.engine.acceptsNoPassword = true
        assertTrue(rig.coordinator.connect(id).isSuccess)
    }

    private val incomplete = DomainResult.err(SftpError.Failed(FailureReason.INCOMPLETE_HOST))

    @Test
    fun `A saved password is not carried over to another address or port`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saved(AuthInput.Password("pw"))
        val before = rig.hosts.getById(id)

        assertEquals(incomplete, rig.save(AuthInput.Password(null), existing = id, host = "192.0.2.6"))
        assertEquals(incomplete, rig.save(AuthInput.Password(null), existing = id, port = 2222))
        assertEquals(before, rig.hosts.getById(id))

        assertTrue(rig.save(AuthInput.Password("pw6"), existing = id, host = "192.0.2.6").isSuccess)
        assertEquals(listOf("pw6"), rig.secretsOf(id))
        // Same address again: the stored one is still for that machine.
        assertTrue(rig.save(AuthInput.Password(null), existing = id, host = "192.0.2.6").isSuccess)
        assertEquals(listOf("pw6"), rig.secretsOf(id))
    }

    @Test
    fun `A key may follow its server to another address, its saved passphrase has to be typed again`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val bare = rig.saved(AuthInput.SshKey("key"))
        assertTrue(rig.save(AuthInput.SshKey(null), existing = bare, host = "192.0.2.6").isSuccess)
        assertEquals(listOf("key", null), rig.secretsOf(bare))

        val locked = rig.saved(AuthInput.SshKey("key", "phrase"))
        assertEquals(incomplete, rig.save(AuthInput.SshKey(null), existing = locked, host = "192.0.2.6"))
        assertTrue(rig.save(AuthInput.SshKey(null, "phrase"), existing = locked, host = "192.0.2.6").isSuccess)
        assertEquals(listOf("key", "phrase"), rig.secretsOf(locked))

        // A new key comes with its own passphrase, or none.
        assertTrue(rig.save(AuthInput.SshKey("other key"), existing = locked, host = "192.0.2.7").isSuccess)
        assertEquals(listOf("other key", null), rig.secretsOf(locked))
    }

    @Test
    fun `A copy keeps secrets of its own, and the server it came from is untouched`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        for ((auth, empty, secrets) in listOf(
            Triple(AuthInput.Password("pw"), AuthInput.Password(null), listOf("pw")),
            Triple(AuthInput.SshKey("key", "phrase"), AuthInput.SshKey(null), listOf("key", "phrase")),
        )) {
            val original = rig.saved(auth)
            val before = rig.hosts.getById(original)
            val copy = (rig.manageHosts.saveHost(rig.request(empty).copy(name = "nas (copia)", copyOf = original)) as DomainResult.Success).value

            assertEquals(before, rig.hosts.getById(original))
            assertEquals(secrets, rig.secretsOf(copy.id))
            rig.manageHosts.deleteHost(original)
            assertEquals(secrets, rig.secretsOf(copy.id), "its secrets do not go with the other server")
        }
    }

    @Test
    fun `A copy at another address asks for the password or passphrase again, like a move does`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val nas = rig.saved(AuthInput.Password("pw"))
        val locked = rig.saved(AuthInput.SshKey("key", "phrase"))
        suspend fun copy(of: HostId, auth: AuthInput) = rig.manageHosts.saveHost(rig.request(auth, host = "192.0.2.6").copy(copyOf = of))

        assertEquals(incomplete, copy(nas, AuthInput.Password(null)))
        assertEquals(incomplete, copy(locked, AuthInput.SshKey(null)))
        assertEquals(2, rig.hosts.observeHostsWithBookmarks().first().size)

        val moved = (copy(locked, AuthInput.SshKey(null, "phrase")) as DomainResult.Success).value
        assertEquals(listOf("key", "phrase"), rig.secretsOf(moved.id))
    }

    @Test
    fun `A copy of a server whose password can not be read any more is not saved without it`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val nas = rig.saved(AuthInput.Password("pw"))
        rig.vault.snapshot().keys.forEach { rig.vault.delete(it) }

        val copy = rig.manageHosts.saveHost(rig.request(AuthInput.Password(null)).copy(copyOf = nas))

        assertEquals(DomainResult.err(SftpError.Failed(FailureReason.NO_SAVED_CREDENTIALS)), copy)
    }

    @Test
    fun `Changing the address of a connected server closes the session to the old machine`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.connected()
        val old = rig.engine.lastSession!!

        rig.save(AuthInput.Password("pw"), existing = id, host = "192.0.2.6")

        assertFalse(old.isAlive, "the old link is closed")
        assertNull(rig.coordinator.sessions.value[id])
        val now = (rig.coordinator.connect(id) as DomainResult.Success).value
        assertEquals("192.0.2.6", now.address.host)
        assertEquals("192.0.2.6", rig.engine.lastTarget!!.address.host)
    }

    @Test
    fun `A new user or password logs in again, a new name leaves the session open`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.connected()

        rig.manageHosts.saveHost(rig.request(AuthInput.Password(null), id).copy(name = "despacho", accentColorKey = "amber"))
        assertTrue(rig.coordinator.isConnected(id), "same login: the session stays")

        rig.manageHosts.saveHost(rig.request(AuthInput.Password(null), id).copy(username = "luis"))
        assertFalse(rig.coordinator.isConnected(id), "another user")

        rig.coordinator.connect(id)
        rig.save(AuthInput.Password("typed again"), existing = id)
        assertFalse(rig.coordinator.isConnected(id), "another password")
    }

    @Test
    fun `Transfers with the old machine end when the address changes, and never reach the new one`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        try {
            val id = rig.connected()
            rig.startDownload(id)

            rig.save(AuthInput.Password("pw"), existing = id, host = "192.0.2.6")
            rig.scope.advanceUntilIdle()

            assertEquals(listOf(TransferState.Cancelled), rig.transfers.tasks.value.map { it.state })
            assertEquals(1, rig.engine.connectCalls, "nothing reconnected by itself")
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `Fixing the password of a server that is not connected keeps its transfers`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        try {
            val id = rig.connected()
            rig.startDownload(id)
            rig.engine.lastSession!!.close()

            rig.save(AuthInput.Password("pw"), existing = id)
            rig.scope.advanceUntilIdle()

            assertTrue(rig.transfers.tasks.value.single().isUnfinished)
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `A connection still opening when the address changes does not end up on the old machine`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saved(AuthInput.Password("pw"))
        rig.trust("192.0.2.5", "192.0.2.6")
        rig.engine.beforeAnswer = {
            rig.engine.beforeAnswer = null
            rig.save(AuthInput.Password("pw"), existing = id, host = "192.0.2.6")
        }

        val info = (rig.coordinator.connect(id) as DomainResult.Success).value

        assertEquals("192.0.2.6", info.address.host)
        assertEquals("192.0.2.6", rig.engine.lastTarget!!.address.host)
        assertEquals(1, rig.opened.count { it.isAlive }, "the old link is closed")
    }

    @Test
    fun `Deleting a connected server ends its session and its transfers`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        try {
            val id = rig.connected()
            rig.startDownload(id)

            rig.manageHosts.deleteHost(id)
            rig.scope.advanceUntilIdle()

            assertEquals(listOf(TransferState.Cancelled), rig.transfers.tasks.value.map { it.state })
            assertFalse(rig.engine.lastSession!!.isAlive)
            assertTrue(rig.coordinator.sessions.value.isEmpty())
            assertEquals(1, rig.engine.connectCalls, "nothing reconnected by itself")
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `A connection still opening when its server is deleted is closed and forgotten`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.saved(AuthInput.Password("pw"))
        rig.trust("192.0.2.5")
        rig.engine.beforeAnswer = { rig.manageHosts.deleteHost(id) }

        val result = rig.coordinator.connect(id)

        assertEquals(DomainResult.err(SftpError.Failed(FailureReason.HOST_MISSING)), result)
        assertTrue(rig.coordinator.sessions.value.isEmpty(), "no session of a deleted server: ${rig.coordinator.sessions.value}")
        assertTrue(rig.opened.none { it.isAlive })
    }
}
