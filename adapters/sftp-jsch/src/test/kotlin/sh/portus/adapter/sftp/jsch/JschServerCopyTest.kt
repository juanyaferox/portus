package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.test.runTest
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.subsystem.SubsystemFactory
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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
import sh.portus.domain.port.outbound.ServerCopyResult
import sh.portus.domain.port.outbound.SftpSession
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** A session with a server on the real file system, which runs [commands] and serves [sftp]. */
internal suspend fun withSession(
    tempDir: Path,
    commands: CommandFactory?,
    sftp: SubsystemFactory = SftpSubsystemFactory.Builder().build(),
    block: suspend (SftpSession) -> Unit,
) {
    val sshd = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        keyPairProvider = SimpleGeneratorHostKeyProvider(tempDir.resolve("hostkey.ser"))
        setPasswordAuthenticator { username, password, _ -> username == "ferox" && password == "pw" }
        subsystemFactories = listOf(sftp)
        commandFactory = commands
    }
    sshd.start()
    try {
        val session = (JschSftpEngine().connect(
            target = ConnectionTarget(HostId("real-files"), HostAddress("127.0.0.1", sshd.port), "ferox"),
            credentials = ResolvedCredentials.Password("pw"),
            hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
        ) as DomainResult.Success).value
        try {
            block(session)
        } finally {
            session.close()
        }
    } finally {
        sshd.stop(true)
    }
}

/**
 * «Copiar en el servidor» against real SSH servers: one that runs commands like OpenSSH does, one that
 * only speaks SFTP, and one that forces SFTP on every command (OpenSSH's `ForceCommand internal-sftp`).
 * The servers use the real file system, so SFTP paths and the shell's paths are the same.
 */
class JschServerCopyTest {

    /** Runs an exec request as OpenSSH does: `sh -c <command>`, output back to the client. */
    private class ShellCommandFactory : CommandFactory {
        override fun createCommand(channel: ChannelSession, command: String): Command = ProcessCommand { listOf("sh", "-c", command) }
    }

    /** Ignores the command and serves SFTP instead: reads stdin until EOF, prints nothing, exits 0. */
    private class ForcedSftpCommandFactory : CommandFactory {
        override fun createCommand(channel: ChannelSession, command: String): Command = object : Command {
            private lateinit var input: InputStream
            private var exit: ExitCallback? = null
            override fun setInputStream(`in`: InputStream) { input = `in` }
            override fun setOutputStream(out: OutputStream) = Unit
            override fun setErrorStream(err: OutputStream) = Unit
            override fun setExitCallback(callback: ExitCallback) { exit = callback }
            override fun start(channel: ChannelSession, env: Environment) {
                thread { input.readBytes(); exit?.onExit(0) }
            }
            override fun destroy(channel: ChannelSession) = Unit
        }
    }

    private class ProcessCommand(private val argv: () -> List<String>) : Command {
        private lateinit var out: OutputStream
        private var exit: ExitCallback? = null
        override fun setInputStream(`in`: InputStream) = Unit
        override fun setOutputStream(out: OutputStream) { this.out = out }
        override fun setErrorStream(err: OutputStream) = Unit
        override fun setExitCallback(callback: ExitCallback) { exit = callback }
        override fun start(channel: ChannelSession, env: Environment) {
            thread {
                val process = ProcessBuilder(argv()).redirectErrorStream(true).start()
                process.inputStream.copyTo(out)
                out.flush()
                exit?.onExit(process.waitFor())
            }
        }
        override fun destroy(channel: ChannelSession) = Unit
    }

    private fun Path.remote() = RemotePath.of(toAbsolutePath().toString())

    @Test
    fun `A server that runs commands copies by itself, keeps what is already there and copes with any name`(
        @TempDir tempDir: Path,
    ) = runTest {
        val work = tempDir.resolve("work").createDirectories()
        val source = work.resolve("it's a file.txt").apply { writeText("payload") }
        val folder = work.resolve("folder").createDirectories().also { it.resolve("inner.txt").writeText("inner") }
        withSession(tempDir, ShellCommandFactory()) { session ->
            val shell = session.serverShell!!
            assertTrue(shell.canCopy(), "cp is allowed")

            val copy = work.resolve("copy of it's.txt")
            assertEquals(ServerCopyResult.Copied, shell.copy(source.remote(), copy.remote()))
            assertEquals("payload", copy.readText())

            assertEquals(ServerCopyResult.DestinationExists, shell.copy(work.resolve("folder").remote(), copy.remote()))
            assertEquals("payload", copy.readText(), "nothing touched")

            assertEquals(ServerCopyResult.Copied, shell.copy(folder.remote(), work.resolve("folder copy").remote()))
            assertEquals("inner", work.resolve("folder copy").resolve("inner.txt").readText())
        }
    }

    @Test
    fun `A server that only speaks SFTP refuses cp, and the session goes on working`(
        @TempDir tempDir: Path,
    ) = runTest {
        val work = tempDir.resolve("work").createDirectories()
        val source = work.resolve("a.txt").apply { writeText("payload") }
        withSession(tempDir, commands = null) { session ->
            val shell = session.serverShell!!
            assertFalse(shell.canCopy())
            assertTrue(shell.copy(source.remote(), work.resolve("b.txt").remote()) is ServerCopyResult.Failed)
            assertFalse(work.resolve("b.txt").exists())
            assertTrue(session.listDirectory(work.remote()).isSuccess, "SFTP still answers")
        }
    }

    @Test
    fun `A server that forces SFTP on every command is not mistaken for a successful cp`(
        @TempDir tempDir: Path,
    ) = runTest {
        val work = tempDir.resolve("work").createDirectories()
        val source = work.resolve("a.txt").apply { writeText("payload") }
        withSession(tempDir, ForcedSftpCommandFactory()) { session ->
            val shell = session.serverShell!!
            assertFalse(shell.canCopy(), "exit 0 without doing anything is no proof")
            assertTrue(shell.copy(source.remote(), work.resolve("b.txt").remote()) is ServerCopyResult.Failed)
            assertFalse(Files.exists(work.resolve("b.txt")))
        }
    }
}
