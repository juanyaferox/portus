package sh.portus.adapter.sftp.jsch

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.common.util.buffer.Buffer
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.UserAuthNoneFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpFileSystemAccessor
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.apache.sshd.sftp.server.SftpSubsystemProxy
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.ByteArrayUploadSource
import sh.portus.domain.contract.SftpEngineContractSuite
import sh.portus.domain.contract.SftpTransferOpsContractSuite
import sh.portus.domain.model.ByteSpan
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.RandomAccessSink
import sh.portus.domain.port.outbound.UploadSource
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Aborted from another thread: `runTest` alone waits for ever on a blocked thread. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JschSftpEngineContractTest {

    @Test
    fun `transfers, dotfiles and recursive delete work against the embedded SSHD SFTP server`(
        @TempDir tempDir: Path,
    ) = runTest {
        val sftpRoot = Files.createDirectory(tempDir.resolve("sftp-root"))
        val hostKeyFile = tempDir.resolve("hostkey.ser")

        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(hostKeyFile)
            setPasswordAuthenticator { username, password, _ ->
                username == "ferox" && password == "vpn-secret-2026"
            }
            subsystemFactories = listOf(SftpSubsystemFactory.Builder().build())
            fileSystemFactory = VirtualFileSystemFactory(sftpRoot)
        }

        sshd.start()
        try {
            val engine = JschSftpEngine()
            val target = ConnectionTarget(
                hostId = HostId("embedded-test"),
                address = HostAddress("127.0.0.1", sshd.port),
                username = "ferox",
            )
            // Real-protocol edge cases: dotfiles, nested recursive delete, file copy & Phase 3 transferOps
            val session = (engine.connect(
                target = target,
                credentials = ResolvedCredentials.Password("vpn-secret-2026"),
                hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
            ) as DomainResult.Success).value
            try {
                val transfer = session.transferOps!!
                val payload = "PORTUS_SFTP_MVP_2026\nline2=ok".toByteArray(StandardCharsets.UTF_8)
                assertTrue(session.mkdir(RemotePath.of("/nested")).isSuccess)
                val envPath = RemotePath.of("/nested/.env")
                val writeRes = transfer.writeChunks(envPath, flowOf(payload))
                assertEquals(DomainResult.ok(payload.size.toLong()), writeRes)

                val copyPath = RemotePath.of("/nested/env.copy")
                assertTrue(session.copy(envPath, copyPath).isSuccess)

                val readBack = transfer.readChunks(copyPath).toList()
                    .fold(ByteArray(0)) { acc, chunk -> acc + chunk }
                assertEquals(String(payload, StandardCharsets.UTF_8), String(readBack, StandardCharsets.UTF_8))

                val listed = (session.listDirectory(RemotePath.of("/nested")) as DomainResult.Success).value
                assertTrue(listed.any { it.name == ".env" && it.isHidden })
                assertTrue(listed.any { it.name == "env.copy" && !it.isHidden })

                // Recursive delete of non-empty folder
                assertTrue(session.delete(RemotePath.of("/nested"), recursive = true).isSuccess)
                assertTrue(session.stat(RemotePath.of("/nested")) is DomainResult.Failure)

                // Simultaneous pipelined downloads (3 x 1 MB in parallel) + mid-transfer cancel + unblocked browsing
                val files = (1..3).map { idx ->
                    val data = ByteArray(1024 * 1024) { ((it + idx * 31) and 0xFF).toByte() }
                    val localFile = sftpRoot.resolve("big-$idx.bin")
                    Files.write(localFile, data)
                    RemotePath.of("/big-$idx.bin") to data
                }

                val parallelResults = files.map { (remotePath, expected) ->
                    async {
                        val out = ByteArrayOutputStream(expected.size)
                        val maxSeen = AtomicLong(0L)
                        val res = transfer.downloadTo(
                            path = remotePath,
                            destination = out,
                            onProgress = { done, total ->
                                assertEquals(expected.size.toLong(), total)
                                maxSeen.set(done)
                            },
                        )
                        assertTrue(res is DomainResult.Success, "Parallel download failed: $res")
                        assertEquals(expected.size.toLong(), maxSeen.get())
                        assertArrayEquals(expected, out.toByteArray())
                        // Verify directory browsing works concurrently without blocking
                        assertTrue(session.listDirectory(RemotePath.ROOT).isSuccess)
                    }
                }
                parallelResults.awaitAll()

                // Verify immediate mid-transfer cancellation cleanly returns SftpError.Cancelled
                val cancelFlag = AtomicBoolean(false)
                val cancelledOut = ByteArrayOutputStream()
                val cancelRes = transfer.downloadTo(
                    path = RemotePath.of("/big-1.bin"),
                    destination = cancelledOut,
                    onProgress = { done, _ -> if (done > 0L) cancelFlag.set(true) },
                    isCancelled = { cancelFlag.get() },
                )
                assertTrue(
                    cancelRes is DomainResult.Failure && cancelRes.error is SftpError.Cancelled,
                    "Expected SftpError.Cancelled, got $cancelRes",
                )

                // Empty 0-byte file and NotFound error mapping via FastSftpDownloader
                val emptyPath = RemotePath.of("/empty.dat")
                Files.write(sftpRoot.resolve("empty.dat"), ByteArray(0))
                val emptyOut = ByteArrayOutputStream()
                assertEquals(DomainResult.ok(0L), transfer.downloadTo(emptyPath, emptyOut))
                assertEquals(0, emptyOut.size())

                val notFoundRes = transfer.downloadTo(RemotePath.of("/does-not-exist.bin"), ByteArrayOutputStream())
                assertTrue(notFoundRes is DomainResult.Failure && notFoundRes.error is SftpError.NotFound)

                // Multi-connection (4x parallel work-stealing) random-access download on 16 MB file
                val largeBytes = ByteArray(16 * 1024 * 1024) { idx ->
                    ((idx * 131 + (idx ushr 8) * 17 + (idx ushr 16) * 7) and 0xFF).toByte()
                }
                val expectedSha = MessageDigest.getInstance("SHA-256").digest(largeBytes)
                Files.write(sftpRoot.resolve("movie-16mb.bin"), largeBytes)

                val destFile = tempDir.resolve("downloaded-16mb.bin").toFile()
                val lastProgress = AtomicLong(0L)
                val parallelLargeRes = RandomAccessFile(destFile, "rw").use { raf ->
                    val ch = raf.channel
                    val sink = object : RandomAccessSink {
                        override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) {
                            var pos = fileOffset
                            val buf = ByteBuffer.wrap(data, dataOffset, length)
                            while (buf.hasRemaining()) {
                                pos += ch.write(buf, pos)
                            }
                        }
                    }
                    transfer.downloadToRandomAccess(
                        path = RemotePath.of("/movie-16mb.bin"),
                        destination = sink,
                        onProgress = { done, total ->
                            assertEquals(largeBytes.size.toLong(), total)
                            lastProgress.set(done)
                        },
                    )
                }
                assertEquals(DomainResult.ok(largeBytes.size.toLong()), parallelLargeRes)
                assertEquals(largeBytes.size.toLong(), lastProgress.get())
                val actualBytes = Files.readAllBytes(destFile.toPath())
                assertEquals(largeBytes.size, actualBytes.size)
                assertArrayEquals(expectedSha, MessageDigest.getInstance("SHA-256").digest(actualBytes))

                // Mid-transfer cancel on 4x parallel random-access download
                val cancelParallel = AtomicBoolean(false)
                val cancelFile = tempDir.resolve("cancelled-16mb.bin").toFile()
                val cancelParallelRes = RandomAccessFile(cancelFile, "rw").use { raf ->
                    val ch = raf.channel
                    val sink = object : RandomAccessSink {
                        override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) {
                            var pos = fileOffset
                            val buf = ByteBuffer.wrap(data, dataOffset, length)
                            while (buf.hasRemaining()) {
                                pos += ch.write(buf, pos)
                            }
                        }
                    }
                    transfer.downloadToRandomAccess(
                        path = RemotePath.of("/movie-16mb.bin"),
                        destination = sink,
                        onProgress = { done, _ -> if (done >= 256 * 1024L) cancelParallel.set(true) },
                        isCancelled = { cancelParallel.get() },
                    )
                }
                assertTrue(
                    cancelParallelRes is DomainResult.Failure && cancelParallelRes.error is SftpError.Cancelled,
                    "Expected SftpError.Cancelled on parallel random-access cancel, got $cancelParallelRes",
                )

                // Phase 3: upload / range-read / resume capabilities (shared TCK for any future engine)
                SftpTransferOpsContractSuite.verifyAll(session, RemotePath.ROOT)
                SftpTransferOpsContractSuite.verifySmallFiles(session, RemotePath.ROOT)

                // Resume a 16 MB parallel download fetching only the missing gaps
                val resumeFile = tempDir.resolve("resumed-16mb.bin").toFile()
                val skip = listOf(ByteSpan(0L, 4L * 1024 * 1024), ByteSpan(9L * 1024 * 1024, 11L * 1024 * 1024))
                val resumeProgress = AtomicLong(0L)
                val resumeRes = RandomAccessFile(resumeFile, "rw").use { raf ->
                    val ch = raf.channel
                    for (span in skip) {
                        ch.write(ByteBuffer.wrap(largeBytes, span.start.toInt(), span.length.toInt()), span.start)
                    }
                    val sink = object : RandomAccessSink {
                        override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) {
                            check(skip.none { fileOffset < it.endExclusive && fileOffset + length > it.start }) {
                                "Resumed download must not rewrite persisted span at $fileOffset"
                            }
                            var pos = fileOffset
                            val buf = ByteBuffer.wrap(data, dataOffset, length)
                            while (buf.hasRemaining()) pos += ch.write(buf, pos)
                        }
                    }
                    transfer.downloadToRandomAccess(
                        path = RemotePath.of("/movie-16mb.bin"),
                        destination = sink,
                        onProgress = { done, _ -> resumeProgress.set(done) },
                        skip = skip,
                    )
                }
                assertEquals(DomainResult.ok(largeBytes.size.toLong()), resumeRes)
                assertEquals(largeBytes.size.toLong(), resumeProgress.get())
                assertArrayEquals(expectedSha, MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(resumeFile.toPath())))

                // Large pipelined upload (24 MB, 252 KB writes) verified byte-for-byte on the server
                val uploadBytes = ByteArray(24 * 1024 * 1024) { idx -> ((idx * 37 + (idx ushr 11)) and 0xFF).toByte() }
                val uploadProgress = AtomicLong(0L)
                val uploadRes = transfer.uploadFrom(
                    destination = RemotePath.of("/upload-24mb.bin"),
                    source = ByteArrayUploadSource(uploadBytes),
                    onProgress = { done, total ->
                        assertEquals(uploadBytes.size.toLong(), total)
                        uploadProgress.set(done)
                    },
                )
                assertEquals(DomainResult.ok(uploadBytes.size.toLong()), uploadRes)
                assertEquals(uploadBytes.size.toLong(), uploadProgress.get())
                assertArrayEquals(
                    MessageDigest.getInstance("SHA-256").digest(uploadBytes),
                    MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(sftpRoot.resolve("upload-24mb.bin"))),
                )

                // Source with unknown size (stream-like provider) still uploads completely
                val unknownSize = object : UploadSource {
                    private val data = "unknown-size-payload\n".repeat(5000).toByteArray()
                    override val sizeBytes: Long = -1L
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                        if (position >= data.size) return -1
                        val n = minOf(length.toLong(), data.size - position).toInt()
                        System.arraycopy(data, position.toInt(), buffer, offset, n)
                        return n
                    }
                }
                val unknownRes = transfer.uploadFrom(RemotePath.of("/unknown.txt"), unknownSize)
                val expectedUnknown = "unknown-size-payload\n".repeat(5000).toByteArray().size.toLong()
                assertEquals(DomainResult.ok(expectedUnknown), unknownRes)
                assertEquals(expectedUnknown, Files.size(sftpRoot.resolve("unknown.txt")))

                // Cancelling an upload mid-way returns Cancelled promptly
                val cancelUpload = AtomicBoolean(false)
                val cancelUploadRes = transfer.uploadFrom(
                    destination = RemotePath.of("/cancelled-upload.bin"),
                    source = ByteArrayUploadSource(uploadBytes),
                    onProgress = { done, _ -> if (done >= 1024 * 1024) cancelUpload.set(true) },
                    isCancelled = { cancelUpload.get() },
                )
                assertTrue(
                    cancelUploadRes is DomainResult.Failure && cancelUploadRes.error is SftpError.Cancelled,
                    "Expected Cancelled upload, got $cancelUploadRes",
                )

                // Uploading into a missing directory maps to NotFound
                val missingDir = transfer.uploadFrom(RemotePath.of("/no/such/dir/file.bin"), ByteArrayUploadSource(byteArrayOf(1)))
                assertTrue(missingDir is DomainResult.Failure && missingDir.error is SftpError.NotFound, "got $missingDir")
            } finally {
                session.close()
            }
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun `JschSftpEngine satisfies full SftpEngineContractSuite against real embedded SSHD SFTP server`(
        @TempDir tempDir: Path,
    ) = runTest {
        val sshd = server(tempDir, sftpRoot = Files.createDirectory(tempDir.resolve("sftp-root")))
        sshd.start()
        try {
            SftpEngineContractSuite.verifyAll(
                engine = JschSftpEngine(),
                target = ConnectionTarget(HostId("contract"), HostAddress("127.0.0.1", sshd.port), "demo"),
                validCredentials = ResolvedCredentials.Password("pw"),
                invalidCredentials = ResolvedCredentials.Password("wrong-pass"),
                writableRoot = RemotePath.ROOT,
            )
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun `a listing gives each path once and none outside the folder, whatever names the server sends`(
        @TempDir tempDir: Path,
    ) = runTest {
        val sftpRoot = Files.createDirectory(tempDir.resolve("sftp-root"))
        Files.write(sftpRoot.resolve("outside.txt"), byteArrayOf(1))
        for (name in listOf("twins/latin-1", "twins/latin-2", "twins/b", "trap/escape")) {
            Files.createDirectories(sftpRoot.resolve(name).parent)
            Files.write(sftpRoot.resolve(name), byteArrayOf(1))
        }
        // «a» and a lone byte: two names that are no UTF-8 and read the same once decoded.
        val sentNames = mapOf(
            "latin-1" to byteArrayOf(0x61, 0xFE.toByte()),
            "latin-2" to byteArrayOf(0x61, 0xFF.toByte()),
            "escape" to "../outside.txt".toByteArray(),
        )
        val accessor = object : SftpFileSystemAccessor {
            override fun putRemoteFileName(
                subsystem: SftpSubsystemProxy,
                path: Path,
                buf: Buffer,
                name: String,
                shortName: Boolean,
            ) = buf.putBytes(sentNames[name] ?: name.toByteArray())
        }
        val sshd = server(tempDir, sftpRoot, SftpSubsystemFactory.Builder().withFileSystemAccessor(accessor).build())
        sshd.start()
        try {
            val session = (JschSftpEngine().connect(
                target = ConnectionTarget(HostId("names"), HostAddress("127.0.0.1", sshd.port), "demo"),
                credentials = ResolvedCredentials.Password("pw"),
                hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
            ) as DomainResult.Success).value
            try {
                val twins = (session.listDirectory(RemotePath.of("/twins")) as DomainResult.Success).value
                assertEquals(listOf("/twins/a\uFFFD", "/twins/b"), twins.map { it.path.value }.sorted())

                val trap = RemotePath.of("/trap")
                assertEquals(DomainResult.ok(emptyList<RemoteNode>()), session.listDirectory(trap))
                assertTrue(session.delete(trap, recursive = true) is DomainResult.Failure, "the folder is not empty")
                assertTrue(Files.exists(sftpRoot.resolve("outside.txt")), "deleting a folder reached a file next to it")
            } finally {
                session.close()
            }
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun `A server that knows its users by the network lets them in without a password`(@TempDir tempDir: Path) = runTest {
        val sftpRoot = Files.createDirectory(tempDir.resolve("sftp-root"))
        val photo = ByteArray(4 * 1024 * 1024) { (it % 251).toByte() }
        Files.write(sftpRoot.resolve("photo.raw"), photo)
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(tempDir.resolve("hostkey.ser"))
            userAuthFactories = listOf(UserAuthNoneFactory.INSTANCE)
            subsystemFactories = listOf(SftpSubsystemFactory.Builder().build())
            fileSystemFactory = VirtualFileSystemFactory(sftpRoot)
        }
        sshd.start()
        try {
            val connected = JschSftpEngine().connect(
                target = ConnectionTarget(HostId("tailnet"), HostAddress("127.0.0.1", sshd.port), "ferox"),
                credentials = ResolvedCredentials.None,
                hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
            )
            assertTrue(connected is DomainResult.Success, "got $connected")
            val session = (connected as DomainResult.Success).value
            try {
                // The transfer links log in on their own, the same way.
                val out = ByteArrayOutputStream()
                assertEquals(
                    DomainResult.ok(photo.size.toLong()),
                    session.transferOps!!.downloadTo(RemotePath.of("/photo.raw"), out),
                )
                assertArrayEquals(photo, out.toByteArray())
            } finally {
                session.close()
            }
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun `JschSftpEngine maps closed local port to SftpError Unreachable`() = runTest {
        val engine = JschSftpEngine()
        val res = engine.connect(
            target = ConnectionTarget(
                hostId = HostId("unreachable"),
                address = HostAddress("127.0.0.1", 1),
                username = "demo",
                connectTimeoutMillis = 2000L,
            ),
            credentials = ResolvedCredentials.Password("pw"),
            hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
        )
        assertTrue(res is DomainResult.Failure && res.error is SftpError.Unreachable)
    }

    private fun server(
        tempDir: Path,
        sftpRoot: Path,
        sftp: SftpSubsystemFactory = SftpSubsystemFactory.Builder().build(),
    ): SshServer = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        keyPairProvider = SimpleGeneratorHostKeyProvider(tempDir.resolve("hostkey.ser"))
        setPasswordAuthenticator { _, password, _ -> password == "pw" }
        subsystemFactories = listOf(sftp)
        fileSystemFactory = VirtualFileSystemFactory(sftpRoot)
        // As OpenSSH does: without it every small reply waits some 40 ms for an ACK.
        CoreModuleProperties.TCP_NODELAY.set(this, true)
    }
}
