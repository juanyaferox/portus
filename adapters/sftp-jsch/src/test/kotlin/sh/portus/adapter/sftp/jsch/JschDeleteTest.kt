package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.test.runTest
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.sftp.server.SftpEventListener
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import java.nio.file.Files
import java.nio.file.Path

class JschDeleteTest {

    @Test
    fun `A folder is deleted whole even if some of its files vanish meanwhile`(@TempDir tempDir: Path) = runTest {
        val folder = Files.createDirectory(tempDir.resolve("fotos"))
        listOf("a.jpg", "b.jpg", "c.jpg").forEach { Files.write(folder.resolve(it), byteArrayOf(1)) }
        // What a cancelled upload does when it tidies up its temporary files.
        val tidiesUp = object : SftpEventListener {
            override fun removing(session: ServerSession, path: Path, isDirectory: Boolean) {
                if (!isDirectory) Files.list(folder).use { all -> all.filter { it.fileName != path.fileName }.forEach(Files::delete) }
            }
        }
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(tempDir.resolve("hostkey.ser"))
            setPasswordAuthenticator { username, password, _ -> username == "ferox" && password == "pw" }
            subsystemFactories = listOf(SftpSubsystemFactory.Builder().build().apply { addSftpEventListener(tidiesUp) })
        }
        sshd.start()
        try {
            val session = (JschSftpEngine().connect(
                target = ConnectionTarget(HostId("delete-test"), HostAddress("127.0.0.1", sshd.port), "ferox"),
                credentials = ResolvedCredentials.Password("pw"),
                hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
            ) as DomainResult.Success).value
            try {
                assertEquals(DomainResult.ok(Unit), session.delete(RemotePath.of(folder.toAbsolutePath().toString()), recursive = true))
                assertFalse(Files.exists(folder))
            } finally {
                session.close()
            }
        } finally {
            sshd.stop(true)
        }
    }
}
