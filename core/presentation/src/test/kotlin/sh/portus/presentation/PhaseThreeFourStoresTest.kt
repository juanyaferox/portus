package sh.portus.presentation

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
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
import sh.portus.domain.contract.FakeThumbnailStore
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LockGracePeriod
import sh.portus.domain.model.PreviewClassifier
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.outbound.AlwaysOnlineNetworkMonitor
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.EditRemoteTextService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManagePreferencesService
import sh.portus.domain.service.ManageSessionsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.PreviewRemoteFileService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.ThumbnailService
import sh.portus.domain.service.TransferRemoteFileService
import sh.portus.presentation.browser.BrowserDialogUi
import sh.portus.presentation.browser.BrowserEffect
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserStore
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.browser.FolderSizeUi
import sh.portus.presentation.browser.PasteSheetUi
import sh.portus.presentation.browser.SelectionThumbnails
import sh.portus.presentation.browser.ViewerRequest
import sh.portus.presentation.common.AccentVariant
import sh.portus.presentation.common.DensityVariant
import sh.portus.presentation.common.ThemeVariant
import sh.portus.presentation.common.ThumbnailPolicy
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.SortLabel
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.lock.LockIntent
import sh.portus.presentation.lock.LockStore
import sh.portus.presentation.settings.SettingsIntent
import sh.portus.presentation.settings.SettingsStore
import sh.portus.presentation.transfers.ConflictChoice
import sh.portus.presentation.transfers.NoRoomUi
import sh.portus.presentation.transfers.TransferStatusUi
import sh.portus.presentation.transfers.TransfersEffect
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersStore
import sh.portus.presentation.viewer.MediaKind
import sh.portus.presentation.viewer.SyntaxHighlighter
import sh.portus.presentation.viewer.SyntaxLanguage
import sh.portus.presentation.viewer.TextMatchUi
import sh.portus.presentation.viewer.TokenKind
import sh.portus.presentation.viewer.ViewerContentUi
import sh.portus.presentation.viewer.ViewerEffect
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.presentation.viewer.ViewerPhoto
import sh.portus.presentation.viewer.ViewerStore
import sh.portus.presentation.viewer.ViewerWindow

@OptIn(ExperimentalCoroutinesApi::class)
class PhaseThreeFourStoresTest {

    private class Harness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem()
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val prefs = FakePreferencesRepository()
        val vault = FakeSecretVault()
        val localFiles = FakeLocalFileGateway()
        val sources = FakeLocalSourceGateway()
        val clock = FakeClock(1_000_000L)
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = { FakeSftpSession(homePath = RemotePath.of("/srv"), fs = fs) },
        )
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, clock, TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        val manageHosts = ManageHostsService(hosts, bookmarks, vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)
        val transfers = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = localFiles,
            clock = clock,
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = TestDispatcherProvider(dispatcher),
            managerScope = scope,
            localSourceGateway = sources,
            preferences = prefs,
        )
        val managePrefs = ManagePreferencesService(prefs, knownHosts)
        val thumbStore = FakeThumbnailStore()
        val thumbnails = ThumbnailService(
            coordinator = coordinator,
            store = thumbStore,
            networkMonitor = AlwaysOnlineNetworkMonitor,
            preferences = prefs,
            dispatchers = TestDispatcherProvider(dispatcher),
            scope = scope,
        )
        val browser = BrowserStore(
            manageSessions, manageHosts, BrowseRemoteService(coordinator), MutateRemoteNodeService(coordinator, hosts, transfers.tasks),
            transfers, managePrefs, scope, thumbnails,
        )
        val transfersStore = TransfersStore(transfers, managePrefs, scope)
        val network = FakeNetworkMonitor()
        /** Runs only when told to, so that a test sees what the viewer leaves for it. */
        val computing = ArrayDeque<Runnable>()
        val viewer = ViewerStore(
            PreviewRemoteFileService(coordinator),
            EditRemoteTextService(coordinator),
            transfers,
            object : DispatcherProvider {
                override val io = dispatcher
                override val default = object : CoroutineDispatcher() {
                    override fun dispatch(context: CoroutineContext, block: Runnable) {
                        computing += block
                    }
                }
            },
            scope,
            network,
        )
        val lock = LockStore(managePrefs, clock, scope)
        val settings = SettingsStore(managePrefs, scope)

        val browserEffects = mutableListOf<BrowserEffect>()
        val transferEffects = mutableListOf<TransfersEffect>()
        val viewerEffects = mutableListOf<ViewerEffect>()

        fun transferMessages() = transferEffects.mapNotNull { (it as? TransfersEffect.ShowMessage)?.message }
        fun browserMessages() = browserEffects.mapNotNull { (it as? BrowserEffect.ShowMessage)?.message }

        init {
            fs.nodes[RemotePath.of("/srv/conf.d")] = FakeSftpSession.dirNode(RemotePath.of("/srv/conf.d"))
            fs.putFile(RemotePath.of("/srv/nginx.conf"), "server {\n  listen 80;\n}\n".toByteArray())
            fs.putFile(RemotePath.of("/srv/photo.png"), ByteArray(4096) { 7 })
            fs.putFile(RemotePath.of("/srv/report.pdf"), ByteArray(2048) { 1 })
            fs.putFile(RemotePath.of("/srv/backup.tar.gz"), ByteArray(1024) { 3 })
            scope.launch { browser.effects.collect { browserEffects += it } }
            scope.launch { transfersStore.effects.collect { transferEffects += it } }
            scope.launch { viewer.effects.collect { viewerEffects += it } }
        }

        fun settleViewer() {
            scope.advanceUntilIdle()
            while (computing.isNotEmpty()) {
                computing.removeFirst().run()
                scope.advanceUntilIdle()
            }
        }

        /** Opens the first of three photos; [started] gets every file whose bytes the server is asked for. */
        suspend fun openFirstOfThreePhotos(started: MutableList<String>, slow: Set<String> = emptySet()) {
            for (name in listOf("a.jpg", "b.jpg", "c.jpg")) fs.putFile(RemotePath.of("/srv/fotos/$name"), ByteArray(300) { 7 })
            fs.nodes[RemotePath.of("/srv/fotos")] = FakeSftpSession.dirNode(RemotePath.of("/srv/fotos"))
            val hostId = connect()
            fs.chunkGate = { path, sent ->
                if (sent == 0L) started += path.name
                if (path.name in slow) awaitCancellation()
            }
            val photos = listOf("a.jpg", "b.jpg", "c.jpg").map { ViewerPhoto("/srv/fotos/$it", it, 300L) }
            viewer.dispatch(ViewerIntent.OpenImage(hostId, "/srv/fotos/a.jpg", "a.jpg", 300L, photos))
            scope.advanceUntilIdle()
        }

        fun shownPhoto() = viewer.state.value.content as ViewerContentUi.Media
        fun viewerText() = viewer.state.value.content as ViewerContentUi.Text
        fun scrolls() = viewerEffects.filterIsInstance<ViewerEffect.ScrollToLine>()

        suspend fun connect(name: String = "nas", ip: String = "10.8.0.5"): String {
            val saved = manageHosts.saveHost(
                SaveHostRequest(name = name, host = ip, username = "ferox", auth = AuthInput.Password("pw"), initialPath = "/srv"),
            )
            val id = (saved as DomainResult.Success).value.id
            knownHosts.trust(KnownHost(ip, 22, engine.serverFingerprint, 1L))
            manageSessions.connect(id)
            scope.advanceUntilIdle()
            return id.value
        }

        fun close() = scope.cancel()
    }

    @Test
    fun `text viewer streams the tail of big logs, switches to the head and searches`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            val log = (1..40_000).joinToString("\n", postfix = "\n") { "2026-12-15 INFO request $it" }
            h.fs.putFile(RemotePath.of("/srv/app.log"), log.toByteArray())

            h.viewer.dispatch(ViewerIntent.OpenText(hostId, "/srv/app.log", "app.log", log.length.toLong()))
            h.settleViewer()
            var text = h.viewer.state.value.content as ViewerContentUi.Text
            assertFalse(text.isLoading)
            assertEquals(ViewerWindow.TAIL, text.window)
            assertTrue(text.canSwitchWindow)
            assertTrue(text.windowLabel!!.startsWith("Últimos"))
            assertFalse(text.canShowLineNumbers, "tail slice must not show fake line numbers starting at 1")
            assertFalse(text.showsLineNumbers)
            assertEquals("2026-12-15 INFO request 40000", text.lines.last().text)
            assertEquals(SyntaxLanguage.LOG, text.language)
            assertTrue(h.viewerEffects.any { it is ViewerEffect.ScrollToLine }, "tail opens scrolled to the end")

            h.viewer.dispatch(ViewerIntent.UpdateSearch("request 39999", fromLine = 0))
            h.settleViewer()
            text = h.viewer.state.value.content as ViewerContentUi.Text
            assertEquals(1, text.matches.size)
            assertEquals("1/1", text.matchLabel)

            h.viewer.dispatch(ViewerIntent.SwitchWindow(ViewerWindow.HEAD))
            h.settleViewer()
            text = h.viewer.state.value.content as ViewerContentUi.Text
            assertTrue(text.canShowLineNumbers)
            assertTrue(text.showsLineNumbers)
            assertEquals("2026-12-15 INFO request 1", text.lines.first().text)
            assertTrue(text.windowLabel!!.startsWith("Primeros"))
            assertTrue(text.matches.isEmpty(), "line 39999 is not in the first megabyte")

            h.viewer.dispatch(ViewerIntent.ZoomIn)
            h.viewer.dispatch(ViewerIntent.ToggleWrap)
            text = h.viewer.state.value.content as ViewerContentUi.Text
            assertTrue(text.fontScale > 1f)
            assertFalse(text.wrapLines)

            h.viewer.dispatch(ViewerIntent.CopyPath)
            h.settleViewer()
            assertTrue(h.viewerEffects.any { it is ViewerEffect.CopyToClipboard && it.text == "/srv/app.log" })
            assertEquals(UiMessage.PathCopied, h.viewerEffects.filterIsInstance<ViewerEffect.CopyToClipboard>().last().done)

            h.viewer.dispatch(ViewerIntent.Close)
            assertNull(h.viewer.state.value.content)
        } finally {
            h.close()
        }
    }

    @Test
    fun `splitting and searching leave the main thread, and a new letter drops the old search`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.fs.putFile(RemotePath.of("/srv/empty-lines.txt"), ByteArray(1024 * 1024) { '\n'.code.toByte() })
            h.viewer.dispatch(ViewerIntent.OpenText(hostId, "/srv/empty-lines.txt", "empty-lines.txt", 1024L * 1024))
            h.scope.advanceUntilIdle()
            assertTrue(h.viewerText().isLoading, "the lines are split elsewhere")
            h.settleViewer()
            assertEquals(1024 * 1024, h.viewerText().lines.size)

            h.fs.putFile(RemotePath.of("/srv/notes.txt"), "uno\ndos\nuna\n".toByteArray())
            h.viewer.dispatch(ViewerIntent.OpenText(hostId, "/srv/notes.txt", "notes.txt", 12))
            h.settleViewer()
            h.viewer.dispatch(ViewerIntent.UpdateSearch("u", fromLine = 0))
            h.scope.advanceUntilIdle()
            assertEquals("u", h.viewerText().searchQuery, "the field shows the letter at once")
            assertEquals("", h.viewerText().matchLabel, "not «0/0» while it searches")
            h.viewer.dispatch(ViewerIntent.UpdateSearch("una", fromLine = 0))
            h.settleViewer()
            assertEquals(listOf(TextMatchUi(2, 0, 3)), h.viewerText().matches)
            assertEquals(listOf(ViewerEffect.ScrollToLine(2, 0)), h.scrolls(), "the search for «u» never lands")
            h.viewer.dispatch(ViewerIntent.UpdateSearch("nada", fromLine = 0))
            h.settleViewer()
            assertEquals("0/0", h.viewerText().matchLabel)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a search lands on the match nearest to the lines on screen`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            val lines = (0 until 20_000).joinToString("\n") { if (it == 100 || it == 9_000) "an ERROR here" else "one line" }
            h.fs.putFile(RemotePath.of("/srv/big.txt"), lines.toByteArray())
            h.viewer.dispatch(ViewerIntent.OpenText(hostId, "/srv/big.txt", "big.txt", lines.length.toLong()))
            h.settleViewer()
            fun landingOf(query: String, fromLine: Int): ViewerEffect.ScrollToLine {
                h.viewer.dispatch(ViewerIntent.UpdateSearch(query, fromLine))
                h.settleViewer()
                return h.scrolls().last()
            }
            assertEquals(ViewerEffect.ScrollToLine(9_000, 3), landingOf("error", fromLine = 4_000))
            assertEquals("2/2", h.viewerText().matchLabel)
            assertEquals(ViewerEffect.ScrollToLine(9_000, 3), landingOf("error", fromLine = 15_000), "nothing below: the last one above")
            // With more matches than are kept, the kept ones are those around the reader.
            assertEquals(ViewerEffect.ScrollToLine(19_990, 0), landingOf("one", fromLine = 19_990))

            h.viewer.dispatch(ViewerIntent.UpdateSearch("error", fromLine = 0))
            h.settleViewer()
            h.viewer.dispatch(ViewerIntent.NextMatch)
            h.settleViewer()
            assertEquals(ViewerEffect.ScrollToLine(9_000, 3), h.scrolls().last())
        } finally {
            h.close()
        }
    }

    @Test
    fun `a long line is cut between characters and searched as one`() {
        val smile = "\uD83D\uDE00"
        val lines = ViewerStore.splitDisplayLines("a".repeat(1_999) + smile + "needle\nneedle")
        assertEquals(listOf(1, null, 2), lines.map { it.number })
        assertEquals(smile + "needle", lines[1].text, "an emoji is not cut in two")

        val crossing = ViewerStore.splitDisplayLines("x".repeat(1_997) + "needle and needle")
        assertEquals(listOf(TextMatchUi(0, 1_997, 2_003), TextMatchUi(1, 8, 14)), ViewerStore.computeMatches(crossing, "needle"))
        assertEquals(emptyList<TextMatchUi>(), ViewerStore.computeMatches(ViewerStore.splitDisplayLines("nee\ndle"), "needle"))
    }

    @Test
    fun `the start of a log opens at the top after its end, and reloading keeps the place`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            val log = (1..60_000).joinToString("\n", postfix = "\n") { "2026-12-15 INFO request $it" }
            h.fs.putFile(RemotePath.of("/srv/app.log"), log.toByteArray())
            h.viewer.dispatch(ViewerIntent.OpenText(hostId, "/srv/app.log", "app.log", log.length.toLong()))
            h.settleViewer()
            assertEquals(listOf(ViewerEffect.ScrollToLine(h.viewerText().lines.lastIndex)), h.scrolls())

            h.viewer.dispatch(ViewerIntent.SwitchWindow(ViewerWindow.HEAD))
            h.settleViewer()
            assertEquals(ViewerEffect.ScrollToLine(0), h.scrolls().last())
            h.viewerEffects.clear()
            h.viewer.dispatch(ViewerIntent.Reload)
            h.settleViewer()
            assertEquals(emptyList<ViewerEffect>(), h.viewerEffects)
        } finally {
            h.close()
        }
    }

    @Test
    fun `copying a text bigger than the clipboard takes the part that was opened first and says so`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            fun copied(name: String, text: String): ViewerEffect.CopyToClipboard {
                h.fs.putFile(RemotePath.of("/srv/$name"), text.toByteArray())
                h.viewer.dispatch(ViewerIntent.OpenText(hostId, "/srv/$name", name, text.length.toLong()))
                h.settleViewer()
                h.viewer.dispatch(ViewerIntent.CopyContent)
                h.settleViewer()
                return h.viewerEffects.filterIsInstance<ViewerEffect.CopyToClipboard>().last()
            }
            val lines = (1..100_000).joinToString("\n") { "line number $it" }

            val head = copied("big.txt", lines)
            assertTrue(head.text.startsWith("line number 1\n") && head.text.length in 100_000..250_000, "${head.text.length}")
            assertEquals(UiMessage.CopiedPartly(isEnd = false), head.done)
            val tail = copied("big.log", lines)
            assertTrue(tail.text.endsWith("line number 100000") && tail.text.length in 100_000..250_000, "${tail.text.length}")
            assertEquals(UiMessage.CopiedPartly(isEnd = true), tail.done)
            assertEquals(UiMessage.CopiedToClipboard("notes.txt"), copied("notes.txt", "hola").done)
        } finally {
            h.close()
        }
    }

    @Test
    fun `downloading from the viewer says so once the file is in Downloads`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.fs.putFile(RemotePath.of("/srv/notes.txt"), "hola".toByteArray())
            h.viewer.dispatch(ViewerIntent.OpenText(hostId, "/srv/notes.txt", "notes.txt", 4))
            h.settleViewer()
            h.viewerEffects.clear()

            h.viewer.dispatch(ViewerIntent.Download)
            h.settleViewer()

            assertEquals(
                listOf<UiMessage>(
                    UiMessage.TransfersFinished(isUpload = false, done = 1, failed = 0, destination = h.transfers.downloadsDisplayLabel, name = "notes.txt"),
                ),
                h.viewerEffects.mapNotNull { (it as? ViewerEffect.ShowMessage)?.message },
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun `image viewer downloads through the queue, shows the cached file and keeps the queue clean`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.viewer.dispatch(ViewerIntent.OpenImage(hostId, "/srv/photo.png", "photo.png", 4096))
            h.scope.advanceUntilIdle()

            val image = h.viewer.state.value.content as ViewerContentUi.Media
            assertEquals(MediaKind.IMAGE, image.kind)
            assertTrue(image.isReady, "image must be ready: $image")
            assertEquals("/cache/sftp_preview/photo.png", image.localPath)
            assertEquals("image/png", image.mimeType)
            assertTrue(h.transfers.tasks.value.isEmpty(), "previews shown in-app are dismissed from the queue")

            h.viewer.dispatch(ViewerIntent.Share)
            h.scope.advanceUntilIdle()
            assertTrue(h.viewerEffects.any { it is ViewerEffect.ShareLocalFile && it.absolutePath == image.localPath })
        } finally {
            h.close()
        }
    }

    @Test
    fun `on wifi the next photo is ready before the finger asks for it, and only that one`() = runTest {
        val h = Harness(this)
        try {
            val started = mutableListOf<String>()
            h.openFirstOfThreePhotos(started)
            assertEquals(listOf("a.jpg", "b.jpg"), started)
            assertEquals("a.jpg", h.shownPhoto().fileName, "what comes ahead does not change what is on screen")
            assertEquals(0, h.shownPhoto().photoIndex)

            h.viewer.dispatch(ViewerIntent.ShowPhoto(1))
            assertEquals("b.jpg", h.shownPhoto().fileName)
            assertTrue(h.shownPhoto().isReady, "it was already on the phone")
            h.scope.advanceUntilIdle()
            assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), started)

            h.viewer.dispatch(ViewerIntent.ShowPhoto(0))
            h.scope.advanceUntilIdle()
            assertTrue(h.shownPhoto().isReady)
            assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), started, "a photo already seen is not downloaded again")
            assertTrue(h.transfers.tasks.value.isEmpty(), "nothing of it stays in the queue")
        } finally {
            h.close()
        }
    }

    @Test
    fun `mobile data pays only for the photo on screen`() = runTest {
        val h = Harness(this)
        try {
            h.network.set(online = true, metered = true)
            val started = mutableListOf<String>()
            h.openFirstOfThreePhotos(started)
            assertEquals(listOf("a.jpg"), started)

            h.viewer.dispatch(ViewerIntent.ShowPhoto(1))
            h.scope.advanceUntilIdle()
            assertEquals(listOf("a.jpg", "b.jpg"), started)
            assertTrue(h.shownPhoto().isReady)
        } finally {
            h.close()
        }
    }

    @Test
    fun `reaching a photo half way down goes on with it, and passing it by ends it`() = runTest {
        val h = Harness(this)
        try {
            val started = mutableListOf<String>()
            h.openFirstOfThreePhotos(started, slow = setOf("b.jpg", "c.jpg"))
            h.viewer.dispatch(ViewerIntent.ShowPhoto(1))
            h.scope.advanceUntilIdle()
            assertEquals(listOf("a.jpg", "b.jpg"), started, "the download that was coming is the one shown")
            assertFalse(h.shownPhoto().isReady)
            assertEquals(listOf("b.jpg"), h.transfers.tasks.value.map { it.fileName })

            h.viewer.dispatch(ViewerIntent.ShowPhoto(2))
            h.scope.advanceUntilIdle()
            assertEquals(listOf("c.jpg"), h.transfers.tasks.value.map { it.fileName })

            h.viewer.dispatch(ViewerIntent.Close)
            h.scope.advanceUntilIdle()
            assertEquals(emptyList<Any>(), h.transfers.tasks.value)
        } finally {
            h.close()
        }
    }

    @Test
    fun `leaving also ends the photo that was coming ahead`() = runTest {
        val h = Harness(this)
        try {
            h.openFirstOfThreePhotos(mutableListOf(), slow = setOf("b.jpg"))
            assertEquals(listOf("b.jpg"), h.transfers.tasks.value.map { it.fileName })
            h.viewer.dispatch(ViewerIntent.Close)
            h.scope.advanceUntilIdle()
            assertEquals(emptyList<Any>(), h.transfers.tasks.value)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a photo that fails ahead says so only when it is reached, and can be tried again`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            val photos = listOf("photo.png", "gone.png").map { ViewerPhoto("/srv/$it", it, 4096L) }
            h.viewer.dispatch(ViewerIntent.OpenImage(hostId, "/srv/photo.png", "photo.png", 4096L, photos))
            h.scope.advanceUntilIdle()
            assertTrue(h.shownPhoto().isReady)
            assertNull(h.shownPhoto().error)
            assertTrue(h.transfers.tasks.value.isEmpty())

            h.viewer.dispatch(ViewerIntent.ShowPhoto(1))
            h.scope.advanceUntilIdle()
            assertNotNull(h.shownPhoto().error)

            h.fs.putFile(RemotePath.of("/srv/gone.png"), ByteArray(300) { 7 })
            h.viewer.dispatch(ViewerIntent.Reload)
            h.scope.advanceUntilIdle()
            assertNull(h.shownPhoto().error)
            assertTrue(h.shownPhoto().isReady)
            assertEquals(1, h.shownPhoto().photoIndex)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a photo opens with the other images of the folder as they are sorted and filtered`() = runTest {
        val h = Harness(this)
        try {
            for (name in listOf("viaje_a.jpg", "viaje_b.png", "otra.jpg", "viaje.txt")) {
                h.fs.putFile(RemotePath.of("/srv/$name"), ByteArray(300) { 7 })
            }
            h.fs.nodes[RemotePath.of("/srv/viaje.jpg")] = FakeSftpSession.dirNode(RemotePath.of("/srv/viaje.jpg"))
            h.connect()
            h.browser.dispatch(BrowserIntent.SelectSort(SortLabel.NAME_DESC))
            h.browser.dispatch(BrowserIntent.UpdateSearchQuery("viaje"))
            h.scope.advanceUntilIdle()
            h.browser.dispatch(BrowserIntent.ClickItem("/srv/viaje_a.jpg"))
            h.scope.advanceUntilIdle()

            val request = h.browserEffects.filterIsInstance<BrowserEffect.OpenViewer>().single().request as ViewerRequest.Image
            assertEquals(listOf("viaje_b.png", "viaje_a.jpg"), request.photos.map { it.fileName })
            assertEquals("/srv/viaje_a.jpg", request.remotePath)
            assertTrue(request.photos.all { it.thumbnailPath != null }, "the thumbnail stands in while the photo loads")
        } finally {
            h.close()
        }
    }

    @Test
    fun `pdf viewer caches the file through the queue and hands the local copy to the renderer`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.viewer.dispatch(ViewerIntent.OpenPdf(hostId, "/srv/report.pdf", "report.pdf", 2048))
            h.scope.advanceUntilIdle()

            val pdf = h.viewer.state.value.content as ViewerContentUi.Media
            assertEquals(MediaKind.PDF, pdf.kind)
            assertTrue(pdf.isReady, "pdf must be ready: $pdf")
            assertEquals("/cache/sftp_preview/report.pdf", pdf.localPath)
            assertEquals("application/pdf", pdf.mimeType)
            assertTrue(h.transfers.tasks.value.isEmpty(), "previews shown in-app are dismissed from the queue")

            h.viewer.dispatch(ViewerIntent.OpenExternally)
            h.scope.advanceUntilIdle()
            assertTrue(h.viewerEffects.any { it is ViewerEffect.OpenLocalFile && it.absolutePath == pdf.localPath })
        } finally {
            h.close()
        }
    }

    @Test
    fun `leaving a preview that is downloading or failed leaves nothing in the queue`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.fs.chunkGate = { path, _ -> if (path.name == "photo.png") awaitCancellation() }
            h.viewer.dispatch(ViewerIntent.OpenImage(hostId, "/srv/photo.png", "photo.png", 4096))
            h.scope.advanceUntilIdle()
            assertEquals(1, h.transfers.tasks.value.size)
            h.viewer.dispatch(ViewerIntent.Close)
            h.scope.advanceUntilIdle()
            assertEquals(emptyList<Any>(), h.transfers.tasks.value, "a preview is not a download")

            h.viewer.dispatch(ViewerIntent.OpenPdf(hostId, "/srv/gone.pdf", "gone.pdf", 2048))
            h.scope.advanceUntilIdle()
            assertNotNull((h.viewer.state.value.content as ViewerContentUi.Media).error)
            h.viewer.dispatch(ViewerIntent.Close)
            h.scope.advanceUntilIdle()
            assertEquals(emptyList<Any>(), h.transfers.tasks.value)
        } finally {
            h.close()
        }
    }

    @Test
    fun `taps route text, images and pdfs to the viewer and everything else to external apps`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.browser.dispatch(BrowserIntent.ClickItem("/srv/photo.png"))
            h.browser.dispatch(BrowserIntent.ClickItem("/srv/report.pdf"))
            h.browser.dispatch(BrowserIntent.ClickItem("/srv/backup.tar.gz"))
            h.scope.advanceUntilIdle()

            assertTrue(h.browserEffects.any { it is BrowserEffect.OpenViewer && it.request is ViewerRequest.Image })
            assertTrue(h.browserEffects.any { it is BrowserEffect.OpenViewer && it.request is ViewerRequest.Pdf })
            val external = h.browserEffects.filterIsInstance<BrowserEffect.OpenLocalFile>().single()
            assertEquals("backup.tar.gz", external.fileName)

            // With the integrated viewer disabled, even text files go to another app.
            h.settings.dispatch(SettingsIntent.SetInAppPreview(false))
            h.scope.advanceUntilIdle()
            h.browserEffects.clear()
            h.browser.dispatch(BrowserIntent.ClickItem("/srv/nginx.conf"))
            h.scope.advanceUntilIdle()
            assertEquals("text/plain", h.browserEffects.filterIsInstance<BrowserEffect.OpenLocalFile>().single().mimeType)
        } finally {
            h.close()
        }
    }

    @Test
    fun `an upload that does not fit asks once, keeps the shared files, and goes on if told to`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.fs.freeBytes = 1_000
            h.sources.add("content://shared/1", "video.mp4", ByteArray(3_000))
            h.transfersStore.dispatch(TransfersIntent.StageSharedFiles(listOf("content://shared/1")))
            h.scope.advanceUntilIdle()

            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv"))
            h.scope.advanceUntilIdle()
            assertEquals(NoRoomUi("/srv", size = "2.9 KB", free = "1000 B"), h.transfersStore.state.value.noRoom)
            assertNull(h.fs.contents[RemotePath.of("/srv/video.mp4")], "nothing goes up before the user decides")

            h.transfersStore.dispatch(TransfersIntent.DismissNoRoom)
            h.scope.advanceUntilIdle()
            assertNull(h.transfersStore.state.value.noRoom)
            assertNotNull(h.transfersStore.state.value.pendingShare, "they can still go to another server")

            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv"))
            h.scope.advanceUntilIdle()
            h.transfersStore.dispatch(TransfersIntent.UploadAnyway)
            h.scope.advanceUntilIdle()
            assertNull(h.transfersStore.state.value.noRoom)
            assertNull(h.transfersStore.state.value.pendingShare)
            assertEquals(3_000, h.fs.contents[RemotePath.of("/srv/video.mp4")]?.size)
        } finally {
            h.close()
        }
    }

    @Test
    fun `the open folder says what is left on its disk, and the paste sheet when a copy does not fit`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            assertNull(h.browser.state.value.freeSpace, "a server that does not say it shows nothing")

            h.fs.freeBytes = 4_000
            h.browser.dispatch(BrowserIntent.NavigateToPath("/srv/conf.d"))
            h.scope.advanceUntilIdle()
            assertEquals("3.9 KB", h.browser.state.value.freeSpace)

            fun sheetFor(mode: ClipboardMode): PasteSheetUi {
                h.browser.dispatch(BrowserIntent.NavigateToPath("/srv"))
                h.scope.advanceUntilIdle()
                h.browser.dispatch(BrowserIntent.StageClipboard(listOf("/srv/photo.png"), mode))
                h.browser.dispatch(BrowserIntent.NavigateToPath("/srv/conf.d"))
                h.scope.advanceUntilIdle()
                h.browser.dispatch(BrowserIntent.OpenPasteSheet)
                return h.browser.state.value.pasteSheet!!
            }
            assertEquals("3.9 KB", sheetFor(ClipboardMode.COPY).shortOfSpace)
            assertNull(sheetFor(ClipboardMode.MOVE).shortOfSpace, "moving takes no more room")
            h.fs.freeBytes = 4_096
            assertNull(sheetFor(ClipboardMode.COPY).shortOfSpace)
        } finally {
            h.close()
        }
    }

    @Test
    fun `what is left on the disk stays while its folder reloads, and goes when the server changes`() = runTest {
        val h = Harness(this)
        try {
            val nas = h.connect()
            h.connect("vps", "10.8.0.6")
            h.browser.dispatch(BrowserIntent.ActivateHost(nas))
            h.fs.freeBytes = 4_000
            h.browser.dispatch(BrowserIntent.Refresh)
            h.scope.advanceUntilIdle()

            val shown = mutableListOf<String?>()
            val watching = h.scope.launch { h.browser.state.collect { shown += it.freeSpace } }
            h.browser.dispatch(BrowserIntent.Refresh)
            h.scope.advanceUntilIdle()
            assertEquals(setOf("3.9 KB"), shown.toSet())
            watching.cancel()

            h.fs.listGate = { awaitCancellation() }
            h.browser.dispatch(BrowserIntent.ActivateHost(h.browser.state.value.tabs.single { it.hostName == "vps" }.hostId))
            h.scope.advanceUntilIdle()
            assertNull(h.browser.state.value.freeSpace, "that was the other server's")
        } finally {
            h.close()
        }
    }

    @Test
    fun `the inspector counts what a folder takes while it is open`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.putFile(RemotePath.of("/srv/conf.d/a.conf"), ByteArray(2_048))
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.listGate = { path -> if (path.name == "conf.d") gate.receive() }
            fun inspector() = h.browser.state.value.inspector

            h.browser.dispatch(BrowserIntent.OpenChmodBatch(listOf("/srv/conf.d", "/srv/photo.png")))
            assertTrue(inspector()!!.hasFolders)
            assertNull(inspector()!!.sizeFormatted)
            h.browser.dispatch(BrowserIntent.MeasureInspected)
            h.scope.advanceUntilIdle()
            assertEquals(FolderSizeUi("4 KB", files = 1, unreadableFolders = 0, isCounting = true), inspector()!!.folderSize)
            gate.send(Unit)
            h.scope.advanceUntilIdle()
            assertEquals(FolderSizeUi("6 KB", files = 2, unreadableFolders = 0, isCounting = false), inspector()!!.folderSize)

            h.browser.dispatch(BrowserIntent.MeasureInspected)
            h.scope.advanceUntilIdle()
            h.browser.dispatch(BrowserIntent.DismissInspector)
            h.scope.advanceUntilIdle()
            gate.send(Unit)
            h.scope.advanceUntilIdle()
            assertNotNull(gate.tryReceive().getOrNull(), "closing the sheet ends the count")
            assertNull(inspector())
            assertEquals(emptyList<UiMessage>(), h.browserMessages())

            h.browser.dispatch(BrowserIntent.OpenChmodBatch(listOf("/srv/report.pdf", "/srv/photo.png")))
            assertEquals("6 KB", inspector()!!.sizeFormatted, "files alone need no counting")
        } finally {
            h.close()
        }
    }

    @Test
    fun `uploads ask before replacing existing files and refresh the visible folder`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.sources.add("content://picked/1", "nginx.conf", "server { listen 443; }".toByteArray())
            h.sources.add("content://picked/2", "new.txt", "hello".toByteArray())

            h.transfersStore.dispatch(TransfersIntent.UploadFiles(hostId, "/srv", listOf("content://picked/1", "content://picked/2")))
            h.scope.advanceUntilIdle()
            val conflict = h.transfersStore.state.value.uploadConflict
            assertNotNull(conflict)
            assertEquals(listOf("nginx.conf"), conflict!!.conflictingNames)
            assertEquals(2, conflict.totalCount)
            assertTrue(h.fs.contents[RemotePath.of("/srv/new.txt")] == null, "nothing is uploaded before the user decides")

            // Held half way: nothing is said while they go up.
            val gate = Channel<Unit>(Channel.UNLIMITED)
            var held = true
            h.fs.chunkGate = { path, _ ->
                if (held && path.name.startsWith(".new.txt")) {
                    gate.receive()
                    held = false
                }
            }
            h.transfersStore.dispatch(TransfersIntent.ResolveConflicts(ConflictChoice.REPLACE))
            h.scope.advanceUntilIdle()
            assertEquals(emptyList<UiMessage>(), h.transferMessages(), "nothing said when they are queued")

            gate.send(Unit)
            h.scope.advanceUntilIdle()
            assertNull(h.transfersStore.state.value.uploadConflict)
            assertArrayEquals("server { listen 443; }".toByteArray(), h.fs.contents[RemotePath.of("/srv/nginx.conf")])
            assertArrayEquals("hello".toByteArray(), h.fs.contents[RemotePath.of("/srv/new.txt")])
            assertTrue(h.browser.state.value.items.any { it.fullName == "new.txt" }, "listing refreshes after uploads")
            assertEquals(
                listOf<UiMessage>(UiMessage.TransfersFinished(isUpload = true, done = 2, failed = 0, destination = "/srv")),
                h.transferMessages(),
                "one notice, once both arrived",
            )
            assertEquals(2, h.transfersStore.state.value.items.count { it.status == TransferStatusUi.COMPLETED && it.isUpload })
        } finally {
            h.close()
        }
    }

    @Test
    fun `a phone folder is uploaded whole into the open folder and the explorer shows it`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.sources.addFolder("tree:fotos", "fotos", mapOf("a.jpg" to ByteArray(30) { 1 }, "2026/b.jpg" to ByteArray(40) { 2 }))

            h.transfersStore.dispatch(TransfersIntent.UploadFolder(hostId, "/srv", "tree:fotos"))
            assertTrue(h.transfersStore.state.value.isPlanningUpload, "walking the folder shows as preparing")
            h.scope.advanceUntilIdle()

            assertFalse(h.transfersStore.state.value.isPlanningUpload)
            assertEquals(
                listOf<UiMessage>(
                    UiMessage.TransfersFinished(isUpload = true, done = 2, failed = 0, destination = "/srv", name = "fotos", isFolder = true),
                ),
                h.transferMessages(),
                "one notice for the whole folder, when it is up",
            )
            assertArrayEquals(ByteArray(40) { 2 }, h.fs.contents[RemotePath.of("/srv/fotos/2026/b.jpg")])
            val uploaded = h.transfersStore.state.value.items.single()
            assertEquals(TransferStatusUi.COMPLETED, uploaded.status)
            assertTrue(uploaded.isUpload && uploaded.isFolder)
            assertEquals("fotos", uploaded.fileName)
            assertTrue(uploaded.detailText.contains("2 archivos"), uploaded.detailText)
            assertTrue(h.browser.state.value.items.any { it.fullName == "fotos" && it.isDirectory }, "listing refreshes")
        } finally {
            h.close()
        }
    }

    @Test
    fun `an empty phone folder is just made, and says so`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.sources.addFolder("tree:vacia", "vacia", emptyMap(), emptyFolders = listOf("dentro"))

            h.transfersStore.dispatch(TransfersIntent.UploadFolder(hostId, "/srv", "tree:vacia"))
            h.scope.advanceUntilIdle()

            assertTrue(h.transferEffects.any { (it as? TransfersEffect.ShowMessage)?.message == UiMessage.FolderCreated("vacia") }, "${h.transferEffects}")
            assertTrue(h.fs.nodes.containsKey(RemotePath.of("/srv/vacia/dentro")))
        } finally {
            h.close()
        }
    }

    @Test
    fun `a phone folder that can not be read says so and uploads nothing`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()

            h.transfersStore.dispatch(TransfersIntent.UploadFolder(hostId, "/srv", "tree:gone"))
            h.scope.advanceUntilIdle()

            assertTrue(
                h.transferEffects.any { (it as? TransfersEffect.ShowMessage)?.message == UiMessage.ConnectionError(ErrorKind.LOCAL_FILE_UNREADABLE) },
                "${h.transferEffects}",
            )
            assertTrue(h.transfersStore.state.value.items.isEmpty())
        } finally {
            h.close()
        }
    }

    @Test
    fun `files shared from other apps wait until the user picks a destination folder`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.sources.add("content://shared/9", "IMG_2026.jpg", ByteArray(1500) { 3 })

            h.transfersStore.dispatch(TransfersIntent.StageSharedFiles(listOf("content://shared/9")))
            h.scope.advanceUntilIdle()
            val pending = h.transfersStore.state.value.pendingShare
            assertNotNull(pending)
            assertEquals(listOf("IMG_2026.jpg"), pending!!.fileNames)

            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv/conf.d"))
            h.scope.advanceUntilIdle()
            assertNull(h.transfersStore.state.value.pendingShare)
            assertEquals(1500, h.fs.contents[RemotePath.of("/srv/conf.d/IMG_2026.jpg")]?.size)
        } finally {
            h.close()
        }
    }

    private fun Harness.share(vararg names: String) {
        names.forEach { sources.add("content://shared/$it", it, ByteArray(10), isShared = true) }
        transfersStore.dispatch(TransfersIntent.StageSharedFiles(names.map { "content://shared/$it" }))
        scope.advanceUntilIdle()
    }

    private fun Harness.waiting() = transfersStore.state.value.pendingShare?.fileNames

    @Test
    fun `a second share joins the one still waiting for its folder`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.share("1.jpg", "2.jpg")
            h.share("2.jpg", "3.jpg")
            assertEquals(listOf("1.jpg", "2.jpg", "3.jpg"), h.waiting())
            assertEquals("30 B", h.transfersStore.state.value.pendingShare?.totalSizeLabel)

            // One more arrives while those are being placed: it stays for the next folder.
            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv"))
            h.share("4.jpg")
            assertEquals(listOf("4.jpg"), h.waiting())
            assertTrue((1..3).all { h.fs.contents.containsKey(RemotePath.of("/srv/$it.jpg")) })
        } finally {
            h.close()
        }
    }

    @Test
    fun `a shared text waits next to the shared files and goes up as a txt`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.share("1.jpg")
            h.transfersStore.dispatch(TransfersIntent.StageSharedText("Compra", "leche, pan"))
            h.scope.advanceUntilIdle()
            assertEquals(listOf("1.jpg", "Compra.txt"), h.waiting())
            assertEquals(UiMessage.SharedFilesReady(1), h.transferMessages().last())

            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv"))
            h.scope.advanceUntilIdle()
            assertArrayEquals("leche, pan".toByteArray(), h.fs.contents[RemotePath.of("/srv/Compra.txt")])
        } finally {
            h.close()
        }
    }

    @Test
    fun `tapping upload twice places a share only once`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.share("1.jpg")
            repeat(2) { h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv")) }
            h.scope.advanceUntilIdle()
            assertEquals(1, h.transfersStore.state.value.items.size)
            assertNull(h.waiting())

            // The next share is placed as usual.
            h.share("2.jpg")
            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv"))
            h.scope.advanceUntilIdle()
            assertEquals(2, h.transfersStore.state.value.items.size)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a share whose conflicts are dismissed, or whose folder does not answer, goes on waiting`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.share("nginx.conf")
            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv/no-existe"))
            h.scope.advanceUntilIdle()
            assertEquals(listOf("nginx.conf"), h.waiting())

            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv"))
            h.scope.advanceUntilIdle()
            assertNotNull(h.transfersStore.state.value.uploadConflict)
            h.transfersStore.dispatch(TransfersIntent.DismissConflicts)
            assertNull(h.transfersStore.state.value.uploadConflict)
            assertEquals(listOf("nginx.conf"), h.waiting())

            h.transfersStore.dispatch(TransfersIntent.UploadStagedHere(hostId, "/srv/conf.d"))
            h.scope.advanceUntilIdle()
            assertNull(h.waiting())
            assertTrue(h.fs.contents.containsKey(RemotePath.of("/srv/conf.d/nginx.conf")))
        } finally {
            h.close()
        }
    }

    @Test
    fun `two uploads with names already taken are asked about one after the other`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.sources.add("content://picked/1", "nginx.conf", "nuevo".toByteArray())
            h.sources.add("content://picked/2", "photo.png", "foto".toByteArray())
            h.transfersStore.dispatch(TransfersIntent.UploadFiles(hostId, "/srv", listOf("content://picked/1")))
            h.transfersStore.dispatch(TransfersIntent.UploadFiles(hostId, "/srv", listOf("content://picked/2")))
            h.scope.advanceUntilIdle()

            assertEquals(listOf("nginx.conf"), h.transfersStore.state.value.uploadConflict?.conflictingNames)
            h.transfersStore.dispatch(TransfersIntent.ResolveConflicts(ConflictChoice.REPLACE))
            assertEquals(listOf("photo.png"), h.transfersStore.state.value.uploadConflict?.conflictingNames)
            h.transfersStore.dispatch(TransfersIntent.ResolveConflicts(ConflictChoice.KEEP_BOTH))
            h.scope.advanceUntilIdle()

            assertNull(h.transfersStore.state.value.uploadConflict)
            assertArrayEquals("nuevo".toByteArray(), h.fs.contents[RemotePath.of("/srv/nginx.conf")])
            assertArrayEquals("foto".toByteArray(), h.fs.contents[RemotePath.of("/srv/photo (1).png")])
        } finally {
            h.close()
        }
    }

    @Test
    fun `picked or shared files that can not be read are counted out loud, never dropped in silence`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.sources.add("content://a/1", "1.jpg", ByteArray(10))
            h.sources.add("content://a/2", "2.jpg", ByteArray(10))

            h.transfersStore.dispatch(TransfersIntent.UploadFiles(hostId, "/srv", listOf("content://a/1", "content://gone/3", "content://gone/4")))
            h.scope.advanceUntilIdle()
            assertEquals(UiMessage.FilesUnreadable(2), h.transferMessages().first())
            assertEquals(10, h.fs.contents[RemotePath.of("/srv/1.jpg")]?.size, "the others go up")

            h.transferEffects.clear()
            h.transfersStore.dispatch(TransfersIntent.UploadFiles(hostId, "/srv", listOf("content://gone/3")))
            h.scope.advanceUntilIdle()
            assertEquals(listOf<UiMessage>(UiMessage.FilesUnreadable(1)), h.transferMessages())

            // One of these can not be read and two more were refused at the door.
            h.transferEffects.clear()
            h.transfersStore.dispatch(TransfersIntent.StageSharedFiles(listOf("content://a/2", "content://gone/3"), refused = 2))
            h.scope.advanceUntilIdle()
            assertEquals(listOf<UiMessage>(UiMessage.FilesUnreadable(3)), h.transferMessages())
            assertEquals(listOf("2.jpg"), h.transfersStore.state.value.pendingShare?.fileNames)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a phone folder shows in the listing as soon as it starts going up`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.sources.addFolder("tree:fotos", "fotos", mapOf("a.jpg" to ByteArray(50_000)))
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.chunkGate = { _, _ -> gate.receive() }

            h.transfersStore.dispatch(TransfersIntent.UploadFolder(hostId, "/srv", "tree:fotos"))
            h.scope.advanceUntilIdle()

            assertEquals(TransferStatusUi.RUNNING, h.transfersStore.state.value.items.single().status)
            assertTrue(h.browser.state.value.items.any { it.fullName == "fotos" }, "${h.browser.state.value.items.map { it.fullName }}")
        } finally {
            h.close()
        }
    }

    @Test
    fun `queue items can be paused and resumed, and closing a busy tab asks first`() = runTest {
        val h = Harness(this)
        try {
            val hostId = h.connect()
            h.fs.putFile(RemotePath.of("/srv/big.iso"), ByteArray(64 * 1024) { 5 })
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.chunkGate = { path, _ -> if (path.name == "big.iso") gate.receive() }

            h.browser.dispatch(BrowserIntent.DownloadPaths(listOf("/srv/big.iso")))
            gate.send(Unit)
            h.scope.advanceUntilIdle()
            val running = h.transfersStore.state.value.items.single()
            assertEquals(TransferStatusUi.RUNNING, running.status)
            assertTrue(running.canPause)
            // Progress emissions are throttled (150 ms wall clock), so only the prefix is deterministic here.
            assertTrue(h.transfersStore.state.value.summary!!.startsWith("Descargando big.iso"))
            assertEquals("Descargando de nas", h.transfersStore.state.value.heroTitle)
            assertEquals("Descargas/Portus", h.transfersStore.state.value.destinationLabel)
            assertNotNull(h.transfersStore.state.value.transferredLabel)

            h.transfersStore.dispatch(TransfersIntent.Pause(running.id))
            gate.send(Unit)
            h.scope.advanceUntilIdle()
            val paused = h.transfersStore.state.value.items.single()
            assertEquals(TransferStatusUi.PAUSED, paused.status)
            assertTrue(paused.canResume)
            assertTrue(paused.detailText.startsWith("En pausa"))

            h.transfersStore.dispatch(TransfersIntent.Resume(paused.id))
            gate.send(Unit)
            h.scope.advanceUntilIdle()
            assertEquals(TransferStatusUi.RUNNING, h.transfersStore.state.value.items.single().status)

            // Closing the session tab while it transfers asks for confirmation first.
            h.browser.dispatch(BrowserIntent.CloseSessionTab(hostId))
            val dialog = h.browser.state.value.dialog
            assertTrue(dialog is BrowserDialogUi.ConfirmDisconnect && dialog.activeTransfers == 1, "dialog=$dialog")
            h.browser.dispatch(BrowserIntent.ConfirmDialog)
            h.scope.advanceUntilIdle()
            assertEquals(TransferStatusUi.CANCELLED, h.transfersStore.state.value.items.single().status)
            assertTrue(h.browser.state.value.tabs.isEmpty())
            assertTrue(h.browserEffects.contains(BrowserEffect.NavigateToHosts))
        } finally {
            h.close()
        }
    }

    @Test
    fun `a folder download says it is preparing the zip while it lists, then saves it`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            h.fs.nodes[RemotePath.of("/srv/conf.d/sites")] = FakeSftpSession.dirNode(RemotePath.of("/srv/conf.d/sites"))
            h.fs.putFile(RemotePath.of("/srv/conf.d/a.conf"), ByteArray(3000) { 1 })
            h.fs.putFile(RemotePath.of("/srv/conf.d/sites/b.conf"), ByteArray(1000) { 2 })
            val gate = Channel<Unit>(Channel.UNLIMITED)
            h.fs.listGate = { path -> if (path.name == "sites") gate.receive() }

            h.browser.dispatch(BrowserIntent.DownloadPaths(listOf("/srv/conf.d")))
            h.scope.advanceUntilIdle()
            assertEquals(emptyList<UiMessage>(), h.browserMessages(), "a light folder says nothing while it is zipped")
            val preparing = h.transfersStore.state.value.items.single()
            assertEquals("conf.d.zip", preparing.fileName)
            assertEquals(TransferStatusUi.PREPARING, preparing.status)
            assertTrue(preparing.detailText.startsWith("Preparando .zip · 1 archivo · "), preparing.detailText)
            assertTrue(preparing.canCancel)
            assertTrue(h.transfersStore.state.value.summary!!.startsWith("Preparando conf.d.zip"))

            gate.send(Unit)
            h.scope.advanceUntilIdle()
            val done = h.transfersStore.state.value.items.single()
            assertEquals(TransferStatusUi.COMPLETED, done.status, done.detailText)
            assertEquals(null, done.skippedNote)
            val zip = java.util.zip.ZipInputStream(h.localFiles.downloadedFiles.getValue("conf.d.zip").inputStream())
            val names = generateSequence { zip.nextEntry }.map { it.name }.toList()
            assertEquals(listOf("conf.d/", "conf.d/a.conf", "conf.d/sites/", "conf.d/sites/b.conf"), names)
            assertEquals(
                listOf<UiMessage>(
                    UiMessage.TransfersFinished(isUpload = false, done = 1, failed = 0, destination = h.transfers.downloadsDisplayLabel, name = "conf.d.zip"),
                ),
                h.browserMessages(),
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun `image and pdf cells show cached thumbnails unless thumbnails are disabled`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            val photo = h.browser.state.value.items.first { it.fullName == "photo.png" }
            val pdf = h.browser.state.value.items.first { it.fullName == "report.pdf" }
            assertNotNull(photo.thumbnailPath, "image thumbnail must be projected into the grid")
            assertNotNull(pdf.thumbnailPath, "pdf thumbnail must be projected into the grid")
            assertNull(h.browser.state.value.items.first { it.fullName == "nginx.conf" }.thumbnailPath)
            assertEquals(2, h.thumbStore.storeCalls)

            h.prefs.update { it.copy(thumbnailMode = ThumbnailMode.NEVER) }
            h.scope.advanceUntilIdle()
            assertFalse(h.browser.state.value.thumbnailsEnabled)
            assertNull(h.browser.state.value.items.first { it.fullName == "photo.png" }.thumbnailPath)
            assertNull(h.browser.state.value.items.first { it.fullName == "report.pdf" }.thumbnailPath)
        } finally {
            h.close()
        }
    }

    @Test
    fun `images or pdfs can lose their thumbnails from the settings`() = runTest {
        val h = Harness(this)
        assertFalse(h.settings.state.value.preferencesLoaded, "only the defaults: the app must not draw them yet")
        h.scope.advanceUntilIdle()
        assertTrue(h.settings.state.value.preferencesLoaded)
        try {
            h.connect()
            fun thumbOf(name: String) = h.browser.state.value.items.first { it.fullName == name }.thumbnailPath

            h.settings.dispatch(SettingsIntent.SetPdfThumbnails(false))
            h.scope.advanceUntilIdle()
            assertFalse(h.settings.state.value.pdfThumbnails)
            assertTrue(h.settings.state.value.imageThumbnails)
            assertNull(thumbOf("report.pdf"))
            assertNotNull(thumbOf("photo.png"))

            h.settings.dispatch(SettingsIntent.SetImageThumbnails(false))
            h.settings.dispatch(SettingsIntent.SetPdfThumbnails(true))
            h.scope.advanceUntilIdle()
            assertNull(thumbOf("photo.png"))
            assertNotNull(thumbOf("report.pdf"), "turned back on, the cached thumbnail shows again")
            assertEquals(2, h.thumbStore.storeCalls, "and it is not downloaded twice")
        } finally {
            h.close()
        }
    }

    @Test
    fun `a selected file's thumbnail can be removed and brought back`() = runTest {
        val h = Harness(this)
        try {
            h.connect()
            fun item(name: String) = h.browser.state.value.items.first { it.fullName == name }
            val photo = item("photo.png").path

            h.browser.dispatch(BrowserIntent.LongPressItem(item("nginx.conf").path))
            h.scope.advanceUntilIdle()
            assertNull(h.browser.state.value.selectionThumbnails, "a text file has no thumbnail to remove")

            h.browser.dispatch(BrowserIntent.ClickItem(photo))
            h.scope.advanceUntilIdle()
            assertEquals(SelectionThumbnails.REMOVE, h.browser.state.value.selectionThumbnails)

            h.browser.dispatch(BrowserIntent.SetThumbnailsHidden(h.browser.state.value.selectedPaths.toList(), hidden = true))
            h.scope.advanceUntilIdle()
            assertNull(item("photo.png").thumbnailPath)
            assertNotNull(item("report.pdf").thumbnailPath, "only the chosen file loses its thumbnail")
            assertFalse(h.browser.state.value.selectionMode)

            h.browser.dispatch(BrowserIntent.LongPressItem(photo))
            h.scope.advanceUntilIdle()
            assertEquals(SelectionThumbnails.RESTORE, h.browser.state.value.selectionThumbnails)

            h.browser.dispatch(BrowserIntent.SetThumbnailsHidden(listOf(photo), hidden = false))
            h.scope.advanceUntilIdle()
            assertNotNull(item("photo.png").thumbnailPath)
        } finally {
            h.close()
        }
    }

    @Test
    fun `optional lock engages on cold start and only after the grace period`() = runTest {
        val h = Harness(this)
        try {
            h.scope.advanceUntilIdle()
            assertFalse(h.lock.state.value.isLocked, "the lock is off by default")

            h.prefs.update { it.copy(appLockEnabled = true, appLockGrace = LockGracePeriod(30)) }
            h.scope.advanceUntilIdle()
            assertFalse(h.lock.state.value.isLocked, "enabling while in use does not lock immediately")

            // Cold start with the lock on.
            val coldStart = LockStore(h.managePrefs, h.clock, h.scope)
            h.scope.advanceUntilIdle()
            assertTrue(coldStart.state.value.isLocked)
            coldStart.dispatch(LockIntent.AuthenticationSucceeded)
            assertFalse(coldStart.state.value.isLocked)

            coldStart.dispatch(LockIntent.AppBackgrounded)
            h.clock.currentMillis += 10_000
            coldStart.dispatch(LockIntent.AppForegrounded)
            assertFalse(coldStart.state.value.isLocked, "within the grace period")

            coldStart.dispatch(LockIntent.AppBackgrounded)
            h.clock.currentMillis += 31_000
            coldStart.dispatch(LockIntent.AppForegrounded)
            assertTrue(coldStart.state.value.isLocked, "after the grace period")
            coldStart.dispatch(LockIntent.AuthenticationSucceeded)

            // Portus' own file picker does not trigger the lock.
            coldStart.dispatch(LockIntent.ExpectExternalActivity)
            coldStart.dispatch(LockIntent.AppBackgrounded)
            h.clock.currentMillis += 120_000
            coldStart.dispatch(LockIntent.AppForegrounded)
            assertFalse(coldStart.state.value.isLocked)

            h.prefs.update { it.copy(appLockEnabled = false) }
            h.scope.advanceUntilIdle()
            assertFalse(coldStart.state.value.lockEnabled)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a fingerprint prompt lost in the background does not leave the lock verifying forever`() = runTest {
        val h = Harness(this)
        try {
            h.prefs.update { it.copy(appLockEnabled = true) }
            val lock = LockStore(h.managePrefs, h.clock, h.scope)
            h.scope.advanceUntilIdle()
            lock.dispatch(LockIntent.AuthenticationStarted)

            // The system drops the prompt with the app and its answer never comes.
            lock.dispatch(LockIntent.AppBackgrounded)
            lock.dispatch(LockIntent.AppForegrounded)

            assertTrue(lock.state.value.isLocked)
            assertFalse(lock.state.value.isAuthenticating)
        } finally {
            h.close()
        }
    }

    @Test
    fun `an unlock answered once the app is in the background does not excuse the return`() = runTest {
        val h = Harness(this)
        try {
            h.prefs.update { it.copy(appLockEnabled = true, appLockGrace = LockGracePeriod(30)) }
            val lock = LockStore(h.managePrefs, h.clock, h.scope)
            h.scope.advanceUntilIdle()

            lock.dispatch(LockIntent.AuthenticationStarted)
            lock.dispatch(LockIntent.AppBackgrounded)
            lock.dispatch(LockIntent.AuthenticationSucceeded)
            h.clock.currentMillis += 31_000
            lock.dispatch(LockIntent.AppForegrounded)

            assertTrue(lock.state.value.isLocked)
        } finally {
            h.close()
        }
    }

    @Test
    fun `closing an external sheet without leaving the app clears the skip for the next exit`() = runTest {
        val h = Harness(this)
        try {
            h.prefs.update { it.copy(appLockEnabled = true, appLockGrace = LockGracePeriod(30)) }
            val lock = LockStore(h.managePrefs, h.clock, h.scope)
            h.scope.advanceUntilIdle()
            lock.dispatch(LockIntent.AuthenticationSucceeded)

            lock.dispatch(LockIntent.ExpectExternalActivity)
            lock.dispatch(LockIntent.ExternalActivityOver)

            lock.dispatch(LockIntent.AppBackgrounded)
            h.clock.currentMillis += 31_000
            lock.dispatch(LockIntent.AppForegrounded)
            assertTrue(lock.state.value.isLocked)
        } finally {
            h.close()
        }
    }

    @Test
    fun `settings expose every phase 4 personalization option`() = runTest {
        val h = Harness(this)
        try {
            listOf(
                SettingsIntent.SetThemeVariant(ThemeVariant.SLATE),
                SettingsIntent.SetAccent(AccentVariant.VIOLET),
                SettingsIntent.SetDensity(DensityVariant.COMPACT),
                SettingsIntent.SetThumbnailPolicy(ThumbnailPolicy.ALWAYS),
                SettingsIntent.SetShowExtensionBadge(false),
                SettingsIntent.SetShowItemIndex(false),
                SettingsIntent.SetShowPermissions(false),
                SettingsIntent.SetMaxConcurrentTransfers(9),
                SettingsIntent.SetAutoRetryTransfers(false),
                SettingsIntent.SetAppLock(true),
                SettingsIntent.SetAppLockGrace(61),
            ).forEach(h.settings::dispatch)
            h.scope.advanceUntilIdle()

            val s = h.settings.state.value
            assertEquals(ThemeVariant.SLATE, s.themeVariant)
            assertEquals(AccentVariant.VIOLET, s.accent)
            assertEquals(DensityVariant.COMPACT, s.density)
            assertEquals(ThumbnailPolicy.ALWAYS, s.thumbnailPolicy)
            assertFalse(s.showExtensionBadge)
            assertFalse(s.showItemIndex)
            assertFalse(s.showPermissions)
            assertEquals(5, s.maxConcurrentTransfers, "clamped to the supported maximum")
            assertFalse(s.autoRetryTransfers)
            assertTrue(s.appLockEnabled)
            assertEquals(60, s.appLockGraceSeconds, "snapped to the nearest allowed grace period")
            assertEquals(5, h.transfersStore.state.value.maxConcurrent)
        } finally {
            h.close()
        }
    }

    @Test
    fun `host picker opens new sessions and the bookmarks sheet manages favorites`() = runTest {
        val h = Harness(this)
        try {
            h.connect(name = "nas", ip = "10.8.0.5")
            val second = (h.manageHosts.saveHost(
                SaveHostRequest(name = "vps", host = "10.8.0.9", username = "root", auth = AuthInput.Password("pw")),
            ) as DomainResult.Success).value.id.value
            h.scope.advanceUntilIdle()

            h.browser.dispatch(BrowserIntent.OpenHostPicker)
            val picker = h.browser.state.value.hostPicker!!
            assertEquals(listOf("vps", "nas"), picker.map { it.name }, "hosts without a session first")
            assertEquals(listOf(false, true), picker.map { it.isConnected })
            h.browser.dispatch(BrowserIntent.PickHost(second))
            h.scope.advanceUntilIdle()
            assertNull(h.browser.state.value.hostPicker)
            assertTrue(h.browserEffects.contains(BrowserEffect.ConnectHost(second)))

            h.browser.dispatch(BrowserIntent.NavigateToPath("/srv/conf.d"))
            h.scope.advanceUntilIdle()
            h.browser.dispatch(BrowserIntent.OpenAddBookmark)
            h.browser.dispatch(BrowserIntent.UpdateDialogInput("conf"))
            h.browser.dispatch(BrowserIntent.ConfirmDialog)
            h.scope.advanceUntilIdle()

            h.browser.dispatch(BrowserIntent.OpenBookmarks)
            h.scope.advanceUntilIdle()
            val sheet = h.browser.state.value.bookmarksSheet!!
            assertTrue(sheet.currentIsBookmarked)
            val bookmark = sheet.bookmarks.single()
            assertEquals("conf", bookmark.label)

            h.browser.dispatch(BrowserIntent.RemoveBookmark(bookmark.id))
            h.scope.advanceUntilIdle()
            assertTrue(h.browser.state.value.bookmarksSheet!!.bookmarks.isEmpty())
        } finally {
            h.close()
        }
    }

    @Test
    fun `syntax highlighter colors configs, scripts and logs without false positives`() {
        fun kindsOf(line: String, lang: SyntaxLanguage): Map<String, TokenKind> =
            SyntaxHighlighter.highlight(line, lang).associate { line.substring(it.start, it.end) to it.kind }

        val yaml = kindsOf("  image: \"nginx:1.27\"  # pinned", SyntaxLanguage.YAML)
        assertEquals(TokenKind.KEY, yaml["image"])
        assertEquals(TokenKind.STRING, yaml["\"nginx:1.27\""])
        assertEquals(TokenKind.COMMENT, yaml["# pinned"])

        val shell = kindsOf("export PATH=\$HOME/bin:\$PATH # comment", SyntaxLanguage.SHELL)
        assertEquals(TokenKind.KEYWORD, shell["export"])
        assertEquals(TokenKind.VARIABLE, shell["\$HOME"])
        assertEquals(TokenKind.COMMENT, shell["# comment"])
        assertTrue(SyntaxHighlighter.highlight("echo \$# args", SyntaxLanguage.SHELL).none { it.kind == TokenKind.COMMENT })

        val log = kindsOf("2026-12-15 10:00:01 ERROR db timeout after 30s", SyntaxLanguage.LOG)
        assertEquals(TokenKind.TIMESTAMP, log["2026-12-15 10:00:01"])
        assertEquals(TokenKind.LOG_ERROR, log["ERROR"])

        val json = kindsOf("{\"port\": 8080, \"tls\": true}", SyntaxLanguage.JSON)
        assertEquals(TokenKind.KEY, json["\"port\""])
        assertEquals(TokenKind.NUMBER, json["8080"])
        assertEquals(TokenKind.LITERAL, json["true"])

        assertEquals(TokenKind.SECTION, kindsOf("[Unit]", SyntaxLanguage.INI)["[Unit]"])
        assertEquals(TokenKind.KEY, kindsOf("ExecStart=/usr/bin/app", SyntaxLanguage.INI)["ExecStart"])
        assertEquals(TokenKind.KEYWORD, kindsOf("    listen 443 ssl;", SyntaxLanguage.NGINX)["listen"])
        assertTrue(SyntaxHighlighter.highlight("it's fine", SyntaxLanguage.YAML).none { it.kind == TokenKind.STRING })
        assertTrue(SyntaxHighlighter.highlight("anything", SyntaxLanguage.PLAIN).isEmpty())
    }

    @Test
    fun `rust lifetimes and template literals do not swallow the rest of the line`() {
        fun kindsOf(line: String, lang: SyntaxLanguage): Map<String, TokenKind> =
            SyntaxHighlighter.highlight(line, lang).associate { line.substring(it.start, it.end) to it.kind }

        val rust = SyntaxLanguage.valueOf(PreviewClassifier.languageOf("parser.rs").name)
        val lifetimes = kindsOf("fn first<'a, 'b>(x: &'a str) -> &'static str { // ok", rust)
        assertEquals(emptyList<String>(), lifetimes.filterValues { it == TokenKind.STRING }.keys.toList())
        assertEquals(TokenKind.COMMENT, lifetimes["// ok"])
        val chars = kindsOf("let quote = ['a', '\\n']; let s = \"it's\";", rust)
        assertEquals(setOf("'a'", "'\\n'", "\"it's\""), chars.filterValues { it == TokenKind.STRING }.keys)

        val template = kindsOf("get(`https://example.org/\${id}`); // list", SyntaxLanguage.C_LIKE)
        assertEquals(TokenKind.STRING, template["`https://example.org/\${id}`"])
        assertEquals(TokenKind.COMMENT, template["// list"])
    }
}
