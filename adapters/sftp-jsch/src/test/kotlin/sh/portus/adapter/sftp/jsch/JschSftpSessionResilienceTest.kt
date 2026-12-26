package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.session.SessionListener
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.sftp.server.DirectoryHandle
import org.apache.sshd.sftp.server.FileHandle
import org.apache.sshd.sftp.server.SftpEventListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.ByteArrayUploadSource
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.service.SessionCoordinator
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

/** A browsing session over a server, or a link, that stops answering. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JschSftpSessionResilienceTest {

    @TempDir
    lateinit var tempDir: Path

    private suspend fun SftpSession.namesIn(path: String): List<String> =
        (listDirectory(RemotePath.of(path)) as DomainResult.Success).value.map { it.name }.sorted()

    private fun TestServer.folder(name: String, files: Int): Path =
        Files.createDirectories(root.resolve(name)).also { dir -> repeat(files) { Files.write(dir.resolve("$it.txt"), testBytes(10)) } }

    private fun assertQuick(what: String, block: suspend () -> Unit) = runBlocking {
        val millis = measureTimeMillis { block() }
        assertTrue(millis < 3_000, "$what took $millis ms")
    }

    @Test
    fun `Disconnecting does not wait for a folder the server does not open`(): Unit = runBlocking {
        StuckAt("stuck").use { stuck ->
            TestServer(tempDir, events = stuck).use { server ->
                server.folder("stuck", files = 1)
                val session = JschSftpEngine().connectTo(server.port)
                val listing = async(Dispatchers.IO) { session.listDirectory(RemotePath.of("/stuck")) }
                stuck.await()

                assertQuick("disconnecting") { session.close() }
                assertQuick("the listing") { assertTrue(listing.await() is DomainResult.Failure) }
            }
        }
    }

    @Test
    fun `Disconnecting does not wait for an upload blocked on a dead link`(): Unit = runBlocking {
        // A server that would take it all at once: it is the link that stops the upload.
        TestServer(tempDir, configure = { CoreModuleProperties.WINDOW_SIZE.set(this, 32L * 1024 * 1024) }).use { server ->
            FaultyLink(server.port).use { link ->
                val session = JschSftpEngine().connectTo(link.port)
                val upload = async(Dispatchers.IO) {
                    session.transferOps!!.uploadFrom(
                        RemotePath.of("/file.bin"),
                        ByteArrayUploadSource(testBytes(32 * 1024 * 1024)),
                        onProgress = { done, _ -> if (done > 0L) link.frozen = true },
                    )
                }
                while (!link.frozen) delay(5)
                delay(500) // for the buffers in between to fill up and block the writer

                assertQuick("disconnecting") { session.close() }
                assertQuick("the upload") { assertTrue(upload.await() is DomainResult.Failure) }
            }
        }
    }

    @Test
    fun `A silent server times out without killing the rest of the session`(): Unit = runBlocking {
        StuckAt("stuck").use { stuck ->
            TestServer(tempDir, events = stuck).use { server ->
                server.folder("stuck", files = 1)
                server.folder("good", files = 2)
                val session = JschSftpEngine(null, LinkPatience(browseIdleMillis = 1_500L)).connectTo(server.port)

                val result = withTimeoutOrNull(10_000L) {
                    session.listDirectory(RemotePath.of("/stuck"))
                }
                assertNotNull(result, "stuck listing did not time out")
                assertEquals(DomainResult.err(SftpError.Failed(FailureReason.SERVER_TIMED_OUT)), result)
                assertTrue(session.isAlive, "the SSH session should stay open for other folders")
                assertQuick("the next folder") { assertEquals(listOf("0.txt", "1.txt"), session.namesIn("/good")) }
                session.close()
            }
        }
    }

    @Test
    fun `A slow folder that keeps sending entries is not cut off`(): Unit = runBlocking {
        val batches = AtomicInteger(0)
        val slow = object : SftpEventListener {
            override fun readingEntries(session: ServerSession, remoteHandle: String, localHandle: DirectoryHandle) {
                if (localHandle.file.fileName?.toString() == "slow") {
                    batches.incrementAndGet()
                    Thread.sleep(300)
                }
            }
        }
        TestServer(tempDir, events = slow).use { server ->
            // Enough entries for several READDIR replies so total time exceeds browseIdleMillis.
            server.folder("slow", files = 1_500)
            val session = JschSftpEngine(null, LinkPatience(browseIdleMillis = 1_500L)).connectTo(server.port)

            var names: List<String> = emptyList()
            val millis = measureTimeMillis {
                names = session.namesIn("/slow")
            }
            assertEquals(1_500, names.size)
            assertTrue(millis >= 1_600L, "listing finished too fast ($millis ms, ${batches.get()} batches) to prove the deadline was reset")
            session.close()
        }
    }

    @Test
    fun `Leaving a folder the server does not open leaves the session free for the next one`(): Unit = runBlocking {
        StuckAt("stuck").use { stuck ->
            TestServer(tempDir, events = stuck).use { server ->
                server.folder("stuck", files = 1)
                server.folder("good", files = 2)
                val session = JschSftpEngine().connectTo(server.port)
                val listing = launch(Dispatchers.IO) { session.listDirectory(RemotePath.of("/stuck")) }
                stuck.await()

                listing.cancel()
                val next = withTimeoutOrNull(4_000L) { session.namesIn("/good") }
                assertEquals(listOf("0.txt", "1.txt"), next)
                session.close()
            }
        }
    }

    @Test
    fun `A slow operation does not make the health probe open a second session`(): Unit = runBlocking {
        val removed = AtomicInteger(0)
        val slow = object : SftpEventListener {
            override fun removing(session: ServerSession, path: Path, isDirectory: Boolean) {
                removed.incrementAndGet()
                Thread.sleep(80)
            }
        }
        TestServer(tempDir, events = slow).use { server ->
            server.folder("big", files = 50)
            val real = JschSftpEngine()
            val connects = AtomicInteger(0)
            val countingEngine = object : SftpEngine {
                override suspend fun connect(
                    target: ConnectionTarget,
                    credentials: ResolvedCredentials,
                    hostKeyVerifier: HostKeyVerifier,
                ): DomainResult<SftpSession, SftpError> {
                    connects.incrementAndGet()
                    return real.connect(target, credentials, hostKeyVerifier)
                }
            }
            val hosts = FakeHostRepository()
            val known = FakeKnownHostRepository()
            val vault = FakeSecretVault()
            val hostId = HostId("h1")
            val vaultRef = "host-vault-ref"
            vault.store(vaultRef, "pw")
            hosts.upsert(
                HostProfile(
                    id = hostId,
                    name = "test",
                    address = HostAddress("127.0.0.1", server.port),
                    username = "test",
                    authMethod = AuthMethod.Password(vaultRef),
                ),
            )
            val coordinator = SessionCoordinator(
                sftpEngine = countingEngine,
                hostRepository = hosts,
                knownHostRepository = known,
                secretVault = vault,
                clock = FakeClock(),
                dispatchers = TestDispatcherProvider(Dispatchers.IO),
                lastSessionStore = FakeLastSessionStore(),
            )
            // First connect asks to trust host key; trust it and connect cleanly.
            val first = coordinator.connect(hostId)
            val fp = ((first as DomainResult.Failure).error as SftpError.HostKeyUnknown).fingerprint
            assertTrue(coordinator.trustHostKeyAndConnect(hostId, fp) is DomainResult.Success)
            val connectsAfterOpen = connects.get()

            val deleting = async(Dispatchers.IO) {
                coordinator.withActiveSession(hostId) { it.delete(RemotePath.of("/big")) }
            }
            while (removed.get() < 3) delay(10)

            coordinator.checkSessions(roundTrip = true, timeoutMillis = 2_000L)

            assertEquals(connectsAfterOpen, connects.get(), "health probe should not open another session")
            assertEquals(SessionStatus.Connected, coordinator.sessions.value[hostId]?.status)
            assertEquals(DomainResult.ok(Unit), deleting.await())
            coordinator.disconnect(hostId)
        }
    }

    @Test
    fun `Browsing goes on while a folder is deleted and a file is copied`(): Unit = runBlocking {
        val removed = AtomicInteger(0)
        val slow = object : SftpEventListener {
            override fun removing(session: ServerSession, path: Path, isDirectory: Boolean) {
                removed.incrementAndGet()
                Thread.sleep(50)
            }

            override fun writing(session: ServerSession, remoteHandle: String, localHandle: FileHandle, offset: Long, data: ByteArray, dataOffset: Int, dataLen: Int) =
                Thread.sleep(50)
        }
        TestServer(tempDir, events = slow).use { server ->
            server.folder("big", files = 100)
            server.folder("good", files = 2)
            Files.write(server.root.resolve("movie.bin"), testBytes(3 * 1024 * 1024))
            val session = JschSftpEngine().connectTo(server.port)

            val deleting = async(Dispatchers.IO) { session.delete(RemotePath.of("/big")) }
            while (removed.get() < 5) delay(5)
            assertQuick("a folder during the deletion") { assertEquals(2, session.namesIn("/good").size) }
            assertTrue(deleting.isActive, "the deletion was over already")
            assertEquals(DomainResult.ok(Unit), deleting.await())
            assertTrue(Files.notExists(server.root.resolve("big")))

            val copying = async(Dispatchers.IO) { session.copy(RemotePath.of("/movie.bin"), RemotePath.of("/copy.bin")) }
            while (Files.notExists(server.root.resolve("copy.bin"))) delay(5)
            assertQuick("a folder during the copy") { assertEquals(2, session.namesIn("/good").size) }
            assertTrue(copying.isActive, "the copy was over already")
            assertEquals(DomainResult.ok(Unit), copying.await())
            assertEquals(-1L, Files.mismatch(server.root.resolve("movie.bin"), server.root.resolve("copy.bin")))
            session.close()
        }
    }

    @Test
    fun `A server limited to one channel queues concurrent browse calls instead of failing`(): Unit = runBlocking {
        val slow = object : SftpEventListener {
            override fun readingEntries(session: ServerSession, remoteHandle: String, localHandle: DirectoryHandle) {
                if (localHandle.file.fileName?.toString() == "first") Thread.sleep(250)
            }
        }
        TestServer(
            tempDir,
            events = slow,
            configure = { capChannelsPerSession(1) },
        ).use { server ->
            server.folder("first", files = 2)
            server.folder("second", files = 3)
            val session = JschSftpEngine().connectTo(server.port)

            val first = async(Dispatchers.IO) { session.namesIn("/first") }
            val second = async(Dispatchers.IO) { session.namesIn("/second") }

            assertEquals(listOf("0.txt", "1.txt"), first.await())
            assertEquals(listOf("0.txt", "1.txt", "2.txt"), second.await())
            session.close()
        }
    }

    @Test
    fun `Waiting for the only channel does not count as a silent server`(): Unit = runBlocking {
        val removed = AtomicInteger(0)
        val slow = object : SftpEventListener {
            override fun removing(session: ServerSession, path: Path, isDirectory: Boolean) {
                removed.incrementAndGet()
                Thread.sleep(200)
            }
        }
        TestServer(tempDir, events = slow, configure = { capChannelsPerSession(1) }).use { server ->
            server.folder("big", files = 15)
            val session = JschSftpEngine(null, LinkPatience(browseIdleMillis = 1_000L)).connectTo(server.port)

            val deleting = async(Dispatchers.IO) { session.delete(RemotePath.of("/big")) }
            while (removed.get() < 1) delay(5)
            assertEquals(DomainResult.ok(Unit), session.mkdir(RemotePath.of("/new")))
            assertEquals(DomainResult.ok(Unit), deleting.await())
            session.close()
        }
    }

    @Test
    fun `A change the server takes long to make is not cut off`(): Unit = runBlocking {
        val slow = object : SftpEventListener {
            override fun removing(session: ServerSession, path: Path, isDirectory: Boolean) = Thread.sleep(3_000)
        }
        TestServer(tempDir, events = slow).use { server ->
            Files.write(server.root.resolve("huge.bin"), testBytes(10))
            val session = JschSftpEngine(null, LinkPatience(browseIdleMillis = 1_000L)).connectTo(server.port)

            assertEquals(DomainResult.ok(Unit), session.delete(RemotePath.of("/huge.bin")))
            session.close()
        }
    }

    @Test
    fun `Leaving folders while their channel opens leaves none open on the server`(): Unit = runBlocking {
        val channels = ChannelCount(openMillis = 300)
        StuckAt("stuck").use { stuck ->
            TestServer(tempDir, events = stuck, configure = { count(channels) }).use { server ->
                server.folder("stuck", files = 1)
                server.folder("good", files = 2)
                val session = JschSftpEngine().connectTo(server.port)
                val stuckListing = launch(Dispatchers.IO) { session.listDirectory(RemotePath.of("/stuck")) }
                stuck.await()

                repeat(3) {
                    val before = channels.asked.get()
                    val leaving = launch(Dispatchers.IO) { session.listDirectory(RemotePath.of("/good")) }
                    while (channels.asked.get() == before) delay(5)
                    leaving.cancel()
                    leaving.join()
                }
                assertEquals(listOf("0.txt", "1.txt"), session.namesIn("/good"))

                // The stuck one and the one kept for the next folder.
                val over = System.currentTimeMillis() + 5_000L
                while (channels.open.get() > 2 && System.currentTimeMillis() < over) delay(20)
                assertEquals(2, channels.open.get(), "channels open on the server")
                stuckListing.cancel()
                session.close()
            }
        }
    }

    @Test
    fun `A server that opens the channel but never speaks SFTP does not hang the connection`(): Unit = runBlocking {
        TestServer(tempDir, configure = { subsystemFactories = listOf(MuteSubsystem) }).use { server ->
            val engine = JschSftpEngine(null, LinkPatience(browseIdleMillis = 500L))
            assertQuick("giving up") { assertTrue(engine.tryConnect(server.port) is DomainResult.Failure) }
        }
    }

    @Test
    fun `A connection cancelled while it opens is not left open`(): Unit = runBlocking {
        val sessions = AtomicInteger(0)
        val count = object : SessionListener {
            override fun sessionCreated(session: Session) { sessions.incrementAndGet() }
            override fun sessionClosed(session: Session) { sessions.decrementAndGet() }
        }
        val channels = ChannelCount(openMillis = 300)
        TestServer(tempDir, configure = { count(channels); addSessionListener(count) }).use { server ->
            val connecting = launch(Dispatchers.IO) { JschSftpEngine().tryConnect(server.port) }
            while (channels.asked.get() == 0) delay(5)
            connecting.cancel()
            connecting.join()

            val over = System.currentTimeMillis() + 5_000L
            while (sessions.get() > 0 && System.currentTimeMillis() < over) delay(20)
            assertEquals(0, sessions.get(), "connections left open")
        }
    }

    @Test
    fun `Disconnecting from a cancelled coroutine still closes the connection`(): Unit = runBlocking {
        TestServer(tempDir).use { server ->
            val session = JschSftpEngine().connectTo(server.port)
            launch {
                cancel()
                runCatching { session.close() }
            }.join()
            assertFalse(session.isAlive)
            session.close()
        }
    }

    @Test
    fun `A channel given up by one folder is offered to the one waiting for it`(): Unit = runBlocking {
        val removed = AtomicInteger(0)
        StuckAt("stuck").use { stuck ->
            val slowAndStuck = object : SftpEventListener {
                override fun readingEntries(session: ServerSession, remoteHandle: String, localHandle: DirectoryHandle) =
                    stuck.readingEntries(session, remoteHandle, localHandle)

                override fun removing(session: ServerSession, path: Path, isDirectory: Boolean) {
                    removed.incrementAndGet()
                    Thread.sleep(200)
                }
            }
            TestServer(tempDir, events = slowAndStuck, configure = { capChannelsPerSession(2) }).use { server ->
                server.folder("stuck", files = 1)
                server.folder("big", files = 50)
                server.folder("good", files = 2)
                val session = JschSftpEngine().connectTo(server.port)
                val leaving = launch(Dispatchers.IO) { session.listDirectory(RemotePath.of("/stuck")) }
                stuck.await()
                val deleting = async(Dispatchers.IO) { session.delete(RemotePath.of("/big")) }
                while (removed.get() < 1) delay(5)
                val waiting = async(Dispatchers.IO) { session.namesIn("/good") }
                delay(300) // for the server to refuse it a channel of its own

                leaving.cancel()
                assertQuick("the folder that waited") { assertEquals(listOf("0.txt", "1.txt"), waiting.await()) }
                assertTrue(deleting.isActive, "the deletion was over already")
                session.close()
                deleting.await()
            }
        }
    }

    @Test
    fun `Leaving a folder on a server with a single channel leaves it for the next one`(): Unit = runBlocking {
        StuckAt("stuck").use { stuck ->
            // As OpenSSH does, it counts a channel until what ran on it ends, a moment after it is closed.
            TestServer(tempDir, events = stuck, configure = { capChannelsPerSession(1, freesAfterMillis = 300) }).use { server ->
                server.folder("stuck", files = 1)
                server.folder("good", files = 2)
                val session = JschSftpEngine().connectTo(server.port)
                val leaving = launch(Dispatchers.IO) { session.listDirectory(RemotePath.of("/stuck")) }
                stuck.await()

                leaving.cancel()
                assertEquals(listOf("0.txt", "1.txt"), session.namesIn("/good"))
                session.close()
            }
        }
    }
}
