package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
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
}
