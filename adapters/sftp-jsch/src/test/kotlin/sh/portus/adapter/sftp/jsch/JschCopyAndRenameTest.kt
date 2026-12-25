package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ProcessShellFactory
import org.apache.sshd.server.subsystem.SubsystemFactory
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import sh.portus.domain.contract.SftpEngineContractSuite
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists

/**
 * Copies and renames over the real file system, on the embedded server and on OpenSSH's own
 * `sftp-server` (where it is installed): it refuses a taken name with a bare «Failure».
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JschCopyAndRenameTest {

    enum class Server(val subsystem: () -> SubsystemFactory) {
        EMBEDDED({ SftpSubsystemFactory.Builder().build() }),
        OPENSSH({
            assumeTrue(OPENSSH_SFTP_SERVER.exists(), "OpenSSH's sftp-server is not installed")
            object : SubsystemFactory {
                override fun getName() = "sftp"
                override fun createSubsystem(channel: ChannelSession): Command =
                    ProcessShellFactory(OPENSSH_SFTP_SERVER.toString(), OPENSSH_SFTP_SERVER.toString()).createShell(channel)
            }
        }),
    }

    private fun withServer(server: Server, tempDir: Path, block: suspend (ConnectionTarget) -> Unit) {
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(tempDir.resolve("hostkey.ser"))
            setPasswordAuthenticator { username, password, _ -> username == "demo" && password == "pw" }
            subsystemFactories = listOf(server.subsystem())
        }
        sshd.start()
        try {
            runBlocking(Dispatchers.IO) { block(ConnectionTarget(HostId("test"), HostAddress("127.0.0.1", sshd.port), "demo")) }
        } finally {
            sshd.stop(true)
        }
    }

    private fun Path.remote() = RemotePath.of(toAbsolutePath().toString())

    @ParameterizedTest
    @EnumSource
    fun `the engine satisfies the contract suite on a real file system`(server: Server, @TempDir tempDir: Path) =
        withServer(server, tempDir) { target ->
            SftpEngineContractSuite.verifyAll(
                engine = JschSftpEngine(),
                target = target,
                validCredentials = ResolvedCredentials.Password("pw"),
                invalidCredentials = ResolvedCredentials.Password("wrong"),
                writableRoot = tempDir.resolve("root").createDirectories().remote(),
            )
        }

    private companion object {
        val OPENSSH_SFTP_SERVER: Path = Path.of("/usr/lib/openssh/sftp-server")
    }
}
