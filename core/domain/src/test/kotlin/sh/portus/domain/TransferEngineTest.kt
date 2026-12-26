package sh.portus.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.SftpTransferOpsContractSuite
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.ConcurrentTransfers
import sh.portus.domain.model.ConflictPolicy
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.RetryReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.UploadPlan
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.RetryPolicy
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService

@OptIn(ExperimentalCoroutinesApi::class)
class TransferEngineTest {

    private class Harness(
        testScope: TestScope,
        maxConcurrent: Int = 3,
        retryPolicy: RetryPolicy = RetryPolicy(),
        val network: FakeNetworkMonitor = FakeNetworkMonitor(),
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

    private fun <T> DomainResult<T, SftpError>.idsOrFail(): T = (this as? DomainResult.Success)?.value ?: error("failed: $this")
}
