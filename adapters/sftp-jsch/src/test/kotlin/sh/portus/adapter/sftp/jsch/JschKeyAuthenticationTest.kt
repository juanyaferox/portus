package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.test.runTest
import org.apache.sshd.common.NamedFactory
import org.apache.sshd.common.cipher.BuiltinCiphers
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter
import org.apache.sshd.common.kex.BuiltinDHFactories
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.ServerBuilder
import org.apache.sshd.server.SshServer
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.SftpSession
import java.io.ByteArrayOutputStream
import java.security.KeyPair

/**
 * Signing in with a private key as `ssh-keygen` writes it, and servers that only speak today's
 * algorithms: what JSch cannot do on Android without BouncyCastle.
 */
class JschKeyAuthenticationTest {

    /** The key file as the app keeps it: the form trims what was pasted. */
    private fun KeyPair.toOpenSshFile(passphrase: String?): String {
        val encryption = passphrase?.let {
            OpenSSHKeyEncryptionContext().apply {
                password = it
                cipherType = "256"
            }
        }
        return ByteArrayOutputStream()
            .also { OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(this, "test", encryption, it) }
            .toString(Charsets.US_ASCII)
            .trim()
    }

    private suspend fun connect(
        userKey: KeyPair,
        credentials: ResolvedCredentials,
        configure: SshServer.() -> Unit = {},
    ): DomainResult<SftpSession, SftpError> {
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = KeyPairProvider.wrap(KeyUtils.generateKeyPair("ecdsa-sha2-nistp256", 256))
            setPublickeyAuthenticator { username, key, _ -> username == "ferox" && KeyUtils.compareKeys(key, userKey.public) }
            subsystemFactories = listOf(SftpSubsystemFactory.Builder().build())
            configure()
        }
        sshd.start()
        try {
            val result = JschSftpEngine().connect(
                target = ConnectionTarget(HostId("key-test"), HostAddress("127.0.0.1", sshd.port), "ferox"),
                credentials = credentials,
                hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
            )
            if (result is DomainResult.Success) {
                assertTrue(result.value.listDirectory(RemotePath.ROOT).isSuccess)
                result.value.close()
            }
            return result
        } finally {
            sshd.stop(true)
        }
    }

    @ParameterizedTest
    @CsvSource(
        "ssh-ed25519, 256,",
        "ssh-ed25519, 256, a long phrase",
        "ecdsa-sha2-nistp256, 256,",
        "ssh-rsa, 2048,",
        "ssh-rsa, 2048, a long phrase",
    )
    fun `A private key signs in, with or without a passphrase`(type: String, size: Int, passphrase: String?) = runTest {
        val key = KeyUtils.generateKeyPair(type, size)
        val result = connect(key, ResolvedCredentials.SshKey(key.toOpenSshFile(passphrase), passphrase))
        assertTrue(result is DomainResult.Success, "got $result")
    }

    @ParameterizedTest
    @ValueSource(strings = ["ssh-ed25519", "ecdsa-sha2-nistp256"])
    fun `A wrong or missing passphrase is told as such`(type: String) = runTest {
        val key = KeyUtils.generateKeyPair(type, 256)
        val file = key.toOpenSshFile("a long phrase")
        for (passphrase in listOf("another phrase", null)) {
            assertEquals(
                DomainResult.err(SftpError.Failed(FailureReason.KEY_PASSPHRASE_REJECTED)),
                connect(key, ResolvedCredentials.SshKey(file, passphrase)),
                "passphrase: $passphrase",
            )
        }
    }

    @Test
    fun `A text that is not a whole private key is told as such`() = runTest {
        val key = KeyUtils.generateKeyPair("ssh-ed25519", 256)
        val file = key.toOpenSshFile(null)
        val notKeys = mapOf(
            "the public key" to PublicKeyEntry.toString(key.public),
            "a key with a line missing" to file.lines().filterIndexed { index, _ -> index != 2 }.joinToString("\n"),
            "a key cut short" to file.take(file.length / 2),
            "any other text" to "hello",
        )
        for ((name, text) in notKeys) {
            assertEquals(
                DomainResult.err(SftpError.Failed(FailureReason.PRIVATE_KEY_INVALID)),
                connect(key, ResolvedCredentials.SshKey(text, null)),
                name,
            )
        }
    }

    @Test
    fun `A key the server does not know is a rejected login`() = runTest {
        val stranger = KeyUtils.generateKeyPair("ssh-ed25519", 256)
        val result = connect(KeyUtils.generateKeyPair("ssh-ed25519", 256), ResolvedCredentials.SshKey(stranger.toOpenSshFile(null), null))
        assertTrue(result is DomainResult.Failure && result.error is SftpError.AuthFailed, "got $result")
    }

    @Test
    fun `A server that only offers modern algorithms can be reached`() = runTest {
        val key = KeyUtils.generateKeyPair("ecdsa-sha2-nistp256", 256)
        val modern = mapOf<String, SshServer.() -> Unit>(
            "ed25519 host key" to { keyPairProvider = KeyPairProvider.wrap(KeyUtils.generateKeyPair("ssh-ed25519", 256)) },
            "curve25519 key exchange" to { keyExchangeFactories = listOf(ServerBuilder.DH2KEX.apply(BuiltinDHFactories.curve25519)) },
            "post-quantum key exchange" to { keyExchangeFactories = listOf(ServerBuilder.DH2KEX.apply(BuiltinDHFactories.mlkem768x25519)) },
            "chacha20 cipher" to { cipherFactories = NamedFactory.setUpBuiltinFactories(false, listOf(BuiltinCiphers.cc20p1305_openssh)) },
        )
        for ((name, configure) in modern) {
            val result = connect(key, ResolvedCredentials.SshKey(key.toOpenSshFile(null), null), configure)
            assertTrue(result is DomainResult.Success, "$name: $result")
        }
    }
}
