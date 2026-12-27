package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.sftp.server.FileHandle
import org.apache.sshd.sftp.server.SftpEventListener
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.InMemoryRandomAccessSink
import sh.portus.domain.model.ByteSpan
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.RandomAccessSink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean

/** Downloads over links and servers that fail half way: they end, with the whole file or with the reason. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FastSftpDownloaderResilienceTest {

    @TempDir
    lateinit var tempDir: Path

    private val remote = RemotePath.of("/file.bin")

    @Test
    fun `A parallel download survives connections dying in the middle of a reply`(): Unit = runBlocking {
        // Enough for the other connections to find work, however late they come.
        val data = testBytes(32 * 1024 * 1024)
        // A reply this long comes in two packets; the cut falls after the first one.
        TestServer(tempDir, maxReadReply = 261_120).use { server ->
            Files.write(server.root.resolve("file.bin"), data)
            FaultyLink(
                server.port,
                cutAfterBytes = { if (it >= 2) 264_000L else Long.MAX_VALUE },
                // The first one crawls until then, so that there is work left for the others.
                millisPerChunk = { if (it == 1 && cuts == 0) 10L else 0L },
            ).use { link ->
                val session = JschSftpEngine().connectTo(link.port)
                val sink = InMemoryRandomAccessSink()

                assertEquals(DomainResult.ok(data.size.toLong()), session.transferOps!!.downloadToRandomAccess(remote, sink))
                assertArrayEquals(data, sink.toByteArray())
                assertTrue(link.cuts > 0, "no connection was cut")
                session.close()
            }
        }
    }

    @Test
    fun `Cancelling a parallel download ends it, also when only its coroutine is cancelled`(): Unit = runBlocking {
        TestServer(tempDir).use { server ->
            Files.write(server.root.resolve("file.bin"), testBytes(16 * 1024 * 1024))
            val session = JschSftpEngine().connectTo(server.port)
            val started = AtomicBoolean(false)
            // A disk slow enough for the download to be under way, with blocks waiting, when it is cancelled.
            val slowDisk = object : RandomAccessSink {
                override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) = Thread.sleep(50)
            }

            val download = launch(Dispatchers.IO) {
                session.transferOps!!.downloadToRandomAccess(remote, slowDisk, onProgress = { done, _ -> if (done > 0L) started.set(true) })
            }
            while (!started.get()) delay(5)
            download.cancel()
            download.join()
            session.close()
        }
    }

    @Test
    fun `Short replies never leave a download unfinished`(): Unit = runBlocking {
        val data = testBytes(300 * 1024)
        TestServer(tempDir, maxReadReply = 32 * 1024).use { server ->
            Files.write(server.root.resolve("file.bin"), data)
            val session = JschSftpEngine().connectTo(server.port)
            repeat(150) { run ->
                val sink = InMemoryRandomAccessSink().apply { writeAt(0L, data, 0, 100_000) }
                val result = session.transferOps!!.downloadToRandomAccess(remote, sink, skip = listOf(ByteSpan(0L, 100_000L)))
                assertEquals(DomainResult.ok(data.size.toLong()), result, "run $run")
                assertArrayEquals(data, sink.toByteArray(), "run $run")
            }
            session.close()
        }
    }

    @Test
    fun `A file the server ends early is not taken for a whole one`(): Unit = runBlocking {
        val whole = testBytes(4 * 1024 * 1024)
        val file = tempDir.resolve("root/file.bin")
        val shrinks = object : SftpEventListener {
            override fun reading(session: ServerSession, remoteHandle: String, localHandle: FileHandle, offset: Long, data: ByteArray, dataOffset: Int, dataLen: Int) {
                if (offset > 1_000_000L) Files.newByteChannel(file, StandardOpenOption.WRITE).use { it.truncate(500_000L) }
            }
        }
        TestServer(tempDir, events = shrinks).use { server ->
            Files.write(file, whole)
            val session = JschSftpEngine().connectTo(server.port)

            val streamed = session.transferOps!!.downloadTo(remote, ByteArrayOutputStream())
            assertTrue(streamed is DomainResult.Failure && streamed.error is SftpError.Disconnected, "streamed: $streamed")

            Files.write(file, whole)
            val parallel = session.transferOps!!.downloadToRandomAccess(remote, InMemoryRandomAccessSink())
            assertTrue(parallel is DomainResult.Failure && parallel.error is SftpError.Disconnected, "parallel: $parallel")
            session.close()
        }
    }

    @Test
    fun `A phone that can not save the file is told as such, not as a dropped connection`(): Unit = runBlocking {
        TestServer(tempDir).use { server ->
            Files.write(server.root.resolve("file.bin"), testBytes(1024 * 1024))
            val session = JschSftpEngine().connectTo(server.port)
            val ops = session.transferOps!!
            fun stream(message: String) = object : OutputStream() {
                override fun write(b: Int) = throw IOException(message)
            }
            fun sink(message: String) = object : RandomAccessSink {
                override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) = throw IOException(message)
            }

            val full = DomainResult.err(SftpError.Failed(FailureReason.LOCAL_STORAGE_FULL))
            val failed = DomainResult.err(SftpError.Failed(FailureReason.LOCAL_SAVE_FAILED))
            assertEquals(full, ops.downloadTo(remote, stream("write failed: ENOSPC (No space left on device)")))
            assertEquals(failed, ops.downloadTo(remote, stream("write failed: EIO")))
            assertEquals(full, ops.downloadToRandomAccess(remote, sink("write failed: ENOSPC (No space left on device)")))
            assertEquals(failed, ops.downloadToRandomAccess(remote, sink("write failed: EIO")))
            session.close()
        }
    }

    @Test
    fun `A petabyte file does not pre-split millions of work blocks in memory`() {
        val block = 4L * 1024 * 1024
        val onePetabyte = 1L shl 50
        val queue = FastSftpDownloader.WorkBlockQueue(
            spans = listOf(sh.portus.domain.model.ByteSpan(0L, onePetabyte)),
            blockBytes = block,
        )
        assertEquals(FastSftpDownloader.ByteRange(0L, block), queue.claim())
        assertEquals(FastSftpDownloader.ByteRange(block, block), queue.claim())
        assertTrue(queue.remaining() > 0)

        val gaps = FastSftpDownloader.WorkBlockQueue(
            spans = listOf(
                sh.portus.domain.model.ByteSpan(0L, 5L * 1024 * 1024),
                sh.portus.domain.model.ByteSpan(10L * 1024 * 1024, 12L * 1024 * 1024),
            ),
            blockBytes = block,
        )
        assertEquals(3, gaps.remaining())
        assertEquals(FastSftpDownloader.ByteRange(0L, block), gaps.claim())
        assertEquals(FastSftpDownloader.ByteRange(block, 1L * 1024 * 1024), gaps.claim())
        assertEquals(FastSftpDownloader.ByteRange(10L * 1024 * 1024, 2L * 1024 * 1024), gaps.claim())
        assertEquals(0, gaps.remaining())
        assertEquals(null, gaps.claim())
    }
}
