package sh.portus.domain

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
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
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.SessionCoordinator

/** Saving, editing and deleting a server: its secrets always match it, and go only to its machine. */
class SavedServerTest {

    private class Rig(dispatcher: TestDispatcher) {
        val hosts = FakeHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(expectedPassword = "pw")
        val coordinator = SessionCoordinator(
            engine, hosts, FakeKnownHostRepository(), vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore(),
        )
        val manageHosts = ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())

        suspend fun save(
            auth: AuthInput,
            existing: HostId? = null,
            host: String = "192.0.2.5",
            port: Int = 22,
        ): DomainResult<HostProfile, SftpError> = manageHosts.saveHost(
            SaveHostRequest(existingId = existing, name = "nas", host = host, port = port, username = "ana", auth = auth),
        )

        suspend fun saved(auth: AuthInput): HostId = (save(auth) as DomainResult.Success).value.id

        /** What the saved server would log in with: its password, or its key and passphrase. */
        suspend fun secretsOf(id: HostId): List<String?> = when (val auth = hosts.getById(id)!!.authMethod) {
            is AuthMethod.Password -> listOf(vault.retrieve(auth.secretId))
            is AuthMethod.SshKey -> listOf(
                vault.retrieve(auth.privateKeySecretId),
                auth.passphraseSecretId?.let { vault.retrieve(it) },
            )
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
}
