package sh.portus.presentation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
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
import sh.portus.presentation.browser.BrowserEffect
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserStore
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage

/** Pasting from the explorer: what is asked, what the clipboard keeps and what is told when it ends. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowserPasteTest {

    private class Harness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = TestDispatcherProvider(dispatcher)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem()
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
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
        )
        val browser = BrowserStore(
            manageSessions, manageHosts, BrowseRemoteService(coordinator), MutateRemoteNodeService(coordinator, hosts, transfers.tasks),
            transfers, ManagePreferencesService(FakePreferencesRepository(), knownHosts), scope,
        )
        val messages = mutableListOf<UiMessage>()
        val state get() = browser.state.value

        init {
            scope.launch { browser.effects.collect { if (it is BrowserEffect.ShowMessage) messages += it.message } }
        }

        /** Connected and looking at /dst, on a server with these files (each holding its own path) and folders («/x/»). */
        suspend fun openDst(vararg paths: String) {
            for (path in paths.toList() + "/srv/" + "/dst/") {
                val item = RemotePath.of(path)
                item.parent().segments().forEach { fs.nodes.getOrPut(it.fullPath) { FakeSftpSession.dirNode(it.fullPath) } }
                if (path.endsWith("/")) fs.nodes.getOrPut(item) { FakeSftpSession.dirNode(item) } else fs.putFile(item, path.toByteArray())
            }
            val hostId = (manageHosts.saveHost(
                SaveHostRequest(name = "nas", host = "192.0.2.5", username = "ferox", auth = AuthInput.Password("pw"), initialPath = "/srv"),
            ) as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.5", 22, engine.serverFingerprint, 1L))
            manageSessions.connect(hostId)
            scope.advanceUntilIdle()
        }

        fun send(vararg intents: BrowserIntent) = intents.forEach {
            browser.dispatch(it)
            scope.advanceUntilIdle()
        }

        /** Takes [names] of /srv and pastes them in /dst. */
        fun paste(mode: ClipboardMode, vararg names: String) = send(
            BrowserIntent.StageClipboard(names.map { "/srv/$it" }, mode),
            BrowserIntent.NavigateToPath("/dst"),
            BrowserIntent.PasteClipboard,
        ).also { messages.removeAll { it is UiMessage.ClipboardReady } }

        fun texts() = fs.contents.entries.associate { it.key.value to it.value.decodeToString() }
        fun shown() = state.items.map { it.fullName }
        fun close() = scope.cancel()
    }

    private fun paste(block: suspend (Harness) -> Unit) = runTest {
        val h = Harness(this)
        try {
            block(h)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A move stopped half way keeps only what is left to move, and pasting again finishes it`() = paste { h ->
        h.openDst("/srv/a.txt", "/srv/b.txt", "/srv/c.txt")
        val denied = SftpError.PermissionDenied(RemotePath.of("/dst/b.txt"))
        h.fs.renameGate = { from, _ -> if (from.name == "b.txt") h.engine.lastSession!!.failNextWith = denied }

        h.paste(ClipboardMode.MOVE, "a.txt", "b.txt", "c.txt")

        assertEquals(listOf("/srv/b.txt", "/srv/c.txt"), h.state.clipboard?.paths)
        assertEquals(listOf("b.txt", "c.txt"), h.state.clipboard?.items?.map { it.name })
        assertEquals(listOf("a.txt"), h.shown(), "what did move is on screen")
        assertEquals(listOf<UiMessage>(UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "b.txt")), h.messages)

        h.fs.renameGate = null
        h.send(BrowserIntent.PasteClipboard)
        assertEquals(setOf("/dst/a.txt", "/dst/b.txt", "/dst/c.txt"), h.texts().keys)
        assertNull(h.state.clipboard)
        assertEquals(UiMessage.Moved(2), h.messages.last())
    }

    @Test
    fun `Something copied while pasting stays on the clipboard`() = paste { h ->
        h.openDst("/srv/a.txt", "/dst/other.txt")
        val server = CompletableDeferred<Unit>()
        h.fs.copyGate = { _, _ -> server.await() }

        h.paste(ClipboardMode.COPY, "a.txt")
        h.send(BrowserIntent.PasteClipboard) // Once at a time: a second tap does nothing.
        h.send(BrowserIntent.StageClipboard(listOf("/dst/other.txt"), ClipboardMode.MOVE))
        server.complete(Unit)
        h.scope.advanceUntilIdle()

        assertEquals(listOf("/dst/other.txt"), h.state.clipboard?.paths)
        assertEquals(setOf("/srv/a.txt", "/dst/a.txt", "/dst/other.txt"), h.texts().keys)
    }
}
