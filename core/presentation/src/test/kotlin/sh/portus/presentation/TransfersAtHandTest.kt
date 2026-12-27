package sh.portus.presentation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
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
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.UploadPlan
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.OpenReadyEvent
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
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserStore
import sh.portus.presentation.transfers.TransferStatusUi
import sh.portus.presentation.transfers.TransfersEffect
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersStore

@OptIn(ExperimentalCoroutinesApi::class)
class TransfersAtHandTest {

    private class FakeTransfersQueue : TransferRemoteFileUseCase {
        val tasksFlow = MutableStateFlow<List<TransferTask>>(emptyList())
        override val tasks: StateFlow<List<TransferTask>> = tasksFlow
        override val openReadyEvents: SharedFlow<OpenReadyEvent> = MutableSharedFlow()
        override val downloadsDisplayLabel: String = "Descargas/Portus"
        var cancelAllCalls = 0
        val retriedIds = mutableListOf<TransferId>()

        override suspend fun enqueueOpenFile(hostId: HostId, path: RemotePath, sizeHintBytes: Long) =
            throw UnsupportedOperationException()
        override suspend fun enqueueDownloads(hostId: HostId, paths: List<RemotePath>) =
            throw UnsupportedOperationException()
        override suspend fun describeLocalSources(refs: List<String>) = emptyList<LocalSourceInfo>()
        override suspend fun saveSharedText(subject: String?, text: String) = throw UnsupportedOperationException()
        override suspend fun planUpload(hostId: HostId, destinationDir: RemotePath, refs: List<String>) =
            throw UnsupportedOperationException()
        override suspend fun enqueueUploads(plan: UploadPlan, policy: ConflictPolicy) =
            throw UnsupportedOperationException()
        override suspend fun uploadFolder(hostId: HostId, destinationDir: RemotePath, localFolderRef: String) =
            throw UnsupportedOperationException()
        override suspend fun copyBetweenServers(
            from: HostId,
            sources: List<RemotePath>,
            to: HostId,
            destinationDir: RemotePath,
            replacing: Set<RemotePath>,
        ) = throw UnsupportedOperationException()
        override fun pauseTransfer(transferId: TransferId) = Unit
        override fun resumeTransfer(transferId: TransferId) = Unit
        override fun retryTransfer(transferId: TransferId) { retriedIds += transferId }
        override fun cancelTransfer(transferId: TransferId) = Unit
        override fun cancelTransfersForHost(hostId: HostId) = Unit
        override fun pauseAll() = Unit
        override fun resumeAll() = Unit
        override fun cancelAllActive() { cancelAllCalls++ }
        override fun dismissTransfer(transferId: TransferId) = Unit
        override fun clearFinished() = Unit
    }

    private fun downloadTask(
        id: String,
        name: String,
        state: TransferState,
        purpose: TransferPurpose = TransferPurpose.DOWNLOAD,
    ) = TransferTask(
        id = TransferId(id),
        hostId = HostId("h1"),
        hostName = "nas-casa",
        remotePath = RemotePath.of("/srv/$name"),
        fileName = name,
        purpose = purpose,
        state = state,
        createdAtEpochMillis = 1L,
    )

    private fun uploadTask(
        id: String,
        name: String,
        remotePath: String,
        state: TransferState,
        folderFiles: FolderFiles? = null,
    ) = TransferTask(
        id = TransferId(id),
        hostId = HostId("h1"),
        hostName = "nas-casa",
        remotePath = RemotePath.of(remotePath),
        fileName = name,
        purpose = TransferPurpose.UPLOAD,
        state = state,
        createdAtEpochMillis = 1L,
        folderFiles = folderFiles,
    )

    @Test
    fun `Finished download and upload rows show size and destination and emit open or share effects`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val queue = FakeTransfersQueue()
        val store = TransfersStore(queue, ManagePreferencesService(FakePreferencesRepository(), FakeKnownHostRepository()), scope)
        val effects = mutableListOf<TransfersEffect>()
        scope.launch { store.effects.collect { effects += it } }

        val local = LocalFileRef("/downloads/foto.jpg", "foto.jpg", "image/jpeg", 2_048L)
        queue.tasksFlow.value = listOf(
            downloadTask("d1", "foto.jpg", TransferState.Completed(TransferOutcome.SavedLocally(local))),
            uploadTask("u1", "doc.pdf", "/srv/docs/doc.pdf", TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/docs/doc.pdf"), 4_096L))),
            uploadTask(
                "u2",
                "viaje",
                "/srv/fotos/viaje",
                TransferState.Completed(TransferOutcome.Uploaded(RemotePath.of("/srv/fotos/viaje"), 10_240L)),
                folderFiles = FolderFiles(found = 3, done = 3, listed = true),
            ),
        )
        scope.advanceUntilIdle()

        val items = store.state.value.items.associateBy { it.id }
        val d1 = items.getValue("d1")
        assertTrue(d1.detailText.contains("Descargas/Portus"), "expected destination in ${d1.detailText}")
        assertTrue(d1.detailText.contains("2"), "expected size in ${d1.detailText}")
        assertTrue(d1.canOpen)
        assertTrue(d1.canShare)

        val u1 = items.getValue("u1")
        assertTrue(u1.detailText.contains("nas-casa:/srv/docs"), "expected upload folder in ${u1.detailText}")
        assertTrue(u1.canOpen)
        assertFalse(u1.canShare)

        val u2 = items.getValue("u2")
        assertTrue(u2.detailText.contains("nas-casa:/srv/fotos/viaje"), "expected uploaded folder path in ${u2.detailText}")
        assertTrue(u2.canOpen)
        assertFalse(u2.canShare)

        store.dispatch(TransfersIntent.OpenSheet)
        store.dispatch(TransfersIntent.OpenFinished("d1"))
        store.dispatch(TransfersIntent.ShareFinished("d1"))
        store.dispatch(TransfersIntent.OpenFinished("u1"))
        scope.advanceUntilIdle()

        assertEquals(
            listOf(
                TransfersEffect.OpenLocalFile("/downloads/foto.jpg", "foto.jpg", "image/jpeg"),
                TransfersEffect.ShareLocalFile("/downloads/foto.jpg", "foto.jpg", "image/jpeg"),
                TransfersEffect.OpenRemoteFolder("h1", "/srv/docs"),
            ),
            effects,
        )
        assertFalse(store.state.value.sheetOpen, "opening an upload folder closes the sheet")

        effects.clear()
        store.dispatch(TransfersIntent.OpenFinished("u2"))
        scope.advanceUntilIdle()
        assertEquals(listOf(TransfersEffect.OpenRemoteFolder("h1", "/srv/fotos/viaje")), effects)

        scope.cancel()
    }

    @Test
    fun `Cancel all asks confirmation when more than one transfer or several megabytes are done`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val queue = FakeTransfersQueue()
        val store = TransfersStore(queue, ManagePreferencesService(FakePreferencesRepository(), FakeKnownHostRepository()), scope)

        // Single small active transfer cancels immediately without asking.
        queue.tasksFlow.value = listOf(
            downloadTask("t1", "small.bin", TransferState.Running(500_000L, 1_000_000L, 100_000L)),
        )
        scope.advanceUntilIdle()
        store.dispatch(TransfersIntent.CancelAll)
        assertNull(store.state.value.cancelAllConfirm)
        assertEquals(1, queue.cancelAllCalls)

        // Single transfer with >= 5 MB done asks first.
        queue.tasksFlow.value = listOf(
            downloadTask("t2", "big.iso", TransferState.Running(8L * 1024 * 1024, 50L * 1024 * 1024, 1_000_000L)),
        )
        scope.advanceUntilIdle()
        store.dispatch(TransfersIntent.CancelAll)
        assertNotNull(store.state.value.cancelAllConfirm)
        assertEquals(1, queue.cancelAllCalls)

        store.dispatch(TransfersIntent.DismissCancelAll)
        assertNull(store.state.value.cancelAllConfirm)
        assertEquals(1, queue.cancelAllCalls)

        // Two small active transfers also ask first.
        queue.tasksFlow.value = listOf(
            downloadTask("t3", "a.bin", TransferState.Running(100L, 1_000L, 50L)),
            downloadTask("t4", "b.bin", TransferState.Queued),
        )
        scope.advanceUntilIdle()
        store.dispatch(TransfersIntent.CancelAll)
        assertEquals(2, store.state.value.cancelAllConfirm?.count)
        assertEquals(1, queue.cancelAllCalls)

        store.dispatch(TransfersIntent.ConfirmCancelAll)
        assertNull(store.state.value.cancelAllConfirm)
        assertEquals(2, queue.cancelAllCalls)

        scope.cancel()
    }

    @Test
    fun `Running at zero bytes avoids SFTP jargon and skipped archives use proper plural`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val queue = FakeTransfersQueue()
        val store = TransfersStore(queue, ManagePreferencesService(FakePreferencesRepository(), FakeKnownHostRepository()), scope)

        val zip1 = LocalFileRef("/downloads/a.zip", "a.zip", "application/zip", 100L)
        val zip2 = LocalFileRef("/downloads/b.zip", "b.zip", "application/zip", 200L)
        queue.tasksFlow.value = listOf(
            downloadTask("r1", "log.txt", TransferState.Running(0L, -1L, 0L)),
            downloadTask("c1", "cut.bin", TransferState.Cancelled),
            downloadTask("s1", "a.zip", TransferState.Completed(TransferOutcome.SavedLocally(zip1, skippedEntries = 1))),
            downloadTask("s2", "b.zip", TransferState.Completed(TransferOutcome.SavedLocally(zip2, skippedEntries = 2))),
        )
        scope.advanceUntilIdle()

        val items = store.state.value.items.associateBy { it.id }
        assertFalse(items.getValue("r1").detailText.contains("SFTP", ignoreCase = true))
        assertEquals(TransferStatusUi.CANCELLED, items.getValue("c1").status)
        assertEquals("Cancelado", items.getValue("c1").detailText)
        assertTrue(items.getValue("c1").canRetry)
        assertEquals("1 elemento omitido: sin permiso o ya no está", items.getValue("s1").skippedNote)
        assertEquals("2 elementos omitidos: sin permiso o ya no están", items.getValue("s2").skippedNote)

        scope.cancel()
    }

    @Test
    fun `The explorer says what it is doing on the server until the last of it ends`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = TestDispatcherProvider(dispatcher)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem()
        fs.nodes[RemotePath.of("/srv")] = FakeSftpSession.dirNode(RemotePath.of("/srv"))
        fs.putFile(RemotePath.of("/srv/a.txt"), "a".toByteArray())
        fs.putFile(RemotePath.of("/srv/b.txt"), "b".toByteArray())
        fs.putFile(RemotePath.of("/srv/c.txt"), "c".toByteArray())

        val deleteGate = CompletableDeferred<Unit>()
        val baseEngine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val engine = object : SftpEngine {
            override suspend fun connect(
                target: ConnectionTarget,
                credentials: ResolvedCredentials,
                hostKeyVerifier: HostKeyVerifier,
            ): DomainResult<SftpSession, SftpError> = when (val res = baseEngine.connect(target, credentials, hostKeyVerifier)) {
                is DomainResult.Failure -> res
                is DomainResult.Success -> DomainResult.ok(
                    object : SftpSession by res.value {
                        override suspend fun delete(path: RemotePath, recursive: Boolean): DomainResult<Unit, SftpError> {
                            deleteGate.await()
                            return res.value.delete(path, recursive)
                        }
                    },
                )
            }
        }
        val bookmarks = FakeBookmarkRepository()
        val hosts = FakeHostRepository(bookmarks)
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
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
        try {
            val hostId = (manageHosts.saveHost(
                SaveHostRequest(name = "alfa", host = "192.0.2.1", username = "demo", auth = AuthInput.Password("pw"), initialPath = "/srv"),
            ) as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("192.0.2.1", 22, baseEngine.serverFingerprint, 1L))
            manageSessions.connect(hostId)
            scope.advanceUntilIdle()
            browser.dispatch(BrowserIntent.ActivateHost(hostId.value))
            scope.advanceUntilIdle()

            browser.dispatch(BrowserIntent.OpenDeleteConfirm(listOf("/srv/a.txt", "/srv/b.txt")))
            browser.dispatch(BrowserIntent.ConfirmDialog)
            dispatcher.scheduler.runCurrent()

            assertEquals("Borrando 2…", browser.state.value.activeOperation)

            // Another change that ends first does not take the sign of the one still running.
            browser.dispatch(BrowserIntent.OpenRename("/srv/c.txt"))
            browser.dispatch(BrowserIntent.UpdateDialogInput("d.txt"))
            browser.dispatch(BrowserIntent.ConfirmDialog)
            dispatcher.scheduler.runCurrent()
            assertEquals("Borrando 2…", browser.state.value.activeOperation)

            deleteGate.complete(Unit)
            scope.advanceUntilIdle()
            assertNull(browser.state.value.activeOperation)
        } finally {
            scope.cancel()
        }
    }
}
