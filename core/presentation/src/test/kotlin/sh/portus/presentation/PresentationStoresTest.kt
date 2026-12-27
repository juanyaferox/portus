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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
import sh.portus.domain.model.PosixPermissions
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
import sh.portus.domain.service.ByteSizeFormatter
import sh.portus.presentation.browser.pasteSheetOf
import sh.portus.presentation.browser.ClipboardUi
import sh.portus.presentation.browser.ClipItemUi
import sh.portus.presentation.browser.PasteSheetUi
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserStore
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.browser.SessionLinkUi
import sh.portus.presentation.browser.ViewerRequest
import sh.portus.presentation.transfers.TransferStatusUi
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersStore
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.ThemeVariant
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.hosts.HostCardStatus
import sh.portus.presentation.hosts.HostsEffect
import sh.portus.presentation.hosts.HostsIntent
import sh.portus.presentation.hosts.HostsStore
import sh.portus.presentation.settings.SettingsIntent
import sh.portus.presentation.settings.SettingsStore

@OptIn(ExperimentalCoroutinesApi::class)
class PresentationStoresTest {

    private class Harness(
        testScope: TestScope,
        extraFolders: List<String> = emptyList(),
    ) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val storeScope = TestScope(dispatcher)
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val prefs = FakePreferencesRepository()
        val vault = FakeSecretVault()
        val localFiles = FakeLocalFileGateway()

        val fsNodes = linkedMapOf(
            RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT),
            RemotePath.of("/srv") to FakeSftpSession.dirNode(RemotePath.of("/srv")),
            RemotePath.of("/srv/conf.d") to FakeSftpSession.dirNode(RemotePath.of("/srv/conf.d")),
            RemotePath.of("/srv/nginx.conf") to FakeSftpSession.fileNode(
                RemotePath.of("/srv/nginx.conf"),
                sizeBytes = 3400,
                mode = PosixPermissions.fromOctal("644")!!,
            ),
            RemotePath.of("/srv/.env") to FakeSftpSession.fileNode(
                RemotePath.of("/srv/.env"),
                sizeBytes = 412,
                mode = PosixPermissions.fromOctal("600")!!,
            ),
        ).apply {
            extraFolders.map { RemotePath.of(it) }.forEach { put(it, FakeSftpSession.dirNode(it)) }
        }

        val engine = FakeSftpEngine(
            expectedPassword = "linux-pass",
            sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fsNodes) },
        )

        /** What the app kept from its last run: seed it to stand for an earlier launch. */
        val lastSessions = FakeLastSessionStore()

        val coordinator = SessionCoordinator(
            engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), lastSessions,
        )
        val manageHosts = ManageHostsService(hosts, bookmarks, vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)
        val browseRemote = BrowseRemoteService(coordinator)
        val transferRemote = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = localFiles,
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = TestDispatcherProvider(dispatcher),
            managerScope = storeScope,
        )
        val mutateRemote = MutateRemoteNodeService(coordinator, hosts, transferRemote.tasks)
        val managePrefs = ManagePreferencesService(prefs, knownHosts)

        val hostsStore = HostsStore(manageHosts, manageSessions, storeScope, transferRemote)
        val browserStore = BrowserStore(
            manageSessions, manageHosts, browseRemote, mutateRemote, transferRemote, managePrefs, storeScope,
        )
        val transfersStore = TransfersStore(transferRemote, managePrefs, storeScope)
        val settingsStore = SettingsStore(managePrefs, storeScope)

        fun close() {
            storeScope.cancel()
        }
    }

    @Test
    fun `End-to-end headless MVP flow - host save, TOFU accept, 4-col browse, pinch zoom, chmod and clipboard move`() = runTest {
        val h = Harness(this)
        try {
            h.storeScope.advanceUntilIdle()

            // 1. Add VPN Linux host via HostsStore
            h.hostsStore.dispatch(HostsIntent.OpenNewHost)
            h.hostsStore.dispatch(HostsIntent.UpdateName("prod-eu-01"))
            h.hostsStore.dispatch(HostsIntent.UpdateHost("10.8.0.14"))
            h.hostsStore.dispatch(HostsIntent.UpdatePort("22"))
            h.hostsStore.dispatch(HostsIntent.UpdateUsername("ferox"))
            h.hostsStore.dispatch(HostsIntent.UpdatePassword("linux-pass"))
            h.hostsStore.dispatch(HostsIntent.UpdateInitialPath("/srv"))
            h.hostsStore.dispatch(HostsIntent.SaveEditor(connectAfterSave = true))
            h.storeScope.advanceUntilIdle()

            // TOFU prompt must appear on first connection
            assertNotNull(h.hostsStore.state.value.tofuPrompt)
            assertFalse(h.hostsStore.state.value.tofuPrompt!!.isKeyChanged)

            // Accept TOFU -> connects and populates BrowserStore automatically
            h.hostsStore.dispatch(HostsIntent.AcceptTofuAndConnect)
            h.storeScope.advanceUntilIdle()

            assertNull(h.hostsStore.state.value.tofuPrompt)
            assertEquals(1, h.hostsStore.state.value.activeSessionCount)

            val browserState = h.browserStore.state.value
            assertEquals(1, browserState.gridColumns)
            assertEquals("/srv", browserState.currentPath)
            assertEquals(listOf("conf.d", ".env", "nginx.conf"), browserState.items.map { it.fullName })

            // 2. Customize grid columns via pinch zoom & direct selection
            h.browserStore.dispatch(BrowserIntent.PinchZoomOut)
            h.storeScope.advanceUntilIdle()
            assertEquals(2, h.browserStore.state.value.gridColumns)
            assertEquals(2, h.settingsStore.state.value.gridColumns)

            h.settingsStore.dispatch(SettingsIntent.SetThemeVariant(ThemeVariant.OLED))
            h.settingsStore.dispatch(SettingsIntent.SetShowDotfiles(false))
            h.storeScope.advanceUntilIdle()
            assertEquals(ThemeVariant.OLED, h.settingsStore.state.value.themeVariant)
            assertEquals(listOf("conf.d", "nginx.conf"), h.browserStore.state.value.items.map { it.fullName })
            assertEquals(1, h.browserStore.state.value.hiddenCount)

            // 3. Single tap on a text file OPENS it in the integrated viewer (NO chmod inspector, no download)
            val collectedEffects = mutableListOf<BrowserEffect>()
            val effectJob = h.storeScope.launch { h.browserStore.effects.collect { collectedEffects += it } }

            h.browserStore.dispatch(BrowserIntent.ClickItem("/srv/nginx.conf"))
            h.storeScope.advanceUntilIdle()
            assertNull(h.browserStore.state.value.inspector, "Tap on file must open it, not show chmod")
            val viewerEffect = collectedEffects.filterIsInstance<BrowserEffect.OpenViewer>().single()
            assertEquals(ViewerRequest.Text(viewerEffect.request.hostId, "/srv/nginx.conf", "nginx.conf", 3400), viewerEffect.request)
            assertTrue(h.localFiles.cachedFiles.isEmpty(), "text previews are streamed, never cached as files")

            // 4. Long-press activates selection -> Simultaneous downloads of multiple files work together
            h.browserStore.dispatch(BrowserIntent.LongPressItem("/srv/nginx.conf"))
            assertTrue(h.browserStore.state.value.selectionMode)
            assertEquals(1, h.browserStore.state.value.selectedCount)

            h.browserStore.dispatch(BrowserIntent.DownloadPaths(listOf("/srv/nginx.conf", "/srv/.env")))
            h.storeScope.advanceUntilIdle()
            assertTrue("nginx.conf" in h.localFiles.downloadedFiles)
            assertTrue(".env" in h.localFiles.downloadedFiles)
            assertFalse(h.browserStore.state.value.selectionMode)
            assertEquals(2, h.transfersStore.state.value.items.count { it.status == TransferStatusUi.COMPLETED })

            // Clear finished transfers cleans queue
            h.transfersStore.dispatch(TransfersIntent.ClearFinished)
            h.storeScope.advanceUntilIdle()
            assertTrue(h.transfersStore.state.value.items.isEmpty())

            // 5. Chmod still works explicitly from long-press selection bar
            h.browserStore.dispatch(BrowserIntent.LongPressItem("/srv/nginx.conf"))
            h.browserStore.dispatch(BrowserIntent.OpenChmodBatch(listOf("/srv/nginx.conf")))
            h.storeScope.advanceUntilIdle()
            val insp = h.browserStore.state.value.inspector!!
            assertEquals("0644", insp.octalDisplay)

            h.browserStore.dispatch(BrowserIntent.ToggleChmodBit(scopeRow = 0, permCol = 2))
            assertEquals("0744", h.browserStore.state.value.inspector!!.octalDisplay)

            h.browserStore.dispatch(BrowserIntent.ApplyChmod)
            h.storeScope.advanceUntilIdle()
            assertNull(h.browserStore.state.value.inspector)
            assertEquals("744", h.browserStore.state.value.items.first { it.fullName == "nginx.conf" }.octalPermissions)

            // 6. Back button & Default Path button navigation + clipboard move
            h.browserStore.dispatch(BrowserIntent.LongPressItem("/srv/nginx.conf"))
            h.browserStore.dispatch(BrowserIntent.StageClipboard(listOf("/srv/nginx.conf"), ClipboardMode.MOVE))
            h.browserStore.dispatch(BrowserIntent.ClickItem("/srv/conf.d"))
            h.storeScope.advanceUntilIdle()
            assertEquals("/srv/conf.d", h.browserStore.state.value.currentPath)
            assertFalse(h.browserStore.state.value.isAtDefaultPath)
            assertTrue(h.browserStore.state.value.canNavigateBack)
            assertTrue(h.browserStore.state.value.canPasteHere)

            h.browserStore.dispatch(BrowserIntent.PasteClipboard)
            h.storeScope.advanceUntilIdle()
            assertEquals(listOf("nginx.conf"), h.browserStore.state.value.items.map { it.fullName })
            assertNull(h.browserStore.state.value.clipboard)

            // Back pops history -> /srv
            h.browserStore.dispatch(BrowserIntent.NavigateBack)
            h.storeScope.advanceUntilIdle()
            assertEquals("/srv", h.browserStore.state.value.currentPath)
            assertTrue(h.browserStore.state.value.isAtDefaultPath)

            // Back with empty history stays put; Up climbs to the parent -> /
            assertFalse(h.browserStore.state.value.canNavigateBack)
            h.browserStore.dispatch(BrowserIntent.NavigateBack)
            h.storeScope.advanceUntilIdle()
            assertEquals("/srv", h.browserStore.state.value.currentPath)
            h.browserStore.dispatch(BrowserIntent.NavigateUp)
            h.storeScope.advanceUntilIdle()
            assertEquals("/", h.browserStore.state.value.currentPath)
            assertFalse(h.browserStore.state.value.isAtDefaultPath)

            // Default Path button jumps directly back to /srv
            h.browserStore.dispatch(BrowserIntent.NavigateToDefaultPath)
            h.storeScope.advanceUntilIdle()
            assertEquals("/srv", h.browserStore.state.value.currentPath)
            assertTrue(h.browserStore.state.value.isAtDefaultPath)

            effectJob.cancel()
        } finally {
            h.close()
        }
    }

    @Test
    fun `Host validation, edit without re-entering password, search filter, mkdir, rename and delete flows work cleanly`() = runTest {
        val h = Harness(this)
        try {
            h.storeScope.advanceUntilIdle()

            // Validation catches missing fields
            h.hostsStore.dispatch(HostsIntent.OpenNewHost)
            h.hostsStore.dispatch(HostsIntent.SaveEditor(connectAfterSave = false))
            assertNotNull(h.hostsStore.state.value.editor?.validationError)

            // Save valid host without auto-connecting
            h.hostsStore.dispatch(HostsIntent.UpdateName("homelab"))
            h.hostsStore.dispatch(HostsIntent.UpdateHost("10.8.0.5"))
            h.hostsStore.dispatch(HostsIntent.UpdatePort("22"))
            h.hostsStore.dispatch(HostsIntent.UpdateUsername("ferox"))
            h.hostsStore.dispatch(HostsIntent.UpdatePassword("linux-pass"))
            h.hostsStore.dispatch(HostsIntent.UpdateInitialPath("/srv"))
            h.hostsStore.dispatch(HostsIntent.SaveEditor(connectAfterSave = false))
            h.storeScope.advanceUntilIdle()

            val hostId = h.hostsStore.state.value.hosts.first().id

            // Edit host name leaving password blank -> keeps saved secret
            h.hostsStore.dispatch(HostsIntent.OpenEditHost(hostId))
            h.storeScope.advanceUntilIdle()
            h.hostsStore.dispatch(HostsIntent.UpdateName("homelab-nas"))
            h.hostsStore.dispatch(HostsIntent.SaveEditor(connectAfterSave = true))
            h.storeScope.advanceUntilIdle()

            // Accept TOFU and verify rename + mkdir + search + delete
            h.hostsStore.dispatch(HostsIntent.AcceptTofuAndConnect)
            h.storeScope.advanceUntilIdle()
            assertEquals("homelab-nas", h.browserStore.state.value.tabs.first().hostName)

            h.browserStore.dispatch(BrowserIntent.OpenCreateFolder)
            h.browserStore.dispatch(BrowserIntent.UpdateDialogInput("ssl"))
            h.browserStore.dispatch(BrowserIntent.ConfirmDialog)
            h.storeScope.advanceUntilIdle()
            assertTrue(h.browserStore.state.value.items.any { it.fullName == "ssl" })

            // Search filter
            h.browserStore.dispatch(BrowserIntent.ToggleSearch)
            h.browserStore.dispatch(BrowserIntent.UpdateSearchQuery("nginx"))
            assertEquals(listOf("nginx.conf"), h.browserStore.state.value.items.map { it.fullName })
            h.browserStore.dispatch(BrowserIntent.ClearSearch)

            // Rename folder
            h.browserStore.dispatch(BrowserIntent.OpenRename("/srv/ssl"))
            h.browserStore.dispatch(BrowserIntent.UpdateDialogInput("certs"))
            h.browserStore.dispatch(BrowserIntent.ConfirmDialog)
            h.storeScope.advanceUntilIdle()
            assertTrue(h.browserStore.state.value.items.any { it.fullName == "certs" })

            // Delete folder
            h.browserStore.dispatch(BrowserIntent.OpenDeleteConfirm(listOf("/srv/nginx.conf")))
            assertEquals(false, (h.browserStore.state.value.dialog as BrowserDialogUi.DeleteConfirm).hasFolders)
            h.browserStore.dispatch(BrowserIntent.OpenDeleteConfirm(listOf("/srv/nginx.conf", "/srv/certs")))
            assertEquals(true, (h.browserStore.state.value.dialog as BrowserDialogUi.DeleteConfirm).hasFolders)
            h.browserStore.dispatch(BrowserIntent.OpenDeleteConfirm(listOf("/srv/certs")))
            h.browserStore.dispatch(BrowserIntent.ConfirmDialog)
            h.storeScope.advanceUntilIdle()
            assertFalse(h.browserStore.state.value.items.any { it.fullName == "certs" })
        } finally {
            h.close()
        }
    }

    /** Launch connect leaves the user where they are: no jump to the explorer and no "connected" toast. */
    private fun assertLaunchConnectIsSilent(effects: List<HostsEffect>) {
        assertTrue(effects.none { it is HostsEffect.NavigateToBrowser }, "launch connect must not switch screens: $effects")
        assertTrue(effects.none { it is HostsEffect.ShowMessage }, "launch connect must not announce itself: $effects")
    }

    /** A successful connect is never announced; [opensExplorer] says whether it also lands on the explorer. */
    private fun assertQuietConnect(effects: List<HostsEffect>, hostId: String, opensExplorer: Boolean) {
        val opened = effects.any { it is HostsEffect.NavigateToBrowser && it.hostId == hostId }
        assertEquals(opensExplorer, opened, "lands on the explorer: $effects")
        assertTrue(effects.none { it is HostsEffect.ShowMessage }, "a successful connect needs no toast: $effects")
    }

    /** Everything [flow] emits from now on, collected in the stores' scope. */
    private fun <T> Harness.record(flow: kotlinx.coroutines.flow.Flow<T>): MutableList<T> {
        val seen = mutableListOf<T>()
        storeScope.launch { flow.collect { seen += it } }
        storeScope.advanceUntilIdle()
        return seen
    }

    private fun Harness.card(hostId: String) = hostsStore.state.value.hosts.single { it.id == hostId }

    private suspend fun Harness.saveNas(): String = (manageHosts.saveHost(
        SaveHostRequest(
            name = "nas",
            host = "10.8.0.10",
            port = 22,
            username = "ferox",
            auth = AuthInput.Password("linux-pass"),
            initialPath = "/srv",
        ),
    ) as sh.portus.domain.model.DomainResult.Success).value.id.value

    @Test
    fun `Connecting by hand stays on Servers, and the connected card then opens the explorer`() = runTest {
        val h = Harness(this)
        try {
            val id = h.saveNas()
            h.knownHosts.trust(KnownHost("10.8.0.10", 22, h.engine.serverFingerprint, 1L))
            h.storeScope.advanceUntilIdle()
            val effects = h.record(h.hostsStore.effects)

            h.hostsStore.dispatch(HostsIntent.Connect(id))
            h.storeScope.advanceUntilIdle()
            assertQuietConnect(effects, id, opensExplorer = false)
            assertEquals(HostCardStatus.Connected, h.card(id).status, "the card now says explorar")
            assertEquals("/srv", h.browserStore.state.value.currentPath, "the explorer has the session ready")

            effects.clear()
            h.hostsStore.dispatch(HostsIntent.Connect(id))
            h.storeScope.advanceUntilIdle()
            assertQuietConnect(effects, id, opensExplorer = true)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A bookmark, or the explorer asking, connects and opens the explorer`() = runTest {
        val h = Harness(this)
        try {
            val id = h.saveNas()
            h.knownHosts.trust(KnownHost("10.8.0.10", 22, h.engine.serverFingerprint, 1L))
            h.storeScope.advanceUntilIdle()
            val effects = h.record(h.hostsStore.effects)

            h.hostsStore.dispatch(HostsIntent.Connect(id, "/srv/conf.d"))
            h.storeScope.advanceUntilIdle()
            assertQuietConnect(effects, id, opensExplorer = true)

            h.manageSessions.disconnect(HostId(id))
            effects.clear()
            h.hostsStore.dispatch(HostsIntent.Connect(id, openExplorer = true))
            h.storeScope.advanceUntilIdle()
            assertQuietConnect(effects, id, opensExplorer = true)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Trusting a new host key connects without announcing it or leaving Servers`() = runTest {
        val h = Harness(this)
        try {
            val id = h.saveNas()
            h.storeScope.advanceUntilIdle()
            val effects = mutableListOf<HostsEffect>()
            val job = h.storeScope.launch { h.hostsStore.effects.collect { effects += it } }

            h.hostsStore.dispatch(HostsIntent.Connect(id))
            h.storeScope.advanceUntilIdle()
            assertNotNull(h.hostsStore.state.value.tofuPrompt)
            h.hostsStore.dispatch(HostsIntent.AcceptTofuAndConnect)
            h.storeScope.advanceUntilIdle()

            assertQuietConnect(effects, id, opensExplorer = false)
            assertEquals(HostCardStatus.Connected, h.card(id).status)
            job.cancel()
        } finally {
            h.close()
        }
    }

    @Test
    fun `A bookmark to a host with a new key asks to trust it and then still opens the explorer`() = runTest {
        val h = Harness(this)
        try {
            val id = h.saveNas()
            h.storeScope.advanceUntilIdle()
            val effects = h.record(h.hostsStore.effects)

            h.hostsStore.dispatch(HostsIntent.Connect(id, "/srv/conf.d"))
            h.storeScope.advanceUntilIdle()
            assertNotNull(h.hostsStore.state.value.tofuPrompt)
            assertTrue(effects.isEmpty(), "nothing happens until the key is trusted: $effects")

            h.hostsStore.dispatch(HostsIntent.AcceptTofuAndConnect)
            h.storeScope.advanceUntilIdle()

            assertQuietConnect(effects, id, opensExplorer = true)
            assertEquals("/srv/conf.d", h.browserStore.state.value.currentPath)
        } finally {
            h.close()
        }
    }

    @Test
    fun `The explorer's host picker offers a lost host to connect again, not as open`() = runTest {
        val h = connectedBrowser(this)
        try {
            val id = h.browserStore.state.value.activeHostId!!
            h.browserStore.dispatch(BrowserIntent.OpenHostPicker)
            assertTrue(h.browserStore.state.value.hostPicker!!.single { it.hostId == id }.isConnected)

            h.serverGoesDown()
            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()

            assertFalse(
                h.browserStore.state.value.hostPicker!!.single { it.hostId == id }.isConnected,
                "an open picker follows the loss",
            )
        } finally {
            h.close()
        }
    }

    /** A connected session on /srv (the host's initial path), with the folders the test needs. */
    private suspend fun connectedBrowser(testScope: TestScope, vararg folders: String): Harness {
        val h = Harness(testScope, extraFolders = folders.toList())
        val saved = (h.manageHosts.saveHost(
            SaveHostRequest(
                name = "nas",
                host = "10.8.0.10",
                port = 22,
                username = "ferox",
                auth = AuthInput.Password("linux-pass"),
                initialPath = "/srv",
            ),
        ) as sh.portus.domain.model.DomainResult.Success).value
        h.knownHosts.trust(KnownHost("10.8.0.10", 22, h.engine.serverFingerprint, 1L))
        h.storeScope.advanceUntilIdle()
        h.hostsStore.dispatch(HostsIntent.Connect(saved.id.value))
        h.storeScope.advanceUntilIdle()
        assertEquals("/srv", h.browserStore.state.value.currentPath)
        return h
    }

    /** The connected session's server stops answering and can not be reached again. */
    private fun Harness.serverGoesDown() {
        engine.lastSession!!.failNextWith = SftpError.Disconnected("connection reset")
        engine.reachable = false
    }

    @Test
    fun `A server that went down while the app was away - the card offers to reconnect, a toast says so, the explorer drops its folder`() = runTest {
        val h = connectedBrowser(this)
        try {
            val id = h.browserStore.state.value.activeHostId!!
            assertTrue(h.browserStore.state.value.items.isNotEmpty())
            val hostEffects = h.record(h.hostsStore.effects)
            val browserEffects = h.record(h.browserStore.effects)

            h.serverGoesDown()
            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()

            assertEquals(HostCardStatus.Lost, h.card(id).status, "the card offers to reconnect")
            assertEquals(listOf<HostsEffect>(HostsEffect.ShowMessage(UiMessage.ConnectionLost("nas"))), hostEffects)
            val browser = h.browserStore.state.value
            assertTrue(browser.link is SessionLinkUi.Lost, "the explorer knows: ${browser.link}")
            assertFalse(browser.canBrowse)
            assertTrue(browser.items.isEmpty(), "nothing stale is listed: ${browser.items.map { it.fullName }}")
            assertTrue(browser.breadcrumbs.isEmpty())
            assertTrue(browserEffects.none { it is BrowserEffect.ShowMessage }, "one toast is enough: $browserEffects")
        } finally {
            h.close()
        }
    }

    @Test
    fun `A tab closed while its server reconnects stays closed, with no word about how that went`() = runTest {
        val h = connectedBrowser(this)
        try {
            val id = h.browserStore.state.value.activeHostId!!
            h.serverGoesDown()
            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()
            val answer = CompletableDeferred<Unit>()
            h.engine.beforeAnswer = { answer.await() }
            h.hostsStore.dispatch(HostsIntent.Connect(id))
            h.storeScope.advanceUntilIdle()
            assertEquals(HostCardStatus.Connecting, h.card(id).status)
            val hostEffects = h.record(h.hostsStore.effects)

            h.browserStore.dispatch(BrowserIntent.CloseSessionTab(id))
            h.storeScope.advanceUntilIdle()
            answer.complete(Unit)
            h.storeScope.advanceUntilIdle()

            assertEquals(HostCardStatus.Closed, h.card(id).status)
            assertTrue(h.browserStore.state.value.tabs.isEmpty())
            assertEquals(emptyList<HostsEffect>(), hostEffects)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Reconnecting while lost reports why it failed, and once the server is back the explorer lists again`() = runTest {
        val h = connectedBrowser(this)
        try {
            val id = h.browserStore.state.value.activeHostId!!
            h.serverGoesDown()
            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()
            val hostEffects = h.record(h.hostsStore.effects)
            val browserEffects = h.record(h.browserStore.effects)

            h.hostsStore.dispatch(HostsIntent.Connect(id))
            h.storeScope.advanceUntilIdle()
            val message = (hostEffects.single() as HostsEffect.ShowMessage).message
            assertEquals(ErrorKind.UNREACHABLE, (message as UiMessage.ConnectionError).kind, "not a second loss: $hostEffects")
            assertEquals(HostCardStatus.Lost, h.card(id).status)

            h.engine.reachable = true
            hostEffects.clear()
            h.browserStore.dispatch(BrowserIntent.Reconnect)
            h.storeScope.advanceUntilIdle()
            assertEquals(listOf<BrowserEffect>(BrowserEffect.ConnectHost(id)), browserEffects)
            // What the app root does with ConnectHost.
            h.hostsStore.dispatch(HostsIntent.Connect(id, openExplorer = true))
            h.storeScope.advanceUntilIdle()

            assertQuietConnect(hostEffects, id, opensExplorer = true)
            assertEquals(HostCardStatus.Connected, h.card(id).status)
            assertEquals(SessionLinkUi.Connected, h.browserStore.state.value.link)
            assertTrue(h.browserStore.state.value.items.isNotEmpty(), "the folder is listed again")
        } finally {
            h.close()
        }
    }

    /** As if the app ran before and [id]'s session ended up [state] when it went away. */
    private fun Harness.leftLastTime(id: String, state: LastSessionState) {
        lastSessions.record.value = LastSession(HostId(id), state)
        storeScope.launch { hosts.updateLastConnected(HostId(id), 1L) }
        storeScope.advanceUntilIdle()
    }

    /** A saved, trusted nas that this run has not connected yet. */
    private suspend fun Harness.trustedNas(): String {
        val id = saveNas()
        knownHosts.trust(KnownHost("10.8.0.10", 22, engine.serverFingerprint, 1L))
        storeScope.advanceUntilIdle()
        return id
    }

    @Test
    fun `Entering the app brings back the server left connected, without moving or a word`() = runTest {
        val h = Harness(this)
        try {
            val id = h.trustedNas()
            h.leftLastTime(id, LastSessionState.OPEN)
            val effects = h.record(h.hostsStore.effects)

            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()

            assertEquals(HostCardStatus.Connected, h.card(id).status)
            assertLaunchConnectIsSilent(effects)
            assertEquals(id, h.browserStore.state.value.activeHostId, "the explorer has the session when you get there")
            assertEquals("/srv", h.browserStore.state.value.currentPath)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Entering the app retries a server that dropped without the user, quietly`() = runTest {
        val h = Harness(this)
        try {
            val id = h.trustedNas()
            h.leftLastTime(id, LastSessionState.DROPPED)
            val effects = h.record(h.hostsStore.effects)

            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()

            assertEquals(HostCardStatus.Connected, h.card(id).status)
            assertLaunchConnectIsSilent(effects)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A server the user disconnected stays disconnected on entering, and its card offers to reconnect`() = runTest {
        val h = Harness(this)
        try {
            val id = h.trustedNas()
            h.hostsStore.dispatch(HostsIntent.Connect(id))
            h.storeScope.advanceUntilIdle()
            h.hostsStore.dispatch(HostsIntent.Disconnect(id))
            h.storeScope.advanceUntilIdle()
            assertEquals(HostCardStatus.Closed, h.card(id).status, "the card says reconectar")

            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()
            assertEquals(0, h.hostsStore.state.value.activeSessionCount, "coming back to the app keeps it closed")
            assertEquals(HostCardStatus.Closed, h.card(id).status)
        } finally {
            h.close()
        }

        val relaunched = Harness(this)
        try {
            val id = relaunched.trustedNas()
            relaunched.leftLastTime(id, LastSessionState.CLOSED_BY_USER)

            relaunched.hostsStore.dispatch(HostsIntent.AppEntered)
            relaunched.storeScope.advanceUntilIdle()

            assertEquals(0, relaunched.hostsStore.state.value.activeSessionCount, "a new launch keeps it closed too")
            assertEquals(HostCardStatus.Closed, relaunched.card(id).status)

            relaunched.hostsStore.dispatch(HostsIntent.Connect(id))
            relaunched.storeScope.advanceUntilIdle()
            assertEquals(HostCardStatus.Connected, relaunched.card(id).status, "reconectar connects it again")
        } finally {
            relaunched.close()
        }
    }

    @Test
    fun `Only the last server connected offers to reconnect`() = runTest {
        val h = Harness(this)
        try {
            val nas = h.trustedNas()
            val vps = (h.manageHosts.saveHost(
                SaveHostRequest(name = "vps", host = "10.8.0.11", port = 22, username = "ferox", auth = AuthInput.Password("linux-pass")),
            ) as sh.portus.domain.model.DomainResult.Success).value.id.value
            h.knownHosts.trust(KnownHost("10.8.0.11", 22, h.engine.serverFingerprint, 1L))
            listOf(nas, vps).forEach {
                h.hostsStore.dispatch(HostsIntent.Connect(it))
                h.storeScope.advanceUntilIdle()
            }

            h.hostsStore.dispatch(HostsIntent.Disconnect(nas))
            h.storeScope.advanceUntilIdle()
            assertEquals(HostCardStatus.Idle, h.card(nas).status, "nas was not the last one: plain conectar")

            h.hostsStore.dispatch(HostsIntent.Disconnect(vps))
            h.storeScope.advanceUntilIdle()
            assertEquals(HostCardStatus.Closed, h.card(vps).status)
            assertEquals(HostCardStatus.Idle, h.card(nas).status)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Entering the app never connects a server that was never connected`() = runTest {
        val h = Harness(this)
        try {
            val id = h.trustedNas()

            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()

            assertEquals(0, h.hostsStore.state.value.activeSessionCount)
            assertEquals(HostCardStatus.Idle, h.card(id).status)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Bringing back a server that is down offers to reconnect, says so once and stays on Servers`() = runTest {
        val h = Harness(this)
        try {
            val id = h.trustedNas()
            h.leftLastTime(id, LastSessionState.OPEN)
            val effects = h.record(h.hostsStore.effects)

            h.engine.reachable = false
            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()

            assertEquals(listOf<HostsEffect>(HostsEffect.ShowMessage(UiMessage.ConnectionLost("nas"))), effects)
            assertEquals(HostCardStatus.Lost, h.card(id).status)
            assertTrue(h.browserStore.state.value.link is SessionLinkUi.Lost)
            assertTrue(h.browserStore.state.value.items.isEmpty())

            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()
            assertEquals(1, effects.size, "trying again on the next return is no news: $effects")
            assertEquals(HostCardStatus.Lost, h.card(id).status)
        } finally {
            h.close()
        }
    }

    @Test
    fun `A connection lost with the app open comes back by itself on return, once the server is up`() = runTest {
        val h = connectedBrowser(this)
        try {
            val id = h.browserStore.state.value.activeHostId!!
            h.serverGoesDown()
            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()
            assertEquals(HostCardStatus.Lost, h.card(id).status)
            val effects = h.record(h.hostsStore.effects)

            h.engine.reachable = true
            h.hostsStore.dispatch(HostsIntent.AppEntered)
            h.storeScope.advanceUntilIdle()

            assertEquals(HostCardStatus.Connected, h.card(id).status)
            assertLaunchConnectIsSilent(effects)
            assertEquals(SessionLinkUi.Connected, h.browserStore.state.value.link)
            assertEquals("/srv", h.browserStore.state.value.currentPath, "back in the folder it was in")
            assertTrue(h.browserStore.state.value.items.isNotEmpty())
        } finally {
            h.close()
        }
    }

    private fun Harness.openEditor(id: String) {
        hostsStore.dispatch(HostsIntent.OpenEditHost(id))
        storeScope.advanceUntilIdle()
    }

    @Test
    fun `Turning on copy on the server first checks that the connected server allows cp`() = runTest {
        val h = connectedBrowser(this)
        try {
            val id = h.browserStore.state.value.activeHostId!!
            h.engine.lastSession!!.shellCopyAllowed = true
            h.openEditor(id)
            assertFalse(h.hostsStore.state.value.editor!!.copyOnServer, "off by default")

            h.hostsStore.dispatch(HostsIntent.SetCopyOnServer(true))
            h.storeScope.advanceUntilIdle()
            assertTrue(h.hostsStore.state.value.editor!!.copyOnServer)

            h.hostsStore.dispatch(HostsIntent.SaveEditor(connectAfterSave = false))
            h.storeScope.advanceUntilIdle()
            assertTrue(h.manageHosts.getHost(HostId(id))!!.copyOnServer, "saved with the server")
        } finally {
            h.close()
        }
    }

    @Test
    fun `Copy on the server stays off without a connection to check with, and says so`() = runTest {
        val h = Harness(this)
        try {
            val id = h.saveNas()
            h.storeScope.advanceUntilIdle()
            h.openEditor(id)
            val effects = h.record(h.hostsStore.effects)

            h.hostsStore.dispatch(HostsIntent.SetCopyOnServer(true))
            h.storeScope.advanceUntilIdle()

            assertFalse(h.hostsStore.state.value.editor!!.copyOnServer)
            assertEquals(listOf<HostsEffect>(HostsEffect.ShowMessage(UiMessage.ServerCopyNeedsConnection("nas"))), effects)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Copy on the server stays off when the server does not let the account run cp, and says so`() = runTest {
        val h = connectedBrowser(this)
        try {
            val id = h.browserStore.state.value.activeHostId!!
            h.engine.lastSession!!.shellCopyAllowed = false
            h.openEditor(id)
            val effects = h.record(h.hostsStore.effects)

            h.hostsStore.dispatch(HostsIntent.SetCopyOnServer(true))
            h.storeScope.advanceUntilIdle()

            assertFalse(h.hostsStore.state.value.editor!!.copyOnServer)
            assertEquals(listOf<HostsEffect>(HostsEffect.ShowMessage(UiMessage.ServerCopyNotAllowed("nas"))), effects)
        } finally {
            h.close()
        }
    }

    @Test
    fun `When cp fails on paste the copy goes through the phone, it says so and the setting turns off`() = runTest {
        val h = connectedBrowser(this, "/srv/backup")
        try {
            val id = h.browserStore.state.value.activeHostId!!
            h.hosts.upsert(h.hosts.getById(HostId(id))!!.copy(copyOnServer = true))
            h.engine.lastSession!!.shellCopyAllowed = false
            val effects = h.record(h.browserStore.effects)

            h.browserStore.dispatch(BrowserIntent.StageClipboard(listOf("/srv/nginx.conf"), ClipboardMode.COPY))
            h.go(BrowserIntent.ClickItem("/srv/backup"))
            h.browserStore.dispatch(BrowserIntent.PasteClipboard)
            h.storeScope.advanceUntilIdle()

            assertTrue(RemotePath.of("/srv/backup/nginx.conf") in h.engine.lastSession!!.nodes, "copied anyway")
            assertTrue(BrowserEffect.ShowMessage(UiMessage.ServerCopyTurnedOff("nas")) in effects, "says so: $effects")
            assertFalse(h.manageHosts.getHost(HostId(id))!!.copyOnServer)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Archivo vacio asks for a name, creates the empty file here and refuses a name that is taken`() = runTest {
        val h = connectedBrowser(this)
        try {
            val effects = h.record(h.browserStore.effects)
            h.browserStore.dispatch(BrowserIntent.OpenCreateFile)
            assertEquals(BrowserDialogUi.CreateFile(), h.browserStore.state.value.dialog)

            h.browserStore.dispatch(BrowserIntent.UpdateDialogInput("notas.txt"))
            h.browserStore.dispatch(BrowserIntent.ConfirmDialog)
            h.storeScope.advanceUntilIdle()

            assertNull(h.browserStore.state.value.dialog)
            assertEquals(BrowserEffect.ShowMessage(UiMessage.FileCreated("notas.txt")), effects.last())
            val made = h.browserStore.state.value.items.single { it.fullName == "notas.txt" }
            assertFalse(made.isDirectory, "a file, listed after the refresh")

            h.browserStore.dispatch(BrowserIntent.OpenCreateFile)
            h.browserStore.dispatch(BrowserIntent.UpdateDialogInput("nginx.conf"))
            h.browserStore.dispatch(BrowserIntent.ConfirmDialog)
            h.storeScope.advanceUntilIdle()
            val refused = UiMessage.ValidationError(ValidationReason.NAME_TAKEN)
            assertEquals(BrowserDialogUi.CreateFile("nginx.conf", error = refused), h.browserStore.state.value.dialog)
            assertEquals(1, effects.size, "told in the dialog, not in a toast: $effects")
        } finally {
            h.close()
        }
    }

    @Test
    fun `A name the server refuses leaves its dialog open with what was typed and why`() = runTest {
        val h = connectedBrowser(this)
        try {
            val taken = UiMessage.ValidationError(ValidationReason.NAME_TAKEN)
            fun dialog() = h.browserStore.state.value.dialog
            fun submit(name: String) {
                h.browserStore.dispatch(BrowserIntent.UpdateDialogInput(name))
                h.browserStore.dispatch(BrowserIntent.ConfirmDialog)
                h.storeScope.advanceUntilIdle()
            }

            h.browserStore.dispatch(BrowserIntent.OpenRename("/srv/nginx.conf"))
            submit("conf.d")
            assertEquals(BrowserDialogUi.Rename("/srv/nginx.conf", "nginx.conf", "conf.d", error = taken), dialog())
            assertEquals(setOf("nginx.conf", "conf.d", ".env"), h.browserStore.state.value.items.map { it.fullName }.toSet())
            submit("a/b")
            assertEquals(UiMessage.ValidationError(ValidationReason.INVALID_NAME), (dialog() as BrowserDialogUi.Rename).error)
            h.browserStore.dispatch(BrowserIntent.UpdateDialogInput("site.conf"))
            assertNull((dialog() as BrowserDialogUi.Rename).error, "typing takes the error away")
            submit("site.conf")
            assertNull(dialog())
            assertEquals(setOf("site.conf", "conf.d", ".env"), h.browserStore.state.value.items.map { it.fullName }.toSet())

            h.browserStore.dispatch(BrowserIntent.OpenCreateFolder)
            submit("conf.d")
            assertEquals(BrowserDialogUi.CreateFolder("conf.d", error = taken), dialog())
            h.engine.lastSession!!.failNextWith = SftpError.PermissionDenied(RemotePath.of("/srv/logs"))
            submit("logs")
            val denied = UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "logs")
            assertEquals(BrowserDialogUi.CreateFolder("logs", error = denied), dialog(), "any failure keeps the text")
        } finally {
            h.close()
        }
    }

    @Test
    fun `While a name is being sent it is not sent again, and closing the dialog does not lose the answer`() = runTest {
        val h = connectedBrowser(this)
        try {
            val effects = h.record(h.browserStore.effects)
            h.browserStore.dispatch(BrowserIntent.OpenCreateFolder)
            h.browserStore.dispatch(BrowserIntent.UpdateDialogInput("logs"))
            repeat(2) { h.browserStore.dispatch(BrowserIntent.ConfirmDialog) }
            assertEquals(BrowserDialogUi.CreateFolder("logs", isSending = true), h.browserStore.state.value.dialog)
            h.storeScope.advanceUntilIdle()
            assertNull(h.browserStore.state.value.dialog)
            assertEquals(listOf<BrowserEffect>(BrowserEffect.ShowMessage(UiMessage.FolderCreated("logs"))), effects)

            h.browserStore.dispatch(BrowserIntent.OpenCreateFolder)
            h.browserStore.dispatch(BrowserIntent.UpdateDialogInput("logs"))
            h.browserStore.dispatch(BrowserIntent.ConfirmDialog)
            h.browserStore.dispatch(BrowserIntent.DismissDialog)
            // The one opened meanwhile waits for its own answer, not for the first one's.
            h.browserStore.dispatch(BrowserIntent.OpenCreateFile)
            h.browserStore.dispatch(BrowserIntent.UpdateDialogInput("notas.txt"))
            h.browserStore.dispatch(BrowserIntent.ConfirmDialog)
            h.storeScope.advanceUntilIdle()
            assertNull(h.browserStore.state.value.dialog)
            val taken = UiMessage.ValidationError(ValidationReason.NAME_TAKEN)
            assertEquals(
                setOf<BrowserEffect>(BrowserEffect.ShowMessage(taken), BrowserEffect.ShowMessage(UiMessage.FileCreated("notas.txt"))),
                effects.drop(1).toSet(),
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun `The plus bar opens over the dock and closes once it has started something`() = runTest {
        val h = connectedBrowser(this)
        try {
            fun open(): Boolean {
                h.browserStore.dispatch(BrowserIntent.OpenAddBar)
                return h.browserStore.state.value.addBarOpen
            }
            assertFalse(h.browserStore.state.value.addBarOpen, "closed to begin with")

            assertTrue(open())
            h.browserStore.dispatch(BrowserIntent.CloseAddBar)
            assertFalse(h.browserStore.state.value.addBarOpen, "the × closes it")

            assertTrue(open())
            h.browserStore.dispatch(BrowserIntent.OpenCreateFolder)
            assertFalse(h.browserStore.state.value.addBarOpen, "Carpeta closes it")
            h.browserStore.dispatch(BrowserIntent.DismissDialog)

            assertTrue(open())
            h.browserStore.dispatch(BrowserIntent.OpenCreateFile)
            assertFalse(h.browserStore.state.value.addBarOpen, "Archivo vacío closes it")
            h.browserStore.dispatch(BrowserIntent.DismissDialog)

            assertTrue(open())
            h.browserStore.dispatch(BrowserIntent.LongPressItem("/srv/nginx.conf"))
            assertTrue(h.browserStore.state.value.selectionMode)
            assertFalse(h.browserStore.state.value.addBarOpen, "selecting takes the dock")
        } finally {
            h.close()
        }
    }

    @Test
    fun `The plus bar does not open without a folder to add to`() = runTest {
        val h = Harness(this)
        try {
            h.storeScope.advanceUntilIdle()
            h.browserStore.dispatch(BrowserIntent.OpenAddBar)
            assertFalse(h.browserStore.state.value.addBarOpen)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Pegar opens a sheet with what will be pasted, how much, and where to`() = runTest {
        val h = connectedBrowser(this, "/srv/backup")
        try {
            h.browserStore.dispatch(BrowserIntent.StageClipboard(listOf("/srv/nginx.conf", "/srv/conf.d"), ClipboardMode.COPY))
            h.go(BrowserIntent.ClickItem("/srv/backup"))
            h.browserStore.dispatch(BrowserIntent.OpenAddBar)

            h.browserStore.dispatch(BrowserIntent.OpenPasteSheet)

            assertFalse(h.browserStore.state.value.addBarOpen, "the bar gives way to the sheet")
            assertEquals(
                PasteSheetUi(
                    isMove = false,
                    count = 2,
                    destination = "nas:/srv/backup",
                    names = "nginx.conf · conf.d",
                    total = "${ByteSizeFormatter.format(3400)} + 1 carpeta",
                ),
                h.browserStore.state.value.pasteSheet,
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun `From the sheet, Pegar aqui pastes, the cross keeps what was copied and Descartar empties it`() = runTest {
        val h = connectedBrowser(this, "/srv/backup")
        try {
            h.browserStore.dispatch(BrowserIntent.StageClipboard(listOf("/srv/nginx.conf"), ClipboardMode.MOVE))
            h.go(BrowserIntent.ClickItem("/srv/backup"))

            h.browserStore.dispatch(BrowserIntent.OpenPasteSheet)
            assertTrue(h.browserStore.state.value.pasteSheet!!.isMove)
            h.browserStore.dispatch(BrowserIntent.DismissPasteSheet)
            assertNull(h.browserStore.state.value.pasteSheet)
            assertTrue(h.browserStore.state.value.clipboard != null, "× keeps it for another folder")

            h.browserStore.dispatch(BrowserIntent.OpenPasteSheet)
            assertTrue(h.browserStore.state.value.pasteSheet != null)
            h.browserStore.dispatch(BrowserIntent.PasteClipboard)
            h.storeScope.advanceUntilIdle()
            assertNull(h.browserStore.state.value.pasteSheet)
            assertNull(h.browserStore.state.value.clipboard)
            assertTrue(h.browserStore.state.value.items.any { it.fullName == "nginx.conf" }, "moved here")

            h.browserStore.dispatch(BrowserIntent.StageClipboard(listOf("/srv/backup/nginx.conf"), ClipboardMode.COPY))
            h.browserStore.dispatch(BrowserIntent.OpenPasteSheet)
            assertTrue(h.browserStore.state.value.pasteSheet != null)
            h.browserStore.dispatch(BrowserIntent.CancelClipboard)
            assertNull(h.browserStore.state.value.pasteSheet)
            assertNull(h.browserStore.state.value.clipboard, "Descartar empties it")
        } finally {
            h.close()
        }
    }

    @Test
    fun `With nothing to paste here, Pegar opens nothing`() = runTest {
        val h = connectedBrowser(this)
        try {
            h.browserStore.dispatch(BrowserIntent.OpenPasteSheet)
            assertNull(h.browserStore.state.value.pasteSheet)
        } finally {
            h.close()
        }
    }

    @Test
    fun `The sheet totals files by size and counts folders apart`() {
        fun total(vararg items: ClipItemUi) = pasteSheetOf(ClipboardUi("h", items.map { "/x/${it.name}" }, ClipboardMode.COPY, items.toList()), "nas", "/srv").total
        assertEquals(ByteSizeFormatter.format(3_000), total(ClipItemUi("a", 1_000, false), ClipItemUi("b", 2_000, false)))
        assertEquals("2 carpetas", total(ClipItemUi("a", 4_096, true), ClipItemUi("b", 4_096, true)))
        assertEquals("${ByteSizeFormatter.format(1_000)} + 1 carpeta", total(ClipItemUi("a", 1_000, false), ClipItemUi("d", 4_096, true)))
        assertEquals(ByteSizeFormatter.format(0), total(ClipItemUi("a", -1, false)), "an unknown size counts as nothing")
    }

    private fun Harness.go(intent: BrowserIntent): String {
        browserStore.dispatch(intent)
        storeScope.advanceUntilIdle()
        return browserStore.state.value.currentPath
    }

    @Test
    fun `System back walks the visited folders and stops at the folder the session started in`() = runTest {
        val h = connectedBrowser(this, "/srv/x", "/srv/x/y", "/srv/x/y/z")
        try {
            assertFalse(h.browserStore.state.value.canNavigateBack, "nothing to go back to at the initial path")
            h.go(BrowserIntent.ClickItem("/srv/x"))
            h.go(BrowserIntent.ClickItem("/srv/x/y"))
            assertEquals("/srv/x/y/z", h.go(BrowserIntent.ClickItem("/srv/x/y/z")))

            assertEquals("/srv/x/y", h.go(BrowserIntent.NavigateBack))
            assertEquals("/srv/x", h.go(BrowserIntent.NavigateBack))
            assertEquals("/srv", h.go(BrowserIntent.NavigateBack))
            assertFalse(h.browserStore.state.value.canNavigateBack)

            assertEquals("/srv", h.go(BrowserIntent.NavigateBack), "back never climbs above where the session started")
        } finally {
            h.close()
        }
    }

    @Test
    fun `System back retraces every visit, even to a folder seen twice`() = runTest {
        val h = connectedBrowser(this, "/srv/x", "/srv/y")
        try {
            h.go(BrowserIntent.ClickItem("/srv/x"))
            h.go(BrowserIntent.NavigateToPath("/srv/y"))
            assertEquals("/srv/x", h.go(BrowserIntent.NavigateToPath("/srv/x")))

            assertEquals("/srv/y", h.go(BrowserIntent.NavigateBack))
            assertEquals("/srv/x", h.go(BrowserIntent.NavigateBack))
            assertEquals("/srv", h.go(BrowserIntent.NavigateBack))
            assertFalse(h.browserStore.state.value.canNavigateBack)
        } finally {
            h.close()
        }
    }

    @Test
    fun `Up climbs to the parent folder, not the last visited one, until the root stops it`() = runTest {
        val h = connectedBrowser(this, "/srv/x", "/srv/x/y", "/srv/x/y/z")
        try {
            h.go(BrowserIntent.NavigateToPath("/srv/x/y/z"))
            assertEquals("/srv/x/y", h.go(BrowserIntent.NavigateUp))
            assertEquals("/srv/x", h.go(BrowserIntent.NavigateUp))
            assertEquals("/srv", h.go(BrowserIntent.NavigateUp))
            assertTrue(h.browserStore.state.value.canNavigateUp)
            assertEquals("/", h.go(BrowserIntent.NavigateUp), "up goes above the initial path too")

            assertFalse(h.browserStore.state.value.canNavigateUp, "nothing above the root")
            assertEquals("/", h.go(BrowserIntent.NavigateUp))

            // Climbing is a visit like any other: system back returns to where up was pressed.
            assertEquals("/srv", h.go(BrowserIntent.NavigateBack))
        } finally {
            h.close()
        }
    }

    @Test
    fun `A folder that fails to open leaves no step to go back to`() = runTest {
        val h = connectedBrowser(this)
        try {
            assertEquals("/srv", h.go(BrowserIntent.NavigateToPath("/srv/missing")))
            assertFalse(h.browserStore.state.value.canNavigateBack, "the user never left /srv")
        } finally {
            h.close()
        }
    }

    @Test
    fun `A name ending in a space is opened, copied, renamed and deleted as it is, never its trimmed neighbour`() = runTest {
        val h = connectedBrowser(this, "/srv/notas", "/srv/notas ", "/srv/notas /dentro", "/srv/solo ")
        fun shown() = h.browserStore.state.value.items.map { it.path }.filter { "notas" in it || "solo" in it }.toSet()
        try {
            val effects = mutableListOf<BrowserEffect>()
            val job = h.storeScope.launch { h.browserStore.effects.collect { effects += it } }
            assertEquals("/srv/notas ", h.go(BrowserIntent.ClickItem("/srv/notas ")))
            assertEquals(listOf("/srv/notas /dentro"), h.browserStore.state.value.items.map { it.path })
            h.go(BrowserIntent.NavigateUp)

            h.go(BrowserIntent.CopyPath("/srv/notas "))
            assertTrue(BrowserEffect.CopyToClipboard("Ruta", "/srv/notas ") in effects, "the raw path: $effects")

            h.go(BrowserIntent.OpenRename("/srv/solo "))
            h.go(BrowserIntent.ConfirmDialog)
            assertEquals(setOf("/srv/notas", "/srv/notas ", "/srv/solo "), shown(), "a name left as it was is no rename")

            h.go(BrowserIntent.OpenRename("/srv/notas "))
            h.go(BrowserIntent.UpdateDialogInput(" apuntes de notas "))
            h.go(BrowserIntent.ConfirmDialog)
            assertEquals(setOf("/srv/notas", "/srv/apuntes de notas", "/srv/solo "), shown(), "what is typed is trimmed")

            h.go(BrowserIntent.OpenDeleteConfirm(listOf("/srv/solo ")))
            h.go(BrowserIntent.ConfirmDialog)
            assertEquals(setOf("/srv/notas", "/srv/apuntes de notas"), shown())
            job.cancel()
        } finally {
            h.close()
        }
    }

    @Test
    fun `A file path typed in Ir a ruta is refused instead of opened as a folder`() = runTest {
        val h = connectedBrowser(this)
        try {
            val effects = mutableListOf<BrowserEffect>()
            val job = h.storeScope.launch { h.browserStore.effects.collect { effects += it } }
            h.go(BrowserIntent.OpenEditPath)
            h.go(BrowserIntent.UpdateDialogInput("/srv/nginx.conf"))

            assertEquals("/srv", h.go(BrowserIntent.ConfirmDialog), "the explorer stays in the folder it was in")
            assertEquals(
                BrowserEffect.ShowMessage(UiMessage.ConnectionError(ErrorKind.NOT_A_DIRECTORY, "nginx.conf")),
                effects.last(),
            )
            val state = h.browserStore.state.value
            assertFalse(state.canNavigateBack, "a refused path is not a visit")
            assertTrue(state.items.any { it.path == "/srv/nginx.conf" }, "the listing is still /srv's: ${state.items}")
            job.cancel()
        } finally {
            h.close()
        }
    }

    @Test
    fun `Downloading a folder queues one zip and, light as it is, only says so once it is saved`() = runTest {
        val h = connectedBrowser(this)
        try {
            val effects = mutableListOf<BrowserEffect>()
            val job = h.storeScope.launch { h.browserStore.effects.collect { effects += it } }
            h.go(BrowserIntent.DownloadPaths(listOf("/srv/conf.d", "/srv/nginx.conf")))

            assertEquals(
                listOf(BrowserEffect.ShowMessage(UiMessage.TransfersFinished(isUpload = false, done = 2, failed = 0, destination = "Descargas/Portus"))),
                effects.filterIsInstance<BrowserEffect.ShowMessage>(),
            )
            val names = h.transfersStore.state.value.items.map { it.fileName }
            assertEquals(setOf("conf.d.zip", "nginx.conf"), names.toSet())
            assertTrue(h.localFiles.downloadedFiles.containsKey("conf.d.zip"), "the archive lands in Downloads")
            job.cancel()
        } finally {
            h.close()
        }
    }
}
