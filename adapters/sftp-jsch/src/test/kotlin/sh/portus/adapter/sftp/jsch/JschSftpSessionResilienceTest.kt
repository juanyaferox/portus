package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.apache.sshd.core.CoreModuleProperties
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.ByteArrayUploadSource
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.RemotePath
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.measureTimeMillis

/** A browsing session over a server, or a link, that stops answering. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JschSftpSessionResilienceTest {

    @TempDir
    lateinit var tempDir: Path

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
}
