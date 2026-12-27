package sh.portus.presentation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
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
import sh.portus.domain.model.ConflictPolicy
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.inbound.ThumbnailUseCase
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManagePreferencesService
import sh.portus.domain.service.ManageSessionsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService
import sh.portus.presentation.browser.BrowserEffect
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.BrowserStore
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.browser.SessionLinkUi
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage

/** What the explorer shows, and acts on, always belongs to the server and the folder it says. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowserPlaceTest {

    /** A saved server with files of its own; its session starts in /srv. */
    private class Server(val name: String, val address: String) {
        val fs = FakeRemoteFileSystem()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        var id = HostId("unset")

        /** Files, and folders if they end in «/». */
        fun put(vararg paths: String) = paths.forEach { path ->
            val item = RemotePath.of(path)
            if (path.endsWith("/")) fs.nodes[item] = FakeSftpSession.dirNode(item) else fs.putFile(item, path.toByteArray())
        }
    }

    private class Harness(testScope: TestScope) {
        val alfa = Server("alfa", "192.0.2.1")
        val beta = Server("beta", "192.0.2.2")
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = TestDispatcherProvider(dispatcher)
        val scope = TestScope(dispatcher)
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val sources = FakeLocalSourceGateway()
        /** Held by a test to catch a server half way through connecting. */
        var connectGate: CompletableDeferred<Unit>? = null
        val engine = object : SftpEngine {
            override suspend fun connect(target: ConnectionTarget, credentials: ResolvedCredentials, hostKeyVerifier: HostKeyVerifier): DomainResult<SftpSession, SftpError> {
                connectGate?.await()
                return listOf(alfa, beta).first { it.address == target.address.host }.engine.connect(target, credentials, hostKeyVerifier)
            }
        }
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
        val thumbMap = MutableStateFlow<Map<String, String>>(emptyMap())
        val thumbs = object : ThumbnailUseCase {
            override val thumbnails: StateFlow<Map<String, String>> = thumbMap
            override fun request(hostId: HostId, nodes: List<RemoteNode>) = Unit
            override fun cancelPending() = Unit
        }
        val browser = BrowserStore(
            manageSessions, manageHosts, BrowseRemoteService(coordinator), MutateRemoteNodeService(coordinator, hosts, transfers.tasks),
            transfers, ManagePreferencesService(FakePreferencesRepository(), knownHosts), scope, thumbnails = thumbs,
        )
        val messages = mutableListOf<UiMessage>()
        val state get() = browser.state.value

        init {
            scope.launch { browser.effects.collect { if (it is BrowserEffect.ShowMessage) messages += it.message } }
        }

        /** Connects [server], which becomes the open tab, looking at /srv. */
        suspend fun open(server: Server) {
            server.id = (manageHosts.saveHost(
                SaveHostRequest(name = server.name, host = server.address, username = "demo", auth = AuthInput.Password("pw"), initialPath = "/srv"),
            ) as DomainResult.Success).value.id
            knownHosts.trust(KnownHost(server.address, 22, server.engine.serverFingerprint, 1L))
            manageSessions.connect(server.id)
            scope.advanceUntilIdle()
            send(BrowserIntent.ActivateHost(server.id.value))
        }

        fun send(vararg intents: BrowserIntent) = intents.forEach {
            browser.dispatch(it)
            scope.advanceUntilIdle()
        }

        suspend fun close(server: Server) {
            manageSessions.disconnect(server.id)
            scope.advanceUntilIdle()
        }

        fun shown() = state.items.map { it.fullName }
        fun close() = scope.cancel()
    }

    /** The server, its folder and what is listed of it, as the screen tells them. */
    private fun BrowserState.place() = "$activeHostName:$currentPath ${items.map { it.fullName }}"

    private fun browse(block: suspend (Harness) -> Unit) = runTest {
        val h = Harness(this)
        try {
            block(h)
        } finally {
            h.close()
        }
    }

    /** Both servers open, alfa's tab on top, each with a file of the same name in /srv. */
    private suspend fun Harness.openBoth() {
        alfa.put("/srv/", "/srv/a.txt", "/srv/www/", "/srv/www/index.html")
        beta.put("/srv/", "/srv/a.txt", "/srv/b.txt")
        open(beta)
        open(alfa)
    }

    @Test
    fun `Closing the tab where something is selected selects nothing on the server that takes its place`() = browse { h ->
        h.openBoth()
        h.send(
            BrowserIntent.LongPressItem("/srv/a.txt"),
            BrowserIntent.OpenDeleteConfirm(listOf("/srv/a.txt")),
        )

        h.close(h.alfa)

        assertEquals("beta:/srv [a.txt, b.txt]", h.state.place())
        assertFalse(h.state.selectionMode)
        assertEquals(emptySet<String>(), h.state.selectedPaths)
        assertTrue(h.state.items.none { it.isSelected })
        assertNull(h.state.dialog)
    }

    @Test
    fun `Another tab shows its own folder at once, and never what the last one listed`() = browse { h ->
        h.openBoth()
        h.send(BrowserIntent.ClickItem("/srv/www"))
        val answer = CompletableDeferred<Unit>()
        h.beta.fs.listGate = { answer.await() }

        h.send(BrowserIntent.ActivateHost(h.beta.id.value))
        assertEquals("beta:/srv []", h.state.place())
        assertEquals(listOf("/", "srv"), h.state.breadcrumbs.map { it.label })
        assertTrue(h.state.isLoading)

        // Thumbnails keep arriving meanwhile, and each batch draws the rows again.
        h.thumbMap.value = mapOf(ThumbnailUseCase.keyOf(h.alfa.id, RemotePath.of("/srv/www/a.jpg")) to "/cache/a.webp")
        h.scope.advanceUntilIdle()
        assertEquals("beta:/srv []", h.state.place())

        answer.complete(Unit)
        h.scope.advanceUntilIdle()
        assertEquals("beta:/srv [a.txt, b.txt]", h.state.place())
    }

    @Test
    fun `A tab whose folder can not be opened says so in its own folder`() = browse { h ->
        h.openBoth()
        h.send(BrowserIntent.ClickItem("/srv/www"))
        h.beta.fs.nodes.remove(RemotePath.of("/srv"))

        h.send(BrowserIntent.ActivateHost(h.beta.id.value))

        assertEquals("beta:/srv []", h.state.place())
        assertEquals(UiMessage.ConnectionError(ErrorKind.NOT_FOUND, "srv"), h.state.errorMessage)

        h.send(BrowserIntent.NavigateUp)
        assertEquals("beta:/ []", h.state.place())
        assertFalse(h.state.canNavigateBack, "a folder that never opened is no step back")
    }

    @Test
    fun `A listing that arrives after moving to a tab without connection is not shown there`() = browse { h ->
        h.openBoth()
        h.beta.engine.reachable = false
        h.beta.engine.lastSession!!.close()
        h.manageSessions.checkSessions(roundTrip = false)
        val answer = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { answer.await() }

        h.send(BrowserIntent.Refresh, BrowserIntent.ActivateHost(h.beta.id.value))
        answer.complete(Unit)
        h.scope.advanceUntilIdle()

        assertEquals("beta:/srv []", h.state.place())
        assertFalse(h.state.isLoading)
    }

    @Test
    fun `Closing the last tab leaves nothing of its server behind`() = browse { h ->
        h.scope.advanceUntilIdle()
        val before = h.state
        h.alfa.put("/srv/", "/srv/a.txt", "/srv/www/", "/srv/www/a.txt")
        h.open(h.alfa)
        h.send(
            BrowserIntent.StageClipboard(listOf("/srv/a.txt"), ClipboardMode.COPY),
            BrowserIntent.ClickItem("/srv/www"),
            BrowserIntent.OpenPasteSheet,
            BrowserIntent.PasteClipboard,
        )
        h.alfa.fs.unreadable[RemotePath.of("/srv/www")] = SftpError.PermissionDenied(RemotePath.of("/srv/www"))
        h.send(
            BrowserIntent.Refresh,
            BrowserIntent.ToggleSearch,
            BrowserIntent.UpdateSearchQuery("a"),
            BrowserIntent.OpenAddBar,
            BrowserIntent.OpenRename("/srv/www/a.txt"),
            BrowserIntent.OpenChmodBatch(listOf("/srv/www/a.txt")),
            BrowserIntent.OpenBookmarks,
            BrowserIntent.OpenHostPicker,
        )
        assertNotNull(h.state.clipboard)
        assertNotNull(h.state.pasteConflict)
        assertNotNull(h.state.errorMessage)
        assertNotNull(h.state.dialog)
        assertNotNull(h.state.hostPicker)

        h.close(h.alfa)

        assertEquals(before, h.state)
    }

    @Test
    fun `What was copied goes with its server, and stays while only another one closes`() = browse { h ->
        h.openBoth()
        h.send(BrowserIntent.StageClipboard(listOf("/srv/a.txt"), ClipboardMode.COPY), BrowserIntent.ActivateHost(h.beta.id.value))
        assertNotNull(h.state.clipboard, "waits for its server's tab")

        h.close(h.alfa)
        assertNull(h.state.clipboard)

        h.open(h.alfa)
        h.send(BrowserIntent.StageClipboard(listOf("/srv/a.txt"), ClipboardMode.COPY))
        h.close(h.beta)
        assertNotNull(h.state.clipboard)
    }

    @Test
    fun `A server closed and connected again starts without steps back`() = browse { h ->
        h.openBoth()
        h.send(BrowserIntent.ClickItem("/srv/www"))
        assertTrue(h.state.canNavigateBack)

        h.close(h.alfa)
        h.manageSessions.connect(h.alfa.id)
        h.send(BrowserIntent.ActivateHost(h.alfa.id.value))

        assertEquals("alfa:/srv [www, a.txt]", h.state.place())
        assertFalse(h.state.canNavigateBack)
    }

    @Test
    fun `Connecting an open server to a missing folder keeps the folder on screen and in the session`() = browse { h ->
        h.openBoth()
        h.manageSessions.connect(h.alfa.id, RemotePath.of("/srv/missing"))
        h.scope.advanceUntilIdle()
        assertEquals("alfa:/srv [www, a.txt]", h.state.place(), "never moves the path while showing the old listing")

        h.send(BrowserIntent.ActivateHost(h.alfa.id.value))
        assertEquals("alfa:/srv [www, a.txt]", h.state.place())
        assertEquals(UiMessage.ConnectionError(ErrorKind.NOT_FOUND, "missing"), h.messages.last())

        // Switching tabs away and back must return to /srv, not retry the missing bookmark.
        h.send(BrowserIntent.ActivateHost(h.beta.id.value), BrowserIntent.ActivateHost(h.alfa.id.value))
        assertEquals("alfa:/srv [www, a.txt]", h.state.place())
    }

    @Test
    fun `Connecting a server whose saved folder no longer exists never lists another folder under it`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a.txt")
        h.open(h.alfa)
        h.beta.id = (h.manageHosts.saveHost(
            SaveHostRequest(name = "beta", host = h.beta.address, username = "demo", auth = AuthInput.Password("pw"), initialPath = "/srv/missing"),
        ) as DomainResult.Success).value.id
        h.knownHosts.trust(KnownHost(h.beta.address, 22, h.beta.engine.serverFingerprint, 1L))
        h.manageSessions.connect(h.beta.id)
        h.scope.advanceUntilIdle()

        h.send(BrowserIntent.ActivateHost(h.beta.id.value))

        assertEquals("beta:/srv/missing []", h.state.place())
        assertEquals(UiMessage.ConnectionError(ErrorKind.NOT_FOUND, "missing"), h.state.errorMessage)
    }

    @Test
    fun `A cancelled listing that finishes late never overwrites the session path after moving on`() = browse { h ->
        h.alfa.put("/srv/", "/srv/slow/", "/srv/fast/", "/srv/fast/ok.txt")
        h.beta.put("/srv/", "/srv/b.txt")
        h.open(h.beta)
        h.open(h.alfa)

        val slowDone = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { path ->
            // Simulates a blocking SFTP ls that finishes after the coroutine was cancelled.
            if (path == RemotePath.of("/srv/slow")) withContext(NonCancellable) { slowDone.await() }
        }

        h.send(BrowserIntent.ClickItem("/srv/slow"))
        h.send(BrowserIntent.ClickItem("/srv/fast"))
        assertEquals("alfa:/srv/fast [ok.txt]", h.state.place())

        slowDone.complete(Unit)
        h.scope.advanceUntilIdle()

        assertEquals(RemotePath.of("/srv/fast"), h.manageSessions.observeSessions().value[h.alfa.id]?.currentPath)
        h.send(BrowserIntent.ActivateHost(h.beta.id.value), BrowserIntent.ActivateHost(h.alfa.id.value))
        assertEquals("alfa:/srv/fast [ok.txt]", h.state.place())
    }

    @Test
    fun `Entering a folder closes the search and going back does not restore it`() = browse { h ->
        h.alfa.put("/srv/", "/srv/nginx/", "/srv/nginx/sites.conf", "/srv/nginx/mime.types", "/srv/locked/", "/srv/other.txt")
        h.alfa.fs.unreadable[RemotePath.of("/srv/locked")] = SftpError.PermissionDenied(RemotePath.of("/srv/locked"))
        h.open(h.alfa)

        h.send(BrowserIntent.ToggleSearch, BrowserIntent.UpdateSearchQuery("nginx"))
        assertEquals(listOf("nginx"), h.shown())

        h.send(BrowserIntent.Refresh)
        assertTrue(h.state.searchOpen, "refreshing keeps the search")
        assertEquals("nginx", h.state.searchQuery)

        h.send(BrowserIntent.NavigateToPath("/srv/locked"))
        assertTrue(h.state.searchOpen, "a folder that failed to open keeps the search")
        assertEquals("nginx", h.state.searchQuery)

        h.send(BrowserIntent.ClickItem("/srv/nginx"))
        assertFalse(h.state.searchOpen)
        assertEquals("", h.state.searchQuery)
        assertEquals(listOf("mime.types", "sites.conf"), h.shown())

        h.send(BrowserIntent.NavigateBack)
        assertFalse(h.state.searchOpen)
        assertEquals("", h.state.searchQuery)
        assertEquals(listOf("locked", "nginx", "other.txt"), h.shown())
    }

    @Test
    fun `Hiding items with search or dotfiles removes them from the selection so nothing is acted on unseen`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a.txt", "/srv/b.txt", "/srv/.env")
        h.open(h.alfa)

        h.send(BrowserIntent.LongPressItem("/srv/a.txt"), BrowserIntent.ClickItem("/srv/b.txt"), BrowserIntent.ClickItem("/srv/.env"))
        assertEquals(setOf("/srv/a.txt", "/srv/b.txt", "/srv/.env"), h.state.selectedPaths)

        // Filtering by search drops hidden items from selection.
        h.send(BrowserIntent.ToggleSearch, BrowserIntent.UpdateSearchQuery("a"))
        assertEquals(listOf("a.txt"), h.shown())
        assertEquals(setOf("/srv/a.txt"), h.state.selectedPaths)
        assertEquals(1, h.state.selectedCount)

        // SelectAll on the filtered view matches the visible set.
        h.send(BrowserIntent.SelectAll)
        assertEquals(setOf("/srv/a.txt"), h.state.selectedPaths)

        // Clearing search keeps what remained selected, not what was dropped.
        h.send(BrowserIntent.ClearSearch)
        assertEquals(setOf("/srv/a.txt"), h.state.selectedPaths)

        // Hiding dotfiles drops a selected dotfile so deleting never touches it unseen.
        h.send(BrowserIntent.ClickItem("/srv/.env"))
        assertEquals(setOf("/srv/a.txt", "/srv/.env"), h.state.selectedPaths)
        h.send(BrowserIntent.ToggleDotfiles)
        assertEquals(setOf("/srv/a.txt"), h.state.selectedPaths)
        h.send(BrowserIntent.OpenDeleteConfirm(h.state.selectedPaths.toList()), BrowserIntent.ConfirmDialog)
        assertTrue(RemotePath.of("/srv/.env") in h.alfa.fs.nodes, "hidden dotfile was not deleted unseen")
        assertFalse(RemotePath.of("/srv/a.txt") in h.alfa.fs.nodes)
    }

    @Test
    fun `Refreshing drops items from the selection that no longer exist on the server`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a.txt", "/srv/b.txt")
        h.open(h.alfa)
        h.send(BrowserIntent.LongPressItem("/srv/a.txt"), BrowserIntent.ClickItem("/srv/b.txt"))

        h.alfa.fs.nodes.remove(RemotePath.of("/srv/b.txt"))
        h.send(BrowserIntent.Refresh)

        assertEquals(setOf("/srv/a.txt"), h.state.selectedPaths)
        assertEquals(1, h.state.selectedCount)
        assertEquals(listOf("/srv/a.txt"), h.state.items.filter { it.isSelected }.map { it.path })
    }

    @Test
    fun `Navigating clears row selection even when the target folder fails to open`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a.txt")
        h.open(h.alfa)
        h.send(BrowserIntent.LongPressItem("/srv/a.txt"))
        assertTrue(h.state.items.single().isSelected)

        h.send(BrowserIntent.NavigateToPath("/srv/missing"))

        assertFalse(h.state.selectionMode)
        assertEquals(emptySet<String>(), h.state.selectedPaths)
        assertTrue(h.state.items.none { it.isSelected }, "rows must not look selected after navigateTo failed")
    }

    @Test
    fun `Finishing uploads in the current folder never cancel a navigation out of it`() = browse { h ->
        h.alfa.put("/srv/", "/srv/www/", "/srv/www/index.html")
        h.open(h.alfa)
        h.sources.add("content://u1", "u1.txt", "one".toByteArray())
        h.sources.add("content://u2", "u2.txt", "two".toByteArray())
        val uploadGate = CompletableDeferred<Unit>()
        h.alfa.fs.chunkGate = { _, _ -> uploadGate.await() }
        val plan = (h.transfers.planUpload(h.alfa.id, RemotePath.of("/srv"), listOf("content://u1", "content://u2")) as DomainResult.Success).value
        h.transfers.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH)
        h.scope.advanceUntilIdle()

        val navGate = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { path -> if (path == RemotePath.of("/srv/www")) navGate.await() }
        h.send(BrowserIntent.ClickItem("/srv/www"))

        // Uploads finish while /srv/www is still opening: they must not cancel or undo the navigation.
        uploadGate.complete(Unit)
        h.scope.advanceUntilIdle()

        navGate.complete(Unit)
        h.scope.advanceUntilIdle()
        assertEquals("alfa:/srv/www [index.html]", h.state.place())
    }

    @Test
    fun `A mutation finishing after moving to another folder or tab does not refresh the new place`() = browse { h ->
        h.openBoth()
        val delGate = CompletableDeferred<Unit>()
        h.alfa.fs.deleteGate = { delGate.await() }

        h.send(
            BrowserIntent.OpenDeleteConfirm(listOf("/srv/a.txt")),
            BrowserIntent.ConfirmDialog,
        )

        // Move to beta:/srv, which has the same path name as alfa's /srv, and hold beta's listing.
        var betaLists = 0
        val betaGate = CompletableDeferred<Unit>()
        h.beta.fs.listGate = {
            betaLists++
            betaGate.await()
        }
        h.send(BrowserIntent.ActivateHost(h.beta.id.value))
        assertEquals(1, betaLists)

        // alfa's delete finishes while beta:/srv is loading: it must not cancel/restart beta's listing.
        delGate.complete(Unit)
        h.scope.advanceUntilIdle()
        assertEquals(1, betaLists, "a finished mutation on alfa must not refresh beta")

        betaGate.complete(Unit)
        h.scope.advanceUntilIdle()
        assertEquals("beta:/srv [a.txt, b.txt]", h.state.place())
    }

    @Test
    fun `A failed or cancelled back navigation keeps its history entry`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a/", "/srv/a/b/", "/srv/a/b/c/")
        h.open(h.alfa)
        h.send(BrowserIntent.ClickItem("/srv/a"), BrowserIntent.ClickItem("/srv/a/b"))
        assertEquals("/srv/a/b", h.state.currentPath)

        // Failed back: /srv/a temporarily fails, so staying in /srv/a/b keeps /srv/a on the stack.
        h.alfa.fs.unreadable[RemotePath.of("/srv/a")] = SftpError.PermissionDenied(RemotePath.of("/srv/a"))
        h.send(BrowserIntent.NavigateBack)
        assertEquals("/srv/a/b", h.state.currentPath)
        assertTrue(h.state.canNavigateBack)

        // Once readable again, back lands on /srv/a rather than skipping it.
        h.alfa.fs.unreadable.remove(RemotePath.of("/srv/a"))
        val backGate = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { path -> if (path == RemotePath.of("/srv/a")) backGate.await() }

        // Cancelled back: navigating forward to /srv/a/b/c cancels the in-flight back without losing /srv/a.
        h.send(BrowserIntent.NavigateBack)
        h.send(BrowserIntent.ClickItem("/srv/a/b/c"))
        backGate.complete(Unit)
        h.alfa.fs.listGate = null
        h.scope.advanceUntilIdle()
        assertEquals("/srv/a/b/c", h.state.currentPath)

        h.send(BrowserIntent.NavigateBack)
        assertEquals("/srv/a/b", h.state.currentPath)
        h.send(BrowserIntent.NavigateBack)
        assertEquals("/srv/a", h.state.currentPath, "cancelled back must not have dropped /srv/a")
        h.send(BrowserIntent.NavigateBack)
        assertEquals("/srv", h.state.currentPath)
        assertFalse(h.state.canNavigateBack)
    }

    @Test
    fun `Dismissing the permissions sheet while applying does not bring it back if chmod fails`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a.txt", "/srv/b.txt")
        h.open(h.alfa)
        val gate = CompletableDeferred<Unit>()
        h.alfa.fs.chmodGate = { path ->
            gate.await()
            h.alfa.engine.lastSession!!.failNextWith = SftpError.PermissionDenied(path)
        }

        h.send(BrowserIntent.OpenChmodBatch(listOf("/srv/a.txt")), BrowserIntent.ToggleChmodBit(0, 2))
        h.browser.dispatch(BrowserIntent.ApplyChmod)
        h.scope.advanceUntilIdle()
        assertTrue(h.state.inspector!!.isApplying)

        h.send(BrowserIntent.DismissInspector)
        assertNull(h.state.inspector)

        gate.complete(Unit)
        h.scope.advanceUntilIdle()

        assertNull(h.state.inspector, "dismissed sheet must stay closed after failure")
        assertEquals(UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "a.txt"), h.messages.last())
    }

    @Test
    fun `A partial chmod failure refreshes the listing so changed items show their new mode`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a.txt", "/srv/b.txt")
        h.open(h.alfa)
        h.alfa.fs.chmodGate = { path ->
            if (path == RemotePath.of("/srv/b.txt")) {
                h.alfa.engine.lastSession!!.failNextWith = SftpError.PermissionDenied(path)
            }
        }

        h.send(
            BrowserIntent.OpenChmodBatch(listOf("/srv/a.txt", "/srv/b.txt")),
            BrowserIntent.ToggleChmodBit(0, 2), // 0644 -> 0744
            BrowserIntent.ApplyChmod,
        )

        assertEquals("744", h.state.items.single { it.fullName == "a.txt" }.octalPermissions)
        assertEquals("644", h.state.items.single { it.fullName == "b.txt" }.octalPermissions)
        assertEquals(UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "b.txt"), h.messages.last())
    }

    @Test
    fun `Applying one mode to a mix of files and folders keeps folders enterable with execute where read is set`() = browse { h ->
        h.alfa.put("/srv/", "/srv/www/", "/srv/logs/", "/srv/a.txt")
        h.open(h.alfa)

        // Folder first, file second (matching folders-first display order).
        h.send(BrowserIntent.OpenChmodBatch(listOf("/srv/www", "/srv/a.txt")))
        assertEquals("0644", h.state.inspector!!.octalDisplay, "a mix starts from a file mode so files are not made executable")
        assertEquals("0755", h.state.inspector!!.directoryOctalDisplay, "tells what folders will receive")

        // Turn off group read and others read: 0644 -> 0600; folder must get 0700 (x where r is set).
        h.send(
            BrowserIntent.ToggleChmodBit(1, 0),
            BrowserIntent.ToggleChmodBit(2, 0),
        )
        assertEquals("0700", h.state.inspector!!.directoryOctalDisplay)

        h.send(BrowserIntent.ApplyChmod)

        assertEquals("600", h.state.items.single { it.fullName == "a.txt" }.octalPermissions)
        assertEquals("700", h.state.items.single { it.fullName == "www" }.octalPermissions)
        assertEquals(UiMessage.ChmodApplied(count = 2, octal = "600", directoryOctal = "700"), h.messages.last())

        // Folder-only selection is not a mix: the user controls every bit directly.
        h.send(
            BrowserIntent.OpenChmodBatch(listOf("/srv/www", "/srv/logs")),
            BrowserIntent.ToggleChmodBit(0, 2), // 0700 -> 0600
        )
        assertNull(h.state.inspector!!.directoryOctalDisplay)
        h.send(BrowserIntent.ApplyChmod)
        assertEquals("600", h.state.items.single { it.fullName == "www" }.octalPermissions)
        assertEquals("600", h.state.items.single { it.fullName == "logs" }.octalPermissions)
        assertEquals(UiMessage.ChmodApplied(count = 2, octal = "600", directoryOctal = null), h.messages.last())
    }

    @Test
    fun `Opening a folder exposes openingPath while items stay on screen, while refreshes do not`() = browse { h ->
        h.alfa.put("/srv/", "/srv/www/", "/srv/www/index.html", "/srv/a.txt")
        h.open(h.alfa)
        assertNull(h.state.openingPath)

        // Opening /srv/www while /srv's items are still visible exposes what is opening.
        val openGate = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { path -> if (path == RemotePath.of("/srv/www")) openGate.await() }
        h.send(BrowserIntent.ClickItem("/srv/www"))
        assertTrue(h.state.isLoading)
        assertEquals("/srv/www", h.state.openingPath)
        assertTrue(h.state.items.isNotEmpty(), "previous listing stays visible until the new one arrives")

        openGate.complete(Unit)
        h.scope.advanceUntilIdle()
        assertFalse(h.state.isLoading)
        assertNull(h.state.openingPath)
        assertEquals("/srv/www", h.state.currentPath)

        // Pull-to-refresh sets isRefreshing, not openingPath.
        val pullGate = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { pullGate.await() }
        h.send(BrowserIntent.Refresh)
        assertTrue(h.state.isRefreshing)
        assertFalse(h.state.isLoading)
        assertNull(h.state.openingPath)
        pullGate.complete(Unit)
        h.scope.advanceUntilIdle()

        // Silent refresh after a mutation does not flash openingPath or isLoading.
        val silentGate = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { silentGate.await() }
        h.send(BrowserIntent.OpenCreateFile, BrowserIntent.UpdateDialogInput("new.txt"), BrowserIntent.ConfirmDialog)
        assertFalse(h.state.isLoading)
        assertFalse(h.state.isRefreshing)
        assertNull(h.state.openingPath)
        silentGate.complete(Unit)
        h.scope.advanceUntilIdle()
    }

    @Test
    fun `Selection toggles and thumbnail batches update only affected rows and keep unchanged items intact`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a.jpg", "/srv/b.jpg", "/srv/c.txt")
        h.open(h.alfa)
        val initial = h.state.items.associateBy { it.path }

        // Toggling selection on a.jpg updates only a.jpg; b.jpg and c.txt keep the exact same instance.
        h.send(BrowserIntent.LongPressItem("/srv/a.jpg"))
        val afterSelect = h.state.items.associateBy { it.path }
        assertTrue(afterSelect.getValue("/srv/a.jpg").isSelected)
        assertSame(initial.getValue("/srv/b.jpg"), afterSelect.getValue("/srv/b.jpg"))
        assertSame(initial.getValue("/srv/c.txt"), afterSelect.getValue("/srv/c.txt"))

        // A thumbnail arriving for b.jpg patches only b.jpg.
        val keyB = ThumbnailUseCase.keyOf(h.alfa.id, RemotePath.of("/srv/b.jpg"))
        h.thumbMap.value = mapOf(keyB to "/cache/b.webp")
        h.scope.advanceTimeBy(121L)
        val afterThumb = h.state.items.associateBy { it.path }
        assertEquals("/cache/b.webp", afterThumb.getValue("/srv/b.jpg").thumbnailPath)
        assertSame(afterSelect.getValue("/srv/a.jpg"), afterThumb.getValue("/srv/a.jpg"))
        assertSame(afterSelect.getValue("/srv/c.txt"), afterThumb.getValue("/srv/c.txt"))

        // Hiding thumbnails on selected a.jpg + b.jpg hides b.jpg's thumbnail without touching c.txt.
        h.send(BrowserIntent.SetThumbnailsHidden(listOf("/srv/a.jpg", "/srv/b.jpg"), hidden = true))
        val afterHide = h.state.items.associateBy { it.path }
        assertNull(afterHide.getValue("/srv/b.jpg").thumbnailPath)
        assertSame(afterThumb.getValue("/srv/c.txt"), afterHide.getValue("/srv/c.txt"))
    }

    @Test
    fun `Opening a folder when the link had dropped connects again and never stays connecting`() = browse { h ->
        h.openBoth()
        h.alfa.engine.lastSession!!.close()
        val answer = CompletableDeferred<Unit>()
        h.connectGate = answer

        h.send(BrowserIntent.ClickItem("/srv/www"))
        assertEquals(SessionLinkUi.Connecting, h.state.link)

        answer.complete(Unit)
        h.scope.advanceUntilIdle()
        assertEquals(SessionLinkUi.Connected, h.state.link)
        assertTrue(h.state.items.isNotEmpty())
    }

    @Test
    fun `Leaving a server while it connects again does not leave it connecting for ever`() = browse { h ->
        h.openBoth()
        h.alfa.engine.lastSession!!.close()
        val answer = CompletableDeferred<Unit>()
        h.connectGate = answer

        h.send(BrowserIntent.ClickItem("/srv/www"), BrowserIntent.ActivateHost(h.beta.id.value))
        answer.complete(Unit)
        h.scope.advanceUntilIdle()
        assertEquals("beta:/srv [a.txt, b.txt]", h.state.place())

        h.send(BrowserIntent.ActivateHost(h.alfa.id.value))
        assertEquals(SessionLinkUi.Connected, h.state.link)
        assertEquals("alfa:/srv [www, a.txt]", h.state.place())
    }

    @Test
    fun `Permissions being applied can not be changed half way`() = browse { h ->
        h.alfa.put("/srv/", "/srv/a.txt")
        h.open(h.alfa)
        val gate = CompletableDeferred<Unit>()
        h.alfa.fs.chmodGate = { gate.await() }

        h.send(BrowserIntent.OpenChmodBatch(listOf("/srv/a.txt")), BrowserIntent.ApplyChmod, BrowserIntent.ToggleChmodBit(0, 2))
        gate.complete(Unit)
        h.scope.advanceUntilIdle()

        assertNull(h.state.inspector, "applied: the sheet closes")
    }

    @Test
    fun `Selecting while another folder opens selects nothing once that folder is there`() = browse { h ->
        h.openBoth()
        val answer = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { answer.await() }

        h.send(BrowserIntent.ClickItem("/srv/www"), BrowserIntent.LongPressItem("/srv/a.txt"))
        answer.complete(Unit)
        h.scope.advanceUntilIdle()

        assertEquals("alfa:/srv/www [index.html]", h.state.place())
        assertFalse(h.state.selectionMode)
    }

    @Test
    fun `What was moved leaves the folder it was in, when that is the one on screen by then`() = browse { h ->
        h.openBoth()
        val gate = CompletableDeferred<Unit>()
        h.alfa.fs.renameGate = { _, _ -> gate.await() }

        h.send(
            BrowserIntent.StageClipboard(listOf("/srv/a.txt"), ClipboardMode.MOVE),
            BrowserIntent.ClickItem("/srv/www"),
            BrowserIntent.PasteClipboard,
            BrowserIntent.NavigateBack,
        )
        assertEquals("alfa:/srv [www, a.txt]", h.state.place())
        gate.complete(Unit)
        h.scope.advanceUntilIdle()

        assertEquals("alfa:/srv [www]", h.state.place())
    }

    @Test
    fun `The names already taken on a server are not asked about on another`() = browse { h ->
        h.openBoth()
        h.alfa.put("/srv/www/a.txt")
        h.send(BrowserIntent.StageClipboard(listOf("/srv/a.txt"), ClipboardMode.COPY), BrowserIntent.ClickItem("/srv/www"))
        val gate = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { gate.await() }

        h.send(BrowserIntent.PasteClipboard, BrowserIntent.ActivateHost(h.beta.id.value))
        gate.complete(Unit)
        h.scope.advanceUntilIdle()

        assertNull(h.state.pasteConflict)
        assertFalse(h.state.isMutating)
        assertNotNull(h.state.clipboard, "still there to paste on its server")
    }

    @Test
    fun `An upload that ends while the folder is first opening still says it is opening`() = browse { h ->
        h.openBoth()
        h.sources.add("content://u1", "u1.txt", "one".toByteArray())
        val sent = CompletableDeferred<Unit>()
        h.beta.fs.chunkGate = { _, _ -> sent.await() }
        val plan = (h.transfers.planUpload(h.beta.id, RemotePath.of("/srv"), listOf("content://u1")) as DomainResult.Success).value
        h.transfers.enqueueUploads(plan, ConflictPolicy.KEEP_BOTH)
        h.scope.advanceUntilIdle()
        val answer = CompletableDeferred<Unit>()
        h.beta.fs.listGate = { answer.await() }

        h.send(BrowserIntent.ActivateHost(h.beta.id.value))
        sent.complete(Unit)
        h.scope.advanceUntilIdle()

        assertTrue(h.state.isLoading, "not an empty folder: one still to be read")
        answer.complete(Unit)
        h.scope.advanceUntilIdle()
        assertEquals("beta:/srv [a.txt, b.txt, u1.txt]", h.state.place())
    }

    @Test
    fun `A rename that ends after moving on leaves alone what is selected there`() = browse { h ->
        h.openBoth()
        val gate = CompletableDeferred<Unit>()
        h.alfa.fs.renameGate = { _, _ -> gate.await() }

        h.send(
            BrowserIntent.OpenRename("/srv/a.txt"),
            BrowserIntent.UpdateDialogInput("c.txt"),
            BrowserIntent.ConfirmDialog,
            BrowserIntent.ActivateHost(h.beta.id.value),
            BrowserIntent.LongPressItem("/srv/b.txt"),
        )
        gate.complete(Unit)
        h.scope.advanceUntilIdle()

        assertEquals(setOf("/srv/b.txt"), h.state.selectedPaths)
        assertEquals(listOf("b.txt"), h.state.items.filter { it.isSelected }.map { it.fullName })
    }

    @Test
    fun `Tapping again the folder that is opening does not start it over`() = browse { h ->
        h.openBoth()
        var listings = 0
        val answer = CompletableDeferred<Unit>()
        h.alfa.fs.listGate = { listings++; answer.await() }

        h.send(BrowserIntent.ClickItem("/srv/www"), BrowserIntent.ClickItem("/srv/www"), BrowserIntent.ClickItem("/srv/www"))
        assertEquals(1, listings)

        answer.complete(Unit)
        h.scope.advanceUntilIdle()
        assertEquals("alfa:/srv/www [index.html]", h.state.place())
        h.send(BrowserIntent.NavigateBack)
        assertEquals("alfa:/srv [www, a.txt]", h.state.place())
    }

    @Test
    fun `A folder that could not be read is not empty while it is tried again`() = browse { h ->
        h.openBoth()
        h.beta.fs.unreadable[RemotePath.of("/srv")] = SftpError.PermissionDenied(RemotePath.of("/srv"))
        h.send(BrowserIntent.ActivateHost(h.beta.id.value))
        val why = h.state.errorMessage
        assertNotNull(why)

        val answer = CompletableDeferred<Unit>()
        h.beta.fs.listGate = { answer.await() }
        h.send(BrowserIntent.Refresh)
        assertEquals(why, h.state.errorMessage)
        h.send(BrowserIntent.NavigateUp)
        assertEquals(why, h.state.errorMessage, "still what there is to say of the folder on screen")

        h.beta.fs.unreadable.clear()
        answer.complete(Unit)
        h.scope.advanceUntilIdle()
        assertNull(h.state.errorMessage)
        assertEquals("beta:/ [srv]", h.state.place())
    }

    @Test
    fun `An empty folder stays empty when another one could not be opened from it`() = browse { h ->
        h.alfa.put("/srv/", "/srv/locked/", "/srv/none/")
        h.open(h.alfa)
        h.send(BrowserIntent.ClickItem("/srv/none"))
        assertEquals("alfa:/srv/none []", h.state.place())

        h.alfa.fs.unreadable[RemotePath.of("/srv/locked")] = SftpError.PermissionDenied(RemotePath.of("/srv/locked"))
        h.send(BrowserIntent.NavigateToPath("/srv/locked"))
        assertEquals("alfa:/srv/none []", h.state.place())
        assertNull(h.state.errorMessage, "the message says it; the folder on screen was read")

        h.alfa.fs.unreadable[RemotePath.of("/srv/none")] = SftpError.PermissionDenied(RemotePath.of("/srv/none"))
        h.send(BrowserIntent.Refresh)
        assertNotNull(h.state.errorMessage)
    }
}
