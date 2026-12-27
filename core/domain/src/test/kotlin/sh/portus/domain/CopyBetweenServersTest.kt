package sh.portus.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.BusyItem
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemoteOrigin
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.RetryPolicy
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService

/**
 * «Pegar» on another server: from «pc» to «nas», through the phone. Reading one and writing the other
 * go side by side and wait for each other, so these run on real threads.
 */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CopyBetweenServersTest {

    private class Server(val address: String) {
        val fs = FakeRemoteFileSystem()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        var id = HostId("unset")

        fun file(path: String, bytes: ByteArray) = fs.putFile(RemotePath.of(path), bytes)
        fun folder(path: String) = RemotePath.of(path).let { fs.nodes[it] = FakeSftpSession.dirNode(it) }
        fun contentOf(path: String) = fs.contents[RemotePath.of(path)]
        fun paths(under: String) = fs.nodes.keys.toList().map { it.value }.filter { it.startsWith("$under/") }.toSet()
    }

    private class Rig {
        val pc = Server("192.0.2.1")
        val nas = Server("192.0.2.2")
        private val engine = object : SftpEngine {
            override suspend fun connect(
                target: ConnectionTarget,
                credentials: ResolvedCredentials,
                hostKeyVerifier: HostKeyVerifier,
            ): DomainResult<SftpSession, SftpError> =
                listOf(pc, nas).single { it.address == target.address.host }.engine.connect(target, credentials, hostKeyVerifier)
        }
        private val dispatchers = TestDispatcherProvider(Dispatchers.IO)
        private val hosts = FakeHostRepository()
        private val knownHosts = FakeKnownHostRepository()
        private val vault = FakeSecretVault()
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), dispatchers, FakeLastSessionStore())
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val phone = FakeLocalFileGateway()
        val service = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = phone,
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = dispatchers,
            maxConcurrentTransfers = 1, // The fake server is not made for several writers at once.
            managerScope = scope,
            retryPolicy = RetryPolicy(baseDelayMillis = 20L, maxDelayMillis = 20L),
        )
        val mutate = MutateRemoteNodeService(coordinator, hosts, service.tasks)

        suspend fun connect() {
            val ids = SequentialIdGenerator()
            for ((name, server) in listOf("pc" to pc, "nas" to nas)) {
                val request = SaveHostRequest(name = name, host = server.address, username = "ferox", auth = AuthInput.Password("pw"))
                server.id = (ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, ids).saveHost(request) as DomainResult.Success).value.id
                knownHosts.trust(KnownHost(server.address, 22, server.engine.serverFingerprint, 1L))
                assertTrue(coordinator.connect(server.id) is DomainResult.Success)
                server.folder("/srv")
            }
        }

        suspend fun copy(vararg sources: String, replacing: Set<String> = emptySet()): DomainResult<List<TransferId>, SftpError> =
            service.copyBetweenServers(
                from = pc.id,
                sources = sources.map(RemotePath::of),
                to = nas.id,
                destinationDir = RemotePath.of("/srv"),
                replacing = replacing.map(RemotePath::of).toSet(),
            )

        suspend fun await(condition: (TransferTask) -> Boolean): TransferTask =
            withTimeout(20_000) { service.tasks.first { all -> all.isNotEmpty() && all.all(condition) }.first() }

        suspend fun finish(): TransferTask = await { it.isFinished }

        /** Asked until it takes: the run that failed may not be over yet. */
        suspend fun retry(id: TransferId) {
            while (service.tasks.value.single { it.id == id }.state is TransferState.Failed) {
                service.retryTransfer(id)
                delay(10L)
            }
        }

        fun close() = scope.cancel()
    }

    private fun test(block: suspend Rig.() -> Unit) = runBlocking {
        val rig = Rig()
        try {
            rig.connect()
            rig.block()
        } finally {
            rig.close()
        }
    }

    private fun bytes(size: Int, seed: Int = 7) = ByteArray(size) { (it * seed + it / 251).toByte() }

    private val big = bytes(1_500_000)

    @Test
    fun `A file goes from one server to the other as one upload, and nothing stays on the phone`() = test {
        pc.file("/srv/film.mkv", big)

        val queued = (copy("/srv/film.mkv") as DomainResult.Success).value
        val task = finish()

        assertEquals(listOf(task.id), queued)
        assertEquals(TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/film.mkv"), big.size.toLong())), task.state)
        assertEquals(RemoteOrigin(pc.id, "pc", RemotePath.of("/srv/film.mkv")), task.origin)
        assertEquals(nas.id to "nas", task.hostId to task.hostName)
        assertArrayEquals(big, nas.contentOf("/srv/film.mkv"))
        assertArrayEquals(big, pc.contentOf("/srv/film.mkv"), "the original stays")
        assertEquals(setOf("/srv/film.mkv"), nas.paths("/srv"))
        assertTrue(phone.cachedFiles.isEmpty() && phone.downloadedFiles.isEmpty())
    }

    @Test
    fun `A folder goes whole as one transfer, with every name exactly as it is`() = test {
        pc.folder("/srv/fotos")
        pc.folder("/srv/fotos/vacia")
        pc.folder("/srv/fotos/ 2026 ")
        pc.folder("/srv/otra")
        pc.file("/srv/fotos/a\\b.jpg", bytes(5_000))
        pc.file("/srv/fotos/ 2026 /dic .jpg", bytes(90_000, seed = 3))
        pc.file("/srv/otra/no.jpg", bytes(10))
        val pipe = RemotePath.of("/srv/fotos/pipe")
        pc.fs.nodes[pipe] = FakeSftpSession.fileNode(pipe).copy(isSpecial = true)
        val link = RemotePath.of("/srv/fotos/otra")
        pc.fs.nodes[link] = FakeSftpSession.dirNode(link).let {
            RemoteNode.Symlink(it.name, link, "/srv/otra", isDirectoryTarget = true, 9L, it.permissions, it.owner, it.group, it.modifiedAtEpochMillis)
        }

        copy("/srv/fotos")
        val task = finish()

        assertEquals(TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/fotos"), 95_000L)), task.state)
        assertEquals(FolderFiles(found = 2, done = 2, failed = 0, listed = true), task.folderFiles)
        assertEquals(
            setOf("/srv/fotos", "/srv/fotos/vacia", "/srv/fotos/ 2026 ", "/srv/fotos/a\\b.jpg", "/srv/fotos/ 2026 /dic .jpg"),
            nas.paths("/srv"),
        )
        assertArrayEquals(bytes(90_000, seed = 3), nas.contentOf("/srv/fotos/ 2026 /dic .jpg"))
    }

    @Test
    fun `If the link to either server drops half way, the copy goes on from there by itself`() {
        for (dropped in listOf(Rig::pc, Rig::nas)) test {
            pc.file("/srv/film.mkv", big)
            // Twice: once in a row is what the session itself recovers from.
            repeat(2) { dropped(this).fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 700_000) }

            copy("/srv/film.mkv")
            val task = finish()

            assertTrue(task.state is TransferState.Completed, "${task.state}")
            assertArrayEquals(big, nas.contentOf("/srv/film.mkv"))
            assertEquals(setOf("/srv/film.mkv"), nas.paths("/srv"))
            assertTrue(nas.fs.bytesUploaded < big.size + 600_000, "it started over: ${nas.fs.bytesUploaded}")
        }
    }

    @Test
    fun `It waits for a server that is down, and gives up saying why if it does not come back`() = test {
        pc.file("/srv/film.mkv", big)
        pc.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 700_000)
        pc.fs.chunkGate = { _, sent -> if (sent >= 690_000) pc.engine.reachable = false }

        copy("/srv/film.mkv")
        await { it.state is TransferState.Retrying || it.isFinished }
        pc.fs.chunkGate = null
        val failed = finish()

        assertEquals(TransferState.Failed(SftpError.OnServer("pc", SftpError.Unreachable("192.0.2.1", 22))), failed.state)
        pc.engine.reachable = true
        retry(failed.id)
        assertTrue(await { it.state is TransferState.Completed }.id == failed.id)
        assertArrayEquals(big, nas.contentOf("/srv/film.mkv"))
    }

    @Test
    fun `Paused, it stops reading and sending, and goes on from there when resumed`() = test {
        pc.file("/srv/film.mkv", big)
        val halfWay = CompletableDeferred<Unit>()
        nas.fs.chunkGate = { _, sent ->
            if (sent >= 800_000 && halfWay.complete(Unit)) service.pauseTransfer(service.tasks.value.single().id)
        }

        copy("/srv/film.mkv")
        val paused = await { it.state is TransferState.Paused }
        assertTrue(paused.bytesDone in 700_000L..850_000L, "${paused.bytesDone}")
        assertTrue(pc.fs.bytesDownloaded < 900_000, "it read ahead ${pc.fs.bytesDownloaded}")

        service.resumeTransfer(paused.id)
        assertTrue(finish().state is TransferState.Completed)
        assertArrayEquals(big, nas.contentOf("/srv/film.mkv"))
        assertTrue(nas.fs.bytesUploaded < big.size + 300_000, "it started over: ${nas.fs.bytesUploaded}")
    }

    @Test
    fun `Cancelled, it leaves nothing half copied, and closing either server cancels it`() {
        val waysToStop = listOf<suspend Rig.() -> Unit>(
            { service.cancelTransfer(service.tasks.value.single().id) },
            { coordinator.disconnect(pc.id) },
        )
        for (stop in waysToStop) test {
            pc.file("/srv/film.mkv", big)
            val halfWay = CompletableDeferred<Unit>()
            nas.fs.chunkGate = { _, sent ->
                if (sent >= 800_000) {
                    halfWay.complete(Unit)
                    CompletableDeferred<Unit>().await()
                }
            }
            copy("/srv/film.mkv")
            halfWay.await()

            stop()

            assertEquals(TransferState.Cancelled, finish().state)
            withTimeout(5_000) { while (nas.paths("/srv").isNotEmpty()) delay(10) }
            assertArrayEquals(big, pc.contentOf("/srv/film.mkv"))
        }
    }

    @Test
    fun `Names already taken stay, unless the file is to be replaced`() = test {
        for (name in listOf("a.txt", "b.txt")) {
            pc.file("/srv/$name", bytes(100))
            nas.file("/srv/$name", bytes(50, seed = 2))
        }
        pc.folder("/srv/mis.fotos")
        pc.file("/srv/mis.fotos/new.jpg", bytes(10))
        nas.folder("/srv/mis.fotos")

        copy("/srv/a.txt", "/srv/b.txt", "/srv/mis.fotos", replacing = setOf("/srv/a.txt"))
        finish()

        assertArrayEquals(bytes(100), nas.contentOf("/srv/a.txt"))
        assertArrayEquals(bytes(50, seed = 2), nas.contentOf("/srv/b.txt"))
        assertArrayEquals(bytes(100), nas.contentOf("/srv/b (1).txt"))
        assertEquals(setOf("/srv/mis.fotos (1)/new.jpg"), nas.paths("/srv/mis.fotos (1)"))
        assertTrue(nas.paths("/srv/mis.fotos").isEmpty())
    }

    @Test
    fun `Two halves of two versions of a file are never joined`() = test {
        pc.file("/srv/app.db", big)
        nas.file("/srv/app.db", bytes(50))
        pc.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 700_000)
        pc.fs.chunkGate = { path, sent -> if (sent >= 690_000) pc.file(path.value, bytes(1_600_000, seed = 3)) }

        copy("/srv/app.db", replacing = setOf("/srv/app.db"))

        assertEquals(TransferState.Failed(SftpError.OnServer("pc", SftpError.Failed(FailureReason.REMOTE_FILE_CHANGED, "app.db"))), finish().state)
        assertArrayEquals(bytes(50), nas.contentOf("/srv/app.db"))
    }

    @Test
    fun `The small files of a folder are read and written many at once`() = test {
        listOf(pc, nas).forEach { it.fs.smallFilesAtOnce = true }
        pc.folder("/srv/web")
        pc.folder("/srv/web/img")
        val files = (1..150).associate { "/srv/web/${if (it % 2 == 0) "img/" else ""}f$it.txt" to bytes(it * 40, seed = it) } +
            ("/srv/web/film.mkv" to big)
        for ((path, contents) in files) pc.file(path, contents)

        copy("/srv/web")
        val task = finish()

        assertEquals(FolderFiles(found = 151, done = 151, failed = 0, listed = true), task.folderFiles)
        assertEquals(files.keys + "/srv/web/img", nas.paths("/srv/web"))
        for ((path, contents) in files) assertArrayEquals(contents, nas.contentOf(path), path)
        assertTrue(pc.fs.filesAtOnce > 100 && nas.fs.filesAtOnce > 100, "read ${pc.fs.filesAtOnce}, written ${nas.fs.filesAtOnce}")
    }

    @Test
    fun `What can not be read of a folder is left out and told, and the rest arrives`() = test {
        pc.folder("/srv/fotos")
        pc.file("/srv/fotos/a.jpg", bytes(5_000))
        pc.file("/srv/fotos/b.jpg", bytes(5_000))
        val denied = SftpError.PermissionDenied(RemotePath.of("/srv/fotos/a.jpg"))
        pc.fs.unreadable[RemotePath.of("/srv/fotos/a.jpg")] = denied

        copy("/srv/fotos")
        val task = finish()

        assertEquals(TransferState.Failed(SftpError.OnServer("pc", denied)), task.state)
        assertEquals(FolderFiles(found = 2, done = 1, failed = 1, listed = true), task.folderFiles)
        assertEquals(setOf("/srv/fotos/b.jpg"), nas.paths("/srv/fotos"))

        pc.fs.unreadable.clear()
        retry(task.id)
        assertTrue(await { it.state is TransferState.Completed }.folderFiles!!.done == 2)
    }

    @Test
    fun `When the server written to is the one that refuses, it is the one named`() = test {
        val denied = SftpError.PermissionDenied(RemotePath.of("/srv/a.txt"))
        pc.file("/srv/a.txt", bytes(10))
        nas.fs.transferFaults += FakeRemoteFileSystem.TransferFault(afterBytes = 0, error = denied, killSession = false)

        copy("/srv/a.txt")

        assertEquals(TransferState.Failed(SftpError.OnServer("nas", denied)), finish().state)
    }

    @Test
    fun `A server that was closed is connected again, and if it can not be, nothing is queued`() = test {
        pc.file("/srv/a.txt", bytes(10))
        coordinator.disconnect(pc.id)
        pc.engine.reachable = false
        assertEquals(DomainResult.err(SftpError.OnServer("pc", SftpError.Unreachable("192.0.2.1", 22))), copy("/srv/a.txt"))
        assertTrue(service.tasks.value.isEmpty())

        pc.engine.reachable = true
        copy("/srv/a.txt")
        assertTrue(finish().state is TransferState.Completed)
    }

    @Test
    fun `Nothing is queued if one of the items can not be copied`() = test {
        pc.file("/srv/a.txt", bytes(10))
        val pipe = RemotePath.of("/srv/pipe")
        pc.fs.nodes[pipe] = FakeSftpSession.fileNode(pipe).copy(isSpecial = true)

        assertEquals(DomainResult.err(SftpError.OnServer("pc", SftpError.NotFound(RemotePath.of("/srv/gone")))), copy("/srv/a.txt", "/srv/gone"))
        assertEquals(DomainResult.err(SftpError.Failed(FailureReason.SPECIAL_FILE, "pipe")), copy("/srv/a.txt", "/srv/pipe"))
        assertTrue(service.tasks.value.isEmpty())
    }

    @Test
    fun `While it is being read, the original can not be deleted`() = test {
        pc.folder("/srv/fotos")
        pc.file("/srv/fotos/a.jpg", big)
        val go = CompletableDeferred<Unit>()
        nas.fs.chunkGate = { _, _ -> go.await() }
        copy("/srv/fotos")

        val report = mutate.deleteAll(pc.id, listOf(RemotePath.of("/srv/fotos/a.jpg")))
        assertEquals(SftpError.TransferInProgress(listOf(BusyItem("a.jpg", isUpload = null))), report.error)
        go.complete(Unit)
        assertTrue(finish().state is TransferState.Completed)
        assertEquals(null, mutate.deleteAll(pc.id, listOf(RemotePath.of("/srv/fotos"))).error)
    }
}
