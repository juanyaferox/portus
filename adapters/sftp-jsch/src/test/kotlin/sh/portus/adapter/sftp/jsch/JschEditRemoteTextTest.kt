package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.test.runTest
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.shell.ProcessShellFactory
import org.apache.sshd.server.subsystem.SubsystemFactory
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.ByteArrayUploadSource
import sh.portus.domain.contract.EditRemoteTextContractSuite
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import java.nio.file.Files
import java.nio.file.Path

/** Editing files on the two kinds of server there are: with posix-rename (OpenSSH) and without. */
class JschEditRemoteTextTest {

    /** Serves SFTP with a program of this machine, as OpenSSH does. */
    private class SftpProgram(private vararg val command: String) : SubsystemFactory {
        override fun getName(): String = "sftp"
        override fun createSubsystem(channel: ChannelSession): Command = object : ProcessShellFactory("sftp-server", *command) {
            // As it is: left to itself, a new version of the library runs the name above through a shell.
            override fun resolveEffectiveCommand(channel: ChannelSession, rawCommand: String, parsedElements: List<String>) = parsedElements
        }.createShell(channel)
    }

    private fun assumeOpenSsh() = assumeTrue(Files.isExecutable(Path.of(OPENSSH_SFTP)), "OpenSSH is not installed here")

    private fun verifyOn(sftp: SubsystemFactory, tempDir: Path) = runTest {
        withSession(tempDir, commands = null, sftp = sftp) { session ->
            EditRemoteTextContractSuite.verifyAll(session, RemotePath.of(tempDir.toString())) { link, target ->
                Files.createSymbolicLink(Path.of(link.value), Path.of(target))
            }
        }
    }

    @Test
    fun `a text file is edited in place on a server without posix-rename`(@TempDir tempDir: Path) =
        verifyOn(SftpSubsystemFactory.Builder().build(), tempDir)

    @Test
    fun `a text file is edited in place on OpenSSH`(@TempDir tempDir: Path) {
        assumeOpenSsh()
        verifyOn(SftpProgram(OPENSSH_SFTP), tempDir)
    }

    @Test
    fun `OpenSSH does not say that its disk is full, but it is told`(@TempDir tempDir: Path) = runTest {
        assumeOpenSsh()
        assumeTrue(ProcessBuilder("unshare", "-Urm", "true").start().waitFor() == 0, "No disk of our own can be mounted here")
        val onSmallDisk = "mount -t tmpfs -o size=64k none '$tempDir' && exec $OPENSSH_SFTP"
        withSession(tempDir, commands = null, sftp = SftpProgram("unshare", "-Urm", "sh", "-c", onSmallDisk)) { session ->
            val folder = RemotePath.of(tempDir.toString())
            val ops = session.transferOps!!
            assertEquals(DomainResult.ok(10L), ops.uploadFrom(folder.resolve("fits"), ByteArrayUploadSource(ByteArray(10))))
            assertEquals(
                DomainResult.err(SftpError.Failed(FailureReason.REMOTE_STORAGE_FULL)),
                ops.uploadFrom(folder.resolve("does-not"), ByteArrayUploadSource(ByteArray(100_000))),
            )
        }
    }

    @Test
    fun `a new version takes the group of the file`(@TempDir tempDir: Path) = runTest {
        val file = Files.createFile(tempDir.resolve("app.conf"))
        val draft = Files.createFile(tempDir.resolve("draft"))
        val groups = ProcessBuilder("id", "-G").start().inputStream.bufferedReader().readText().trim().split(" ").map { it.toInt() }
        val other = groups.firstOrNull { it != Files.getAttribute(file, "unix:gid") }
        assumeTrue(other != null, "This account is in one group only")
        Files.setAttribute(file, "unix:gid", other)
        withSession(tempDir, commands = null) { session ->
            session.copyOwnership(RemotePath.of(file.toString()), RemotePath.of(draft.toString()))
        }
        assertEquals(other, Files.getAttribute(draft, "unix:gid"))
    }

    private companion object {
        const val OPENSSH_SFTP = "/usr/lib/openssh/sftp-server"
    }
}
