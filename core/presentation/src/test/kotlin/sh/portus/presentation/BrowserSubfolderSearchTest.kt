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
import org.junit.jupiter.api.Assertions.assertFalse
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
import sh.portus.presentation.browser.SubfolderSearchUi
import sh.portus.presentation.browser.ViewerRequest
import sh.portus.presentation.common.UiMessage

/** «Buscar también en subcarpetas»: what the list shows meanwhile and what can be done with it. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowserSubfolderSearchTest {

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
            localSourceGateway = FakeLocalSourceGateway(),
        )
        val browser = BrowserStore(
            manageSessions, manageHosts, BrowseRemoteService(coordinator), MutateRemoteNodeService(coordinator, hosts, transfers.tasks),
            transfers, ManagePreferencesService(FakePreferencesRepository(), knownHosts), scope,
        )
        val effects = mutableListOf<BrowserEffect>()

        val state get() = browser.state.value
        fun shown() = state.items.map { listOfNotNull(it.subfolder, it.fullName).joinToString("/") }

        fun dispatch(vararg intents: BrowserIntent) {
            scope.advanceUntilIdle()
            intents.forEach { browser.dispatch(it); scope.advanceUntilIdle() }
        }

        /** Opens /srv and looks for [query] in it and below. */
        suspend fun search(query: String) {
            scope.launch { browser.effects.collect { effects += it } }
            for (path in listOf("/srv/fotos", "/srv/fotos/2024", "/srv/notas")) {
                fs.nodes[RemotePath.of(path)] = FakeSftpSession.dirNode(RemotePath.of(path))
            }
            for (path in listOf("/srv/nota.txt", "/srv/leeme.md", "/srv/fotos/nota.md", "/srv/fotos/2024/nota-final.txt")) {
                fs.putFile(RemotePath.of(path), ByteArray(10))
            }
            val id = (manageHosts.saveHost(
                SaveHostRequest(name = "nas", host = "192.0.2.5", username = "ana", auth = AuthInput.Password("pw"), initialPath = "/srv"),
            ) as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.5", 22, engine.serverFingerprint, 1L))
            manageSessions.connect(id)
            scope.advanceUntilIdle()
            dispatch(BrowserIntent.ToggleSearch, BrowserIntent.UpdateSearchQuery(query), BrowserIntent.SearchSubfolders)
        }
    }

    private fun search(query: String = "nota", before: Harness.() -> Unit = {}, test: suspend Harness.() -> Unit) = runTest {
        val h = Harness(this)
        try {
            h.before()
            h.search(query)
            h.test()
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `What is found takes the place of the listing, with its folder, and another query brings the listing back`() = search {
        assertEquals(listOf("notas", "nota.txt", "fotos/nota.md", "fotos/2024/nota-final.txt"), shown())
        assertEquals(SubfolderSearchUi(isRunning = false), state.subfolderSearch)

        dispatch(BrowserIntent.UpdateSearchQuery("nota."))
        assertNull(state.subfolderSearch)
        assertEquals(listOf("nota.txt"), shown())
    }

    @Test
    fun `It can be stopped half way, and closing the search leaves the server alone`() {
        val server = CompletableDeferred<Unit>()
        search(before = { fs.listGate = { if (it.name == "2024") server.await() } }) {
            assertTrue(state.subfolderSearch!!.isRunning)
            assertEquals(3, state.items.size, "what there is so far is already listed")

            dispatch(BrowserIntent.StopSubfolderSearch)
            server.complete(Unit)
            dispatch()
            assertFalse(state.subfolderSearch!!.isRunning)
            assertEquals(3, state.items.size)

            dispatch(BrowserIntent.ClearSearch)
            assertNull(state.subfolderSearch)
            assertEquals(4, state.items.size)
        }
    }

    @Test
    fun `A file found opens and a folder found is gone into`() = search {
        dispatch(BrowserIntent.ClickItem("/srv/fotos/2024/nota-final.txt"))
        val opened = effects.filterIsInstance<BrowserEffect.OpenViewer>().single().request
        assertEquals("/srv/fotos/2024/nota-final.txt", (opened as ViewerRequest.Text).remotePath)

        dispatch(BrowserIntent.ClickItem("/srv/notas"))
        assertEquals("/srv/notas", state.currentPath)
        assertNull(state.subfolderSearch)
        assertFalse(state.searchOpen)
        dispatch(BrowserIntent.NavigateBack)
        assertEquals("/srv", state.currentPath)
    }

    @Test
    fun `What is found can be selected and deleted wherever it is, and the search stays`() = search {
        dispatch(BrowserIntent.LongPressItem("/srv/fotos/nota.md"), BrowserIntent.ClickItem("/srv/fotos/2024/nota-final.txt"))
        assertEquals(setOf("/srv/fotos/nota.md", "/srv/fotos/2024/nota-final.txt"), state.selectedPaths)

        dispatch(BrowserIntent.OpenDeleteConfirm(state.selectedPaths.toList()), BrowserIntent.ConfirmDialog)
        assertFalse(RemotePath.of("/srv/fotos/nota.md") in fs.nodes)
        assertEquals(listOf("notas", "nota.txt"), shown())
    }

    @Test
    fun `After a change it looks again`() = search {
        dispatch(
            BrowserIntent.LongPressItem("/srv/fotos/nota.md"),
            BrowserIntent.OpenRename("/srv/fotos/nota.md"),
            BrowserIntent.UpdateDialogInput("nota nueva.md"),
            BrowserIntent.ConfirmDialog,
        )
        assertTrue("fotos/nota nueva.md" in shown(), "${shown()}")
        assertFalse("fotos/nota.md" in shown())
        assertFalse(state.selectionMode)
    }

    @Test
    fun `What is moved from several folders leaves the one on screen too`() {
        val server = CompletableDeferred<Unit>()
        search(before = { fs.renameGate = { _, _ -> server.await() } }) {
            dispatch(
                BrowserIntent.StageClipboard(listOf("/srv/fotos/nota.md", "/srv/nota.txt"), ClipboardMode.MOVE),
                BrowserIntent.ClickItem("/srv/notas"),
                BrowserIntent.PasteClipboard,
                BrowserIntent.NavigateBack,
            )
            assertTrue("nota.txt" in shown())
            server.complete(Unit)
            dispatch()
            assertEquals(listOf("fotos", "notas", "leeme.md"), shown())
        }
    }

    @Test
    fun `What goes inside a folder that is moved too is not moved apart`() = search(query = "ot") {
        dispatch(BrowserIntent.StageClipboard(listOf("/srv/fotos", "/srv/fotos/nota.md", "/srv/nota.txt"), ClipboardMode.MOVE))
        assertEquals(listOf("fotos", "nota.txt"), state.clipboard!!.items.map { it.name })
    }

    @Test
    fun `A folder and something inside it can be deleted together`() = search(query = "ot") {
        dispatch(BrowserIntent.OpenDeleteConfirm(listOf("/srv/fotos", "/srv/fotos/nota.md")), BrowserIntent.ConfirmDialog)
        assertEquals(listOf("notas", "nota.txt"), shown())
        assertEquals(listOf<UiMessage>(UiMessage.Deleted(2)), effects.filterIsInstance<BrowserEffect.ShowMessage>().map { it.message })
    }
}
