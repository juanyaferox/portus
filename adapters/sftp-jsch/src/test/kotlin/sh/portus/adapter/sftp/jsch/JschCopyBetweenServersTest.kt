package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.sftp.server.FileHandle
import org.apache.sshd.sftp.server.SftpEventListener
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.RetryPolicy
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

/** Copies between two embedded servers through the whole engine: [pc] is read and [nas] written. */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JschCopyBetweenServersTest {

    /** A server of its own, over the folder [root]. */
    private class Server(val name: String, dir: Path) : SftpEventListener {
        val root: Path = dir.resolve(name).createDirectories()
        var id = HostId("unset")
        private val moved = AtomicLong()

        /** How much was read or written of the files it holds. */
        val bytesMoved: Long get() = moved.get()

        /** How many times the first byte of a file was read or written. */
        val starts = AtomicInteger()

        /** Told of each block before it is read or written, with [bytesMoved] so far; it may close the session. */
        @Volatile
        var onBlock: (ServerSession, bytesBefore: Long) -> Unit = { _, _ -> }

        val sshd: SshServer = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(dir.resolve("$name.ser"))
            setPasswordAuthenticator { _, password, _ -> password == "pw" }
            subsystemFactories = listOf(SftpSubsystemFactory.Builder().build().also { it.addSftpEventListener(this@Server) })
            fileSystemFactory = VirtualFileSystemFactory(root)
            CoreModuleProperties.TCP_NODELAY.set(this, true)
        }

        override fun reading(session: ServerSession, remoteHandle: String, localHandle: FileHandle, offset: Long, data: ByteArray, dataOffset: Int, dataLen: Int) =
            block(session, offset, dataLen)

        override fun writing(session: ServerSession, remoteHandle: String, localHandle: FileHandle, offset: Long, data: ByteArray, dataOffset: Int, dataLen: Int) =
            block(session, offset, dataLen)

        private fun block(session: ServerSession, offset: Long, length: Int) {
            onBlock(session, bytesMoved)
            if (offset == 0L) starts.incrementAndGet()
            moved.addAndGet(length.toLong())
        }

        /** Every item below [root], by its path from there. */
        fun items(): Set<String> = Files.walk(root).use { all -> all.filter { it != root }.map { root.relativize(it).toString() }.toList().toSet() }
    }

    private class Rig(dir: Path) {
        val pc = Server("pc", dir)
        val nas = Server("nas", dir)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val dispatchers = TestDispatcherProvider(Dispatchers.IO)
        private val hosts = FakeHostRepository()
        private val knownHosts = FakeKnownHostRepository()
        private val vault = FakeSecretVault()
        val coordinator = SessionCoordinator(JschSftpEngine(), hosts, knownHosts, vault, FakeClock(), dispatchers, FakeLastSessionStore())
        val service = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = FakeLocalFileGateway(),
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = dispatchers,
            managerScope = scope,
            retryPolicy = RetryPolicy(baseDelayMillis = 20L, maxDelayMillis = 20L),
        )

        suspend fun connect() {
            val ids = SequentialIdGenerator()
            for (server in listOf(pc, nas)) {
                server.sshd.start()
                val request = SaveHostRequest(name = server.name, host = "127.0.0.1", port = server.sshd.port, username = "demo", auth = AuthInput.Password("pw"))
                server.id = (ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, ids).saveHost(request) as DomainResult.Success).value.id
                val stranger = (coordinator.connect(server.id) as DomainResult.Failure).error as SftpError.HostKeyUnknown
                knownHosts.trust(KnownHost(stranger.host, stranger.port, stranger.fingerprint, 1L))
                assertTrue(coordinator.connect(server.id) is DomainResult.Success)
            }
        }

        suspend fun copy(vararg names: String, replacing: Set<String> = emptySet()): List<TransferId> {
            val queued = service.copyBetweenServers(
                from = pc.id,
                sources = names.map { RemotePath.of("/$it") },
                to = nas.id,
                destinationDir = RemotePath.of("/"),
                replacing = replacing.map { RemotePath.of("/$it") }.toSet(),
            )
            return (queued as DomainResult.Success).value
        }

        suspend fun finish(): List<TransferTask> = service.tasks.first { all -> all.isNotEmpty() && all.all { it.isFinished } }

        fun close() {
            scope.cancel()
            listOf(pc, nas).forEach { it.sshd.stop(true) }
        }
    }

    private fun test(dir: Path, block: suspend Rig.() -> Unit) = runBlocking {
        val rig = Rig(dir)
        try {
            rig.connect()
            rig.block()
        } finally {
            rig.close()
        }
    }

    private fun bytes(size: Int, seed: Int = 7) = ByteArray(size) { (it * seed + it / 251).toByte() }

    private val big = bytes(24 * MB)
    private val huge by lazy { bytes(80 * MB) }

    @Test
    fun `A big file arrives whole, and the reading waits when the writing does`(@TempDir dir: Path) = test(dir) {
        pc.root.resolve("film.mkv").writeBytes(huge)
        val go = CountDownLatch(1)
        nas.onBlock = { _, _ -> go.await() }

        copy("film.mkv")
        var seen = -1L
        while (seen != pc.bytesMoved || seen == 0L) {
            seen = pc.bytesMoved
            delay(500)
        }
        // Mostly requests on their way, which the server answers from its disk at once.
        assertTrue(seen < 24 * MB, "it read ahead $seen")
        go.countDown()

        assertTrue(finish().single().state is TransferState.Completed, "${service.tasks.value}")
        assertArrayEquals(huge, nas.root.resolve("film.mkv").readBytes())
        assertEquals(setOf("film.mkv"), nas.items())
    }

    @Test
    fun `If either server cuts the link again and again, a big file goes on from the byte it reached`(@TempDir dir: Path) = test(dir) {
        pc.root.resolve("film.mkv").writeBytes(huge)
        val cuts = AtomicInteger()
        for ((server, megabytes) in listOf(pc to listOf(10L, 30L, 50L), nas to listOf(20L, 40L, 60L))) {
            val written = ConcurrentLinkedQueue(megabytes.map { it * MB })
            server.onBlock = { session, _ ->
                val next = written.peek()
                if (next != null && nas.bytesMoved >= next && written.remove(next)) {
                    cuts.incrementAndGet()
                    session.close(true)
                }
            }
        }

        copy("film.mkv")

        assertTrue(finish().single().state is TransferState.Completed, "${service.tasks.value}")
        assertEquals(6, cuts.get())
        assertArrayEquals(huge, nas.root.resolve("film.mkv").readBytes())
        assertEquals(setOf("film.mkv"), nas.items())
        assertEquals(listOf(1, 1), listOf(pc, nas).map { it.starts.get() }, "it started over")
    }

    @Test
    fun `A folder arrives whole although the link is cut in the middle`(@TempDir dir: Path) = test(dir) {
        val fotos = pc.root.resolve("fotos")
        fotos.resolve("2026/dic/vacia").createDirectories()
        repeat(40) { fotos.resolve("2026/foto $it.jpg").writeBytes(bytes(60_000, seed = it + 1)) }
        fotos.resolve("2026/dic/it's [1]*.raw").writeBytes(bytes(3 * MB))
        Files.createSymbolicLink(fotos.resolve("portada.jpg"), Path.of("2026/foto 1.jpg"))
        val cut = AtomicBoolean()
        pc.onBlock = { session, before -> if (before > 2 * MB && cut.compareAndSet(false, true)) session.close(true) }

        copy("fotos")

        val task = finish().single()
        assertTrue(task.state is TransferState.Completed, "${task.state}")
        assertEquals(FolderFiles(found = 42, done = 42, failed = 0, listed = true), task.folderFiles)
        assertTrue(cut.get())
        assertEquals(pc.items(), nas.items())
        for (file in Files.walk(pc.root).use { all -> all.filter(Files::isRegularFile).toList() }) {
            assertArrayEquals(file.readBytes(), nas.root.resolve(pc.root.relativize(file).toString()).readBytes(), file.name)
        }
    }

    @Test
    fun `Names already taken stay, unless the file is to be replaced`(@TempDir dir: Path) = test(dir) {
        for (name in listOf("a.txt", "b.txt")) {
            pc.root.resolve(name).writeText("new")
            nas.root.resolve(name).writeText("old")
        }
        for (server in listOf(pc, nas)) server.root.resolve("conf").createDirectories().resolve("${server.name}.conf").writeText(server.name)

        copy("a.txt", "b.txt", "conf", replacing = setOf("a.txt"))
        finish()

        assertEquals(setOf("a.txt", "b.txt", "b (1).txt", "conf", "conf/nas.conf", "conf (1)", "conf (1)/pc.conf"), nas.items())
        assertEquals(listOf("new", "old", "new"), listOf("a.txt", "b.txt", "b (1).txt").map { nas.root.resolve(it).readText() })
    }

    @Test
    fun `Cancelled in the middle, it leaves nothing on the other server`(@TempDir dir: Path) = test(dir) {
        pc.root.resolve("film.mkv").writeBytes(big)
        nas.onBlock = { _, before -> if (before > 6 * MB) service.cancelAllActive() }

        copy("film.mkv")

        assertEquals(TransferState.Cancelled, finish().single().state)
        while (nas.items().isNotEmpty()) delay(20)
        assertTrue(pc.root.resolve("film.mkv").exists())
        for (server in listOf(pc, nas)) {
            assertTrue(coordinator.withConnectedSession(server.id) { it.listDirectory(RemotePath.of("/")) } is DomainResult.Success, server.name)
        }
    }

    private companion object {
        const val MB = 1024 * 1024
    }
}
