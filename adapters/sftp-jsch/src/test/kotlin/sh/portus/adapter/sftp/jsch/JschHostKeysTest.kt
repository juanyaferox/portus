package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.test.runTest
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.digest.BuiltinDigests
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.SshServer
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.SftpEngineContractSuite
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.RandomAccessSink
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.util.concurrent.atomic.AtomicInteger

/** A server with one host key per algorithm, as OpenSSH installs them, against the one key the app trusts. */
class JschHostKeysTest {

    private val hostKeys: List<KeyPair> = listOf(
        KeyUtils.generateKeyPair("ssh-ed25519", 256),
        KeyUtils.generateKeyPair("ecdsa-sha2-nistp256", 256),
        KeyUtils.generateKeyPair("ssh-rsa", 2048),
    )
    private val credentials = ResolvedCredentials.Password("pw")
    private val logins = AtomicInteger()

    private fun KeyPair.fingerprint() =
        HostKeyFingerprint(KeyUtils.getKeyType(this), KeyUtils.getFingerPrint(BuiltinDigests.sha256, public))

    private suspend fun withServer(root: Path, block: suspend (ConnectionTarget) -> Unit) {
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = KeyPairProvider.wrap(hostKeys)
            setPasswordAuthenticator { _, password, _ -> (password == "pw").also { if (it) logins.incrementAndGet() } }
            subsystemFactories = listOf(SftpSubsystemFactory.Builder().build())
            fileSystemFactory = VirtualFileSystemFactory(root)
        }
        sshd.start()
        try {
            block(ConnectionTarget(HostId("host-keys"), HostAddress("127.0.0.1", sshd.port), "ferox"))
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun `Whichever of its keys was trusted, the server is asked for that one`(@TempDir root: Path) = runTest {
        withServer(root) { target ->
            SftpEngineContractSuite.verifyTrustedKeyIsAskedFor(JschSftpEngine(), target, credentials, hostKeys.map { it.fingerprint() })
        }
    }

    @Test
    fun `The extra connections of a download ask for the trusted key too`(@TempDir root: Path) = runTest {
        val size = 16 * 1024 * 1024
        Files.write(root.resolve("movie.bin"), ByteArray(size))
        withServer(root) { target ->
            for (key in hostKeys.map { it.fingerprint() }) {
                logins.set(0)
                val verifier = object : HostKeyVerifier {
                    override suspend fun verify(host: String, port: Int, fingerprint: HostKeyFingerprint) =
                        if (fingerprint == key) HostKeyVerificationResult.Trusted else HostKeyVerificationResult.Mismatch(key, fingerprint)
                    override suspend fun trustedKey(host: String, port: Int) = key
                }
                val session = (JschSftpEngine().connect(target, credentials, verifier) as DomainResult.Success).value
                try {
                    val sink = object : RandomAccessSink {
                        override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) = Unit
                    }
                    assertEquals(DomainResult.ok(size.toLong()), session.transferOps!!.downloadToRandomAccess(RemotePath.of("/movie.bin"), sink))
                } finally {
                    session.close()
                }
                assertTrue(logins.get() > 1, "no extra connection was opened with the ${key.algorithm} key trusted")
            }
        }
    }
}
