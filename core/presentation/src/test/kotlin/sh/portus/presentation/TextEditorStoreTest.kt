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
import sh.portus.domain.contract.FakeLocalSourceGateway
import sh.portus.domain.contract.FakeNetworkMonitor
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.EditRemoteTextService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManageSessionsService
import sh.portus.domain.service.PreviewRemoteFileService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.viewer.EditorPromptUi
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerEffect
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.presentation.viewer.ViewerStore

@OptIn(ExperimentalCoroutinesApi::class)
class TextEditorStoreTest {

    private class Harness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem().apply { posixRename = true }
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val prefs = FakePreferencesRepository()
        val vault = FakeSecretVault()
        val clock = FakeClock(1_700_000_000_000L)
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = { FakeSftpSession(homePath = RemotePath.of("/srv"), fs = fs) },
        )
        val coordinator = SessionCoordinator(
            engine, hosts, knownHosts, vault, clock, TestDispatcherProvider(dispatcher), FakeLastSessionStore(),
        )
        val manageHosts = ManageHostsService(hosts, bookmarks, vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)
        val transfers = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = FakeLocalFileGateway(),
            clock = clock,
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = TestDispatcherProvider(dispatcher),
            managerScope = scope,
            localSourceGateway = FakeLocalSourceGateway(),
            preferences = prefs,
        )
        val viewer = ViewerStore(
            PreviewRemoteFileService(coordinator),
            EditRemoteTextService(coordinator),
            transfers,
            TestDispatcherProvider(dispatcher),
            scope,
            FakeNetworkMonitor(),
        )
        val viewerEffects = mutableListOf<ViewerEffect>()

        init {
            scope.launch { viewer.effects.collect { viewerEffects += it } }
        }

        suspend fun connect(): String {
            val saved = manageHosts.saveHost(
                SaveHostRequest(name = "nas", host = "192.0.2.5", username = "ferox", auth = AuthInput.Password("pw"), initialPath = "/srv"),
            )
            val id = (saved as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.5", 22, engine.serverFingerprint, 1L))
            manageSessions.connect(id)
            scope.advanceUntilIdle()
            return id.value
        }

        fun text() = viewer.state.value.content as ViewerContentUi.Text
        fun editor() = text().editor!!
        fun onServer(path: RemotePath) = fs.contents[path]?.decodeToString()
        fun messages() = viewerEffects.filterIsInstance<ViewerEffect.ShowMessage>().map { it.message }

        fun send(vararg intents: ViewerIntent) {
            for (intent in intents) {
                viewer.dispatch(intent)
                scope.advanceUntilIdle()
            }
        }

        suspend fun open(name: String, text: String) {
            val hostId = connect()
            fs.putFile(RemotePath.of("/srv/$name"), text.toByteArray())
            send(ViewerIntent.OpenText(hostId, "/srv/$name", name, text.length.toLong()))
        }
    }

    private val config = RemotePath.of("/srv/app.conf")

    /** The scope outlives the test unless cancelled: the stores collect for ever. */
    private fun withHarness(block: suspend (Harness) -> Unit) = runTest {
        val h = Harness(this)
        try {
            block(h)
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `a saved text is what the viewer shows, and can be edited again`() = withHarness { h ->
        h.open("app.conf", "port=80\nname=nas\n")
        h.send(ViewerIntent.ToggleSearch, ViewerIntent.Edit(fromLine = 1))
        assertEquals("port=80\nname=nas\n", h.editor().draft)
        assertEquals("port=80\n".length, h.editor().cursor, "at the line being read")
        assertFalse(h.text().searchOpen)

        h.send(ViewerIntent.UpdateDraft("port=443\nname=nas\n", 8), ViewerIntent.SaveDraft())
        assertNull(h.text().editor)
        assertEquals(listOf("port=443", "name=nas"), h.text().lines.map { it.text })
        assertEquals("18 B", h.text().sizeLabel)
        assertTrue(ViewerEffect.FileSaved("app.conf") in h.viewerEffects)

        h.send(ViewerIntent.Edit(0), ViewerIntent.UpdateDraft("port=1\n", 0), ViewerIntent.SaveDraft())
        assertNull(h.text().editor, "our own save is not a conflict")
        assertEquals("port=1\n", h.onServer(config))
    }

    @Test
    fun `the cursor goes to the line of the file, whatever its pieces and tabs`() = withHarness { h ->
        val long = "x".repeat(4_500)
        h.open("app.conf", "\ta=1\n$long\nlast")
        assertEquals(5, h.text().lines.size)
        h.send(ViewerIntent.Edit(fromLine = 3))
        assertEquals("\ta=1\n".length, h.editor().cursor, "the start of the long line")
        h.send(ViewerIntent.LeaveEditor, ViewerIntent.Edit(fromLine = 4))
        assertEquals("\ta=1\n$long\n".length, h.editor().cursor)
    }

    @Test
    fun `a file the server does not let change tells why, and is not opened to edit`() = withHarness { h ->
        h.open("app.conf", "port=80\n")
        h.fs.nodes[config] = (h.fs.nodes[config] as RemoteNode.File).copy(permissions = PosixPermissions.fromOctal("444")!!)
        assertTrue(h.text().canEdit, "nobody knows until asked")
        h.send(ViewerIntent.Edit(0))
        assertNull(h.text().editor)
        assertFalse(h.text().isOpeningEditor)
        assertEquals(listOf<UiMessage>(UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, "app.conf")), h.messages())

        h.open("broken.txt", "a\r\nb\n")
        assertFalse(h.text().canEdit)
        h.send(ViewerIntent.Edit(0))
        assertNull(h.text().editor)
    }

    @Test
    fun `leaving asks only when there is something to lose`() = withHarness { h ->
        h.open("app.conf", "port=80\n")
        h.send(ViewerIntent.Edit(0), ViewerIntent.LeaveEditor)
        assertNull(h.text().editor)

        h.send(ViewerIntent.Edit(0), ViewerIntent.UpdateDraft("port=443\n", 0), ViewerIntent.LeaveEditor)
        assertEquals(EditorPromptUi.UnsavedChanges, h.editor().prompt)
        h.send(ViewerIntent.KeepEditing)
        assertNull(h.editor().prompt)
        h.send(ViewerIntent.Close) // Something shared from another app closes the viewer.
        assertEquals("port=443\n" to EditorPromptUi.UnsavedChanges, h.editor().draft to h.editor().prompt)
        h.send(ViewerIntent.DiscardDraft)
        assertNull(h.text().editor)
        assertEquals("port=80\n", h.onServer(config))

        h.send(ViewerIntent.Edit(0), ViewerIntent.Close)
        assertNull(h.viewer.state.value.content)
    }

    @Test
    fun `a file changed on the server is only replaced when told to`() = withHarness { h ->
        h.open("app.conf", "port=80\n")
        h.send(ViewerIntent.Edit(0), ViewerIntent.UpdateDraft("port=443\n", 0))
        h.fs.putFile(config, "port=8080 # theirs\n".toByteArray(), modifiedAtEpochMillis = 7_000L)
        repeat(2) {
            h.send(ViewerIntent.SaveDraft())
            assertEquals(EditorPromptUi.RemoteConflict("19 B", 7_000L), h.editor().prompt)
            assertEquals("port=8080 # theirs\n", h.onServer(config))
            h.send(ViewerIntent.KeepEditing)
            assertEquals("port=443\n", h.editor().draft)
        }
        h.send(ViewerIntent.SaveDraft(replace = true))
        assertNull(h.text().editor)
        assertEquals("port=443\n", h.onServer(config))
    }

    @Test
    fun `a save that fails keeps the text and says why, and works once connected again`() = withHarness { h ->
        h.open("app.conf", "port=80\n")
        h.send(ViewerIntent.Edit(0), ViewerIntent.UpdateDraft("port=443\n", 4))
        h.engine.reachable = false
        h.engine.lastSession!!.close()
        h.send(ViewerIntent.SaveDraft())
        assertEquals("port=443\n" to 4, h.editor().draft to h.editor().cursor)
        assertFalse(h.editor().isSaving)
        assertNotNull(h.editor().saveError)

        h.engine.reachable = true
        h.send(ViewerIntent.SaveDraft())
        assertEquals("port=443\n", h.onServer(config))
        assertNull(h.text().editor)

        h.engine.reachable = false
        h.engine.lastSession!!.close()
        h.send(ViewerIntent.Reload)
        assertFalse(h.text().canEdit, "there is no text on screen to edit")
    }

    @Test
    fun `while it saves, saving again, leaving and discarding wait`() = withHarness { h ->
        h.open("app.conf", "port=80\n")
        val slow = CompletableDeferred<Unit>()
        h.fs.chunkGate = { _, _ -> slow.await() }
        h.send(ViewerIntent.Edit(0), ViewerIntent.UpdateDraft("port=443\n", 0), ViewerIntent.SaveDraft())
        h.send(ViewerIntent.SaveDraft(), ViewerIntent.LeaveEditor, ViewerIntent.DiscardDraft, ViewerIntent.Close)
        assertTrue(h.editor().isSaving)
        assertNull(h.editor().prompt)
        slow.complete(Unit)
        h.scope.advanceUntilIdle()
        assertNull(h.text().editor)
        assertEquals(1, h.viewerEffects.count { it is ViewerEffect.FileSaved })
        assertEquals("port=443\n", h.onServer(config))
    }
}
