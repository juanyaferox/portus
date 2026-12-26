package sh.portus.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.yield
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeLocalSourceGateway
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.SmallFilesRoom
import sh.portus.domain.service.TransferRemoteFileService

/**
 * «Subir carpeta»: a folder from the phone recreated, whole, inside the folder open on the server,
 * as one transfer: one row in the queue, going up while the phone folder is still being walked.
 */
class FolderUploadTest {

    private class Harness(testScope: TestScope, maxConcurrent: Int = 3) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem(
            mapOf(
                RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT),
                RemotePath.of("/srv") to FakeSftpSession.dirNode(RemotePath.of("/srv")),
            ),
        )
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        val sources = FakeLocalSourceGateway()
        val service = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = FakeLocalFileGateway(),
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = TestDispatcherProvider(dispatcher),
            maxConcurrentTransfers = maxConcurrent,
            managerScope = scope,
            localSourceGateway = sources,
        )
        var hostId: HostId = HostId("unset")

        suspend fun connect() {
            hostId = (ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
                .saveHost(SaveHostRequest(name = "nas", host = "10.8.0.5", username = "ferox", auth = AuthInput.Password("pw")))
                as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("10.8.0.5", 22, engine.serverFingerprint, 1L))
            assertTrue(coordinator.connect(hostId) is DomainResult.Success)
        }

        fun isFolder(path: String) = fs.nodes[RemotePath.of(path)] is RemoteNode.Directory
        fun contentOf(path: String) = fs.contents[RemotePath.of(path)]
        fun task(): TransferTask = service.tasks.value.single()

        /** Another client deletes [path], whole, behind the app's back. */
        fun deleteOnServer(path: String) {
            fs.nodes.keys.filter { it.value == path || it.value.startsWith("$path/") }.forEach {
                fs.nodes.remove(it)
                fs.contents.remove(it)
            }
        }
        fun leftovers() = fs.nodes.keys.filter { it.name.endsWith(".portus-part") }
        fun close() = scope.cancel()
    }

    private fun bytes(size: Int, seed: Int) = ByteArray(size) { ((it * seed) and 0xFF).toByte() }

    private val a = bytes(3_000, 3)
    private val b = bytes(70_000, 5)
    private val c = bytes(10, 7)

    private fun Harness.addFotos() = sources.addFolder(
        "tree:fotos",
        "fotos",
        mapOf("a.jpg" to a, "2026/b.jpg" to b, "2026/dic/c.jpg" to c),
        emptyFolders = listOf("vacia"),
    )

    private suspend fun Harness.start(ref: String = "tree:fotos") =
        (service.uploadFolder(hostId, RemotePath.of("/srv"), ref) as DomainResult.Success).value

    @Test
    fun `A phone folder goes up as one transfer, and every file lands in its place, empty subfolders too`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.addFotos()

            val started = h.start()
            assertEquals(RemotePath.of("/srv/fotos"), started.remoteFolder)
            assertTrue(h.isFolder("/srv/fotos"), "the folder is on the server at once, before its files")
            val queued = h.task()
            assertEquals(started.transfer, queued.id)
            assertTrue(queued.isFolderUpload)
            assertEquals("fotos", queued.fileName)

            h.scope.advanceUntilIdle()
            assertEquals(1, h.service.tasks.value.size, "one row for the whole folder")
            assertEquals(
                TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/fotos"), (a.size + b.size + c.size).toLong())),
                h.task().state,
            )
            assertEquals(FolderFiles(found = 3, done = 3, failed = 0, listed = true), h.task().folderFiles)
            assertTrue(listOf("/srv/fotos/2026", "/srv/fotos/2026/dic", "/srv/fotos/vacia").all(h::isFolder))
            assertArrayEquals(a, h.contentOf("/srv/fotos/a.jpg"))
            assertArrayEquals(b, h.contentOf("/srv/fotos/2026/b.jpg"))
            assertArrayEquals(c, h.contentOf("/srv/fotos/2026/dic/c.jpg"))
            assertEquals(emptyList<RemotePath>(), h.leftovers())
        } finally {
            h.close()
        }
    }

    @Test
    fun `Files start going up while the phone folder is still being walked`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.addFotos()
            val walk = Channel<Unit>(Channel.UNLIMITED)
            h.sources.walkGate = { entry -> if (entry.relativePath == "2026/b.jpg") walk.receive() }

            h.start()
            h.scope.advanceUntilIdle()
            assertArrayEquals(a, h.contentOf("/srv/fotos/a.jpg"), "what was found is already up")
            val halfway = h.task().folderFiles!!
            assertEquals(1, halfway.done)
            assertTrue(!halfway.listed, "the walk is still going")
            assertTrue(h.task().isActive)

            walk.send(Unit)
            h.scope.advanceUntilIdle()
            assertTrue(h.task().state is TransferState.Completed, "${h.task().state}")
            assertArrayEquals(c, h.contentOf("/srv/fotos/2026/dic/c.jpg"))
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder of that name already there is kept, and the new one gets the next free name`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.nodes[RemotePath.of("/srv/mis.fotos")] = FakeSftpSession.dirNode(RemotePath.of("/srv/mis.fotos"))
            h.fs.nodes[RemotePath.of("/srv/mis.fotos/old.jpg")] = FakeSftpSession.fileNode(RemotePath.of("/srv/mis.fotos/old.jpg"), sizeBytes = 4)
            h.sources.addFolder("tree:mis", "mis.fotos", mapOf("new.jpg" to bytes(20, 3)))

            val started = h.start("tree:mis")
            h.scope.advanceUntilIdle()

            assertEquals(RemotePath.of("/srv/mis.fotos (1)"), started.remoteFolder, "a folder keeps its dot")
            assertTrue(h.contentOf("/srv/mis.fotos (1)/new.jpg") != null)
            assertTrue(RemotePath.of("/srv/mis.fotos/new.jpg") !in h.fs.nodes, "the old folder is not touched")
            assertTrue(RemotePath.of("/srv/mis.fotos/old.jpg") in h.fs.nodes)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Files open one by one as their turn comes, as many at once as transfers may run, and all are closed`() = runTest {
        val h = Harness(this, maxConcurrent = 2)
        try {
            h.connect()
            h.sources.addFolder("tree:many", "many", (1..12).associate { "f$it.bin" to bytes(150_000, it) })
            // A link that takes its time: files going up side by side overlap.
            h.fs.chunkGate = { _, _ -> yield() }

            h.start("tree:many")
            assertEquals(0, h.sources.openCount, "nothing is opened while queuing")

            h.scope.advanceUntilIdle()
            assertEquals(FolderFiles(found = 12, done = 12, failed = 0, listed = true), h.task().folderFiles)
            assertEquals(2, h.sources.mostOpenAtOnce, "two files go up side by side, never more")
            assertEquals(12, h.sources.openCount)
            assertEquals(h.sources.openCount, h.sources.closeCount, "every source closed")
        } finally {
            h.close()
        }
    }

    @Test
    fun `A file gone from the phone fails alone, the rest arrive, and retrying sends only what is missing`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.sources.addFolder("tree:docs", "docs", mapOf("a.txt" to bytes(10, 1), "b.txt" to bytes(10, 2), "c.txt" to bytes(10, 3)))
            h.sources.remove("tree:docs/b.txt")

            h.start("tree:docs")
            h.scope.advanceUntilIdle()

            val state = h.task().state
            assertTrue(state is TransferState.Failed, "$state")
            assertEquals(FailureReason.LOCAL_FILE_UNREADABLE, ((state as TransferState.Failed).error as SftpError.Failed).reason)
            assertEquals(FolderFiles(found = 3, done = 2, failed = 1, listed = true), h.task().folderFiles)
            assertTrue(h.contentOf("/srv/docs/a.txt") != null && h.contentOf("/srv/docs/c.txt") != null)
            assertNull(h.contentOf("/srv/docs/b.txt"))

            h.sources.add("tree:docs/b.txt", "b.txt", bytes(10, 2))
            val sentBefore = h.fs.bytesUploaded
            val openedBefore = h.sources.openCount
            h.service.retryTransfer(h.task().id)
            h.scope.advanceUntilIdle()

            assertTrue(h.task().state is TransferState.Completed, "${h.task().state}")
            assertEquals(FolderFiles(found = 3, done = 3, failed = 0, listed = true), h.task().folderFiles)
            assertArrayEquals(bytes(10, 2), h.contentOf("/srv/docs/b.txt"))
            assertEquals(10L, h.fs.bytesUploaded - sentBefore, "only b.txt went up again")
            assertEquals(1, h.sources.openCount - openedBefore)
            assertEquals(listOf("a.txt", "b.txt", "c.txt"), h.fs.nodes.keys.filter { it.parent() == RemotePath.of("/srv/docs") }.map { it.name }.sorted())
        } finally {
            h.close()
        }
    }

    @Test
    fun `A dropped link carries on where it was, without sending again what had arrived`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            val big = bytes(1024 * 1024, 11)
            h.sources.addFolder("tree:v", "v", mapOf("a.bin" to a, "big.bin" to big, "c.bin" to c))
            h.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 700L * 1024)

            h.start("tree:v")
            h.scope.advanceUntilIdle()

            assertTrue(h.task().state is TransferState.Completed, "${h.task().state}")
            assertEquals(FolderFiles(found = 3, done = 3, failed = 0, listed = true), h.task().folderFiles)
            assertArrayEquals(a, h.contentOf("/srv/v/a.bin"))
            assertArrayEquals(big, h.contentOf("/srv/v/big.bin"))
            assertArrayEquals(c, h.contentOf("/srv/v/c.bin"))
            val sent = h.fs.bytesUploaded
            assertTrue(sent < a.size + c.size + big.size + big.size / 2, "resumed, not restarted, and nothing sent twice: $sent")
            assertEquals(emptyList<RemotePath>(), h.leftovers())
        } finally {
            h.close()
        }
    }

    @Test
    fun `Cancelling a folder leaves no file half written on the server`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.addFotos()
            h.fs.chunkGate = { _, sent -> if (sent > 0L) delay(1_000L) }
            h.start()
            h.scope.advanceTimeBy(500L)
            assertTrue(h.leftovers().isNotEmpty())

            h.service.cancelTransfer(h.task().id)
            h.scope.advanceUntilIdle()

            assertEquals(emptyList<RemotePath>(), h.leftovers())
        } finally {
            h.close()
        }
    }

    @Test
    fun `Two folders carry on after a dropped link that catches both making their subfolders`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val files = (1..4).associate { "dia $it/foto.jpg" to bytes(100, it) }
            h.sources.addFolder("tree:enero", "enero", files)
            h.sources.addFolder("tree:febrero", "febrero", files)
            val linkDown = CompletableDeferred<Unit>()
            h.sources.walkGate = { linkDown.await() }
            h.start("tree:enero")
            h.start("tree:febrero")

            h.engine.reachable = false
            h.engine.lastSession!!.failNextWith = SftpError.Disconnected("connection reset")
            linkDown.complete(Unit)
            h.scope.advanceTimeBy(500)
            h.engine.reachable = true
            h.scope.advanceUntilIdle()

            assertEquals(listOf(true, true), h.service.tasks.value.map { it.state is TransferState.Completed }, "${h.service.tasks.value.map { it.state }}")
            for (month in listOf("enero", "febrero")) {
                files.forEach { (path, contents) -> assertArrayEquals(contents, h.contentOf("/srv/$month/$path"), "$month/$path") }
            }
        } finally {
            h.close()
        }
    }

    @Test
    fun `Cancelling stops the folder where it is, keeping what arrived`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.addFotos()
            val walk = Channel<Unit>(Channel.UNLIMITED)
            h.sources.walkGate = { entry -> if (entry.relativePath == "2026/b.jpg") walk.receive() }
            h.start()
            h.scope.advanceUntilIdle()

            h.service.cancelTransfer(h.task().id)
            walk.send(Unit)
            h.scope.advanceUntilIdle()

            assertEquals(TransferState.Cancelled, h.task().state)
            assertArrayEquals(a, h.contentOf("/srv/fotos/a.jpg"))
            assertNull(h.contentOf("/srv/fotos/2026/b.jpg"))
            assertNull(h.contentOf("/srv/fotos/2026/dic/c.jpg"))
        } finally {
            h.close()
        }
    }

    @Test
    fun `Cancelling in the middle of a file leaves no partial file on the server`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.addFotos()
            h.fs.chunkGate = { _, _ -> awaitCancellation() }
            h.start()
            h.scope.advanceUntilIdle()
            assertEquals(1, h.fs.nodes.keys.count { it.name.endsWith(".portus-part") })

            h.service.cancelTransfer(h.task().id)
            h.scope.advanceUntilIdle()

            assertEquals(TransferState.Cancelled, h.task().state)
            assertEquals(emptyList<RemotePath>(), h.fs.nodes.keys.filter { it.name.endsWith(".portus-part") })
        } finally {
            h.close()
        }
    }

    @Test
    fun `Pausing holds the folder, even while it waits for the walk, and resuming carries on`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.addFotos()
            val walk = Channel<Unit>(Channel.UNLIMITED)
            h.sources.walkGate = { entry -> if (entry.relativePath == "2026/b.jpg") walk.receive() }
            h.start()
            h.scope.advanceUntilIdle()

            h.service.pauseTransfer(h.task().id)
            h.scope.advanceUntilIdle()
            assertTrue(h.task().state is TransferState.Paused, "${h.task().state}")
            walk.send(Unit)
            h.scope.advanceUntilIdle()
            assertTrue(h.task().state is TransferState.Paused, "${h.task().state}")
            assertNull(h.contentOf("/srv/fotos/2026/b.jpg"), "nothing goes up while paused")

            h.service.resumeTransfer(h.task().id)
            h.scope.advanceUntilIdle()
            assertTrue(h.task().state is TransferState.Completed, "${h.task().state}")
            assertArrayEquals(b, h.contentOf("/srv/fotos/2026/b.jpg"))
            assertEquals(FolderFiles(found = 3, done = 3, failed = 0, listed = true), h.task().folderFiles)
        } finally {
            h.close()
        }
    }

    /** Small and big files, some of them in subfolders, and one that is gone from the phone. */
    private fun Harness.addMixed() {
        val files = (1..100).associate { "f$it.txt" to bytes(it * 31, it) } +
            (1..30).associate { "sub/p$it.jpg" to bytes(60_000 + it, it) } +
            mapOf("sub/big.bin" to bytes(200_000, 3), "sub/deeper/last" to c, "empty" to ByteArray(0))
        sources.addFolder("tree:mix", "mix", files, emptyFolders = listOf("nothing"))
        sources.remove("tree:mix/f50.txt")
    }

    @Test
    fun `Small files sent many at once leave the same on the server as one by one`() = runTest {
        val outcomes = listOf(false, true).map { atOnce ->
            val h = Harness(this)
            try {
                h.connect()
                h.addMixed()
                h.sources.modifiedAtEpochMillis = 1_626_340_830_000L
                h.fs.smallFilesAtOnce = atOnce
                h.fs.unwritable += RemotePath.of("/srv/mix/.f7.txt.portus-part")
                h.start("tree:mix")
                h.scope.advanceUntilIdle()

                assertEquals(FolderFiles(found = 133, done = 132, failed = 1, listed = true), h.task().folderFiles)
                assertEquals(emptyList<RemotePath>(), h.leftovers())
                assertEquals(h.sources.openCount, h.sources.closeCount, "every source closed")
                assertTrue(if (atOnce) h.fs.filesAtOnce > 100 else h.fs.filesAtOnce == 0, "at once: ${h.fs.filesAtOnce}")
                val dates = h.fs.nodes.values.filterIsInstance<RemoteNode.File>().map { it.modifiedAtEpochMillis }.toSet()
                assertEquals(setOf(1_626_340_830_000L), dates, "every file keeps the date it had on the phone")
                h.task().state to h.fs.nodes.keys.sortedBy { it.value }.associateWith { h.fs.contents[it]?.toList() }
            } finally {
                h.close()
            }
        }
        assertEquals(outcomes[0], outcomes[1])
    }

    @Test
    fun `Pausing, cancelling or losing the link while small files go together does what it does with one`() = runTest {
        for (what in listOf("pause", "cancel", "drop")) {
            val h = Harness(this, maxConcurrent = 1)
            try {
                h.connect()
                h.sources.addFolder("tree:small", "small", (1..40).associate { "f$it" to bytes(it, it) })
                h.fs.smallFilesAtOnce = true
                val gate = Channel<Unit>(Channel.UNLIMITED)
                h.fs.chunkGate = { _, _ -> gate.receive() }
                h.start("tree:small")
                h.scope.advanceUntilIdle()
                assertEquals(40, h.leftovers().size, "all of them are half way")

                when (what) {
                    "pause" -> h.service.pauseTransfer(h.task().id)
                    "cancel" -> h.service.cancelTransfer(h.task().id)
                    else -> h.engine.lastSession!!.close()
                }
                gate.send(Unit)
                h.scope.advanceUntilIdle()
                if (what == "pause") {
                    assertTrue(h.task().state is TransferState.Paused, "${h.task().state}")
                    assertNull(h.contentOf("/srv/small/f1"), "nothing goes up while paused")
                    h.service.resumeTransfer(h.task().id)
                    h.scope.advanceUntilIdle()
                    assertTrue(h.task().state is TransferState.Running, "${h.task().state}")
                }
                if (what != "cancel") {
                    repeat(200) { gate.send(Unit) }
                    h.scope.advanceUntilIdle()
                    assertTrue(h.task().state is TransferState.Completed, "$what: ${h.task().state}")
                    assertTrue((1..40).all { h.contentOf("/srv/small/f$it").contentEquals(bytes(it, it)) }, what)
                } else {
                    assertEquals(TransferState.Cancelled, h.task().state)
                    assertNull(h.contentOf("/srv/small/f1"))
                }
                assertEquals(emptyList<RemotePath>(), h.leftovers(), what)
            } finally {
                h.close()
            }
        }
    }

    @Test
    fun `A resumed folder says that it is going up, also when all its files go together`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.sources.addFolder("tree:small", "small", (1..40).associate { "f$it" to bytes(it, it) })
            h.fs.smallFilesAtOnce = true
            val walk = Channel<Unit>(Channel.UNLIMITED)
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.sources.walkGate = { entry -> if (entry.relativePath == "f1") walk.receive() }
            h.fs.chunkGate = { _, _ -> gate.receive() }
            h.start("tree:small")
            h.scope.advanceUntilIdle()
            h.service.pauseTransfer(h.task().id)
            h.scope.advanceUntilIdle()
            walk.send(Unit)
            h.service.resumeTransfer(h.task().id)
            h.scope.advanceUntilIdle()

            assertEquals(40, h.leftovers().size, "they are on their way")
            assertTrue(h.task().state is TransferState.Running, "${h.task().state}")
        } finally {
            h.close()
        }
    }

    @Test
    fun `Two phone files that get the same name on the server do not mix`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.sources.addFolder("tree:x", "x", mapOf("a" to bytes(500, 1), "one\\b.txt" to bytes(900, 3), "two\\b.txt" to bytes(400, 5), "z" to c))
            h.fs.smallFilesAtOnce = true
            h.start("tree:x")
            h.scope.advanceUntilIdle()

            assertTrue(h.task().state is TransferState.Completed, "${h.task().state}")
            assertEquals(2, h.fs.filesAtOnce, "only the other two go together")
            assertTrue(listOf(bytes(900, 3), bytes(400, 5)).any { it.contentEquals(h.contentOf("/srv/x/b.txt")) })
        } finally {
            h.close()
        }
    }

    @Test
    fun `An empty phone folder is made, and its transfer ends at once`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.sources.addFolder("tree:vacia", "vacia", emptyMap())

            h.start("tree:vacia")
            h.scope.advanceUntilIdle()

            assertTrue(h.isFolder("/srv/vacia"))
            assertEquals(TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/vacia"), 0L)), h.task().state)
            assertEquals(FolderFiles(found = 0, done = 0, failed = 0, listed = true), h.task().folderFiles)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A phone folder that stops being readable half way fails, keeping what arrived`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.addFotos()
            h.sources.walkGate = { entry -> if (entry.relativePath == "2026/b.jpg") throw java.io.IOException("grant revoked") }

            h.start()
            h.scope.advanceUntilIdle()

            val state = h.task().state
            assertTrue(state is TransferState.Failed, "$state")
            assertEquals(FailureReason.LOCAL_FILE_UNREADABLE, ((state as TransferState.Failed).error as SftpError.Failed).reason)
            assertArrayEquals(a, h.contentOf("/srv/fotos/a.jpg"))
            assertTrue(!h.task().folderFiles!!.listed)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder deleted from the server while it goes up fails at once, saying which one is gone`() = runTest {
        // Too big to go together, the third is the last one tried; small, the first one after its batch.
        for ((size, opened) in mapOf(SmallFilesRoom.MAX_FILE_BYTES.toInt() + 1 to 3, 10 to SmallFilesRoom.MAX_FILES + 1)) {
            val h = Harness(this, maxConcurrent = 1)
            try {
                h.connect()
                h.sources.addFolder("tree:many", "many", (1..200).associate { "f$it.bin" to bytes(size, it) })
                h.fs.smallFilesAtOnce = true
                h.fs.chunkGate = { path, sent ->
                    if (size == 10 || path.name.startsWith(".f3.bin") && sent > 0L) h.deleteOnServer("/srv/many")
                }

                h.start("tree:many")
                h.scope.advanceUntilIdle()

                assertEquals(opened, h.sources.openCount, "it stops there instead of trying every other file")
                assertEquals(TransferState.Failed(SftpError.NotFound(RemotePath.of("/srv/many"))), h.task().state)
                assertEquals(h.sources.openCount, h.sources.closeCount)
            } finally {
                h.close()
            }
        }
    }

    @Test
    fun `A subfolder deleted while the folder goes up fails its files alone`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.addFotos()
            h.fs.chunkGate = { path, sent -> if (path.name.startsWith(".c.jpg") && sent == 0L) h.deleteOnServer("/srv/fotos/2026/dic") }

            h.start()
            h.scope.advanceUntilIdle()

            assertTrue(h.task().state is TransferState.Failed, "${h.task().state}")
            assertEquals(FolderFiles(found = 3, done = 2, failed = 1, listed = true), h.task().folderFiles)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder that can not be read is reported and nothing is made on the server`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val before = h.fs.nodes.keys.toSet()

            val started = h.service.uploadFolder(h.hostId, RemotePath.of("/srv"), "tree:gone")

            assertEquals(DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE)), started)
            assertEquals(before, h.fs.nodes.keys.toSet())
            assertTrue(h.service.tasks.value.isEmpty())
        } finally {
            h.close()
        }
    }

    @Test
    fun `Leaving the app half way does not stop a folder upload, and its access is let go when it ends`() = runTest {
        val h = Harness(this, maxConcurrent = 1)
        try {
            h.connect()
            h.addFotos()
            h.sources.walkGate = { entry -> if (entry.relativePath == "2026/b.jpg") h.sources.leaveApp() }

            h.start()
            assertEquals(setOf("tree:fotos"), h.sources.kept)
            h.scope.advanceUntilIdle()

            assertTrue(h.task().state is TransferState.Completed, "state=${h.task().state}")
            assertArrayEquals(c, h.contentOf("/srv/fotos/2026/dic/c.jpg"))
            assertEquals(emptySet<String>(), h.sources.kept)
        } finally {
            h.close()
        }
    }
}
