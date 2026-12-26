package sh.portus.presentation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManagePreferencesService
import sh.portus.domain.service.ManageSessionsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService
import sh.portus.presentation.browser.BrowserDialogUi
import sh.portus.presentation.browser.BrowserEffect
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserStore
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.common.BlockedChange
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage

/** Deleting from the explorer: what the listing and the selection show while it runs and once it ends. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowserDeleteTest {

    private class Harness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = TestDispatcherProvider(dispatcher)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem()
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val sources = FakeLocalSourceGateway()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), dispatchers, FakeLastSessionStore())
        val manageHosts = ManageHostsService(hosts, bookmarks, vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)
        val transfers = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = FakeLocalFileGateway(),
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = dispatchers,
            managerScope = scope,
            localSourceGateway = sources,
        )
        val browser = BrowserStore(
            manageSessions, manageHosts, BrowseRemoteService(coordinator), MutateRemoteNodeService(coordinator, hosts, transfers.tasks),
            transfers, ManagePreferencesService(FakePreferencesRepository(), knownHosts), scope,
        )
        val messages = mutableListOf<UiMessage>()

        init {
            scope.launch { browser.effects.collect { if (it is BrowserEffect.ShowMessage) messages += it.message } }
        }

        var hostId: HostId = HostId("unset")

        suspend fun connect() {
            listOf("/srv/a", "/srv/b", "/srv/c").forEach { fs.nodes[RemotePath.of(it)] = FakeSftpSession.dirNode(RemotePath.of(it)) }
            hostId = (manageHosts.saveHost(
                SaveHostRequest(name = "nas", host = "192.0.2.5", username = "ferox", auth = AuthInput.Password("pw"), initialPath = "/srv"),
            ) as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.5", 22, engine.serverFingerprint, 1L))
            manageSessions.connect(hostId)
            scope.advanceUntilIdle()
        }

        /** Selects [names] in /srv and confirms deleting them. */
        fun delete(vararg names: String) {
            val paths = names.map { "/srv/$it" }
            browser.dispatch(BrowserIntent.LongPressItem(paths.first()))
            paths.drop(1).forEach { browser.dispatch(BrowserIntent.ClickItem(it)) }
            browser.dispatch(BrowserIntent.OpenDeleteConfirm(paths))
            browser.dispatch(BrowserIntent.ConfirmDialog)
            scope.advanceUntilIdle()
        }

        /** Starts uploading a phone folder [name] into /srv that gets stuck on its first file. */
        suspend fun uploadFolder(name: String) {
            sources.addFolder("tree:$name", name, mapOf("a.jpg" to ByteArray(50_000)))
            fs.chunkGate = { _, _ -> awaitCancellation() }
            transfers.uploadFolder(hostId, RemotePath.of("/srv"), "tree:$name")
            browser.dispatch(BrowserIntent.Refresh)
            scope.advanceUntilIdle()
        }

        fun failDeleting(path: String, error: SftpError) {
            fs.deleteGate = { if (it == RemotePath.of(path)) engine.lastSession!!.failNextWith = error }
        }

        fun shown() = browser.state.value.items.map { it.fullName }
        fun selected() = browser.state.value.selectedPaths
        fun close() = scope.cancel()
    }

    @Test
    fun `The rows leave at once, stay out while the server is still deleting, and the selection closes`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val server = CompletableDeferred<Unit>()
            h.fs.deleteGate = { if (it == RemotePath.of("/srv/b")) server.await() }

            h.delete("a", "b")
            assertEquals(listOf("c"), h.shown())
            assertFalse(h.browser.state.value.selectionMode)
            assertEquals(emptyList<UiMessage>(), h.messages, "not told as done until it is")

            h.browser.dispatch(BrowserIntent.Refresh)
            h.scope.advanceUntilIdle()
            assertEquals(listOf("c"), h.shown(), "a refresh does not bring back what is on its way out")

            server.complete(Unit)
            h.scope.advanceUntilIdle()
            assertEquals(listOf("c"), h.shown())
            assertEquals(listOf<UiMessage>(UiMessage.Deleted(2)), h.messages)
        } finally {
            h.close()
        }
    }

    @Test
    fun `When the server refuses half way only what is still there comes back, unselected, and it says why`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.failDeleting("/srv/b", SftpError.PermissionDenied(RemotePath.of("/srv/b")))

            h.delete("a", "b", "c")

            assertEquals(listOf("b", "c"), h.shown())
            assertEquals(emptySet<String>(), h.selected())
            assertFalse(h.browser.state.value.selectionMode)
            assertEquals(listOf<UiMessage>(UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "b")), h.messages)
        } finally {
            h.close()
        }
    }

    @Test
    fun `When the server refuses everything all of it comes back`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.failDeleting("/srv/a", SftpError.PermissionDenied(RemotePath.of("/srv/a")))

            h.delete("a", "b")

            assertEquals(listOf("a", "b", "c"), h.shown())
            assertEquals(listOf<UiMessage>(UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "a")), h.messages)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Deleting what someone else had already deleted just works`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.nodes.remove(RemotePath.of("/srv/a"))

            h.delete("a", "b")

            assertEquals(listOf("c"), h.shown())
            assertEquals(listOf<UiMessage>(UiMessage.Deleted(2)), h.messages)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder opened while the delete runs stays open when it ends`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val deleting = CompletableDeferred<Unit>()
            val listing = CompletableDeferred<Unit>()
            h.fs.deleteGate = { deleting.await() }
            h.fs.listGate = { if (it == RemotePath.of("/srv/c")) listing.await() }

            h.delete("a")
            h.browser.dispatch(BrowserIntent.ClickItem("/srv/c"))
            h.scope.advanceUntilIdle()
            deleting.complete(Unit)
            h.scope.advanceUntilIdle()
            listing.complete(Unit)
            h.scope.advanceUntilIdle()

            assertEquals("/srv/c", h.browser.state.value.currentPath)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder being uploaded stops the whole delete, keeps the selection and can go once cancelled`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.uploadFolder("fotos")

            h.delete("a", "fotos", "b")
            assertEquals(listOf("a", "b", "c", "fotos"), h.shown())
            assertEquals(setOf("/srv/a", "/srv/fotos", "/srv/b"), h.selected())
            assertEquals(listOf<UiMessage>(UiMessage.BlockedByTransfer(BlockedChange.DELETE, "fotos", others = 0, isUpload = true)), h.messages)

            h.transfers.pauseAll()
            h.scope.advanceUntilIdle()
            h.browser.dispatch(BrowserIntent.ClearSelection)
            h.delete("fotos")
            assertEquals(2, h.messages.size, "paused, it still has work left")
            assertEquals(h.messages.first(), h.messages.last())

            h.transfers.cancelAllActive()
            h.scope.advanceUntilIdle()
            h.browser.dispatch(BrowserIntent.ClearSelection)
            h.delete("a", "fotos", "b")
            assertEquals(listOf("c"), h.shown())
            assertEquals(UiMessage.Deleted(3), h.messages.last())
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder being downloaded can not be deleted, renamed or moved`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/a/big.bin"), ByteArray(50_000))
            h.fs.chunkGate = { _, _ -> awaitCancellation() }
            h.browser.dispatch(BrowserIntent.DownloadPaths(listOf("/srv/a")))
            h.scope.advanceUntilIdle()

            h.delete("a")
            h.browser.dispatch(BrowserIntent.OpenRename("/srv/a"))
            h.browser.dispatch(BrowserIntent.UpdateDialogInput("z"))
            h.browser.dispatch(BrowserIntent.ConfirmDialog)
            h.scope.advanceUntilIdle()
            fun blocked(change: BlockedChange) = UiMessage.BlockedByTransfer(change, "a", others = 0, isUpload = false)
            assertEquals(blocked(BlockedChange.RENAME), (h.browser.state.value.dialog as BrowserDialogUi.Rename).error)
            h.browser.dispatch(BrowserIntent.DismissDialog)
            h.browser.dispatch(BrowserIntent.StageClipboard(listOf("/srv/a", "/srv/b"), ClipboardMode.MOVE))
            h.browser.dispatch(BrowserIntent.ClickItem("/srv/c"))
            h.scope.advanceUntilIdle()
            h.browser.dispatch(BrowserIntent.PasteClipboard)
            h.scope.advanceUntilIdle()

            assertEquals(
                listOf(blocked(BlockedChange.DELETE), blocked(BlockedChange.MOVE)),
                h.messages.filterIsInstance<UiMessage.BlockedByTransfer>(),
            )
            assertTrue(listOf("/srv/a", "/srv/b").all { RemotePath.of(it) in h.fs.nodes }, "${h.fs.nodes.keys}")
        } finally {
            h.close()
        }
    }
}
