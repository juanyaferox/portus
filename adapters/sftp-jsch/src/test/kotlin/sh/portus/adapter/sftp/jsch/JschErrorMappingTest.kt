package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.cipher.BuiltinCiphers
import org.apache.sshd.core.CoreModuleProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.service.RetryPolicy
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread

/** Connection and channel errors mapped to the right domain reason and retryability. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JschErrorMappingTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `A channel refused by MaxSessions on a live session is not mapped to Disconnected`(): Unit = runBlocking {
        TestServer(
            tempDir,
            configure = { capChannelsPerSession(1) },
        ).use { server ->
            Files.write(server.root.resolve("note.txt"), testBytes(64))
            val session = JschSftpEngine().connectTo(server.port)
            try {
                // readRange opens a second channel on the primary session while the browse channel holds slot 1.
                val result = session.transferOps!!.readRange(RemotePath.of("/note.txt"), offset = 0L, maxBytes = 64)
                assertTrue(result is DomainResult.Failure, "expected channel refusal, got $result")
                val error = (result as DomainResult.Failure).error
                assertFalse(error is SftpError.Disconnected, "refused channel must not look like a dropped link: $error")
                assertFalse(RetryPolicy().isRetryable(error), "refused channel must not retry on the same session: $error")
                assertTrue(session.isAlive, "the underlying SSH session is still alive")
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun `A server closing the TCP link during the handshake is a transient Disconnected error`(): Unit = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val acceptor = thread(isDaemon = true) {
                repeat(2) { idx ->
                    runCatching {
                        listener.accept().use { client ->
                            if (idx == 1) {
                                // Send banner, then close mid-handshake ("connection is closed by foreign host").
                                client.getOutputStream().write("SSH-2.0-TestDrop\r\n".toByteArray())
                                client.getOutputStream().flush()
                                Thread.sleep(20)
                            }
                        }
                    }
                }
            }

            val immediateDrop = JschSftpEngine().tryConnect(listener.localPort)
            assertTrue(immediateDrop is DomainResult.Failure, "$immediateDrop")
            val err1 = (immediateDrop as DomainResult.Failure).error
            assertTrue(err1 is SftpError.Disconnected, "expected Disconnected for immediate close, got $err1")
            assertTrue(RetryPolicy().isRetryable(err1), "transient drop must be retryable: $err1")

            val midHandshakeDrop = JschSftpEngine().tryConnect(listener.localPort)
            assertTrue(midHandshakeDrop is DomainResult.Failure, "$midHandshakeDrop")
            val err2 = (midHandshakeDrop as DomainResult.Failure).error
            assertTrue(err2 is SftpError.Disconnected, "expected Disconnected for foreign-host close, got $err2")
            assertTrue(RetryPolicy().isRetryable(err2), "transient drop must be retryable: $err2")

            acceptor.join(2_000)
        }
    }

    @Test
    fun `Algorithm negotiation failure gets its own encryption mismatch reason`(): Unit = runBlocking {
        TestServer(
            tempDir,
            configure = { cipherFactories = listOf(BuiltinCiphers.aes128cbc) },
        ).use { server ->
            val result = JschSftpEngine().tryConnect(server.port)
            assertEquals(
                DomainResult.err(SftpError.Failed(FailureReason.ENCRYPTION_MISMATCH)),
                result,
            )
        }
    }

    @Test
    fun `A server that hangs up after too many passwords refuses the password, not the link`(): Unit = runBlocking {
        TestServer(tempDir, configure = {
            CoreModuleProperties.MAX_AUTH_REQUESTS.set(this, 1)
            setPasswordAuthenticator { _, _, _ -> false }
        }).use { server ->
            val result = JschSftpEngine().tryConnect(server.port)
            assertTrue(result is DomainResult.Failure && result.error is SftpError.AuthFailed, "$result")
        }
    }

    @Test
    fun `A channel the server never answers for is a link to retry, not a refusal`(): Unit = runBlocking {
        TestServer(tempDir).use { server ->
            FaultyLink(server.port).use { link ->
                val session = JSch().getSession("test", "127.0.0.1", link.port).apply {
                    setConfig("StrictHostKeyChecking", "no")
                    setPassword("pw".toByteArray())
                    connect(5_000)
                }
                link.frozen = true
                val unanswered = assertThrows<JSchException> { session.openChannel("sftp").connectOrSayWhy(300) }
                assertFalse(isChannelRefusedMessage(unanswered.message.orEmpty()), "$unanswered")
                session.disconnect()
            }
        }
    }
}
