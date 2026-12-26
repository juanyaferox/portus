package sh.portus.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeLocalSourceGateway
import sh.portus.domain.contract.FakeNetworkMonitor
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.LocalSourceGatewayContractSuite
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.SftpTransferOpsContractSuite
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.ConcurrentTransfers
import sh.portus.domain.model.ConflictPolicy
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.RetryReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.UploadPlan
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.outbound.NoOpTransferBackgroundBridge
import sh.portus.domain.port.outbound.TransferBackgroundBridge
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.RetryPolicy
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class TransferEngineTest {

    private class Harness(
        testScope: TestScope,
        maxConcurrent: Int = 3,
        retryPolicy: RetryPolicy = RetryPolicy(),
        val network: FakeNetworkMonitor = FakeNetworkMonitor(),
        bridge: TransferBackgroundBridge = NoOpTransferBackgroundBridge,
    ) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem()
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = { FakeSftpSession(homePath = RemotePath.of("/srv"), fs = fs) },
        )
        val coordinator = SessionCoordinator(
            engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore(),
        )
        val localFiles = FakeLocalFileGateway()
        val sources = FakeLocalSourceGateway()
        val prefs = FakePreferencesRepository()
        val service = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = localFiles,
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = TestDispatcherProvider(dispatcher),
            maxConcurrentTransfers = maxConcurrent,
            managerScope = scope,
            localSourceGateway = sources,
            networkMonitor = network,
            retryPolicy = retryPolicy,
            backgroundBridge = bridge,
        )
        var hostId: HostId = HostId("unset")

        suspend fun connect() {
            val saved = ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
                .saveHost(
                    SaveHostRequest(
                        name = "nas",
                        host = "10.8.0.5",
                        username = "ferox",
                        auth = AuthInput.Password("pw"),
                        initialPath = "/srv",
                    ),
                )
            hostId = (saved as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("10.8.0.5", 22, engine.serverFingerprint, 1L))
            assertTrue(coordinator.connect(hostId) is DomainResult.Success)
        }

        fun task(name: String): TransferTask = service.tasks.value.first { it.fileName == name }

        fun close() = scope.cancel()
    }

    private fun bytes(size: Int, seed: Int = 7) = ByteArray(size) { ((it * seed + (it ushr 9)) and 0xFF).toByte() }

    @Test
    fun `download interrupted twice resumes only the missing bytes and produces an identical file`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val payload = bytes(100 * 1024)
            h.fs.putFile(RemotePath.of("/srv/backup.tar"), payload)
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 30L * 1024)
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 25L * 1024)

            assertEquals(1, h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/backup.tar"))).idsOrFail().size)
            h.scope.advanceUntilIdle()

            val task = h.task("backup.tar")
            assertTrue(task.state is TransferState.Completed, "state=${task.state}")
            assertArrayEquals(payload, h.localFiles.downloadedFiles["backup.tar"])
            // Resume must never fetch already persisted bytes again.
            assertEquals(payload.size.toLong(), h.fs.bytesDownloaded)
            // 1 initial session + 2 transparent reconnections.
            assertEquals(3, h.engine.connectCalls)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a download is saved with the date the file has on the server`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val photo = RemotePath.of("/srv/photo.jpg")
            h.fs.putFile(photo, "jpeg".toByteArray())
            for (randomAccess in listOf(true, false)) {
                h.localFiles.randomAccess = randomAccess
                h.localFiles.downloadedDates.clear()
                h.service.enqueueDownloads(h.hostId, listOf(photo))
                h.scope.advanceUntilIdle()
                val expected = mapOf("photo.jpg" to h.fs.nodes.getValue(photo).modifiedAtEpochMillis)
                assertEquals(expected, h.localFiles.downloadedDates, "random access: $randomAccess")
            }
        } finally {
            h.close()
        }
    }

    @Test
    fun `an upload that replaces a file keeps its permissions, when the server lets`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val key = RemotePath.of("/srv/deploy.key")
            val private = PosixPermissions.fromOctal("600")!!
            h.fs.putFile(key, "old".toByteArray(), mode = private)
            h.sources.add("ref:key", "deploy.key", "new".toByteArray())
            suspend fun replace() {
                val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("ref:key")) as DomainResult.Success).value
                h.service.enqueueUploads(plan, ConflictPolicy.OVERWRITE)
                h.scope.advanceUntilIdle()
                assertArrayEquals("new".toByteArray(), h.fs.contents[key])
            }

            for (atomic in listOf(true, false)) {
                h.fs.posixRename = atomic
                replace()
                assertEquals(private, h.fs.nodes.getValue(key).permissions, "atomic rename: $atomic")
            }

            h.fs.refuseChmod = true
            h.fs.putFile(key, "old".toByteArray(), mode = private)
            replace()

            // A server that does not tell the permissions (0) must not leave a file nobody can open.
            h.fs.refuseChmod = false
            h.fs.putFile(key, "old".toByteArray(), mode = PosixPermissions(0))
            replace()
            assertEquals(PosixPermissions.DEFAULT_FILE, h.fs.nodes.getValue(key).permissions)
        } finally {
            h.close()
        }
    }

    @Test
    fun `upload resumes after a dropped link and lands atomically next to an existing file`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/photo.jpg"), "old".toByteArray())
            val payload = bytes(1024 * 1024, seed = 13)
            h.sources.add("content://media/photo", "photo.jpg", payload)

            val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("content://media/photo"))
                as DomainResult.Success).value
            assertTrue(plan.hasConflicts)
            assertEquals("photo.jpg", plan.items.single().remoteName)

            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 700L * 1024)
            assertEquals(1, h.service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH).idsOrFail().size)
            h.scope.advanceUntilIdle()

            val state = h.task("photo.jpg").state
            assertTrue(state is TransferState.Completed, "state=$state")
            val outcome = (state as TransferState.Completed).outcome as TransferOutcome.Uploaded
            assertEquals(RemotePath.of("/srv/photo (1).jpg"), outcome.remotePath)
            assertArrayEquals(payload, h.fs.contents[RemotePath.of("/srv/photo (1).jpg")])
            assertArrayEquals("old".toByteArray(), h.fs.contents[RemotePath.of("/srv/photo.jpg")])
            assertFalse(h.fs.nodes.keys.any { it.name.endsWith(".portus-part") }, "temp file must be renamed away")
            // Resumed (not restarted): far less than two full uploads went over the wire.
            assertTrue(h.fs.bytesUploaded in (payload.size + 1).toLong() until 2L * payload.size, "uploaded=${h.fs.bytesUploaded}")
            assertEquals(1, h.sources.openCount)
            assertEquals(1, h.sources.closeCount, "the local source must be released when done")
        } finally {
            h.close()
        }
    }

    @Test
    fun `overwrite replaces the remote file even on servers without posix-rename, skip leaves it alone`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.posixRename = false
            h.fs.putFile(RemotePath.of("/srv/nginx.conf"), "old".toByteArray())
            h.fs.putFile(RemotePath.of("/srv/app.env"), "keep".toByteArray())
            h.sources.add("ref:nginx", "nginx.conf", "server {}".toByteArray())
            h.sources.add("ref:env", "app.env", "NEW=1".toByteArray())
            h.sources.add("ref:new", "notes/../readme.md", "# hi".toByteArray())

            val overwritePlan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("ref:nginx"))
                as DomainResult.Success).value
            h.service.enqueueUploads(overwritePlan, ConflictPolicy.OVERWRITE)
            h.scope.advanceUntilIdle()
            assertArrayEquals("server {}".toByteArray(), h.fs.contents[RemotePath.of("/srv/nginx.conf")])

            val skipPlan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("ref:env", "ref:new"))
                as DomainResult.Success).value
            assertEquals(listOf("app.env", "readme.md"), skipPlan.items.map { it.remoteName })
            assertEquals(1, h.service.enqueueUploads(skipPlan, ConflictPolicy.SKIP).idsOrFail().size)
            h.scope.advanceUntilIdle()
            assertArrayEquals("keep".toByteArray(), h.fs.contents[RemotePath.of("/srv/app.env")])
            assertArrayEquals("# hi".toByteArray(), h.fs.contents[RemotePath.of("/srv/readme.md")])
        } finally {
            h.close()
        }
    }

    private suspend fun Harness.upload(name: String, content: ByteArray, policy: ConflictPolicy) {
        sources.add("ref:$name", name, content)
        val plan = (service.planUpload(hostId, RemotePath.of("/srv"), listOf("ref:$name")) as DomainResult.Success).value
        service.enqueueUploads(plan, policy)
        scope.advanceUntilIdle()
    }

    @Test
    fun `a rename whose answer never came does not delete the file it put in place`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val file = RemotePath.of("/srv/nginx.conf")
            h.fs.posixRename = true
            h.fs.putFile(file, "old".toByteArray())
            h.fs.unansweredRenames += file

            h.upload("nginx.conf", "server {}".toByteArray(), ConflictPolicy.OVERWRITE)

            assertEquals("server {}", h.fs.contents[file]?.decodeToString())
            assertTrue(h.task("nginx.conf").state is TransferState.Completed, "${h.task("nginx.conf").state}")
        } finally {
            h.close()
        }
    }

    @Test
    fun `a file the server did not get to look up is not taken for a free name`() = runTest {
        for (unanswered in listOf("/srv/photo.jpg", "/srv/photo (1).jpg")) {
            val h = Harness(this)
            try {
                h.connect()
                h.fs.posixRename = true
                h.fs.putFile(RemotePath.of("/srv/photo.jpg"), "old".toByteArray())
                h.fs.putFile(RemotePath.of("/srv/photo (1).jpg"), "older".toByteArray())
                h.fs.unansweredStats += RemotePath.of(unanswered)

                h.upload("photo.jpg", "new".toByteArray(), ConflictPolicy.KEEP_BOTH)

                val saved = h.fs.contents.mapKeys { it.key.name }.mapValues { it.value.decodeToString() }
                assertEquals(mapOf("photo.jpg" to "old", "photo (1).jpg" to "older", "photo (2).jpg" to "new"), saved, unanswered)
            } finally {
                h.close()
            }
        }
    }

    @Test
    fun `an upload is not started over because the server did not say how much of it arrived`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val payload = bytes(1024 * 1024)
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 700L * 1024)
            h.fs.unansweredStats += TransferRemoteFileService.uploadTempPathFor(RemotePath.of("/srv/video.mp4"))

            h.upload("video.mp4", payload, ConflictPolicy.KEEP_BOTH)

            assertArrayEquals(payload, h.fs.contents[RemotePath.of("/srv/video.mp4")])
            assertTrue(h.fs.bytesUploaded < 1.5 * payload.size, "uploaded=${h.fs.bytesUploaded}")
        } finally {
            h.close()
        }
    }

    @Test
    fun `overwrite replaces the remote file in one step, never leaving the server without it`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val conf = RemotePath.of("/srv/nginx.conf")
            h.fs.putFile(conf, "old".toByteArray())
            h.fs.deleteGate = { assertFalse(it == conf, "the old file was deleted before the new one was in place") }
            h.sources.add("ref:nginx", "nginx.conf", "server {}".toByteArray())

            val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("ref:nginx")) as DomainResult.Success).value
            h.service.enqueueUploads(plan, ConflictPolicy.OVERWRITE)
            h.scope.advanceUntilIdle()
            assertEquals("server {}", h.fs.contents[conf]?.decodeToString())
        } finally {
            h.close()
        }
    }

    @Test
    fun `a file that takes the name at the last moment stays, and the upload goes next to it`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val photo = RemotePath.of("/srv/photo.jpg")
            h.sources.add("ref:photo", "photo.jpg", "mine".toByteArray())
            h.fs.renameGate = { _, to -> if (to == photo) h.fs.putFile(photo, "theirs".toByteArray()) }

            val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("ref:photo")) as DomainResult.Success).value
            assertFalse(plan.hasConflicts)
            h.service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH)
            h.scope.advanceUntilIdle()
            assertEquals("theirs", h.fs.contents[photo]?.decodeToString())
            assertEquals("mine", h.fs.contents[RemotePath.of("/srv/photo (1).jpg")]?.decodeToString())
        } finally {
            h.close()
        }
    }

    @Test
    fun `pause frees the concurrency slot and resume continues without refetching`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            val big = bytes(64 * 1024)
            val small = bytes(8 * 1024, seed = 3)
            h.fs.putFile(RemotePath.of("/srv/big.bin"), big)
            h.fs.putFile(RemotePath.of("/srv/small.bin"), small)
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.chunkGate = { path, _ -> if (path.name == "big.bin") gate.receive() }

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/big.bin")))
            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/small.bin")))
            repeat(4) { gate.send(Unit) }
            h.scope.advanceUntilIdle()

            assertTrue(h.task("big.bin").state is TransferState.Running)
            assertEquals(TransferState.Queued, h.task("small.bin").state, "only one slot is available")

            h.service.pauseTransfer(h.task("big.bin").id)
            gate.send(Unit)
            h.scope.advanceUntilIdle()

            val paused = h.task("big.bin").state
            assertTrue(paused is TransferState.Paused, "state=$paused")
            assertEquals(16L * 1024, (paused as TransferState.Paused).bytesTransferred)
            assertTrue(h.task("small.bin").state is TransferState.Completed, "paused transfer must free its slot")

            h.service.resumeTransfer(h.task("big.bin").id)
            repeat(64) { gate.send(Unit) }
            h.scope.advanceUntilIdle()

            assertTrue(h.task("big.bin").state is TransferState.Completed)
            assertArrayEquals(big, h.localFiles.downloadedFiles["big.bin"])
            assertEquals((big.size + small.size).toLong(), h.fs.bytesDownloaded)
        } finally {
            h.close()
        }
    }

    @Test
    fun `an upload cancelled while it sends or while it is paused leaves no partial file on the server`() = runTest {
        for (pausedFirst in listOf(false, true)) {
            val h = Harness(this)
            try {
                h.connect()
                h.sources.add("ref:big", "big.bin", bytes(1024 * 1024))
                val gate = Channel<Unit>(Channel.UNLIMITED)
                h.fs.chunkGate = { _, _ -> gate.receive() }
                val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("ref:big")) as DomainResult.Success).value
                h.service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH)
                gate.send(Unit)
                h.scope.advanceUntilIdle()
                if (pausedFirst) {
                    h.service.pauseTransfer(h.task("big.bin").id)
                    gate.send(Unit)
                    h.scope.advanceUntilIdle()
                    assertTrue(h.task("big.bin").state is TransferState.Paused)
                }
                assertEquals(1, h.fs.nodes.keys.count { it.name.endsWith(".portus-part") })

                h.service.cancelTransfer(h.task("big.bin").id)
                h.scope.advanceUntilIdle()

                assertEquals(TransferState.Cancelled, h.task("big.bin").state)
                assertEquals(emptyList<RemotePath>(), h.fs.nodes.keys.filter { it.name.endsWith(".portus-part") })
            } finally {
                h.close()
            }
        }
    }

    @Test
    fun `while offline the transfer waits for the network and resumes as soon as it returns`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val payload = bytes(40 * 1024)
            h.fs.putFile(RemotePath.of("/srv/video.mp4"), payload)
            // First drop is retried transparently by the session layer, the second reaches the engine.
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 12L * 1024)
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 0L)
            h.network.set(online = false)

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/video.mp4")))
            h.scope.advanceTimeBy(60_000L)

            val waiting = h.task("video.mp4").state
            assertTrue(waiting is TransferState.Retrying, "state=$waiting")
            assertEquals(RetryReason.WAITING_FOR_NETWORK, (waiting as TransferState.Retrying).reason)
            assertEquals(12L * 1024, waiting.bytesTransferred)

            h.network.set(online = true)
            h.scope.advanceUntilIdle()

            assertTrue(h.task("video.mp4").state is TransferState.Completed)
            assertArrayEquals(payload, h.localFiles.downloadedFiles["video.mp4"])
            assertEquals(payload.size.toLong(), h.fs.bytesDownloaded)
        } finally {
            h.close()
        }
    }

    @Test
    fun `permanent errors fail at once and transient ones stop after the retry limit`() = runTest {
        val h = Harness(this, retryPolicy = RetryPolicy(maxRetries = 2))
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/secret.key"), bytes(16 * 1024))
            h.fs.putFile(RemotePath.of("/srv/flaky.bin"), bytes(16 * 1024))

            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(
                afterBytes = 4096L,
                error = SftpError.PermissionDenied(RemotePath.of("/srv/secret.key")),
                killSession = false,
            )
            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/secret.key")))
            h.scope.advanceUntilIdle()
            val denied = h.task("secret.key").state
            assertTrue(denied is TransferState.Failed && denied.error is SftpError.PermissionDenied, "state=$denied")
            assertEquals(1, h.engine.connectCalls, "permanent errors must not reconnect")

            repeat(10) { h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 1024L) }
            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/flaky.bin")))
            h.scope.advanceUntilIdle()
            val flaky = h.task("flaky.bin").state
            assertTrue(flaky is TransferState.Failed && flaky.error is SftpError.Disconnected, "state=$flaky")
            // 3 attempts (1 + 2 retries), each with one transparent reconnect in the session layer.
            assertEquals(4, h.fs.transferFaults.size)

            // Manual retry from the queue starts over and succeeds once the link is healthy.
            h.fs.transferFaults.clear()
            h.service.retryTransfer(h.task("flaky.bin").id)
            h.scope.advanceUntilIdle()
            assertTrue(h.task("flaky.bin").state is TransferState.Completed)
        } finally {
            h.close()
        }
    }

    private suspend fun Harness.upload(ref: String, bytes: ByteArray) {
        sources.add(ref, "photo.jpg", bytes)
        val plan = (service.planUpload(hostId, RemotePath.of("/srv"), listOf(ref)) as DomainResult.Success).value
        service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH).idsOrFail()
    }

    private fun Harness.uploadedFiles() = fs.nodes.keys.filter { it.parent() == RemotePath.of("/srv") }.map { it.name }.toSet()

    @Test
    fun `two uploads with the same name at once never write to the same file`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val first = bytes(200_000, seed = 3)
            val second = bytes(300_000, seed = 5)
            val written = HashSet<RemotePath>()
            h.fs.chunkGate = { path, sent -> written += path; if (sent > 0L) delay(1_000L) }

            h.upload("doc:1", first)
            h.upload("doc:2", second)
            h.scope.advanceUntilIdle()

            assertEquals(2, written.size, "each one its own: $written")
            assertArrayEquals(first, h.fs.contents[RemotePath.of("/srv/photo.jpg")])
            assertArrayEquals(second, h.fs.contents[RemotePath.of("/srv/photo (1).jpg")])
            assertEquals(setOf("photo.jpg", "photo (1).jpg"), h.uploadedFiles())
        } finally {
            h.close()
        }
    }

    @Test
    fun `a cancelled upload leaves nothing on the server`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.chunkGate = { _, sent -> if (sent > 0L) delay(1_000L) }
            h.upload("doc:1", bytes(200_000))
            h.scope.advanceTimeBy(500L)
            assertEquals(1, h.uploadedFiles().size)

            h.service.cancelTransfer(h.task("photo.jpg").id)
            h.scope.advanceUntilIdle()

            assertEquals(emptySet<String>(), h.uploadedFiles())
        } finally {
            h.close()
        }
    }

    @Test
    fun `an upload retried while the server still deletes its half file does not lose what it sends`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val photo = bytes(200_000)
            var writing: RemotePath? = null
            h.fs.chunkGate = { path, sent -> writing = path; if (sent > 0L) delay(1_000L) }
            h.fs.deleteGate = { delay(1_500L); assertFalse(it == writing, "$it was deleted while it was being written") }
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(
                afterBytes = 70_000L,
                error = SftpError.PermissionDenied(RemotePath.of("/srv")),
                killSession = false,
            )
            h.upload("doc:1", photo)
            while (h.task("photo.jpg").state !is TransferState.Failed) h.scope.advanceTimeBy(100L)
            writing = null

            h.service.retryTransfer(h.task("photo.jpg").id)
            h.scope.advanceUntilIdle()

            assertTrue(h.task("photo.jpg").state is TransferState.Completed, "${h.task("photo.jpg").state}")
            assertArrayEquals(photo, h.fs.contents[RemotePath.of("/srv/photo.jpg")])
            assertEquals(setOf("photo.jpg"), h.uploadedFiles())
        } finally {
            h.close()
        }
    }

    @Test
    fun `retrying what was cancelled a moment ago waits for it to tidy up and starts over, once`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val film = bytes(200_000)
            h.sources.add("doc:film", "film.mkv", film)
            h.fs.chunkGate = { _, sent -> if (sent > 0L) delay(1_000L) }
            val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("doc:film")) as DomainResult.Success).value
            h.service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH)
            h.scope.advanceTimeBy(500L)
            val id = h.task("film.mkv").id
            assertTrue(h.task("film.mkv").state is TransferState.Running)

            h.service.cancelTransfer(id)
            repeat(2) { h.service.retryTransfer(id) }
            h.scope.advanceUntilIdle()

            assertTrue(h.task("film.mkv").state is TransferState.Completed, "${h.task("film.mkv").state}")
            assertArrayEquals(film, h.fs.contents[RemotePath.of("/srv/film.mkv")])
            assertEquals(2, h.sources.openCount, "the first run and one more")
            assertEquals(2, h.sources.closeCount)
        } finally {
            h.close()
        }
    }

    @Test
    fun `closing a session cancels its transfers and the concurrency limit follows the preference`() = runTest {
        val h = Harness(this, maxConcurrent = 3)
        val prefsService = TransferRemoteFileService(
            coordinator = h.coordinator,
            localFileGateway = h.localFiles,
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("px"),
            dispatchers = TestDispatcherProvider(h.dispatcher),
            managerScope = h.scope,
            preferences = h.prefs,
        )
        try {
            h.connect()
            h.prefs.update { it.copy(maxConcurrentTransfers = ConcurrentTransfers(1)) }
            (1..3).forEach { h.fs.putFile(RemotePath.of("/srv/f$it.bin"), bytes(8 * 1024, seed = it)) }
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.chunkGate = { _, _ -> gate.receive() }

            prefsService.enqueueDownloads(h.hostId, (1..3).map { RemotePath.of("/srv/f$it.bin") })
            h.scope.advanceUntilIdle()
            val states = prefsService.tasks.value.map { it.state }
            assertEquals(1, states.count { it is TransferState.Running }, "limit from preferences: $states")
            assertEquals(2, states.count { it == TransferState.Queued })

            h.coordinator.disconnect(h.hostId)
            h.scope.advanceUntilIdle()
            assertTrue(prefsService.tasks.value.all { it.state == TransferState.Cancelled }, "${prefsService.tasks.value}")
        } finally {
            h.close()
        }
    }

    @Test
    fun `simultaneous reconnects after a drop open a single new session`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.engine.lastSession!!.failNextWith = SftpError.Disconnected("reset")
            (h.engine.lastSession as FakeSftpSession).close()

            val results = (1..4).map {
                async { h.coordinator.withActiveSession(h.hostId) { s -> s.homeDirectory() } }
            }.awaitAll()
            assertTrue(results.all { it is DomainResult.Success }, "$results")
            assertEquals(2, h.engine.connectCalls, "one initial + exactly one reconnection")
        } finally {
            h.close()
        }
    }

    @Test
    fun `a file whose folder is deleted from the server while it uploads fails naming that folder`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val docs = RemotePath.of("/srv/docs")
            h.fs.nodes[docs] = FakeSftpSession.dirNode(docs)
            h.sources.add("ref:big", "big.bin", bytes(40 * 1024))
            h.fs.chunkGate = { path, sent -> if (sent > 0L) listOf(path, docs).forEach { h.fs.nodes.remove(it); h.fs.contents.remove(it) } }

            val plan = (h.service.planUpload(h.hostId, docs, listOf("ref:big")) as DomainResult.Success).value
            h.service.enqueueUploads(plan, ConflictPolicy.OVERWRITE)
            h.scope.advanceUntilIdle()

            assertEquals(TransferState.Failed(SftpError.NotFound(docs)), h.task("big.bin").state)
        } finally {
            h.close()
        }
    }

    @Test
    fun `upload plan sanitizes names and deduplicates inside the batch`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.sources.add("a", "IMG_0001.jpg", byteArrayOf(1))
            h.sources.add("b", "IMG_0001.jpg", byteArrayOf(2))
            h.sources.add("c", "../../etc/passwd", byteArrayOf(3))
            h.sources.add("d", "archive.tar.gz", byteArrayOf(4))
            h.fs.putFile(RemotePath.of("/srv/archive.tar.gz"), byteArrayOf(9))

            val plan: UploadPlan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("a", "b", "c", "d"))
                as DomainResult.Success).value
            assertEquals(listOf("IMG_0001.jpg", "IMG_0001 (1).jpg", "passwd", "archive.tar.gz"), plan.items.map { it.remoteName })
            assertEquals(listOf("archive.tar.gz"), plan.conflicts.map { it.remoteName })

            h.service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH)
            h.scope.advanceUntilIdle()
            assertArrayEquals(byteArrayOf(4), h.fs.contents[RemotePath.of("/srv/archive (1).tar.gz")])
            assertEquals(4, h.service.tasks.value.count { it.state is TransferState.Completed })
        } finally {
            h.close()
        }
    }

    private fun Harness.folder(path: String) {
        fs.nodes[RemotePath.of(path)] = FakeSftpSession.dirNode(RemotePath.of(path))
    }

    /** name -> bytes, read through the central directory like a file manager does. */
    private fun unzip(bytes: ByteArray): Map<String, List<Byte>> {
        val file = java.io.File.createTempFile("portus-engine", ".zip")
        try {
            file.writeBytes(bytes)
            val central = java.util.zip.ZipFile(file).use { zf ->
                zf.entries().toList().associate { e -> e.name to zf.getInputStream(e).use { it.readBytes().toList() } }
            }
            val streamed = java.util.zip.ZipInputStream(bytes.inputStream()).use { zin ->
                generateSequence { zin.nextEntry }.associate { it.name to zin.readBytes().toList() }
            }
            assertEquals(central, streamed, "local headers and central directory must agree")
            return central
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a folder downloads as one zip that keeps its tree and contents`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.folder("/srv/fotos")
            h.folder("/srv/fotos/viaje")
            h.folder("/srv/fotos/vacia")
            val photo = bytes(20_000, seed = 3)
            val notes = "hola, esto se comprime\n".repeat(500).toByteArray()
            val log = bytes(9_000, seed = 5)
            h.fs.putFile(RemotePath.of("/srv/fotos/playa.jpg"), photo)
            h.fs.putFile(RemotePath.of("/srv/fotos/notas.txt"), notes)
            h.fs.putFile(RemotePath.of("/srv/fotos/viaje/ruta.log"), log)

            assertEquals(1, h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/fotos"))).idsOrFail().size)
            val queued = h.task("fotos.zip")
            assertTrue(queued.isArchive)
            h.scope.advanceUntilIdle()

            val state = h.task("fotos.zip").state
            assertTrue(state is TransferState.Completed, "state=$state")
            val outcome = (state as TransferState.Completed).outcome as TransferOutcome.SavedLocally
            assertEquals(0, outcome.skippedEntries)
            assertEquals("application/zip", outcome.localFile.mimeType)

            val zip = h.localFiles.downloadedFiles.getValue("fotos.zip")
            assertTrue(zip.size < photo.size + notes.size + log.size, "text is deflated")
            val entries = unzip(zip)
            assertEquals(
                listOf("fotos/", "fotos/notas.txt", "fotos/playa.jpg", "fotos/vacia/", "fotos/viaje/", "fotos/viaje/ruta.log"),
                entries.keys.toList(),
            )
            assertEquals(photo.toList(), entries["fotos/playa.jpg"])
            assertEquals(notes.toList(), entries["fotos/notas.txt"])
            assertEquals(log.toList(), entries["fotos/viaje/ruta.log"])
            assertEquals(photo.size + notes.size + log.size.toLong(), h.fs.bytesDownloaded, "each file is read once")
        } finally {
            h.close()
        }
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a folder zip keeps each name as the server has it and never climbs out through one like dot dot space`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.folder("/srv/fotos ")
            h.folder("/srv/fotos /.. ")
            h.folder("/srv/fotos /   ")
            h.folder("/srv/fotos")
            h.fs.putFile(RemotePath.of("/srv/fotos/otra.txt"), "otra carpeta".toByteArray())
            h.fs.putFile(RemotePath.of("/srv/secreto.txt"), "fuera".toByteArray())
            val names = listOf(
                "notas.txt ", "notas.txt", " notas.txt", "¿Qué?.txt", "*", "a\\b.txt", "ab.txt", "[1]", "{a}", "\"'", "#%20", "ñ \uD83C\uDF89", "a\nb",
                ".. /dentro.txt", "   /dentro.txt",
            )
            names.forEach { h.fs.putFile(RemotePath.of("/srv/fotos /$it"), it.toByteArray()) }

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/fotos ")))
            h.scope.advanceUntilIdle()

            assertTrue(h.task("fotos .zip").state is TransferState.Completed, "state=${h.task("fotos .zip").state}")
            val files = unzip(h.localFiles.downloadedFiles.getValue("fotos .zip")).filterKeys { !it.endsWith("/") }
            assertEquals(
                names.associate { "fotos /$it" to it },
                files.mapValues { (_, content) -> content.toByteArray().decodeToString() },
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun `a dropped connection while packing a folder repeats only the file being packed`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.folder("/srv/datos")
            val first = bytes(8 * 1024, seed = 11)
            val second = bytes(64 * 1024, seed = 17)
            h.fs.putFile(RemotePath.of("/srv/datos/a.bin"), first)
            h.fs.putFile(RemotePath.of("/srv/datos/b.bin"), second)
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 10L * 1024)

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/datos")))
            h.scope.advanceUntilIdle()

            assertTrue(h.task("datos.zip").state is TransferState.Completed, "state=${h.task("datos.zip").state}")
            val entries = unzip(h.localFiles.downloadedFiles.getValue("datos.zip"))
            assertEquals(first.toList(), entries["datos/a.bin"])
            assertEquals(second.toList(), entries["datos/b.bin"])
            // a.bin once, the 8 KB of b.bin sent before the drop, then b.bin again from the start.
            assertEquals(first.size + 8L * 1024 + second.size, h.fs.bytesDownloaded)
            assertEquals(2, h.engine.connectCalls)
        } finally {
            h.close()
        }
    }

    @Test
    fun `pausing a folder archive and resuming it still produces a valid zip`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.folder("/srv/obra")
            val small = bytes(4 * 1024, seed = 2)
            val big = bytes(48 * 1024, seed = 9)
            h.fs.putFile(RemotePath.of("/srv/obra/a.txt"), small)
            h.fs.putFile(RemotePath.of("/srv/obra/z.iso"), big)
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.chunkGate = { path, _ -> if (path.name == "z.iso") gate.receive() }

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/obra")))
            repeat(3) { gate.send(Unit) }
            h.scope.advanceUntilIdle()
            assertTrue(h.task("obra.zip").state is TransferState.Running, "state=${h.task("obra.zip").state}")

            h.service.pauseTransfer(h.task("obra.zip").id)
            gate.send(Unit)
            h.scope.advanceUntilIdle()
            assertTrue(h.task("obra.zip").state is TransferState.Paused, "state=${h.task("obra.zip").state}")

            h.service.resumeTransfer(h.task("obra.zip").id)
            repeat(64) { gate.send(Unit) }
            h.scope.advanceUntilIdle()

            assertTrue(h.task("obra.zip").state is TransferState.Completed, "state=${h.task("obra.zip").state}")
            val entries = unzip(h.localFiles.downloadedFiles.getValue("obra.zip"))
            assertEquals(small.toList(), entries["obra/a.txt"])
            assertEquals(big.toList(), entries["obra/z.iso"])
        } finally {
            h.close()
        }
    }

    @Test
    fun `unreadable files and folders are left out of the zip and counted`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.folder("/srv/etc")
            h.folder("/srv/etc/privada")
            h.fs.putFile(RemotePath.of("/srv/etc/hosts"), "127.0.0.1 localhost\n".toByteArray())
            h.fs.putFile(RemotePath.of("/srv/etc/shadow"), "root:x".toByteArray())
            h.fs.putFile(RemotePath.of("/srv/etc/privada/clave"), "secreto".toByteArray())
            h.fs.unreadable[RemotePath.of("/srv/etc/shadow")] = SftpError.PermissionDenied(RemotePath.of("/srv/etc/shadow"))
            h.fs.unreadable[RemotePath.of("/srv/etc/privada")] = SftpError.PermissionDenied(RemotePath.of("/srv/etc/privada"))

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/etc")))
            h.scope.advanceUntilIdle()

            val state = h.task("etc.zip").state
            assertTrue(state is TransferState.Completed, "state=$state")
            assertEquals(2, ((state as TransferState.Completed).outcome as TransferOutcome.SavedLocally).skippedEntries)
            assertEquals(listOf("etc/", "etc/hosts"), unzip(h.localFiles.downloadedFiles.getValue("etc.zip")).keys.toList())
        } finally {
            h.close()
        }
    }

    /** A tree of small and big files, one that can not be read and one whose size is not what the listing says. */
    private fun Harness.mixedFolder() {
        for (path in listOf("/srv/mix", "/srv/mix/empty", "/srv/mix/sub", "/srv/mix/sub/deeper")) folder(path)
        repeat(90) { fs.putFile(RemotePath.of("/srv/mix/f$it.txt"), bytes(it * 37, seed = it + 1)) }
        repeat(20) { fs.putFile(RemotePath.of("/srv/mix/sub/p$it.jpg"), bytes(100_000 + it, seed = it + 3)) }
        fs.putFile(RemotePath.of("/srv/mix/sub/big.bin"), bytes(300_000, seed = 5))
        fs.putFile(RemotePath.of("/srv/mix/sub/deeper/last"), bytes(9))
        fs.putFile(RemotePath.of("/srv/mix/f91.txt"), bytes(50))
        fs.nodes[RemotePath.of("/srv/mix/f91.txt")] = FakeSftpSession.fileNode(RemotePath.of("/srv/mix/f91.txt"), sizeBytes = 40)
        fs.putFile(RemotePath.of("/srv/mix/f92.txt"), bytes(50))
        fs.unreadable[RemotePath.of("/srv/mix/f92.txt")] = SftpError.PermissionDenied(RemotePath.of("/srv/mix/f92.txt"))
    }

    @Test
    fun `a folder whose small files are read many at once gives the same zip, byte by byte`() = runTest {
        val archives = listOf(false, true).map { atOnce ->
            val h = Harness(this)
            try {
                h.connect()
                h.mixedFolder()
                h.fs.smallFilesAtOnce = atOnce
                h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/mix")))
                h.scope.advanceUntilIdle()

                val state = h.task("mix.zip").state as TransferState.Completed
                assertEquals(1, (state.outcome as TransferOutcome.SavedLocally).skippedEntries)
                assertEquals(if (atOnce) 111 else 0, h.fs.filesAtOnce)
                h.localFiles.downloadedFiles.getValue("mix.zip")
            } finally {
                h.close()
            }
        }
        assertArrayEquals(archives[0], archives[1])
    }

    @Test
    fun `pausing, cancelling or losing the link while small files are read together does what it does with one`() = runTest {
        for (what in listOf("pause", "cancel", "drop")) {
            val h = Harness(this)
            try {
                h.connect()
                h.mixedFolder()
                h.fs.smallFilesAtOnce = true
                val gate = Channel<Unit>(Channel.UNLIMITED)
                h.fs.chunkGate = { _, _ -> gate.receive() }
                h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/mix")))
                h.scope.advanceUntilIdle()
                val id = h.task("mix.zip").id
                assertTrue(h.task("mix.zip").state is TransferState.Running, "state=${h.task("mix.zip").state}")

                when (what) {
                    "pause" -> h.service.pauseTransfer(id)
                    "cancel" -> h.service.cancelTransfer(id)
                    else -> h.engine.lastSession!!.close()
                }
                repeat(if (what == "drop") 1_000 else 2) { gate.send(Unit) }
                h.scope.advanceUntilIdle()
                when (what) {
                    "pause" -> {
                        assertTrue(h.task("mix.zip").state is TransferState.Paused, "state=${h.task("mix.zip").state}")
                        assertEquals(0, h.fs.filesAtOnce)
                        h.service.resumeTransfer(id)
                        repeat(1_000) { gate.send(Unit) }
                        h.scope.advanceUntilIdle()
                        assertEquals(111, h.fs.filesAtOnce, "the ones it was reading go together again")
                    }
                    "cancel" -> {
                        assertEquals(TransferState.Cancelled, h.task("mix.zip").state)
                        assertFalse(h.localFiles.downloadedFiles.containsKey("mix.zip"))
                    }
                }
                if (what != "cancel") {
                    assertTrue(h.task("mix.zip").state is TransferState.Completed, "$what: ${h.task("mix.zip").state}")
                    assertEquals(117, unzip(h.localFiles.downloadedFiles.getValue("mix.zip")).size, what)
                }
            } finally {
                h.close()
            }
        }
    }

    @Test
    fun `a phone that fills up while packing files read together says so`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.mixedFolder()
            h.fs.smallFilesAtOnce = true
            h.localFiles.fullAfterBytes = 100_000

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/mix")))
            h.scope.advanceUntilIdle()

            assertEquals(TransferState.Failed(SftpError.Failed(FailureReason.LOCAL_STORAGE_FULL)), h.task("mix.zip").state)
        } finally {
            h.close()
        }
    }

    @Test
    fun `the fake server moves small files at once like a real one`() = runTest {
        val fs = FakeRemoteFileSystem().apply { smallFilesAtOnce = true }
        SftpTransferOpsContractSuite.verifySmallFiles(FakeSftpSession(RemotePath.of("/srv"), fs = fs), RemotePath.of("/srv"))
    }

    @Test
    fun `a folder that cannot be listed at all fails instead of saving an empty zip`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.folder("/srv/root")
            h.fs.unreadable[RemotePath.of("/srv/root")] = SftpError.PermissionDenied(RemotePath.of("/srv/root"))

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/root")))
            h.scope.advanceUntilIdle()

            val state = h.task("root.zip").state
            assertTrue(state is TransferState.Failed && state.error is SftpError.PermissionDenied, "state=$state")
            assertFalse(h.localFiles.downloadedFiles.containsKey("root.zip"))
        } finally {
            h.close()
        }
    }

    @Test
    fun `Each enqueue hands back the ids of exactly the transfers it queued`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/a.bin"), bytes(10, 1))
            h.folder("/srv/sub")
            h.fs.putFile(RemotePath.of("/srv/sub/b.bin"), bytes(10, 2))
            h.sources.add("ref:up", "up.txt", "hola".toByteArray())

            val downloads = h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/a.bin"), RemotePath.of("/srv/sub"))).idsOrFail()
            val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("ref:up")) as DomainResult.Success).value
            val uploads = h.service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH).idsOrFail()

            val byId = h.service.tasks.value.associateBy { it.id }
            assertEquals(listOf("a.bin", "sub.zip"), downloads.map { byId.getValue(it).fileName })
            assertEquals(listOf("up.txt"), uploads.map { byId.getValue(it).fileName })
            assertEquals(byId.keys, (downloads + uploads).toSet(), "nothing queued that was not handed back")
        } finally {
            h.close()
        }
    }

    @Test
    fun `the bridge hears one change at a time, so a stale list never lands after the last one`() = runTest {
        val heard = Collections.synchronizedList(mutableListOf<Int>())
        val telling = CountDownLatch(1)
        val toldEmpty = CountDownLatch(1)
        val slowBridge = object : TransferBackgroundBridge by NoOpTransferBackgroundBridge {
            override fun onActiveTransfersChanged(activeTasks: List<TransferTask>, pausedTasks: List<TransferTask>) {
                if (activeTasks.isNotEmpty()) {
                    telling.countDown()
                    toldEmpty.await(300, TimeUnit.MILLISECONDS)
                }
                heard += activeTasks.size
                if (activeTasks.isEmpty()) toldEmpty.countDown()
            }
        }
        val h = Harness(this, bridge = slowBridge)
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/a.bin"), bytes(10))
            val canceller = thread {
                telling.await()
                h.service.cancelAllActive()
            }
            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/a.bin")))
            canceller.join()

            assertEquals(listOf(1, 0), heard.toList())
        } finally {
            h.close()
        }
    }

    @Test
    fun `the fake phone files keep the contract of the real ones`() = runTest {
        val sources = FakeLocalSourceGateway().apply { add("content://photos/1", "1.jpg", bytes(10)) }
        LocalSourceGatewayContractSuite.verifyAll(
            sources,
            picked = LocalSourceInfo("content://photos/1", "1.jpg", 10L),
            goneRef = "content://photos/2",
        )
    }

    private suspend fun Harness.upload(refs: List<String>): List<TransferId> {
        val plan = (service.planUpload(hostId, RemotePath.of("/srv"), refs) as DomainResult.Success).value
        return service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH).idsOrFail()
    }

    private fun Harness.addPhotos(count: Int, isShared: Boolean = false) = (1..count).map { n ->
        "content://photos/$n".also { sources.add(it, "$n.jpg", bytes(50, n), isShared) }
    }

    @Test
    fun `picked files open when their turn comes, and go up even if the app is left meanwhile`() = runTest {
        val h = Harness(this, maxConcurrent = 2)
        try {
            h.connect()
            h.upload(h.addPhotos(40))
            assertEquals(0, h.sources.openCount, "nothing is opened while queuing")

            h.sources.leaveApp()
            h.scope.advanceUntilIdle()
            assertEquals(40, h.service.tasks.value.count { it.state is TransferState.Completed })
            assertTrue(h.sources.mostOpenAtOnce <= 2, "open at once: ${h.sources.mostOpenAtOnce}")
            assertEquals(emptySet<String>(), h.sources.kept, "each one is let go once it is up")
        } finally {
            h.close()
        }
    }

    @Test
    fun `the bridge hears how the last transfer ended before it hears that none is left`() = runTest {
        val heard = mutableListOf<String>()
        val bridge = object : TransferBackgroundBridge by NoOpTransferBackgroundBridge {
            override fun onActiveTransfersChanged(activeTasks: List<TransferTask>, pausedTasks: List<TransferTask>) {
                if (activeTasks.isEmpty() && heard.lastOrNull() != "none left") heard += "none left"
            }
            override fun onTransferCompleted(task: TransferTask, localFile: LocalFileRef) {
                heard += task.fileName
            }
            override fun onUploadCompleted(task: TransferTask, remotePath: RemotePath) {
                heard += task.fileName
            }
        }
        val h = Harness(this, bridge = bridge)
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/a.bin"), bytes(10))
            h.sources.add("ref:up", "up.txt", "hola".toByteArray())

            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/a.bin")))
            h.scope.advanceUntilIdle()
            val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), listOf("ref:up")) as DomainResult.Success).value
            h.service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH)
            h.scope.advanceUntilIdle()

            assertEquals(listOf("a.bin", "none left", "up.txt", "none left"), heard)
        } finally {
            h.close()
        }
    }

    @Test
    fun `shared files are opened at once, so they go up after the app is left, but never without a limit`() = runTest {
        val h = Harness(this, maxConcurrent = 2)
        try {
            h.connect()
            h.upload(h.addPhotos(300, isShared = true))
            assertEquals(TransferRemoteFileService.MAX_OPEN_AHEAD, h.sources.openCount)

            h.sources.leaveApp()
            h.scope.advanceUntilIdle()
            val states = h.service.tasks.value.map { it.state }
            assertEquals(TransferRemoteFileService.MAX_OPEN_AHEAD, states.count { it is TransferState.Completed })
            assertEquals(300 - TransferRemoteFileService.MAX_OPEN_AHEAD, states.count { it is TransferState.Failed }, "the rest is told, not lost")
        } finally {
            h.close()
        }
    }

    @Test
    fun `the bridge is told which transfers are paused besides the active ones`() = runTest {
        var active = emptyList<String>()
        var paused = emptyList<String>()
        val bridge = object : TransferBackgroundBridge by NoOpTransferBackgroundBridge {
            override fun onActiveTransfersChanged(activeTasks: List<TransferTask>, pausedTasks: List<TransferTask>) {
                active = activeTasks.map { it.fileName }
                paused = pausedTasks.map { it.fileName }
            }
        }
        val h = Harness(this, bridge = bridge)
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/a.bin"), bytes(64 * 1024))
            h.fs.putFile(RemotePath.of("/srv/b.bin"), bytes(64 * 1024))
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.chunkGate = { _, _ -> gate.receive() }
            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/a.bin"), RemotePath.of("/srv/b.bin")))
            h.scope.advanceUntilIdle()

            h.service.pauseTransfer(h.task("a.bin").id)
            repeat(2) { gate.send(Unit) }
            h.scope.advanceUntilIdle()
            assertEquals(listOf("b.bin") to listOf("a.bin"), active to paused)

            h.service.cancelTransfer(h.task("a.bin").id)
            h.scope.advanceUntilIdle()
            assertEquals(listOf("b.bin") to emptyList<String>(), active to paused)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a failed or cancelled upload can be retried after the app was left, until it is cleared`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            val (one, two) = h.addPhotos(2)
            val denied = SftpError.PermissionDenied(RemotePath.of("/srv/1.jpg"))
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 0L, error = denied, killSession = false)
            val ids = h.upload(listOf(one, two))
            h.service.cancelTransfer(ids[1])
            h.scope.advanceUntilIdle()
            assertTrue(h.task("1.jpg").state is TransferState.Failed, "state=${h.task("1.jpg").state}")

            h.sources.leaveApp()
            h.service.retryTransfer(ids[0])
            h.scope.advanceUntilIdle()
            assertTrue(h.task("1.jpg").state is TransferState.Completed, "state=${h.task("1.jpg").state}")
            assertEquals(setOf(two), h.sources.kept, "the cancelled one may still be retried")

            h.service.clearFinished()
            h.scope.advanceUntilIdle()
            assertEquals(emptySet<String>(), h.sources.kept)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a file going up twice stays readable until both are done`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            val refs = h.addPhotos(1)
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.chunkGate = { _, _ -> gate.receive() }
            h.upload(refs)
            h.upload(refs)
            h.sources.leaveApp()
            repeat(10) { gate.send(Unit) }
            h.scope.advanceUntilIdle()
            assertEquals(2, h.service.tasks.value.count { it.state is TransferState.Completed })
            assertEquals(emptySet<String>(), h.sources.kept)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a slow completion report finishes before the bridge hears no transfers are left`() = runTest {
        val heard = Collections.synchronizedList(mutableListOf<String>())
        val reportingA = CountDownLatch(1)
        val heardEmpty = CountDownLatch(1)
        val bridge = object : TransferBackgroundBridge by NoOpTransferBackgroundBridge {
            override fun onTransferCompleted(task: TransferTask, localFile: LocalFileRef) {
                if (task.fileName == "a.bin") {
                    reportingA.countDown()
                    heardEmpty.await(300, TimeUnit.MILLISECONDS)
                }
                heard += task.fileName
            }

            override fun onActiveTransfersChanged(activeTasks: List<TransferTask>, pausedTasks: List<TransferTask>) {
                if (activeTasks.isEmpty() && heard.lastOrNull() != "none left") {
                    heard += "none left"
                    heardEmpty.countDown()
                }
            }
        }
        val h = Harness(this, bridge = bridge)
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/a.bin"), bytes(10))
            h.fs.putFile(RemotePath.of("/srv/b.bin"), bytes(64 * 1024))
            val bGate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.chunkGate = { path, _ -> if (path.name == "b.bin") bGate.receive() }
            h.service.enqueueDownloads(h.hostId, listOf(RemotePath.of("/srv/a.bin"), RemotePath.of("/srv/b.bin")))

            val canceller = thread {
                reportingA.await(2, TimeUnit.SECONDS)
                h.service.cancelTransfer(h.task("b.bin").id)
            }
            h.scope.advanceUntilIdle()
            canceller.join()

            assertEquals(listOf("a.bin", "none left"), heard.toList())
        } finally {
            h.close()
        }
    }

    @Test
    fun `a file gone before it could be queued fails in its row instead of vanishing`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val refs = h.addPhotos(2, isShared = true)
            val plan = (h.service.planUpload(h.hostId, RemotePath.of("/srv"), refs) as DomainResult.Success).value
            h.sources.remove(refs[1])
            assertEquals(2, h.service.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH).idsOrFail().size)
            h.scope.advanceUntilIdle()
            assertTrue(h.task("1.jpg").state is TransferState.Completed)
            assertTrue(h.task("2.jpg").state is TransferState.Failed, "state=${h.task("2.jpg").state}")
        } finally {
            h.close()
        }
    }

    private fun <T> DomainResult<T, SftpError>.idsOrFail(): T = (this as? DomainResult.Success)?.value ?: error("failed: $this")
}
