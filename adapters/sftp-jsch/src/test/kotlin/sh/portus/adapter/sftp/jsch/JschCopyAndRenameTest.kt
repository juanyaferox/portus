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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import sh.portus.domain.contract.SftpEngineContractSuite
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.SftpSession
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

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

    private fun withSession(server: Server, tempDir: Path, block: suspend (SftpSession) -> Unit) = withServer(server, tempDir) { target ->
        val session = (JschSftpEngine().connect(
            target = target,
            credentials = ResolvedCredentials.Password("pw"),
            hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
        ) as DomainResult.Success).value
        try {
            block(session)
        } finally {
            session.close()
        }
    }

    private fun Path.remote() = RemotePath.of(toAbsolutePath().toString())

    private fun fifo(path: Path) = assertEquals(0, ProcessBuilder("mkfifo", path.toString()).start().waitFor(), "mkfifo failed")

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

    // The embedded server lists a pipe as a file like any other, so only OpenSSH's can tell it is one.
    @ParameterizedTest
    @EnumSource
    fun `a folder is copied with its links as links and without its special files`(server: Server, @TempDir tempDir: Path) {
        val src = tempDir.resolve("src").createDirectories()
        val private = PosixFilePermissions.fromString("rw-r-----")
        src.resolve("plain.txt").writeText("hello")
        Files.setPosixFilePermissions(src.resolve("plain.txt"), private)
        src.resolve("sub").createDirectories().resolve("inside.txt").writeText("nested")
        val links = mapOf(
            "to-file" to "plain.txt",
            "to-folder" to "sub",
            "to-parent" to "../src/sub",
            "to-nowhere" to "/missing/target",
            "to-a-pattern?" to "pla*in\\.txt",
        )
        for ((name, target) in links) Files.createSymbolicLink(src.resolve(name), Path.of(target))
        if (server == Server.OPENSSH) fifo(src.resolve("pipe"))

        val dst = tempDir.resolve("dst")
        withSession(server, tempDir) { session ->
            assertEquals(DomainResult.ok(Unit), session.copy(src.remote(), dst.remote()))
        }

        assertEquals("hello", dst.resolve("plain.txt").readText())
        assertEquals(private, Files.getPosixFilePermissions(dst.resolve("plain.txt")), "a link's 0777 must not reach its file")
        assertEquals("nested", dst.resolve("sub/inside.txt").readText())
        for ((name, target) in links) assertEquals(Path.of(target), Files.readSymbolicLink(dst.resolve(name)), name)
        assertFalse(Files.exists(dst.resolve("pipe"), LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun `a link alone is copied as a link and a special file alone is refused`(@TempDir tempDir: Path) {
        val link = Files.createSymbolicLink(tempDir.resolve("link"), Path.of("sub"))
        fifo(tempDir.resolve("pipe"))
        withSession(Server.OPENSSH, tempDir) { session ->
            assertEquals(DomainResult.ok(Unit), session.copy(link.remote(), tempDir.resolve("copy").remote()))
            assertEquals(Path.of("sub"), Files.readSymbolicLink(tempDir.resolve("copy")))

            val refused = session.copy(tempDir.resolve("pipe").remote(), tempDir.resolve("other").remote())
            assertEquals(DomainResult.err(SftpError.Failed(FailureReason.SPECIAL_FILE, "pipe")), refused)
            assertTrue(session.isAlive)
        }
    }

    @Test
    fun `a listing tells a special file from one that can be read`(@TempDir tempDir: Path) {
        val folder = tempDir.resolve("run").createDirectories()
        folder.resolve("app.log").writeText("log")
        fifo(folder.resolve("app.pipe"))
        withSession(Server.OPENSSH, tempDir) { session ->
            val listed = (session.listDirectory(folder.remote()) as DomainResult.Success).value
            assertEquals(mapOf("app.log" to false, "app.pipe" to true), listed.associate { it.name to (it as RemoteNode.File).isSpecial })
            val pipe = (session.stat(folder.resolve("app.pipe").remote()) as DomainResult.Success).value
            assertTrue((pipe as RemoteNode.File).isSpecial)
        }
    }

    @Test
    fun `a move to another disk says so and leaves the original`(@TempDir tempDir: Path) {
        val otherDisk = Path.of("/dev/shm")
        assumeTrue(Files.isWritable(otherDisk) && Files.getFileStore(otherDisk) != Files.getFileStore(tempDir), "There is no other disk")
        val folder = tempDir.resolve("fotos").createDirectories()
        val file = tempDir.resolve("a.txt").apply { writeText("a") }
        withSession(Server.OPENSSH, tempDir) { session ->
            for (item in listOf(folder, file)) {
                val target = otherDisk.resolve("${tempDir.fileName}-${item.fileName}").remote()
                val expected = DomainResult.err(SftpError.Failed(FailureReason.OTHER_DISK, item.fileName.toString()))
                assertEquals(expected, session.rename(item.remote(), target))
                assertEquals(expected, session.rename(item.remote(), target, replace = true))
                assertTrue(item.exists())
            }
        }
    }

    private companion object {
        val OPENSSH_SFTP_SERVER: Path = Path.of("/usr/lib/openssh/sftp-server")
    }
}
