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
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.PasteReport
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.SessionCoordinator

/** Renaming, copying and moving: what is already on the server never gets lost, whatever happens on the way. */
class PasteTest {

    /** A server with these files, each holding its own text, and the folders they need. */
    private class Harness(testScope: TestScope, vararg files: String) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val fs = FakeRemoteFileSystem()
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        val mutate = MutateRemoteNodeService(coordinator, hosts, MutableStateFlow(emptyList()))
        var hostId: HostId = HostId("unset")
        val dst = RemotePath.of("/dst")

        init {
            folder("/dst")
            files.forEach { file(it, it) }
        }

        fun folder(path: String) = RemotePath.of(path).segments().forEach { fs.nodes.getOrPut(it.fullPath) { FakeSftpSession.dirNode(it.fullPath) } }

        fun file(path: String, text: String) {
            folder(RemotePath.of(path).parent().value)
            fs.putFile(RemotePath.of(path), text.toByteArray())
        }

        suspend fun connect(): Harness {
            hostId = (ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
                .saveHost(SaveHostRequest(name = "nas", host = "192.0.2.5", username = "ferox", auth = AuthInput.Password("pw")))
                as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.5", 22, engine.serverFingerprint, 1L))
            assertTrue(coordinator.connect(hostId) is DomainResult.Success)
            return this
        }

        suspend fun copy(vararg sources: String, into: RemotePath = dst, replacing: List<String> = emptyList()) =
            mutate.copyAll(hostId, paths(*sources), into, replacing.map { RemotePath.of(it) }.toSet())

        suspend fun move(vararg sources: String, into: RemotePath = dst, replacing: List<String> = emptyList()) =
            mutate.moveAll(hostId, paths(*sources), into, replacing.map { RemotePath.of(it) }.toSet())

        fun paths(vararg sources: String) = sources.map { RemotePath.of(it) }

        /** Every file on the server with the text it holds. */
        fun texts() = fs.contents.entries.associate { it.key.value to it.value.decodeToString() }

        fun namesIn(folder: RemotePath) = fs.nodes.keys.filter { it != folder && it.parent() == folder }.map { it.name }.toSet()

        fun dropLink() {
            engine.lastSession!!.failNextWith = SftpError.Disconnected("connection reset")
        }
    }

    @Test
    fun `Renaming to a taken name is refused and both stay`() = runTest {
        val h = Harness(this, "/srv/a.txt", "/srv/b.txt").connect()

        val refused = h.mutate.rename(h.hostId, RemotePath.of("/srv/a.txt"), "b.txt")

        assertEquals(DomainResult.err(SftpError.AlreadyExists(RemotePath.of("/srv/b.txt"))), refused)
        assertEquals(mapOf("/srv/a.txt" to "/srv/a.txt", "/srv/b.txt" to "/srv/b.txt"), h.texts())
    }

    @Test
    fun `Changing only the case of a name works also where the server takes both for the same`() = runTest {
        val h = Harness(this, "/srv/foto.jpg", "/srv/album/1.jpg").connect()
        h.fs.ignoresCase = true

        assertEquals(DomainResult.ok(RemotePath.of("/srv/Foto.jpg")), h.mutate.rename(h.hostId, RemotePath.of("/srv/foto.jpg"), "Foto.jpg"))
        assertEquals(DomainResult.ok(RemotePath.of("/srv/Album")), h.mutate.rename(h.hostId, RemotePath.of("/srv/album"), "Album"))
        assertEquals(mapOf("/srv/Foto.jpg" to "/srv/foto.jpg", "/srv/Album/1.jpg" to "/srv/album/1.jpg"), h.texts())
    }

    @Test
    fun `Changing the case of a name is refused when another file has it already`() = runTest {
        val h = Harness(this, "/srv/foto.jpg", "/srv/Foto.jpg").connect()

        val refused = h.mutate.rename(h.hostId, RemotePath.of("/srv/foto.jpg"), "Foto.jpg")

        assertEquals(DomainResult.err(SftpError.AlreadyExists(RemotePath.of("/srv/Foto.jpg"))), refused)
        assertEquals(setOf("/srv/foto.jpg", "/srv/Foto.jpg"), h.texts().keys)
    }

    @Test
    fun `Renaming what is no longer there names the old one, not the new`() = runTest {
        val h = Harness(this).connect()
        val old = RemotePath.of("/dst/a.txt")
        assertEquals(DomainResult.err(SftpError.NotFound(old)), h.mutate.rename(h.hostId, old, "b.txt"))
    }

    @Test
    fun `A copy into its own folder takes the next number and touches neither the original nor an earlier copy`() = runTest {
        val h = Harness(this, "/dst/notas.txt", "/dst/mis.fotos/1.jpg").connect()
        repeat(2) {
            assertEquals(PasteReport(h.paths("/dst/notas.txt", "/dst/mis.fotos")), h.copy("/dst/notas.txt", "/dst/mis.fotos"))
            h.fs.putFile(RemotePath.of("/dst/notas (1).txt"), "edited since".toByteArray())
        }
        assertEquals(setOf("notas.txt", "notas (1).txt", "notas (2).txt", "mis.fotos", "mis.fotos (1)", "mis.fotos (2)"), h.namesIn(h.dst))
        assertEquals("/dst/notas.txt", h.texts()["/dst/notas.txt"])
        assertEquals("edited since", h.texts()["/dst/notas (1).txt"])
        assertEquals("/dst/notas.txt", h.texts()["/dst/notas (2).txt"])
        assertEquals("/dst/mis.fotos/1.jpg", h.texts()["/dst/mis.fotos (2)/1.jpg"])
    }

    @Test
    fun `What is there stays unless told to replace that file, and the new one goes next to it`() = runTest {
        for (move in listOf(false, true)) for (posixRename in listOf(false, true)) {
            val h = Harness(this, "/srv/a.txt", "/srv/b.txt", "/srv/c.txt", "/dst/a.txt", "/dst/b.txt").connect()
            h.fs.posixRename = posixRename
            val sources = arrayOf("/srv/a.txt", "/srv/b.txt", "/srv/c.txt")
            val replacing = listOf("/srv/b.txt")

            val report = if (move) h.move(*sources, replacing = replacing) else h.copy(*sources, replacing = replacing)

            assertEquals(PasteReport(h.paths(*sources)), report)
            val pasted = mapOf("/dst/a.txt" to "/dst/a.txt", "/dst/a (1).txt" to "/srv/a.txt", "/dst/b.txt" to "/srv/b.txt", "/dst/c.txt" to "/srv/c.txt")
            val originals = if (move) emptyMap() else sources.associateWith { it }
            assertEquals(pasted + originals, h.texts())
        }
    }

    @Test
    fun `A folder is never replaced, not even when told to`() = runTest {
        val h = Harness(this, "/srv/fotos/1.jpg", "/srv/docs", "/dst/fotos/2.jpg", "/dst/docs/x.txt").connect()
        h.move("/srv/fotos", "/srv/docs", replacing = listOf("/srv/fotos", "/srv/docs"))
        assertEquals(
            mapOf("/dst/fotos/2.jpg" to "/dst/fotos/2.jpg", "/dst/fotos (1)/1.jpg" to "/srv/fotos/1.jpg", "/dst/docs/x.txt" to "/dst/docs/x.txt", "/dst/docs (1)" to "/srv/docs"),
            h.texts(),
        )
    }

    @Test
    fun `Replacing by a copy leaves the old file whole until the new one is`() = runTest {
        val h = Harness(this, "/srv/a.txt", "/dst/a.txt").connect()
        h.fs.copyGate = { _, to ->
            h.fs.putFile(to, "half".toByteArray())
            h.engine.lastSession!!.failNextWith = SftpError.Unknown("No space left")
        }

        val report = h.copy("/srv/a.txt", replacing = listOf("/srv/a.txt"))

        assertEquals(PasteReport(emptyList(), SftpError.Unknown("No space left")), report)
        assertEquals("/dst/a.txt", h.texts()["/dst/a.txt"])
        assertEquals(setOf("a.txt"), h.namesIn(h.dst), "the half copy goes away")
    }

    @Test
    fun `A folder can not go into itself, and the server is not even asked`() = runTest {
        val h = Harness(this, "/srv/fotos/2026/1.jpg", "/srv/a.txt").connect()
        val before = h.texts()
        val refused = SftpError.Failed(FailureReason.INTO_ITSELF, "fotos")
        h.fs.listGate = { throw AssertionError("asked the server") }
        for (into in listOf("/srv/fotos", "/srv/fotos/2026").map { RemotePath.of(it) }) {
            for (moving in listOf(false, true)) {
                assertEquals(DomainResult.err(refused), h.mutate.findPasteConflicts(h.hostId, h.paths("/srv/a.txt", "/srv/fotos"), into, moving))
            }
            assertEquals(PasteReport(emptyList(), refused), h.copy("/srv/a.txt", "/srv/fotos", into = into))
            assertEquals(PasteReport(emptyList(), refused), h.move("/srv/a.txt", "/srv/fotos", into = into))
        }
        assertEquals(before, h.texts())
    }

    @Test
    fun `Only names taken by another item are asked about`() = runTest {
        val h = Harness(this, "/srv/a.txt", "/srv/b.txt", "/dst/a.txt", "/dst/c.txt").connect()
        suspend fun asked(vararg sources: String, moving: Boolean) =
            (h.mutate.findPasteConflicts(h.hostId, h.paths(*sources), h.dst, moving) as DomainResult.Success).value

        val conflict = asked("/srv/a.txt", "/srv/b.txt", moving = false).single()
        assertEquals(RemotePath.of("/srv/a.txt") to RemotePath.of("/dst/a.txt"), conflict.source to conflict.existing.path)
        for (moving in listOf(false, true)) assertTrue(asked("/dst/c.txt", moving = moving).isEmpty(), "its own folder")
    }

    @Test
    fun `Moving to the folder where it already is changes nothing`() = runTest {
        val h = Harness(this, "/dst/a.txt").connect()
        assertEquals(PasteReport(h.paths("/dst/a.txt")), h.move("/dst/a.txt"))
        assertEquals(mapOf("/dst/a.txt" to "/dst/a.txt"), h.texts())
    }

    @Test
    fun `A move refused half way tells what is already moved`() = runTest {
        val h = Harness(this, "/srv/a.txt", "/srv/b.txt", "/srv/c.txt").connect()
        val denied = SftpError.PermissionDenied(RemotePath.of("/dst/b.txt"))
        h.fs.renameGate = { from, _ -> if (from.name == "b.txt") h.engine.lastSession!!.failNextWith = denied }

        assertEquals(PasteReport(h.paths("/srv/a.txt"), denied), h.move("/srv/a.txt", "/srv/b.txt", "/srv/c.txt"))
        assertEquals(setOf("/dst/a.txt", "/srv/b.txt", "/srv/c.txt"), h.texts().keys)
    }

    @Test
    fun `A link dropped half way through a move carries on with the rest, whether the server got to do it or not`() = runTest {
        for (done in listOf(false, true)) {
            val h = Harness(this, "/srv/a.txt", "/srv/b.txt", "/srv/c.txt").connect()
            var pending = true
            h.fs.renameGate = { from, to ->
                if (pending && from.name == "b.txt") {
                    pending = false
                    if (done) {
                        h.fs.putFile(to, h.fs.contents.getValue(from))
                        h.fs.nodes -= from
                        h.fs.contents -= from
                    }
                    h.dropLink()
                }
            }

            assertEquals(PasteReport(h.paths("/srv/a.txt", "/srv/b.txt", "/srv/c.txt")), h.move("/srv/a.txt", "/srv/b.txt", "/srv/c.txt"))
            assertEquals(mapOf("/dst/a.txt" to "/srv/a.txt", "/dst/b.txt" to "/srv/b.txt", "/dst/c.txt" to "/srv/c.txt"), h.texts())
            assertEquals(2, h.engine.connectCalls)
        }
    }

    @Test
    fun `A link dropped half way through a copy makes it again whole, once`() = runTest {
        val h = Harness(this, "/srv/a.txt", "/srv/fotos/1.jpg", "/srv/fotos/2.jpg").connect()
        var pending = true
        h.fs.copyGate = { from, to ->
            if (pending && from.name == "fotos") {
                pending = false
                h.file("${to.value}/1.jpg", "half")
                h.dropLink()
            }
        }

        assertEquals(PasteReport(h.paths("/srv/a.txt", "/srv/fotos")), h.copy("/srv/a.txt", "/srv/fotos"))
        assertEquals(setOf("a.txt", "fotos"), h.namesIn(h.dst))
        assertEquals("/srv/fotos/1.jpg" to "/srv/fotos/2.jpg", h.texts()["/dst/fotos/1.jpg"] to h.texts()["/dst/fotos/2.jpg"])
    }

    @Test
    fun `A link dropped after the copy got its name does not copy it twice`() = runTest {
        val h = Harness(this, "/srv/a.txt").connect()
        var pending = true
        h.fs.renameGate = { from, to ->
            if (pending) {
                pending = false
                h.fs.putFile(to, h.fs.contents.getValue(from))
                h.fs.nodes -= from
                h.fs.contents -= from
                h.dropLink()
            }
        }

        assertEquals(PasteReport(h.paths("/srv/a.txt")), h.copy("/srv/a.txt"))
        assertEquals(setOf("a.txt"), h.namesIn(h.dst))
    }
}
