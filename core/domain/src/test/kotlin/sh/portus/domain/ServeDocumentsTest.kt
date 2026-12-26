package sh.portus.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeLocalSourceGateway
import sh.portus.domain.contract.FakeNetworkMonitor
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.FakeThumbnailStore
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.DocumentFolder
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LockGracePeriod
import sh.portus.domain.model.RemoteDocument
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferState
import sh.portus.domain.port.outbound.ClockPort
import sh.portus.domain.port.outbound.DocumentsListener
import sh.portus.domain.service.ServeDocumentsService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.ThumbnailService
import sh.portus.domain.service.TransferRemoteFileService

@OptIn(ExperimentalCoroutinesApi::class)
class ServeDocumentsTest {

    private class World(test: TestScope) {
        val clock = ClockPort { 1_700_000_000_000L + test.currentTime }
        val dispatchers = TestDispatcherProvider(StandardTestDispatcher(test.testScheduler))
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val preferences = FakePreferencesRepository()
        val fs = FakeRemoteFileSystem()
        val engine = FakeSftpEngine(sessionFactory = { FakeSftpSession(homePath = home, fs = fs) }).apply { acceptsNoPassword = true }
        val sources = FakeLocalSourceGateway()
        val thumbnails = FakeThumbnailStore()
        val changedFolders = ArrayList<RemoteDocument>()
        var serversChanges = 0
        val listener = object : DocumentsListener {
            override fun serversChanged() {
                serversChanges++
            }

            override fun folderChanged(folder: RemoteDocument) {
                changedFolders += folder
            }
        }

        private fun coordinator(lastSession: FakeLastSessionStore) =
            SessionCoordinator(engine, hosts, knownHosts, FakeSecretVault(), clock, dispatchers, lastSession)

        val appsLastSession = FakeLastSessionStore()
        val app = coordinator(appsLastSession)
        val own = coordinator(FakeLastSessionStore())
        val transfers = TransferRemoteFileService(
            coordinator = app,
            localFileGateway = FakeLocalFileGateway(),
            clock = clock,
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = dispatchers,
            managerScope = test.backgroundScope,
            localSourceGateway = sources,
        )
        val documents = ServeDocumentsService(
            sessions = own,
            hostRepository = hosts,
            preferences = preferences,
            transfers = transfers,
            localSources = sources,
            thumbnails = ThumbnailService(own, thumbnails, FakeNetworkMonitor(), preferences, dispatchers, test.backgroundScope),
            listener = listener,
            clock = clock,
            scope = test.backgroundScope,
        )

        suspend fun save(id: String, name: String = id, address: String = "192.0.2.1", connectedAt: Long? = 1L): HostProfile {
            val profile = HostProfile(HostId(id), name, HostAddress(address), "demo", AuthMethod.None, lastConnectedAtEpochMillis = connectedAt)
            knownHosts.trust(KnownHost(address, 22, engine.serverFingerprint, 1L))
            hosts.upsert(profile)
            return profile
        }

        fun folder(path: RemotePath) {
            fs.nodes[path] = FakeSftpSession.dirNode(path)
        }
    }

    private val nas = HostId("nas")
    private val start = RemoteDocument(nas, null)
    private fun at(path: String) = RemoteDocument(nas, RemotePath.of(path))
    private fun DocumentFolder.names() = nodes.map { it.name }
    private fun <T> DomainResult<T, SftpError>.value(): T = (this as DomainResult.Success).value

    @Test
    fun `the servers connected to at least once are on offer, and the picker is told when they change`() = runTest {
        val w = World(this)
        w.save("nas")
        w.save("new", connectedAt = null)
        backgroundScope.launch { w.documents.keepUpToDate() }
        runCurrent()

        assertEquals(listOf("nas"), w.documents.servers().map { it.name })
        assertEquals(1, w.serversChanges)

        w.hosts.updateLastConnected(nas, 99L)
        runCurrent()
        assertEquals(1, w.serversChanges, "being used changes nothing that is shown")

        w.save("nas", name = "casa")
        runCurrent()
        assertEquals(listOf("casa"), w.documents.servers().map { it.name })
        assertEquals(2, w.serversChanges)
    }

    @Test
    fun `a server opens in its start folder, without opening it in Portus`() = runTest {
        val w = World(this)
        w.save("nas")
        w.fs.putFile(RemotePath.of("/home/demo/b.txt"), ByteArray(3))
        w.folder(RemotePath.of("/home/demo/zeta"))
        val pipe = RemotePath.of("/home/demo/pipe")
        w.fs.nodes[pipe] = FakeSftpSession.fileNode(pipe).copy(isSpecial = true)

        val folder = w.documents.list(start)

        assertEquals(DocumentFolder(home, folder.nodes), folder)
        assertEquals(listOf("zeta", "b.txt"), folder.names(), "a pipe can not be sent anywhere")
        assertTrue(w.app.sessions.value.isEmpty())
        assertNull(w.appsLastSession.record.value)
        assertEquals(emptyList<RemoteDocument>(), w.changedFolders, "nobody is waiting for news")
    }

    @Test
    fun `dotfiles show up only if they do in Portus`() = runTest {
        val w = World(this)
        w.save("nas")
        w.fs.putFile(RemotePath.of("/home/demo/.bashrc"), ByteArray(3))
        w.preferences.update { it.copy(showDotfiles = false) }

        assertEquals(emptyList<String>(), w.documents.list(start).names())
    }

    @Test
    fun `a slow folder does not hold the picker, which is told when it is ready`() = runTest {
        val w = World(this)
        w.save("nas")
        w.fs.putFile(RemotePath.of("/home/demo/b.txt"), ByteArray(3))
        val answer = CompletableDeferred<Unit>()
        var listings = 0
        w.fs.listGate = {
            listings++
            answer.await()
        }

        assertEquals(DocumentFolder(isLoading = true), w.documents.list(start))
        assertTrue(currentTime <= 2_000L)

        answer.complete(Unit)
        runCurrent()
        assertEquals(emptyList<RemoteDocument>(), w.changedFolders, "the picker is not listening yet")
        advanceTimeBy(500L)
        assertEquals(listOf(start), w.changedFolders)

        val folder = w.documents.list(start)
        assertEquals(listOf("b.txt"), folder.names())
        assertFalse(folder.isLoading)
        assertEquals(1, listings, "what it was told about is not listed again")
    }

    @Test
    fun `a folder seen a while ago is listed again`() = runTest {
        val w = World(this)
        w.save("nas")
        w.documents.list(start)
        w.fs.putFile(RemotePath.of("/home/demo/new.txt"), ByteArray(3))

        advanceTimeBy(6_000L)

        assertEquals(listOf("new.txt"), w.documents.list(start).names())
    }

    @Test
    fun `a server that does not answer says so, and is asked again later`() = runTest {
        val w = World(this)
        w.save("nas")
        w.engine.reachable = false

        assertEquals(DocumentFolder(error = SftpError.Unreachable("192.0.2.1", 22)), w.documents.list(start))

        w.engine.reachable = true
        advanceTimeBy(6_000L)
        assertEquals(DocumentFolder(home), w.documents.list(start))
    }

    @Test
    fun `the connection closes some time after the last use`() = runTest {
        val w = World(this)
        w.save("nas")
        w.documents.list(start)
        val session = w.engine.lastSession!!

        advanceTimeBy(119_000L)
        w.documents.find(at("/home/demo"))
        advanceTimeBy(119_000L)
        assertTrue(session.isAlive)

        advanceTimeBy(2_000L)
        assertFalse(session.isAlive)
    }

    @Test
    fun `a server deleted or changed in Portus is left at once`() = runTest {
        val w = World(this)
        w.save("nas")
        backgroundScope.launch { w.documents.keepUpToDate() }
        w.documents.list(start)
        val session = w.engine.lastSession!!

        w.hosts.delete(nas)
        runCurrent()

        assertFalse(session.isAlive)
        assertEquals(SftpError.Failed(FailureReason.HOST_MISSING), w.documents.list(start).error)
    }

    @Test
    fun `a file is found and read, by its link too`() = runTest {
        val w = World(this)
        w.save("nas")
        val bytes = ByteArray(700_000) { (it % 251).toByte() }
        w.fs.putFile(RemotePath.of("/srv/film.mkv"), bytes)
        val link = RemotePath.of("/home/demo/film")
        w.fs.nodes[link] = FakeSftpSession.fileNode(link, 13).let {
            RemoteNode.Symlink(it.name, link, "/srv/film.mkv", false, 13, it.permissions, it.owner, it.group, it.modifiedAtEpochMillis)
        }
        w.documents.list(start)

        assertEquals(700_000L, w.documents.find(at("/home/demo/film")).value().sizeBytes)

        val reader = w.documents.read(at("/home/demo/film")).value()
        val read = ByteArray(700_000)
        assertEquals(DomainResult.ok(700_000), reader.readAt(0L, read, read.size))
        assertEquals(700_000L, reader.sizeBytes)
        assertArrayEquals(bytes, read)
        reader.close()

        assertEquals(DomainResult.err(SftpError.InvalidPath("/home/demo")), w.documents.read(start))
        assertEquals(DomainResult.err(SftpError.NotFound(RemotePath.of("/no"))), w.documents.read(at("/no")))
    }

    @Test
    fun `reading goes on after the connection drops`() = runTest {
        val w = World(this)
        w.save("nas")
        val bytes = ByteArray(700_000) { (it % 251).toByte() }
        w.fs.putFile(RemotePath.of("/srv/film.mkv"), bytes)
        val reader = w.documents.read(at("/srv/film.mkv")).value()
        reader.readAt(0L, ByteArray(10), 10)

        w.engine.lastSession!!.close()

        val end = ByteArray(10)
        assertEquals(DomainResult.ok(10), reader.readAt(699_990L, end, 10))
        assertArrayEquals(bytes.copyOfRange(699_990, 700_000), end)
        reader.close()
    }

    @Test
    fun `something new never takes the place of what is there`() = runTest {
        val w = World(this)
        w.save("nas")
        w.fs.putFile(RemotePath.of("/home/demo/foto.jpg"), ByteArray(3))
        w.documents.list(start)

        assertEquals(at("/home/demo/foto (1).jpg"), w.documents.create(start, "foto.jpg", isFolder = false).value())
        assertEquals(at("/home/demo/mis.fotos"), w.documents.create(start, "mis.fotos", isFolder = true).value())

        assertEquals(listOf(start, start), w.changedFolders)
        assertEquals(listOf("mis.fotos", "foto (1).jpg", "foto.jpg").sorted(), w.documents.list(start).names().sorted())
        assertEquals(3, w.fs.contents.getValue(RemotePath.of("/home/demo/foto.jpg")).size)
    }

    @Test
    fun `what another app saves is uploaded over the file, as one more transfer`() = runTest {
        val w = World(this)
        w.save("nas", name = "Casa")
        val path = RemotePath.of("/home/demo/nota.txt")
        w.fs.putFile(path, "vieja".toByteArray())

        val draft = w.documents.startWriting(at("/home/demo/nota.txt"), keepContents = false).value()
        assertEquals(0, w.sources.contentsOf(draft.ref)!!.size)
        w.sources.add(draft.ref, "nota.txt", "nueva".toByteArray())
        val id = w.documents.save(draft).value()
        advanceTimeBy(5_000L)

        val task = w.transfers.tasks.value.single { it.id == id }
        assertTrue(task.state is TransferState.Completed, "${task.state}")
        assertEquals("Casa", task.hostName)
        assertEquals("nueva", w.fs.contents.getValue(path).decodeToString())
        assertEquals(setOf(path), w.fs.contents.keys)
        assertNull(w.sources.contentsOf(draft.ref), "the phone copy goes away")
    }

    @Test
    fun `a file opened to change it starts with what it has`() = runTest {
        val w = World(this)
        w.save("nas")
        w.fs.putFile(RemotePath.of("/home/demo/nota.txt"), "vieja".toByteArray())

        val draft = w.documents.startWriting(at("/home/demo/nota.txt"), keepContents = true).value()
        assertEquals("vieja", w.sources.contentsOf(draft.ref)!!.decodeToString())

        w.documents.discard(draft)
        assertNull(w.sources.contentsOf(draft.ref))
        assertEquals(emptyList<Any>(), w.transfers.tasks.value)
    }

    @Test
    fun `saving twice in a row leaves the last version`() = runTest {
        val w = World(this)
        w.save("nas")
        val path = RemotePath.of("/home/demo/nota.txt")
        w.fs.putFile(path, ByteArray(0))
        val slow = CompletableDeferred<Unit>()
        var isFirst = true
        w.fs.chunkGate = { _, _ ->
            if (isFirst) {
                isFirst = false
                slow.await()
            }
        }
        suspend fun write(text: String) {
            val draft = w.documents.startWriting(at("/home/demo/nota.txt"), keepContents = false).value()
            w.sources.add(draft.ref, "nota.txt", text.toByteArray())
            w.documents.save(draft).value()
            runCurrent()
        }

        write("primera")
        write("segunda")
        slow.complete(Unit)
        advanceTimeBy(5_000L)

        assertEquals("segunda", w.fs.contents.getValue(path).decodeToString())
        assertEquals(1, w.transfers.tasks.value.size, "the version left behind is not a failed transfer")
    }

    @Test
    fun `a photo has its thumbnail and a text has none`() = runTest {
        val w = World(this)
        w.save("nas")
        w.fs.putFile(RemotePath.of("/home/demo/foto.jpg"), ByteArray(2_000))
        w.fs.putFile(RemotePath.of("/home/demo/nota.txt"), ByteArray(2_000))
        w.documents.list(start)

        assertNotNull(w.documents.thumbnailOf(at("/home/demo/foto.jpg")))
        assertNotNull(w.documents.thumbnailOf(at("/home/demo/foto.jpg")))
        assertNull(w.documents.thumbnailOf(at("/home/demo/nota.txt")))
        assertEquals(1, w.thumbnails.storeCalls, "it is downloaded once")
    }

    @Test
    fun `with the app lock on, it has to be opened, and it closes when nobody looks any more`() = runTest {
        val w = World(this)
        assertFalse(w.documents.isLocked())

        w.preferences.update { it.copy(appLockEnabled = true, appLockGrace = LockGracePeriod.of(0)) }
        assertTrue(w.documents.isLocked())

        w.documents.unlock()
        repeat(3) {
            advanceTimeBy(100_000L)
            assertFalse(w.documents.isLocked(), "still in use")
        }
        advanceTimeBy(121_000L)
        assertTrue(w.documents.isLocked())
    }

    private companion object {
        val home: RemotePath = RemotePath.of("/home/demo")
    }
}
