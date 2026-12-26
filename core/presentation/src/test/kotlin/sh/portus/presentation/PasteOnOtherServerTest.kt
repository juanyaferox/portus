package sh.portus.presentation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemoteOrigin
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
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
import sh.portus.presentation.browser.BrowserDialogUi
import sh.portus.presentation.browser.BrowserEffect
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserStore
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.transfers.ConflictChoice
import sh.portus.presentation.transfers.TransfersStore

/** Taking something on «pc» and pasting it on «nas»: what is shown, asked, queued and told. */
@OptIn(ExperimentalCoroutinesApi::class)
class PasteOnOtherServerTest {

    /** What was asked to be copied. The copy itself is the domain's; here its transfers only change state. */
    private class RecordedCopies(real: TransferRemoteFileUseCase, private val nas: () -> HostId) : TransferRemoteFileUseCase by real {
        override val tasks = MutableStateFlow<List<TransferTask>>(emptyList())
        val asked = mutableListOf<Pair<List<String>, Set<String>>>()
        var refusal: SftpError? = null

        override suspend fun copyBetweenServers(
            from: HostId,
            sources: List<RemotePath>,
            to: HostId,
            destinationDir: RemotePath,
            replacing: Set<RemotePath>,
        ): DomainResult<List<TransferId>, SftpError> {
            refusal?.let { return DomainResult.err(it) }
            assertEquals(nas(), to)
            asked += sources.map { it.value } to replacing.map { it.value }.toSet()
            tasks.value = sources.map { source ->
                TransferTask(
                    id = TransferId(source.value),
                    hostId = to,
                    hostName = "nas",
                    remotePath = destinationDir.resolve(source.name),
                    fileName = source.name,
                    purpose = TransferPurpose.UPLOAD,
                    state = TransferState.Queued,
                    createdAtEpochMillis = 1L,
                    origin = RemoteOrigin(from, "pc", source),
                )
            }
            return DomainResult.ok(tasks.value.map { it.id })
        }

        fun all(state: (TransferTask) -> TransferState) {
            tasks.value = tasks.value.map { it.copy(state = state(it)) }
        }
    }

    private class Harness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = TestDispatcherProvider(dispatcher)
        val scope = TestScope(dispatcher)
        val files = mapOf("192.0.2.1" to FakeRemoteFileSystem(), "192.0.2.2" to FakeRemoteFileSystem())
        val engines = files.mapValues { (_, fs) -> FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) }) }
        val engine = object : SftpEngine {
            override suspend fun connect(target: ConnectionTarget, credentials: ResolvedCredentials, hostKeyVerifier: HostKeyVerifier): DomainResult<SftpSession, SftpError> =
                engines.getValue(target.address.host).connect(target, credentials, hostKeyVerifier)
        }
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), dispatchers, FakeLastSessionStore())
        val manageHosts = ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
        val manageSessions = ManageSessionsService(coordinator)
        val ids = mutableMapOf<String, HostId>()
        val copies = RecordedCopies(
            TransferRemoteFileService(coordinator, FakeLocalFileGateway(), FakeClock(), SequentialIdGenerator("tx"), dispatchers, managerScope = scope),
        ) { ids.getValue("nas") }
        val preferences = ManagePreferencesService(FakePreferencesRepository(), knownHosts)
        val browser = BrowserStore(
            manageSessions, manageHosts, BrowseRemoteService(coordinator), MutateRemoteNodeService(coordinator, hosts, copies.tasks),
            copies, preferences, scope,
        )
        val queue = TransfersStore(copies, preferences, scope)
        val messages = mutableListOf<UiMessage>()
        val state get() = browser.state.value

        suspend fun connect() {
            scope.launch { browser.effects.collect { if (it is BrowserEffect.ShowMessage) messages += it.message } }
            for ((name, address) in listOf("nas" to "192.0.2.2", "pc" to "192.0.2.1")) {
                files.getValue(address).nodes[RemotePath.of("/srv")] = FakeSftpSession.dirNode(RemotePath.of("/srv"))
                val request = SaveHostRequest(name = name, host = address, username = "ferox", auth = AuthInput.Password("pw"), initialPath = "/srv")
                ids[name] = (manageHosts.saveHost(request) as DomainResult.Success).value.id
                knownHosts.trust(KnownHost(address, 22, engines.getValue(address).serverFingerprint, 1L))
                assertTrue(manageSessions.connect(ids.getValue(name)) is DomainResult.Success)
            }
            scope.advanceUntilIdle()
        }

        fun send(intent: BrowserIntent) {
            browser.dispatch(intent)
            scope.advanceUntilIdle()
        }

        fun goTo(server: String) = send(BrowserIntent.ActivateHost(ids.getValue(server).value))

        /** Takes [names] of pc's /srv, goes to nas (also in /srv) and touches «Pegar». */
        fun take(mode: ClipboardMode, vararg names: String) {
            goTo("pc")
            send(BrowserIntent.StageClipboard(names.map { "/srv/$it" }, mode))
            goTo("nas")
            messages.clear()
            send(BrowserIntent.OpenPasteSheet)
        }
    }

    private fun test(block: suspend Harness.() -> Unit) = runTest {
        val h = Harness(this)
        try {
            h.files.getValue("192.0.2.1").putFile(RemotePath.of("/srv/a.txt"), ByteArray(10))
            h.files.getValue("192.0.2.1").putFile(RemotePath.of("/srv/b.txt"), ByteArray(10))
            h.connect()
            h.block()
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `The sheet says it goes through the phone, and that what was cut stays where it was`() = test {
        take(ClipboardMode.COPY, "a.txt")
        assertEquals("nas:/srv" to "pc", state.pasteSheet?.let { it.destination to it.throughPhoneFrom })
        assertFalse(state.pasteSheet!!.originalStays)

        goTo("pc")
        send(BrowserIntent.OpenPasteSheet)
        assertNull(state.pasteSheet!!.throughPhoneFrom)

        take(ClipboardMode.MOVE, "a.txt")
        assertFalse(state.pasteSheet!!.isMove)
        assertTrue(state.pasteSheet!!.originalStays)
    }

    @Test
    fun `It is queued, told once when everything has arrived, and shown in the queue as a copy`() = test {
        take(ClipboardMode.COPY, "a.txt", "b.txt")
        send(BrowserIntent.PasteClipboard)

        assertEquals(listOf(listOf("/srv/a.txt", "/srv/b.txt") to emptySet<String>()), copies.asked)
        assertNull(state.clipboard)
        assertFalse(state.isMutating)
        assertEquals(emptyList<UiMessage>(), messages)
        copies.all { TransferState.Running(5, 10, 0) }
        scope.advanceUntilIdle()
        assertEquals(listOf("pc → nas:/srv"), queue.state.value.items.map { it.routeText }.distinct())
        assertEquals("2 copias · 50%", queue.state.value.summary)

        copies.all { TransferState.Completed(TransferOutcome.Uploaded(it.remotePath, 10)) }
        scope.advanceUntilIdle()
        assertEquals(listOf<UiMessage>(UiMessage.TransfersFinished(isUpload = true, done = 2, failed = 0, destination = "/srv", isCopy = true)), messages)
        assertEquals(listOf("Copiado · 10 B"), queue.state.value.items.map { it.detailText }.distinct())
    }

    @Test
    fun `A name already taken there is asked about, also when both folders are called the same`() = test {
        files.getValue("192.0.2.2").putFile(RemotePath.of("/srv/a.txt"), ByteArray(3))
        take(ClipboardMode.MOVE, "a.txt", "b.txt")
        send(BrowserIntent.PasteClipboard)
        assertEquals(listOf("a.txt"), state.pasteConflict?.conflictingNames)

        send(BrowserIntent.ResolvePasteConflict(ConflictChoice.REPLACE))
        assertEquals(listOf(listOf("/srv/a.txt", "/srv/b.txt") to setOf("/srv/a.txt")), copies.asked)
    }

    @Test
    fun `If it can not start, it says why and what was copied is kept`() = test {
        take(ClipboardMode.COPY, "a.txt")
        val error = SftpError.OnServer("pc", SftpError.Unreachable("192.0.2.1", 22))
        copies.refusal = error
        send(BrowserIntent.PasteClipboard)

        assertEquals("pc", (messages.single() as UiMessage.ConnectionError).server)
        assertEquals(listOf("/srv/a.txt"), state.clipboard?.paths)
        assertFalse(state.isMutating)
    }

    @Test
    fun `Closing the server it is read from warns that it cuts the copy`() = test {
        take(ClipboardMode.COPY, "a.txt")
        send(BrowserIntent.PasteClipboard)
        send(BrowserIntent.CloseSessionTab(ids.getValue("pc").value))
        assertEquals(1, (state.dialog as BrowserDialogUi.ConfirmDisconnect).activeTransfers)
    }
}
