package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.sftp.server.SftpEventListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.SftpSession
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What the explorer asks many at a time, against what it gets one by one: a server with room for a
 * single channel never gives it the second one that takes.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ManyRequestsAtOnceTest {

    @TempDir
    lateinit var tempDir: Path

    private val folder = RemotePath.of("/folder")

    private fun onServer(path: String): Path = Files.createDirectories(tempDir.resolve("root/folder")).resolve(path)

    /** What [ask] gets from a server that has room for as many channels as asked, and [channels] how many it was. */
    private fun <T> atOnce(channels: Int, events: SftpEventListener? = null, ask: suspend (SftpSession) -> T): T = runBlocking {
        val count = ChannelCount()
        TestServer(tempDir, events = events) { count(count) }.use { server ->
            JschSftpEngine().connectTo(server.port).let { session -> ask(session).also { session.close() } }
        }.also { assertEquals(channels, count.asked.get(), "channels opened") }
    }

    private fun <T> oneByOne(events: SftpEventListener? = null, ask: suspend (SftpSession) -> T): T = runBlocking {
        TestServer(tempDir, events = events) { capChannelsPerSession(1) }.use { server ->
            JschSftpEngine().connectTo(server.port).let { session -> ask(session).also { session.close() } }
        }
    }

    private fun DomainResult<List<RemoteNode>, SftpError>.nodes() = (this as DomainResult.Success).value.sortedBy { it.name }

    @Test
    fun `A long folder lists the same with several pages on their way`() {
        repeat(1_300) { Files.write(onServer("photo-$it ñ.jpg"), ByteArray(it % 7)) }
        Files.createDirectories(onServer("inside"))

        val nodes = atOnce(channels = 2) { it.listDirectory(folder) }.nodes()

        assertEquals(1_301, nodes.size)
        assertEquals(oneByOne { it.listDirectory(folder) }.nodes(), nodes)
        assertEquals(1, nodes.count { it is RemoteNode.Directory })
    }

    @Test
    fun `A folder full of links says where each one leads`() {
        Files.write(onServer("file"), ByteArray(3))
        Files.createDirectories(onServer("inside"))
        repeat(6) {
            Files.createSymbolicLink(onServer("to-file-$it"), Path.of("file"))
            Files.createSymbolicLink(onServer("to-folder-$it"), Path.of("inside"))
            Files.createSymbolicLink(onServer("to-nothing-$it"), Path.of("gone"))
        }

        val nodes = atOnce(channels = 2) { it.listDirectory(folder) }.nodes()

        assertEquals(oneByOne { it.listDirectory(folder) }.nodes(), nodes)
        val links = nodes.filterIsInstance<RemoteNode.Symlink>()
        assertEquals(18, links.size)
        assertEquals((0 until 6).map { "to-folder-$it" }, links.filter { it.isDirectoryTarget }.map { it.name })
        assertTrue(links.filter { it.name.startsWith("to-nothing") }.all { it.targetPath.endsWith("gone") }, "$links")
    }

    @Test
    fun `Deleting a folder takes all of it and nothing its links lead to`() {
        val outside = Files.createDirectories(tempDir.resolve("root/outside"))
        Files.write(outside.resolve("kept"), ByteArray(3))
        for (delete in listOf<(suspend (SftpSession) -> Any) -> Any>({ atOnce(channels = 2, ask = it) }, { oneByOne(ask = it) })) {
            repeat(250) { Files.write(onServer("file-$it"), ByteArray(1)) }
            Files.createDirectories(onServer("inside/deeper"))
            repeat(10) { Files.write(onServer("inside/deeper/file-$it"), ByteArray(1)) }
            Files.createSymbolicLink(onServer("link"), Path.of("../outside"))

            assertEquals(DomainResult.ok(Unit), delete { it.delete(folder) })

            assertFalse(Files.exists(tempDir.resolve("root/folder")))
            assertTrue(Files.exists(outside.resolve("kept")), "what the link led to is still there")
        }
    }

    @Test
    fun `A file the server does not let go of is told as such`() {
        val stubborn = object : SftpEventListener {
            override fun removing(session: ServerSession, path: Path, isDirectory: Boolean) {
                if (path.fileName.toString() == "file-7") throw AccessDeniedException(path.toString())
            }
        }
        repeat(20) { Files.write(onServer("file-$it"), ByteArray(1)) }

        val refused = atOnce(channels = 2, events = stubborn) { it.delete(folder) }

        assertTrue(refused is DomainResult.Failure && refused.error is SftpError.PermissionDenied, "$refused")
        assertEquals(oneByOne(events = stubborn) { it.delete(folder) }, refused)
        assertTrue(Files.exists(onServer("file-7")))
    }

    @Test
    fun `A deletion cancelled with its requests on their way stops there and leaves the session well`() {
        val reached = CountDownLatch(1)
        val over = CountDownLatch(1)
        val slow = object : SftpEventListener {
            override fun removing(session: ServerSession, path: Path, isDirectory: Boolean) {
                reached.countDown()
                over.await()
            }
        }
        repeat(300) { Files.write(onServer("file-$it"), ByteArray(1)) }

        // The third one replaces the one that browsing had, closed to cut the deletion short.
        atOnce(channels = 3, events = slow) { session ->
            withContext(Dispatchers.IO) {
                val deletion = async { session.delete(folder) }
                reached.await()
                deletion.cancelAndJoin()
                over.countDown()
                assertTrue(session.listDirectory(RemotePath.ROOT).isSuccess)
            }
        }
        assertTrue(Files.list(onServer("")).use { it.count() } >= 200, "only what had been asked for is gone")
    }
}
