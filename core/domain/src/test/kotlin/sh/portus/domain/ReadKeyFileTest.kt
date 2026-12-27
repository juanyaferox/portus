package sh.portus.domain

import java.util.Base64
import kotlin.random.Random
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeLocalSourceGateway
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.OfferedKey
import sh.portus.domain.service.ReadKeyFileService

/** The file picked as a private key: what it is, however big or broken it comes. */
class ReadKeyFileTest {

    private val files = FakeLocalSourceGateway()

    private fun TestScope.reader() = ReadKeyFileService(files, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))

    private fun pem(type: String, bodyBytes: Int = 400): String =
        "-----BEGIN $type-----\n${Base64.getMimeEncoder().encodeToString(Random.nextBytes(bodyBytes))}\n-----END $type-----\n"

    @Test
    fun `A private key is handed over as it is, in any of its formats`() = runTest {
        val putty = "PuTTY-User-Key-File-3: ssh-ed25519\nEncryption: none\nPublic-Lines: 2\n"
        for (key in listOf(pem("OPENSSH PRIVATE KEY"), pem("RSA PRIVATE KEY"), pem("PRIVATE KEY"), pem("ENCRYPTED PRIVATE KEY"), putty)) {
            files.add("key", "id_ed25519", key.toByteArray())
            assertEquals(OfferedKey.Private(key), reader().readKeyFile("key"))
        }
        assertEquals(files.openCount, files.closeCount)
    }

    @Test
    fun `The public half is told apart from the private one`() = runTest {
        val body = Base64.getEncoder().encodeToString(Random.nextBytes(51))
        for (key in listOf("ssh-ed25519 $body ana@nas", "ecdsa-sha2-nistp256 $body", pem("PUBLIC KEY"), pem("RSA PUBLIC KEY"))) {
            files.add("key", "id_ed25519.pub", key.toByteArray())
            assertEquals(OfferedKey.Public, reader().readKeyFile("key"), key)
        }
    }

    @Test
    fun `Anything else is no key, and a file over 64 KB is not even looked at`() = runTest {
        for (content in listOf(ByteArray(0), "hola".toByteArray(), Random(7).nextBytes(20_000), pem("PRIVATE KEY", 64 * 1024).toByteArray())) {
            files.add("key", "foto.jpg", content)
            assertEquals(OfferedKey.NotAKey, reader().readKeyFile("key"), "${content.size} bytes")
        }
        assertEquals(files.openCount, files.closeCount)
    }

    @Test
    fun `A file that is gone says so`() = runTest {
        assertEquals(OfferedKey.Unreadable, reader().readKeyFile("gone"))
    }
}
