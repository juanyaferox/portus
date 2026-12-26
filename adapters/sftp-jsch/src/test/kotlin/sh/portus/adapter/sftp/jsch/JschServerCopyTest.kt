package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.apache.sshd.common.session.helpers.AbstractConnectionService
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.server.shell.ProcessShellFactory
import org.apache.sshd.server.subsystem.SubsystemFactory
import org.apache.sshd.sftp.SftpModuleProperties
import org.apache.sshd.sftp.server.FileHandle
import org.apache.sshd.sftp.server.Handle
import org.apache.sshd.sftp.server.SftpEventListener
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.SftpEngineContractSuite
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.ServerCopyResult
import sh.portus.domain.port.outbound.SftpSession
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

/**
 * Copies made by the server itself, against real SSH servers. With `cp` («Copiar en el servidor»): one
 * that runs commands like OpenSSH does, one that only speaks SFTP, and one that forces SFTP on every
 * command (OpenSSH's `ForceCommand internal-sftp`). With `copy-data`: the embedded one and OpenSSH's own
 * `sftp-server`, where it is installed. The servers use the real file system, so SFTP paths and the
 * shell's paths are the same.
 */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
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

    private suspend fun withSession(
        tempDir: Path,
        commands: CommandFactory? = null,
        sftp: SubsystemFactory = SftpSubsystemFactory.Builder().build(),
        block: suspend (SftpSession) -> Unit,
    ) = withServer(tempDir, commands, sftp) { target ->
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

    private suspend fun withServer(
        tempDir: Path,
        commands: CommandFactory?,
        sftp: SubsystemFactory,
        block: suspend (ConnectionTarget) -> Unit,
    ) {
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(tempDir.resolve("hostkey.ser"))
            setPasswordAuthenticator { username, password, _ -> username == "demo" && password == "pw" }
            subsystemFactories = listOf(sftp)
            commandFactory = commands
            CoreModuleProperties.TCP_NODELAY.set(this, true)
        }
        sshd.start()
        try {
            block(ConnectionTarget(HostId("cp-test"), HostAddress("127.0.0.1", sshd.port), "demo"))
        } finally {
            sshd.stop(true)
        }
    }

    /** The embedded server announcing `copy-data` besides its usual rename, as OpenSSH does; [listener] sees every request it gets. */
    private fun embedded(listener: SftpEventListener = object : SftpEventListener {}) =
        object : SftpSubsystemFactory() {
            override fun createSubsystem(channel: ChannelSession): Command {
                SftpModuleProperties.OPENSSH_EXTENSIONS.set(channel.session, "posix-rename@openssh.com=1,copy-data=1")
                return super.createSubsystem(channel)
            }
        }.apply { addSftpEventListener(listener) }

    private fun openSsh(): SubsystemFactory {
        assumeTrue(OPENSSH_SFTP_SERVER.exists(), "OpenSSH's sftp-server is not installed")
        return object : SubsystemFactory {
            override fun getName() = "sftp"
            override fun createSubsystem(channel: ChannelSession): Command =
                ProcessShellFactory(OPENSSH_SFTP_SERVER.toString(), OPENSSH_SFTP_SERVER.toString()).createShell(channel)
        }
    }

    /** Runs [action] when the server is told to create a file called [name]. */
    private fun whenCreating(name: String, action: (ServerSession) -> Unit) = object : SftpEventListener {
        override fun opening(session: ServerSession, remoteHandle: String, localHandle: Handle) {
            if (localHandle.file.fileName.toString() == name && (localHandle as? FileHandle)?.openOptions?.contains(StandardOpenOption.WRITE) == true) {
                action(session)
            }
        }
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

    @Test
    fun `The contract suite holds where the server offers copy-data`(@TempDir tempDir: Path) = runTest {
        for (sftp in listOf(embedded(), openSsh())) {
            withServer(tempDir, commands = null, sftp) { target ->
                SftpEngineContractSuite.verifyAll(
                    engine = JschSftpEngine(),
                    target = target,
                    validCredentials = ResolvedCredentials.Password("pw"),
                    invalidCredentials = ResolvedCredentials.Password("wrong"),
                    writableRoot = tempDir.resolve("root").createDirectories().remote(),
                )
            }
        }
    }

    @Test
    fun `With copy-data no byte of the file reaches the phone, whatever its size`(@TempDir tempDir: Path) = runTest {
        // Over two requests of the copier; a hole in the middle, so it is quick to make.
        val big = tempDir.resolve("big.bin")
        RandomAccessFile(big.toFile(), "rw").use { file ->
            for (at in longArrayOf(0L, 64L * MIB - 2, 128L * MIB - 2, 130L * MIB)) {
                file.seek(at)
                file.write(byteArrayOf(1, 2, 3, 4, 5))
            }
        }
        val throughThePhone = AtomicLong()
        val listener = object : SftpEventListener {
            override fun reading(session: ServerSession, handle: String, file: FileHandle, offset: Long, data: ByteArray, at: Int, length: Int) {
                throughThePhone.addAndGet(length.toLong())
            }

            override fun writing(session: ServerSession, handle: String, file: FileHandle, offset: Long, data: ByteArray, at: Int, length: Int) {
                throughThePhone.addAndGet(length.toLong())
            }
        }
        withSession(tempDir, sftp = embedded(listener)) { session ->
            assertEquals(DomainResult.ok(Unit), session.copyData(big.remote(), tempDir.resolve("copy.bin").remote()))
        }
        assertEquals(-1L, Files.mismatch(big, tempDir.resolve("copy.bin")))
        assertEquals(0L, throughThePhone.get())
    }

    @Test
    fun `OpenSSH's copy-data keeps modes, dates, links and empty files, and leaves special files out`(@TempDir tempDir: Path) = runTest {
        val source = tempDir.resolve("source").createDirectories()
        val date = FileTime.fromMillis(1_500_000_000_000L)
        val closed = source.resolve("closed").createDirectories()
        closed.resolve("inside.txt").writeText("inside")
        source.resolve("empty").writeText("")
        source.resolve("private.txt").apply { writeText("private") }.setPosixFilePermissions(PosixFilePermissions.fromString("rw-------"))
        source.resolve("readonly.txt").apply { writeText("readonly") }.setPosixFilePermissions(PosixFilePermissions.fromString("r--------"))
        val links = mapOf("to-file" to "private.txt", "to-folder" to "closed", "to-nowhere" to "/missing/target")
        for ((name, target) in links) Files.createSymbolicLink(source.resolve(name), Path.of(target))
        assertEquals(0, ProcessBuilder("mkfifo", source.resolve("pipe").toString()).start().waitFor(), "mkfifo failed")
        for (item in listOf(source.resolve("private.txt"), closed, source)) Files.setLastModifiedTime(item, date)
        closed.setPosixFilePermissions(PosixFilePermissions.fromString("r-xr-x---"))

        val copy = tempDir.resolve("copy")
        withSession(tempDir, sftp = openSsh()) { session ->
            assertEquals(DomainResult.ok(Unit), session.copyData(source.remote(), copy.remote()))
            assertNull(session.copyData(source.resolve("pipe").remote(), tempDir.resolve("pipe").remote()), "a pipe would block it")
            assertEquals(DomainResult.ok(Unit), session.copyData(source.resolve("to-folder").remote(), tempDir.resolve("link").remote()))
        }

        assertEquals("inside", copy.resolve("closed/inside.txt").readText())
        assertEquals("", copy.resolve("empty").readText())
        assertEquals("private", copy.resolve("private.txt").readText())
        assertEquals("rw-------", PosixFilePermissions.toString(copy.resolve("private.txt").getPosixFilePermissions()))
        assertEquals("readonly", copy.resolve("readonly.txt").readText())
        assertEquals("r--------", PosixFilePermissions.toString(copy.resolve("readonly.txt").getPosixFilePermissions()))
        assertEquals("r-xr-x---", PosixFilePermissions.toString(copy.resolve("closed").getPosixFilePermissions()))
        for (item in listOf(copy.resolve("private.txt"), copy.resolve("closed"), copy)) assertEquals(date, Files.getLastModifiedTime(item))
        for ((name, target) in links) assertEquals(Path.of(target), Files.readSymbolicLink(copy.resolve(name)), name)
        assertEquals(Path.of("closed"), Files.readSymbolicLink(tempDir.resolve("link")))
        assertFalse(Files.exists(copy.resolve("pipe"), LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun `A folder copied into itself does not copy its own copy`(@TempDir tempDir: Path) = runTest {
        val folder = tempDir.resolve("folder").createDirectories()
        val nested = folder.resolve("nested").createDirectories().also { it.resolve("a.txt").writeText("a") }
        withSession(tempDir, sftp = embedded()) { session ->
            assertEquals(DomainResult.ok(Unit), session.copyData(folder.remote(), nested.resolve("folder").remote()))
        }
        assertEquals("a", nested.resolve("folder/nested/a.txt").readText())
        assertFalse(nested.resolve("folder/nested/folder").exists())
    }

    @Test
    fun `Without copy-data, or with a server that announces it and then refuses, nothing is left behind`(@TempDir tempDir: Path) = runTest {
        val folder = folderOfThree(tempDir)
        val refuses = object : SftpEventListener {
            override fun receivedExtension(session: ServerSession, extension: String, id: Int) =
                throw UnsupportedOperationException(extension)
        }
        for (sftp in listOf(SftpSubsystemFactory.Builder().build(), embedded(refuses))) {
            withSession(tempDir, sftp = sftp) { session ->
                assertNull(session.copyData(folder.remote(), tempDir.resolve("copy").remote()))
                assertFalse(tempDir.resolve("copy").exists())
                assertTrue(session.copy(folder.remote(), tempDir.resolve("copy").remote()).isSuccess, "another way still works")
                assertTrue(session.delete(tempDir.resolve("copy").remote()).isSuccess)
            }
        }
    }

    @Test
    fun `A file that can not be read ends the copy, says which one and leaves nothing behind`(@TempDir tempDir: Path) = runTest {
        val folder = folderOfThree(tempDir)
        val locked = folder.resolve("b.txt").apply { setPosixFilePermissions(emptySet()) }
        assumeFalse(Files.isReadable(locked), "this account can read everything")
        for (sftp in listOf(embedded(), openSsh())) {
            withSession(tempDir, sftp = sftp) { session ->
                val copied = session.copyData(folder.remote(), tempDir.resolve("copy").remote())
                assertEquals(locked.remote(), ((copied as DomainResult.Failure).error as SftpError.PermissionDenied).path)
                assertFalse(tempDir.resolve("copy").exists())
            }
        }
    }

    @Test
    fun `The user can go on browsing during a copy, and cancelling it leaves nothing behind`(@TempDir tempDir: Path) = runBlocking(Dispatchers.IO) {
        val folder = folderOfThree(tempDir)
        // One of them is the last one copied, whatever the order the folder is listed in.
        for (name in listOf("a.txt", "b.txt", "c.txt")) {
            val reached = CountDownLatch(1)
            val goOn = CountDownLatch(1)
            withSession(tempDir, sftp = embedded(whenCreating(name) { reached.countDown(); goOn.await() })) { session ->
                val copy = launch { session.copyData(folder.remote(), tempDir.resolve("copy").remote()) }
                reached.await()
                assertTrue(session.listDirectory(folder.remote()).isSuccess, "browsing waits for nobody")
                assertTrue(tempDir.resolve("copy").exists())

                copy.cancel()
                goOn.countDown()
                copy.join()
                assertFalse(tempDir.resolve("copy").exists(), "cancelled at $name")
                assertTrue(session.isAlive)
            }
        }
    }

    @Test
    fun `A link that drops half way is a dropped link, not a server that can not copy`(@TempDir tempDir: Path) = runTest {
        val folder = folderOfThree(tempDir)
        withSession(tempDir, sftp = embedded(whenCreating("b.txt") { it.close(true) })) { session ->
            val copied = session.copyData(folder.remote(), tempDir.resolve("copy").remote())
            assertTrue((copied as DomainResult.Failure).error is SftpError.Disconnected, "got $copied")
        }
    }

    @Test
    fun `If only the channel of the copy dies, nothing is left behind and another way still works`(@TempDir tempDir: Path) = runTest {
        val folder = folderOfThree(tempDir)
        val killedOnce = AtomicBoolean(false)
        val closeChannel = object : SftpEventListener {
            override fun open(session: ServerSession, remoteHandle: String, localHandle: Handle) {
                if (localHandle.file.fileName.toString() == "b.txt" &&
                    (localHandle as? FileHandle)?.openOptions?.contains(StandardOpenOption.WRITE) == true &&
                    killedOnce.compareAndSet(false, true)
                ) {
                    session.getService(AbstractConnectionService::class.java).channels.maxBy { it.channelId }.close(false)
                }
            }
        }
        withSession(tempDir, sftp = embedded(closeChannel)) { session ->
            assertNull(session.copyData(folder.remote(), tempDir.resolve("copy").remote()))
            assertFalse(tempDir.resolve("copy").exists())
            assertTrue(session.isAlive)
            assertTrue(session.copy(folder.remote(), tempDir.resolve("copy").remote()).isSuccess)
        }
    }

    private fun folderOfThree(tempDir: Path): Path = tempDir.resolve("folder").createDirectories().also { folder ->
        for (name in listOf("a.txt", "b.txt", "c.txt")) folder.resolve(name).writeText(name)
    }

    private companion object {
        const val MIB = 1024L * 1024
        val OPENSSH_SFTP_SERVER: Path = Path.of("/usr/lib/openssh/sftp-server")
    }
}
