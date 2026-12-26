package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.test.runTest
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystem
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.ByteArrayUploadSource
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.SmallUpload
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

/** Dates on the disk of the server, beyond what the contract suites can see through a session. */
class JschFileDatesTest {

    private suspend fun withSession(
        tempDir: Path,
        sftp: SftpSubsystemFactory = SftpSubsystemFactory(),
        block: suspend (SftpSession, root: Path) -> Unit,
    ) {
        val root = Files.createDirectory(tempDir.resolve("sftp-root"))
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(tempDir.resolve("hostkey.ser"))
            setPasswordAuthenticator { username, password, _ -> username == "ferox" && password == "pw" }
            subsystemFactories = listOf(sftp)
            fileSystemFactory = VirtualFileSystemFactory(root)
        }
        sshd.start()
        try {
            val session = (JschSftpEngine().connect(
                target = ConnectionTarget(HostId("dates-test"), HostAddress("127.0.0.1", sshd.port), "ferox"),
                credentials = ResolvedCredentials.Password("pw"),
                hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
            ) as DomainResult.Success).value
            try {
                block(session, root)
            } finally {
                session.close()
            }
        } finally {
            sshd.stop(true)
        }
    }

    private suspend fun SftpSession.upload(name: String, text: String, modifiedAt: Long): DomainResult<Long, *> =
        transferOps!!.uploadFrom(RemotePath.ROOT.resolve(name), ByteArrayUploadSource(text.encodeToByteArray(), modifiedAt))

    /** The same through the many-at-a-time way: the paths that ended in place. */
    private suspend fun SftpSession.uploadTogether(name: String, text: String, modifiedAt: Long): Set<RemotePath> {
        val path = RemotePath.ROOT.resolve(name)
        return transferOps!!.writeSmallFiles(listOf(SmallUpload(path, RemotePath.ROOT.resolve(".$name.part"), text.encodeToByteArray(), modifiedAt)))
    }

    @Test
    fun `A server that refuses to set dates still gets the file`(@TempDir tempDir: Path) = runTest {
        val refusing = object : SftpSubsystemFactory() {
            override fun createSubsystem(channel: ChannelSession): Command = object : SftpSubsystem(channel, this) {
                override fun doFSetStat(id: Int, handle: String, attrs: Map<String, *>) = throw AccessDeniedException(handle)
            }
        }
        withSession(tempDir, refusing) { session, root ->
            assertEquals(DomainResult.ok(4L), session.upload("photo.jpg", "jpeg", modifiedAt = 1_626_340_830_000L))
            assertEquals("jpeg", root.resolve("photo.jpg").readText())
            assertEquals(1, session.uploadTogether("small.jpg", "jpeg", modifiedAt = 1_626_340_830_000L).size)
            assertEquals("jpeg", root.resolve("small.jpg").readText())
        }
    }

    @Test
    fun `A date SFTP can not hold leaves the file with the date of its upload`(@TempDir tempDir: Path) = runTest {
        val year2200 = Instant.parse("2200-01-01T00:00:00Z").toEpochMilli()
        withSession(tempDir) { session, root ->
            val before = System.currentTimeMillis() - 2_000L
            for ((name, date) in mapOf("none" to 0L, "1969" to -86_400_000L, "2200" to year2200)) {
                assertEquals(DomainResult.ok(1L), session.upload(name, "x", date))
                assertEquals(1, session.uploadTogether("$name-small", "x", date).size)
                for (file in listOf(name, "$name-small")) {
                    val saved = root.resolve(file).getLastModifiedTime().toMillis()
                    assertTrue(saved in before..System.currentTimeMillis(), "$file was saved with $saved")
                }
            }
        }
    }

    @Test
    fun `A folder copied through the phone keeps its own date too`(@TempDir tempDir: Path) = runTest {
        val date = FileTime.fromMillis(1_626_340_830_000L)
        withSession(tempDir) { session, root ->
            val folder = Files.createDirectory(root.resolve("album")).also { it.resolve("photo.jpg").writeText("jpeg") }
            folder.setLastModifiedTime(date)

            assertTrue(session.copy(RemotePath.of("/album"), RemotePath.of("/copy")).isSuccess)
            assertEquals(date, root.resolve("copy").getLastModifiedTime())
        }
    }

    @Test
    fun `A date before 1970 reads as no date, and a copy does not turn it into one of the next century`(@TempDir tempDir: Path) = runTest {
        withSession(tempDir) { session, root ->
            val old = root.resolve("old.txt").apply {
                writeText("x")
                setLastModifiedTime(FileTime.from(Instant.parse("1969-07-20T20:17:40Z")))
            }

            val listed = (session.listDirectory(RemotePath.ROOT) as DomainResult.Success).value.single()
            val stat = (session.stat(RemotePath.of("/old.txt")) as DomainResult.Success).value
            assertTrue(listed.modifiedAtEpochMillis <= 0L && stat.modifiedAtEpochMillis <= 0L, "$listed, $stat")

            assertTrue(session.copy(RemotePath.of("/old.txt"), RemotePath.of("/copy.txt")).isSuccess)
            val copied = root.resolve("copy.txt").getLastModifiedTime()
            assertTrue(copied >= old.getLastModifiedTime() && copied.toMillis() <= System.currentTimeMillis(), "$copied")
        }
    }
}
