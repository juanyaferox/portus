package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.sshd.core.CoreModuleProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.ByteArrayUploadSource
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.UploadSource
import java.io.IOException
import java.nio.file.Path

/** Uploads whose phone, link or server fails half way: they end, and with the right reason. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FastSftpUploaderResilienceTest {

    @TempDir
    lateinit var tempDir: Path

    private val remote = RemotePath.of("/file.bin")

    @Test
    fun `A file the phone can not read is told as such, not as a dropped connection`(): Unit = runBlocking {
        TestServer(tempDir).use { server ->
            val session = JschSftpEngine().connectTo(server.port)
            val gone = object : UploadSource {
                override val sizeBytes = 1_000_000L
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
                    if (position == 0L) length else throw IOException("read failed: EIO (I/O error)")
            }

            assertEquals(
                DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE)),
                session.transferOps!!.uploadFrom(remote, gone),
            )
            session.close()
        }
    }

    @Test
    fun `An upload blocked on a dead link is given up long before TCP does`(): Unit = runBlocking {
        // A server that would take it all at once: it is the link that stops the upload.
        TestServer(tempDir, configure = { CoreModuleProperties.WINDOW_SIZE.set(this, 32L * 1024 * 1024) }).use { server ->
            FaultyLink(server.port).use { link ->
                val session = JschSftpEngine(null, LinkPatience(stuckWriteMillis = 1_000L)).connectTo(link.port)

                val upload = session.transferOps!!.uploadFrom(
                    remote,
                    ByteArrayUploadSource(testBytes(32 * 1024 * 1024)),
                    onProgress = { done, _ -> if (done > 0L) link.frozen = true },
                )

                assertTrue(upload is DomainResult.Failure && upload.error is SftpError.Disconnected, "$upload")
                session.close()
            }
        }
    }

    @Test
    fun `Cancelling an upload the server does not take ends it`(): Unit = runBlocking {
        StuckAt("file.bin").use { stuck ->
            TestServer(tempDir, events = stuck).use { server ->
                val session = JschSftpEngine().connectTo(server.port)
                val upload = launch(Dispatchers.IO) {
                    session.transferOps!!.uploadFrom(remote, ByteArrayUploadSource(testBytes(16 * 1024 * 1024)))
                }
                stuck.await()
                delay(500) // for the server's window to fill up and block the writer

                upload.cancel()
                assertNotNull(withTimeoutOrNull(5_000L) { upload.join() }, "the upload goes on")
                assertTrue(session.isAlive)
                session.close()
            }
        }
    }
}
