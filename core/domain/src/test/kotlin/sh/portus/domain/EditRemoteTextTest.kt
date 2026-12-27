package sh.portus.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.EditRemoteTextContractSuite
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeRemoteFileSystem.RenameFault
import sh.portus.domain.contract.FakeRemoteFileSystem.TransferFault
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.EditableText
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.MAX_EDITABLE_TEXT_BYTES
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.PreviewWindow
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SaveTextResult
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.EditRemoteTextService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.PreviewRemoteFileService
import sh.portus.domain.service.SessionCoordinator

@OptIn(ExperimentalCoroutinesApi::class)
class EditRemoteTextTest {

    private val folder = RemotePath.of("/srv")
    private val config = RemotePath.of("/srv/app.conf")
    private val saved = DomainResult.ok(SaveTextResult.Saved)
    private val dropped = SftpError.Disconnected("connection reset")

    private class Harness(testScope: TestScope, posixRename: Boolean = true) {
        val fs = FakeRemoteFileSystem().apply { this.posixRename = posixRename }
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = { FakeSftpSession(homePath = RemotePath.of("/srv"), fs = fs) },
        )
        val coordinator = SessionCoordinator(
            engine, hosts, knownHosts, vault, FakeClock(),
            TestDispatcherProvider(StandardTestDispatcher(testScope.testScheduler)), FakeLastSessionStore(),
        )
        val preview = PreviewRemoteFileService(coordinator)
        val edit = EditRemoteTextService(coordinator)
        var hostId = HostId("none")

        suspend fun connect() {
            val saved = ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
                .saveHost(SaveHostRequest(name = "nas", host = "192.0.2.10", username = "ferox", auth = AuthInput.Password("pw")))
            hostId = (saved as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.10", 22, engine.serverFingerprint, 1L))
            coordinator.connect(hostId)
        }

        suspend fun open(path: RemotePath): EditableText? =
            preview.loadText(hostId, path, PreviewWindow.HEAD).getOrNull()?.editable

        fun textOf(path: RemotePath) = fs.contents[path]?.decodeToString()

        fun filesIn(folder: RemotePath) =
            fs.nodes.values.filter { it is RemoteNode.File && it.path.parent() == folder }.map { it.name }.toSet()
    }

    /** A server with `app.conf`, already read and edited. */
    private suspend fun TestScope.opened(posixRename: Boolean = true): Pair<Harness, EditableText> {
        val h = Harness(this, posixRename)
        h.fs.putFile(config, "port=80\n".toByteArray())
        h.connect()
        return h to h.open(config)!!
    }

    @Test
    fun `the fake server passes the contract with and without posix-rename`() = runTest {
        for (posixRename in listOf(true, false)) {
            val fs = FakeRemoteFileSystem().apply { this.posixRename = posixRename }
            EditRemoteTextContractSuite.verifyAll(FakeSftpSession(homePath = folder, fs = fs), folder) { link, target ->
                fs.nodes[link] = RemoteNode.Symlink(
                    name = link.name,
                    path = link,
                    targetPath = target,
                    isDirectoryTarget = false,
                    sizeBytes = target.length.toLong(),
                    permissions = PosixPermissions.fromOctal("777")!!,
                    owner = "ferox",
                    group = "ops",
                    modifiedAtEpochMillis = 1L,
                )
            }
        }
    }

    @Test
    fun `only a whole file that gives its very bytes back can be edited`() = runTest {
        val h = Harness(this)
        h.connect()
        suspend fun canEdit(bytes: ByteArray): Boolean {
            h.fs.putFile(config, bytes)
            return h.open(config) != null
        }
        val limit = MAX_EDITABLE_TEXT_BYTES.toInt()
        assertTrue(canEdit(ByteArray(0)), "empty")
        assertTrue(canEdit(ByteArray(limit) { 'a'.code.toByte() }), "at the limit")
        assertEquals(false, canEdit(ByteArray(limit + 1) { 'a'.code.toByte() }), "over the limit")
        assertEquals(false, canEdit("año\n".toByteArray() + 0xFF.toByte()), "a broken character")
        assertEquals(false, canEdit("a\r\nb\nc\r\n".toByteArray()), "mixed line endings")
        assertEquals(false, canEdit("\uFEFFab".toByteArray(Charsets.UTF_16LE) + 'c'.code.toByte()), "half a UTF-16 character")
        assertEquals(false, canEdit(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x00)), "a binary")

        h.fs.putFile(config, "aaaa".toByteArray())
        assertNull(h.preview.loadText(h.hostId, config, PreviewWindow.HEAD, maxBytes = 2).getOrNull()?.editable, "a part of it")
        h.fs.nodes[config] = FakeSftpSession.fileNode(config, sizeBytes = 0L)
        assertNull(h.open(config), "a /proc file, which says it is empty")
    }

    @Test
    fun `nobody reads the new version before it has the permissions and the owner of the file`() = runTest {
        val h = Harness(this)
        h.connect()
        h.fs.canChown = true
        h.fs.putFile(config, "token=1\n".toByteArray(), mode = PosixPermissions.fromOctal("600")!!)
        h.fs.nodes[config] = (h.fs.nodes[config] as RemoteNode.File).copy(owner = "www-data", group = "www-data")
        val text = h.open(config)!!
        var draft: RemoteNode? = null
        h.fs.chunkGate = { path, _ -> draft = h.fs.nodes[path] }

        assertEquals(saved, h.edit.saveText(h.hostId, config, "token=2\n", text))

        for (node in listOf(draft!!, h.fs.nodes[config]!!)) {
            assertEquals("0600 www-data www-data", "${node.permissions.toOctalString()} ${node.owner} ${node.group}")
        }
    }

    @Test
    fun `a file changed by someone else is found out even with the same size or while saving`() = runTest {
        val (h, text) = opened()
        h.fs.putFile(config, "port=81\n".toByteArray(), modifiedAtEpochMillis = 5_000L)
        val sameSize = h.edit.saveText(h.hostId, config, "port=443\n", text).getOrNull()
        assertEquals(5_000L, (sameSize as SaveTextResult.Conflict).current.modifiedAtEpochMillis)
        assertEquals("port=81\n", h.textOf(config))

        val again = h.open(config)!!
        h.fs.chunkGate = { path, _ -> if (path != config) h.fs.putFile(config, "port=8080\n".toByteArray()) }
        val whileSaving = h.edit.saveText(h.hostId, config, "port=443\n", again).getOrNull()
        assertTrue(whileSaving is SaveTextResult.Conflict, "$whileSaving")
        assertEquals("port=8080\n", h.textOf(config))
        assertEquals(setOf("app.conf"), h.filesIn(folder))
    }

    @Test
    fun `a save that fails leaves the file as it was and nothing else`() = runTest {
        val (h, text) = opened()
        val full = SftpError.Failed(FailureReason.REMOTE_STORAGE_FULL)
        h.fs.transferFaults += TransferFault(afterBytes = 0L, error = full, killSession = false)
        assertEquals(DomainResult.err(full), h.edit.saveText(h.hostId, config, "port=443\n", text))
        assertEquals("port=80\n", h.textOf(config))
        assertEquals(setOf("app.conf"), h.filesIn(folder))

        assertEquals(saved, h.edit.saveText(h.hostId, config, "port=443\n", text))
        assertEquals("port=443\n", h.textOf(config))
    }

    @Test
    fun `without posix-rename the old file comes back if the new one does not get its place`() = runTest {
        val (h, text) = opened(posixRename = false)
        val refusal = SftpError.PermissionDenied(config)
        h.fs.renameFaults += listOf(null, null, RenameFault(refusal))
        assertEquals(DomainResult.err(refusal), h.edit.saveText(h.hostId, config, "port=443\n", text))
        assertEquals("port=80\n", h.textOf(config))
        assertEquals(setOf("app.conf"), h.filesIn(folder))
    }

    @Test
    fun `without posix-rename a link that drops with the old file aside loses nothing`() = runTest {
        val (h, text) = opened(posixRename = false)
        // Back in place by itself when the link comes back at once...
        h.fs.renameFaults += listOf(null, null, RenameFault(dropped))
        assertEquals(saved, h.edit.saveText(h.hostId, config, "port=443\n", text))
        assertEquals("port=443\n", h.textOf(config))
        assertEquals(setOf("app.conf"), h.filesIn(folder))

        // ...and with the next save when it does not.
        val again = h.open(config)!!
        h.engine.reachable = false
        h.fs.renameFaults += listOf(null, null, RenameFault(dropped))
        assertTrue(h.edit.saveText(h.hostId, config, "port=1\n", again).isFailure)
        assertTrue("port=443\n" in h.fs.contents.values.map { it.decodeToString() }, "the old text is still on the server")
        h.engine.reachable = true
        assertEquals(saved, h.edit.saveText(h.hostId, config, "port=1\n", again))
        assertEquals("port=1\n", h.textOf(config))
        assertEquals(setOf("app.conf"), h.filesIn(folder))
    }

    @Test
    fun `a save whose answer is lost is not taken for someone else's change`() = runTest {
        val (h, text) = opened()
        h.fs.renameFaults += RenameFault(dropped, isDone = true)
        assertEquals(saved, h.edit.saveText(h.hostId, config, "port=443\n", text))
        assertEquals("port=443\n", h.textOf(config))
        assertEquals(setOf("app.conf"), h.filesIn(folder))
    }

    @Test
    fun `leaving in the middle of a save does not stop it half way`() = runTest {
        val (h, text) = opened()
        val slow = CompletableDeferred<Unit>()
        h.fs.chunkGate = { _, _ -> slow.await() }
        val saving = launch { h.edit.saveText(h.hostId, config, "port=443\n", text) }
        advanceUntilIdle()
        assertEquals("port=80\n", h.textOf(config))
        saving.cancel()
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals("port=443\n", h.textOf(config))
        assertEquals(setOf("app.conf"), h.filesIn(folder))
    }

    @Test
    fun `what a dropped link left behind does not get in the way`() = runTest {
        val (h, text) = opened()
        h.engine.lastSession!!.createFile(RemotePath.of("/srv/.app.conf.portus-edit"))
        assertNotNull(h.edit.checkWritable(h.hostId, config).getOrNull())
        assertEquals(setOf("app.conf"), h.filesIn(folder))
        assertEquals(saved, h.edit.saveText(h.hostId, config, "port=443\n", text))
    }
}
