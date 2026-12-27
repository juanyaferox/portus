package sh.portus.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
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
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.PasteReport
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ServerCopyCheck
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.SessionCoordinator

/** Who copies inside a server (its `copy-data`, its `cp` with «Copiar en el servidor» on, or the phone), and what happens when one fails. */
class ServerCopyTest {

    private class Rig(dispatcher: TestDispatcher) {
        private val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        private val knownHosts = FakeKnownHostRepository()
        private val vault = FakeSecretVault()
        private val nodes = linkedMapOf(
            RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT),
            RemotePath.of("/srv") to FakeSftpSession.dirNode(RemotePath.of("/srv")),
            RemotePath.of("/srv/a.txt") to FakeSftpSession.fileNode(RemotePath.of("/srv/a.txt"), sizeBytes = 10),
            RemotePath.of("/srv/b.txt") to FakeSftpSession.fileNode(RemotePath.of("/srv/b.txt"), sizeBytes = 20),
            RemotePath.of("/dst") to FakeSftpSession.dirNode(RemotePath.of("/dst")),
        )
        var allowsCopyOnceBack = false
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), nodes).apply { shellCopyAllowed = allowsCopyOnceBack } },
        )
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        val manageHosts = ManageHostsService(hosts, bookmarks, vault, coordinator, SequentialIdGenerator())
        val mutate = MutateRemoteNodeService(coordinator, hosts, MutableStateFlow(emptyList()))
        val session: FakeSftpSession get() = engine.lastSession!!

        suspend fun host(copyOnServer: Boolean, connect: Boolean = true): HostId {
            val id = (manageHosts.saveHost(
                SaveHostRequest(name = "nas", host = "10.8.0.5", username = "ferox", auth = AuthInput.Password("pw"), copyOnServer = copyOnServer),
            ) as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("10.8.0.5", 22, engine.serverFingerprint, 1L))
            if (connect) coordinator.connect(id)
            return id
        }

        val both = listOf(RemotePath.of("/srv/a.txt"), RemotePath.of("/srv/b.txt"))

        suspend fun copyBoth(id: HostId) = mutate.copyAll(id, both, RemotePath.of("/dst"))

        suspend fun copyOnServerOf(id: HostId): Boolean = hosts.getById(id)!!.copyOnServer
    }

    @Test
    fun `Copies go through the phone by default, even where the server could copy`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = false)
        rig.session.shellCopyAllowed = true

        assertEquals(PasteReport(rig.both), rig.copyBoth(id))
        assertEquals(2, rig.session.phoneCopies)
        assertEquals(0, rig.session.serverCopies)
    }

    @Test
    fun `With the setting on, the server copies and nothing goes through the phone`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true)
        rig.session.shellCopyAllowed = true

        assertEquals(PasteReport(rig.both), rig.copyBoth(id))
        assertEquals(2, rig.session.serverCopies)
        assertEquals(0, rig.session.phoneCopies)
        assertTrue(RemotePath.of("/dst/a.txt") in rig.session.nodes && RemotePath.of("/dst/b.txt") in rig.session.nodes)
        assertTrue(rig.copyOnServerOf(id))
    }

    @Test
    fun `If cp is refused, the copy goes on through the phone and the setting turns off`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true)
        rig.session.shellCopyAllowed = false

        assertEquals(PasteReport(rig.both, serverCopyTurnedOff = true), rig.copyBoth(id))
        assertEquals(2, rig.session.phoneCopies, "every item still gets copied")
        assertFalse(rig.copyOnServerOf(id))
    }

    @Test
    fun `If the link drops during cp, the server copies again once it is back and the setting stays on`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true)
        rig.session.shellCopyDropsLink = true
        rig.allowsCopyOnceBack = true

        assertEquals(PasteReport(rig.both), rig.copyBoth(id))
        assertEquals(2, rig.engine.connectCalls)
        assertEquals(2, rig.session.serverCopies)
        assertEquals(0, rig.session.phoneCopies)
        assertTrue(rig.copyOnServerOf(id))
    }

    @Test
    fun `A crash while copying on the server is caught the same way`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true)
        rig.session.shellCopyThrows = true

        assertEquals(PasteReport(rig.both, serverCopyTurnedOff = true), rig.copyBoth(id))
        assertEquals(2, rig.session.phoneCopies)
        assertFalse(rig.copyOnServerOf(id))
    }

    @Test
    fun `A name already in the destination stays, cp's copy goes next to it and the setting stays on`() =
        verifyTakenNameStays { shellCopyAllowed = true }

    @Test
    fun `A name already in the destination stays, and copy-data's copy goes next to it`() =
        verifyTakenNameStays { offersCopyData = true }

    private fun verifyTakenNameStays(server: FakeSftpSession.() -> Unit) = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true)
        rig.session.server()
        rig.session.nodes[RemotePath.of("/dst/a.txt")] = FakeSftpSession.fileNode(RemotePath.of("/dst/a.txt"), sizeBytes = 1)

        val result = rig.mutate.copyAll(id, listOf(RemotePath.of("/srv/a.txt")), RemotePath.of("/dst"))

        assertEquals(PasteReport(listOf(RemotePath.of("/srv/a.txt"))), result)
        assertEquals(1, rig.session.serverCopies)
        assertEquals(1L, rig.session.nodes.getValue(RemotePath.of("/dst/a.txt")).sizeBytes)
        assertEquals(10L, rig.session.nodes.getValue(RemotePath.of("/dst/a (1).txt")).sizeBytes)
        assertTrue(rig.copyOnServerOf(id))
    }

    @Test
    fun `A server that offers copy-data copies by itself with the setting off and cp forbidden`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = false)
        rig.session.offersCopyData = true

        assertEquals(PasteReport(rig.both), rig.copyBoth(id))
        assertEquals(2, rig.session.serverCopies)
        assertEquals(0, rig.session.phoneCopies)
    }

    @Test
    fun `copy-data comes before cp, so a cp that is no longer allowed is not missed`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true)
        rig.session.offersCopyData = true
        rig.session.shellCopyAllowed = false

        assertEquals(PasteReport(rig.both), rig.copyBoth(id))
        assertEquals(2, rig.session.serverCopies)
        assertTrue(rig.copyOnServerOf(id))
    }

    @Test
    fun `A file that can not be read is not tried again through the phone`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true)
        val denied = SftpError.PermissionDenied(RemotePath.of("/srv/a.txt"))
        rig.session.offersCopyData = true
        rig.session.fs.unreadable[RemotePath.of("/srv/a.txt")] = denied

        assertEquals(PasteReport(emptyList(), denied), rig.copyBoth(id))
        assertEquals(0, rig.session.phoneCopies)
        assertTrue(rig.copyOnServerOf(id))
    }

    @Test
    fun `Cancelling a copy on the server cancels it and does not fall back to the phone`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true)
        rig.session.shellCopyAllowed = true
        rig.session.shellCopyHangs = true

        val job = launch { rig.copyBoth(id) }
        testScheduler.advanceUntilIdle()
        job.cancel()
        testScheduler.advanceUntilIdle()

        assertEquals(0, rig.session.phoneCopies)
        assertTrue(rig.copyOnServerOf(id))
    }

    @Test
    fun `Turning it on is checked against the open session to that server`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val offline = rig.host(copyOnServer = false, connect = false)
        assertEquals(ServerCopyCheck.NOT_CONNECTED, rig.manageHosts.checkServerCopy(offline))

        rig.coordinator.connect(offline)
        rig.session.shellCopyAllowed = true
        assertEquals(ServerCopyCheck.ALLOWED, rig.manageHosts.checkServerCopy(offline))

        rig.session.shellCopyAllowed = false
        assertEquals(ServerCopyCheck.NOT_ALLOWED, rig.manageHosts.checkServerCopy(offline))

        rig.session.shellCopyThrows = true
        assertEquals(ServerCopyCheck.NOT_ALLOWED, rig.manageHosts.checkServerCopy(offline), "a probe that crashes is a no")
    }

    @Test
    fun `The setting is saved with the server and kept when the server is edited`() = runTest {
        val rig = Rig(StandardTestDispatcher(testScheduler))
        val id = rig.host(copyOnServer = true, connect = false)
        assertTrue(rig.copyOnServerOf(id))

        rig.manageHosts.saveHost(
            SaveHostRequest(existingId = id, name = "nas-casa", host = "10.8.0.5", username = "ferox", auth = AuthInput.Password(null), copyOnServer = true),
        )
        assertTrue(rig.copyOnServerOf(id))
        assertEquals("nas-casa", rig.hosts.getById(id)!!.name)
    }
}
