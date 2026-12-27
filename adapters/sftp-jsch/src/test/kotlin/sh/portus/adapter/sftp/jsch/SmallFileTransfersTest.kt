package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.sftp.server.FileHandle
import org.apache.sshd.sftp.server.SftpEventListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.outbound.SftpTransferOps
import sh.portus.domain.port.outbound.SmallFile
import sh.portus.domain.port.outbound.SmallUpload
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Many small files at once on servers that get in the way; what they are for is in the contract suite. */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SmallFileTransfersTest {

    @TempDir
    lateinit var tempDir: Path

    private val files = (0 until 40).map { SmallFile(RemotePath.of("/$it.bin"), 1_000 + it) }
    private val uploads = files.map { SmallUpload(RemotePath.of("/up-${it.path.name}"), RemotePath.of("/.part-${it.path.name}"), testBytes(it.sizeBytes)) }

    private fun TestServer.fill() = files.forEach { Files.write(root.resolve(it.path.name), testBytes(it.sizeBytes)) }

    @Test
    fun `A lot of files take a single channel`(): Unit = runBlocking {
        val channels = ChannelCount()
        TestServer(tempDir) { count(channels) }.use { server ->
            server.fill()
            val session = JschSftpEngine().connectTo(server.port)
            channels.asked.set(0)

            val read = session.transferOps!!.readSmallFiles(files)

            assertEquals(files.map { it.path }.toSet(), read.keys)
            assertTrue(files.all { read[it.path].contentEquals(testBytes(it.sizeBytes)) }, "each one has its own bytes")
            assertEquals(1, channels.asked.get(), "channels opened")
            session.close()
        }
    }

    @Test
    fun `A file the server could not write never gets its name`(): Unit = runBlocking {
        val full = object : SftpEventListener {
            override fun writing(session: ServerSession, remoteHandle: String, localHandle: FileHandle, offset: Long, data: ByteArray, dataOffset: Int, dataLen: Int) {
                if (localHandle.file.fileName.toString() == ".part-7.bin") throw IOException("No space left on device")
            }
        }
        TestServer(tempDir, events = full).use { server ->
            val session = JschSftpEngine().connectTo(server.port)
            val placed = session.transferOps!!.writeSmallFiles(uploads)
            assertEquals(uploads.map { it.destination }.toSet() - RemotePath.of("/up-7.bin"), placed)
            assertFalse(Files.exists(server.root.resolve("up-7.bin")))
            assertFalse(Files.exists(server.root.resolve(".part-7.bin")), "nor leaves its temporary file")
            session.close()
        }
    }

    @Test
    fun `Cancelling it on a server that does not answer ends it and leaves the session well`(): Unit = runBlocking {
        val work = listOf<suspend (SftpTransferOps, () -> Boolean) -> Any>(
            { ops, isCancelled -> ops.readSmallFiles(files, isCancelled) },
            { ops, isCancelled -> ops.writeSmallFiles(uploads, isCancelled) },
        )
        for (byItsCoroutine in listOf(false, true)) for ((index, start) in work.withIndex()) {
            StuckAt(if (index == 0) "7.bin" else ".part-7.bin").use { stuck ->
                TestServer(tempDir, events = stuck).use { server ->
                    server.fill()
                    val session = JschSftpEngine().connectTo(server.port)
                    val cancelled = AtomicBoolean(false)
                    val running = async(Dispatchers.IO) { start(session.transferOps!!, cancelled::get) }
                    stuck.await()
                    if (byItsCoroutine) running.cancelAndJoin() else {
                        cancelled.set(true)
                        assertTrue(running.await().let { it == emptyMap<Any, Any>() || it == emptySet<Any>() })
                    }
                    assertTrue(session.listDirectory(RemotePath.ROOT).isSuccess, "the session goes on")
                    assertTrue(Files.list(server.root).use { all -> all.noneMatch { it.fileName.toString().matches(Regex("(up|.part)-.*")) } }, "nothing in place nor half way")
                    session.close()
                }
            }
        }
    }
}
