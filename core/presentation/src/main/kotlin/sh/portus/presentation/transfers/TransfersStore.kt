package sh.portus.presentation.transfers

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import sh.portus.domain.model.ConflictPolicy
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.HostId
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.RetryReason
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.UploadPlan
import sh.portus.domain.port.inbound.ManagePreferencesUseCase
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.domain.service.ByteSizeFormatter
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.countLabel
import sh.portus.presentation.common.formatEta
import sh.portus.presentation.common.formatEtaClock
import sh.portus.presentation.common.formatSpeed
import sh.portus.presentation.common.toShortSpanish
import sh.portus.presentation.common.toUiMessage

fun interface TransfersStoreFactory {
    fun create(scope: CoroutineScope): TransfersStore
}

/**
 * Headless MVI store for the transfer queue: live progress projection, per-item control
 * (pause / resume / retry / cancel), uploads with conflict resolution and files shared from
 * other apps that wait for a destination folder.
 */
class TransfersStore(
    private val transfers: TransferRemoteFileUseCase,
    private val managePreferences: ManagePreferencesUseCase,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(TransfersState())
    val state: StateFlow<TransfersState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<TransfersEffect>(extraBufferCapacity = 16)
    val effects: SharedFlow<TransfersEffect> = _effects.asSharedFlow()

    /** What other apps shared and has not been placed in a folder yet. */
    private var staged: List<LocalSourceInfo> = emptyList()

    /** From the tap that places [staged] until it is queued or taken back: another tap adds nothing. */
    private var placingShare = false

    /** [sharedRefs]: what it takes from [staged], if it comes from a share. */
    private class PlannedBatch(val plan: UploadPlan, val sharedRefs: List<String>)

    /** Uploads waiting to know what to do with the names already taken: asked about one by one. */
    private val conflicted = ArrayDeque<PlannedBatch>()

    /** The upload [TransfersState.noRoom] asks about. */
    private var tooBig: PlannedBatch? = null

    /** Uploads are told once, when they are up (or failed): never when they are queued. */
    private val batches = TransferBatches(transfers.tasks, scope)

    init {
        scope.launch {
            transfers.tasks.collect { project(it) }
        }
        scope.launch {
            managePreferences.observePreferences().collect { prefs ->
                _state.update { it.copy(maxConcurrent = prefs.maxConcurrentTransfers.value) }
            }
        }
    }

    fun dispatch(intent: TransfersIntent) {
        when (intent) {
            TransfersIntent.OpenSheet -> _state.update { it.copy(sheetOpen = true) }
            TransfersIntent.DismissSheet -> _state.update { it.copy(sheetOpen = false) }

            is TransfersIntent.Pause -> transfers.pauseTransfer(TransferId(intent.transferId))
            is TransfersIntent.Resume -> transfers.resumeTransfer(TransferId(intent.transferId))
            is TransfersIntent.Retry -> transfers.retryTransfer(TransferId(intent.transferId))
            is TransfersIntent.Cancel -> transfers.cancelTransfer(TransferId(intent.transferId))
            TransfersIntent.PauseAll -> transfers.pauseAll()
            TransfersIntent.ResumeAll -> transfers.resumeAll()
            TransfersIntent.CancelAll -> cancelAll()
            TransfersIntent.ConfirmCancelAll -> {
                _state.update { it.copy(cancelAllConfirm = null) }
                transfers.cancelAllActive()
            }
            TransfersIntent.DismissCancelAll -> _state.update { it.copy(cancelAllConfirm = null) }
            TransfersIntent.ClearFinished -> transfers.clearFinished()
            is TransfersIntent.Dismiss -> transfers.dismissTransfer(TransferId(intent.transferId))
            is TransfersIntent.OpenFinished -> openFinished(intent.transferId)
            is TransfersIntent.ShareFinished -> shareFinished(intent.transferId)

            is TransfersIntent.UploadFiles -> planAndUpload(intent.hostId, intent.destinationPath, intent.refs)
            is TransfersIntent.UploadFolder -> uploadFolder(intent.hostId, intent.destinationPath, intent.folderRef)
            is TransfersIntent.StageSharedFiles -> stageSharedFiles(intent.refs, intent.refused)
            is TransfersIntent.StageSharedText -> stageSharedText(intent.subject, intent.text)
            is TransfersIntent.UploadStagedHere -> uploadStaged(intent.hostId, intent.destinationPath)
            TransfersIntent.DiscardStagedFiles -> showStaged(emptyList())

            is TransfersIntent.ResolveConflicts -> resolveConflicts(intent.choice)
            TransfersIntent.DismissConflicts -> dismissConflicts()

            TransfersIntent.UploadAnyway -> uploadAnyway()
            TransfersIntent.DismissNoRoom -> dismissNoRoom()
        }
    }

    private fun stageSharedFiles(refs: List<String>, refused: Int) {
        scope.launch {
            val sources = transfers.describeLocalSources(refs)
            val unreadable = refs.size - sources.size + refused
            if (unreadable > 0) emit(UiMessage.FilesUnreadable(unreadable))
            if (sources.isEmpty()) {
                if (unreadable == 0) emit(UiMessage.NothingSelectedToUpload)
                return@launch
            }
            joinStaged(sources)
            // The banner counts them too: what could not be read is the news.
            if (unreadable == 0) emit(UiMessage.SharedFilesReady(sources.size))
        }
    }

    private fun stageSharedText(subject: String?, text: String) {
        scope.launch {
            when (val saved = transfers.saveSharedText(subject, text)) {
                is DomainResult.Failure -> emit(saved.error.toUiMessage())
                is DomainResult.Success -> {
                    joinStaged(listOf(saved.value))
                    emit(UiMessage.SharedFilesReady(1))
                }
            }
        }
    }

    private fun cancelAll() {
        val cancellable = transfers.tasks.value.filter { it.isActive || it.state is TransferState.Paused }
        if (cancellable.isEmpty()) return
        val bytesDone = cancellable.sumOf { it.bytesDone }
        if (cancellable.size > 1 || bytesDone >= CANCEL_ALL_CONFIRM_BYTES) {
            _state.update {
                it.copy(
                    cancelAllConfirm = CancelAllConfirmUi(
                        count = cancellable.size,
                        bytesDoneLabel = if (bytesDone > 0L) ByteSizeFormatter.format(bytesDone) else null,
                    ),
                )
            }
        } else {
            transfers.cancelAllActive()
        }
    }

    private fun openFinished(transferId: String) {
        val task = transfers.tasks.value.firstOrNull { it.id.value == transferId } ?: return
        val completed = task.state as? TransferState.Completed ?: return
        when (val outcome = completed.outcome) {
            is TransferOutcome.SavedLocally -> scope.launch {
                _effects.emit(
                    TransfersEffect.OpenLocalFile(
                        absolutePath = outcome.localFile.absolutePath,
                        fileName = outcome.localFile.fileName,
                        mimeType = outcome.localFile.mimeType,
                    ),
                )
            }
            is TransferOutcome.Uploaded -> {
                val folderPath = if (task.isFolderUpload) {
                    outcome.remotePath.value
                } else {
                    outcome.remotePath.parent().value
                }
                _state.update { it.copy(sheetOpen = false) }
                scope.launch {
                    _effects.emit(TransfersEffect.OpenRemoteFolder(task.hostId.value, folderPath))
                }
            }
        }
    }

    private fun shareFinished(transferId: String) {
        val task = transfers.tasks.value.firstOrNull { it.id.value == transferId } ?: return
        val completed = task.state as? TransferState.Completed ?: return
        val outcome = completed.outcome as? TransferOutcome.SavedLocally ?: return
        scope.launch {
            _effects.emit(
                TransfersEffect.ShareLocalFile(
                    absolutePath = outcome.localFile.absolutePath,
                    fileName = outcome.localFile.fileName,
                    mimeType = outcome.localFile.mimeType,
                ),
            )
        }
    }

    /** A share may come before the last one has been placed: they wait together. */
    private fun joinStaged(sources: List<LocalSourceInfo>) = showStaged((staged + sources).distinctBy { it.ref })

    private fun showStaged(sources: List<LocalSourceInfo>) {
        staged = sources
        val pending = if (sources.isEmpty()) {
            null
        } else {
            PendingShareUi(
                refs = sources.map { it.ref },
                fileNames = sources.map { it.displayName },
                totalSizeLabel = ByteSizeFormatter.format(sources.sumOf { it.sizeBytes.coerceAtLeast(0L) }),
            )
        }
        _state.update { it.copy(pendingShare = pending) }
    }

    private fun uploadStaged(hostId: String, destinationPath: String) {
        if (staged.isEmpty() || placingShare) return
        placingShare = true
        planAndUpload(hostId, destinationPath, staged.map { it.ref }, fromShare = true)
    }

    /** [placed]: what was queued. Whatever is not goes on waiting for a folder. */
    private fun endPlacingShare(placed: List<String>) {
        placingShare = false
        showStaged(staged.filterNot { it.ref in placed })
    }

    /** Walking a big folder takes a moment: it shows as preparing, like a share being planned. */
    private fun uploadFolder(hostId: String, destinationPath: String, folderRef: String) {
        _state.update { it.copy(isPlanningUpload = true) }
        scope.launch {
            val started = transfers.uploadFolder(HostId(hostId), RemotePath.of(destinationPath), folderRef)
            _state.update { it.copy(isPlanningUpload = false) }
            when (started) {
                is DomainResult.Failure -> emit(started.error.toUiMessage())
                is DomainResult.Success -> {
                    val name = started.value.remoteFolder.name
                    batches.followUploads(listOf(started.value.transfer), destination = destinationPath, folderName = name, say = ::emit)
                }
            }
        }
    }

    private fun planAndUpload(hostId: String, destinationPath: String, refs: List<String>, fromShare: Boolean = false) {
        if (refs.isEmpty()) {
            scope.launch { emit(UiMessage.NothingSelectedToUpload) }
            return
        }
        _state.update { it.copy(isPlanningUpload = true) }
        scope.launch {
            val planned = transfers.planUpload(HostId(hostId), RemotePath.of(destinationPath), refs)
            _state.update { it.copy(isPlanningUpload = false) }
            when (planned) {
                is DomainResult.Failure -> {
                    if (fromShare) endPlacingShare(placed = emptyList())
                    emit(planned.error.toUiMessage())
                }
                is DomainResult.Success -> {
                    val plan = planned.value
                    if (plan.unreadable > 0) emit(UiMessage.FilesUnreadable(plan.unreadable))
                    val upload = PlannedBatch(plan, sharedRefs = if (fromShare) refs else emptyList())
                    if (plan.fits) {
                        start(upload)
                    } else {
                        dismissNoRoom()
                        tooBig = upload
                        _state.update { it.copy(noRoom = plan.noRoom()) }
                    }
                }
            }
        }
    }

    private fun UploadPlan.noRoom() =
        NoRoomUi(destinationDir.value, ByteSizeFormatter.format(totalBytes), ByteSizeFormatter.format(freeBytes ?: 0L))

    private fun uploadAnyway() {
        val upload = tooBig ?: return
        tooBig = null
        _state.update { it.copy(noRoom = null) }
        scope.launch { start(upload) }
    }

    private fun dismissNoRoom() {
        val upload = tooBig ?: return
        tooBig = null
        _state.update { it.copy(noRoom = null) }
        if (upload.sharedRefs.isNotEmpty()) endPlacingShare(placed = emptyList())
    }

    private suspend fun start(upload: PlannedBatch) {
        if (upload.plan.hasConflicts) {
            conflicted += upload
            askAboutConflicts()
        } else {
            enqueue(upload, ConflictPolicy.KEEP_BOTH)
        }
    }

    private fun askAboutConflicts() {
        val asked = conflicted.firstOrNull()?.plan
        _state.update {
            it.copy(
                uploadConflict = asked?.let { plan ->
                    NameConflictUi(
                        destinationPath = plan.destinationDir.value,
                        conflictingNames = plan.conflicts.map { c -> c.remoteName },
                        totalCount = plan.items.size,
                        directoryConflicts = plan.conflicts.count { c -> c.conflictsWithDirectory },
                    )
                },
            )
        }
    }

    private fun resolveConflicts(choice: ConflictChoice) {
        val upload = conflicted.removeFirstOrNull() ?: return
        askAboutConflicts()
        val policy = when (choice) {
            ConflictChoice.REPLACE -> ConflictPolicy.OVERWRITE
            ConflictChoice.KEEP_BOTH -> ConflictPolicy.KEEP_BOTH
            ConflictChoice.SKIP -> ConflictPolicy.SKIP
        }
        scope.launch { enqueue(upload, policy) }
    }

    private fun dismissConflicts() {
        val upload = conflicted.removeFirstOrNull() ?: return
        askAboutConflicts()
        if (upload.sharedRefs.isNotEmpty()) endPlacingShare(placed = emptyList())
    }

    private suspend fun enqueue(upload: PlannedBatch, policy: ConflictPolicy) {
        val plan = upload.plan
        if (upload.sharedRefs.isNotEmpty()) endPlacingShare(placed = upload.sharedRefs)
        if (plan.items.isEmpty()) return
        when (val res = transfers.enqueueUploads(plan, policy)) {
            is DomainResult.Failure -> emit(res.error.toUiMessage())
            is DomainResult.Success -> {
                val skipped = if (policy == ConflictPolicy.SKIP) plan.conflicts.size else 0
                when {
                    // The skipped ones are told with those that arrive.
                    res.value.isNotEmpty() -> batches.followUploads(res.value, plan.destinationDir.value, skipped = skipped, say = ::emit)
                    skipped > 0 -> emit(UiMessage.UploadsSkipped(skipped))
                    else -> emit(UiMessage.NothingSelectedToUpload)
                }
            }
        }
    }

    private fun project(tasks: List<TransferTask>) {
        val items = tasks.map { it.toUi() }
        val active = tasks.filter { it.isActive }
        val running = active.mapNotNull { it.state as? TransferState.Running }
        val measured = active.filter { it.hasKnownTotal }
        val done = measured.sumOf { it.bytesDone }
        val total = measured.sumOf { it.bytesTotal }
        val speed = running.sumOf { it.bytesPerSecond }
        val progress = if (active.isNotEmpty() && total > 0L) {
            (done.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            null
        }
        val waitingForNetwork = active.isNotEmpty() && running.isEmpty() &&
            active.any { (it.state as? TransferState.Retrying)?.reason == RetryReason.WAITING_FOR_NETWORK }

        val pctText = progress?.let { " · ${(it * 100).toInt()}%" } ?: ""
        val speedText = if (speed > 0L) " · ${formatSpeed(speed)}" else ""
        val summary = when {
            active.isEmpty() -> null
            waitingForNetwork -> if (active.size == 1) {
                "Sin red · 1 en espera, se reanudará sola"
            } else {
                "Sin red · ${active.size} en espera, se reanudarán solas"
            }
            active.size == 1 -> {
                val single = active.first()
                val verb = when {
                    single.state is TransferState.Preparing -> "Preparando"
                    single.purpose == TransferPurpose.OPEN_PREVIEW -> "Abriendo"
                    single.origin != null -> "Copiando"
                    single.purpose == TransferPurpose.UPLOAD -> "Subiendo"
                    else -> "Descargando"
                }
                val retrying = (single.state as? TransferState.Retrying)?.let { " · reintentando" } ?: ""
                val ff = single.folderFiles
                if (single.isFolderUpload && ff != null) {
                    val countPart = if (ff.found > 0) " · ${ff.done}/${ff.found}${if (ff.listed) "" else "+"}" else ""
                    "$verb ${single.fileName}/$countPart$pctText$speedText$retrying"
                } else {
                    "$verb ${single.fileName}$pctText$speedText$retrying"
                }
            }
            else -> {
                val copies = active.count { it.origin != null }
                val uploads = active.count { it.isUpload } - copies
                val label = listOfNotNull(
                    (active.size - uploads - copies).takeIf { it > 0 }?.let { countLabel(it, "descarga", "descargas") },
                    uploads.takeIf { it > 0 }?.let { countLabel(it, "subida", "subidas") },
                    copies.takeIf { it > 0 }?.let { countLabel(it, "copia", "copias") },
                ).joinToString(" · ")
                "$label$pctText$speedText"
            }
        }

        val telemetry = buildTransferTelemetry(tasks, active, waitingForNetwork, done, total, speed)

        _state.update {
            it.copy(
                items = items,
                activeCount = active.size,
                pausedCount = tasks.count { t -> t.state is TransferState.Paused },
                finishedCount = tasks.count { t -> t.isFinished },
                summary = summary,
                summaryProgress = progress,
                heroTitle = telemetry.heroTitle,
                speedLabel = telemetry.speedLabel,
                etaLabel = telemetry.etaLabel,
                transferredLabel = telemetry.transferredLabel,
                destinationLabel = telemetry.destinationLabel,
                isWaitingForNetwork = waitingForNetwork,
            )
        }
    }

    private data class TransferTelemetry(
        val heroTitle: String?,
        val speedLabel: String?,
        val etaLabel: String?,
        val transferredLabel: String?,
        val destinationLabel: String?,
    )

    private fun buildTransferTelemetry(
        allTasks: List<TransferTask>,
        active: List<TransferTask>,
        waitingForNetwork: Boolean,
        done: Long,
        total: Long,
        speed: Long,
    ): TransferTelemetry {
        val focus = active.ifEmpty { allTasks.filter { it.state is TransferState.Paused } }
        if (focus.isEmpty()) {
            return TransferTelemetry(null, null, null, null, null)
        }
        val focusMeasured = focus.filter { it.hasKnownTotal }
        val focusDone = if (active.isNotEmpty()) done else focusMeasured.sumOf { it.bytesDone }
        val focusTotal = if (active.isNotEmpty()) total else focusMeasured.sumOf { it.bytesTotal }
        val unmeasuredDone = if (focusTotal <= 0L) focus.sumOf { it.bytesDone } else 0L
        return TransferTelemetry(
            heroTitle = buildHeroTitle(focus, active.isEmpty(), waitingForNetwork),
            speedLabel = if (speed > 0L) formatSpeed(speed) else null,
            etaLabel = if (focusTotal > 0L) formatEtaClock(focusTotal - focusDone, speed) else null,
            transferredLabel = when {
                focusTotal > 0L -> "${ByteSizeFormatter.format(focusDone)} / ${ByteSizeFormatter.format(focusTotal)}"
                unmeasuredDone > 0L -> ByteSizeFormatter.format(unmeasuredDone)
                else -> null
            },
            destinationLabel = buildDestinationLabel(focus),
        )
    }

    private fun buildHeroTitle(
        focus: List<TransferTask>,
        allPaused: Boolean,
        waitingForNetwork: Boolean,
    ): String {
        if (waitingForNetwork) return "Sin red"
        if (allPaused) return "En pausa"
        val hostNames = focus.map { it.hostName }.distinct()
        val onlyCopies = focus.all { it.origin != null }
        val onlyUploads = focus.all { it.purpose == TransferPurpose.UPLOAD && it.origin == null }
        val onlyDownloads = focus.all { it.purpose != TransferPurpose.UPLOAD }
        val hostSuffix = hostNames.singleOrNull()
        return when {
            onlyCopies -> if (hostSuffix != null) "Copiando a $hostSuffix" else "Copiando"
            onlyUploads && hostSuffix != null -> "Subiendo a $hostSuffix"
            onlyDownloads && hostSuffix != null -> "Descargando de $hostSuffix"
            onlyUploads -> "Subiendo"
            onlyDownloads -> "Descargando"
            else -> "Transfiriendo"
        }
    }

    private fun buildDestinationLabel(focus: List<TransferTask>): String {
        val destinations = focus.map { task ->
            when (task.purpose) {
                TransferPurpose.UPLOAD -> task.remotePath.parent().value
                TransferPurpose.DOWNLOAD -> transfers.downloadsDisplayLabel
                TransferPurpose.OPEN_PREVIEW -> "caché"
            }
        }.distinct()
        return destinations.singleOrNull() ?: "${destinations.size} destinos"
    }

    private fun TransferTask.toUi(): TransferItemUi {
        val direction = when (purpose) {
            TransferPurpose.DOWNLOAD -> TransferDirectionUi.DOWNLOAD
            TransferPurpose.OPEN_PREVIEW -> TransferDirectionUi.PREVIEW
            TransferPurpose.UPLOAD -> TransferDirectionUi.UPLOAD
        }
        val status = when (state) {
            TransferState.Queued -> TransferStatusUi.QUEUED
            is TransferState.Preparing -> TransferStatusUi.PREPARING
            is TransferState.Running -> TransferStatusUi.RUNNING
            is TransferState.Retrying -> TransferStatusUi.RETRYING
            is TransferState.Paused -> TransferStatusUi.PAUSED
            is TransferState.Completed -> TransferStatusUi.COMPLETED
            is TransferState.Failed -> TransferStatusUi.FAILED
            TransferState.Cancelled -> TransferStatusUi.CANCELLED
        }
        val detail = if (isFolderUpload) {
            folderUploadDetailText(state, folderFiles ?: FolderFiles(), hostName, remotePath, isCopy = origin != null)
        } else {
            when (val s = state) {
                TransferState.Queued -> "En cola…"
                is TransferState.Preparing -> preparingText(s)
                is TransferState.Running -> progressText(s.bytesTransferred, s.totalBytes, s.bytesPerSecond)
                is TransferState.Retrying -> {
                    val reason = when (s.reason) {
                        RetryReason.WAITING_FOR_NETWORK -> "Sin red · se reanudará al volver la conexión"
                        RetryReason.SERVER_UNREACHABLE -> "Servidor inaccesible · reintento ${s.attempt}/${s.maxAttempts}"
                        RetryReason.CONNECTION_LOST -> "Conexión perdida · reintento ${s.attempt}/${s.maxAttempts}"
                    }
                    if (s.totalBytes > 0L) "$reason · ${percentOf(s.bytesTransferred, s.totalBytes)}%" else reason
                }
                is TransferState.Paused -> if (s.totalBytes > 0L) {
                    "En pausa · ${ByteSizeFormatter.format(s.bytesTransferred)} / ${ByteSizeFormatter.format(s.totalBytes)}"
                } else {
                    "En pausa"
                }
                is TransferState.Completed -> when (val outcome = s.outcome) {
                    is TransferOutcome.SavedLocally -> {
                        val size = ByteSizeFormatter.format(outcome.localFile.sizeBytes)
                        val place = if (purpose == TransferPurpose.OPEN_PREVIEW) "Caché temporal" else transfers.downloadsDisplayLabel
                        "$size · $place"
                    }
                    is TransferOutcome.Uploaded -> {
                        val size = ByteSizeFormatter.format(outcome.sizeBytes)
                        val renamed = if (outcome.remotePath.name != fileName) "como ${outcome.remotePath.name} · " else ""
                        "$renamed$size · $hostName:${outcome.remotePath.parent().value}"
                    }
                }
                is TransferState.Failed -> s.error.toShortSpanish()
                TransferState.Cancelled -> "Cancelado"
            }
        }
        val activeOrPaused = status == TransferStatusUi.QUEUED || status == TransferStatusUi.PREPARING ||
            status == TransferStatusUi.RUNNING || status == TransferStatusUi.RETRYING || status == TransferStatusUi.PAUSED
        val completedOutcome = (state as? TransferState.Completed)?.outcome
        return TransferItemUi(
            id = id.value,
            fileName = fileName,
            hostName = hostName,
            direction = direction,
            status = status,
            progressFraction = progressFraction,
            detailText = detail,
            skippedNote = skippedNote(),
            isFolder = isFolderUpload,
            canOpen = completedOutcome != null,
            canShare = completedOutcome is TransferOutcome.SavedLocally,
            canPause = purpose != TransferPurpose.OPEN_PREVIEW &&
                (status == TransferStatusUi.QUEUED || status == TransferStatusUi.RUNNING || status == TransferStatusUi.RETRYING),
            canResume = status == TransferStatusUi.PAUSED,
            canRetry = status == TransferStatusUi.FAILED || status == TransferStatusUi.CANCELLED,
            canCancel = activeOrPaused,
        )
    }

    private fun folderUploadDetailText(
        state: TransferState,
        ff: FolderFiles,
        hostName: String,
        remotePath: RemotePath,
        isCopy: Boolean,
    ): String = when (state) {
        TransferState.Queued -> "En cola…"
        is TransferState.Preparing -> "Buscando archivos…"
        is TransferState.Running -> {
            val filesPart = when {
                ff.found == 0 && !ff.listed -> "Buscando archivos…"
                ff.listed -> "${ff.done} de ${countLabel(ff.found, "archivo", "archivos")}"
                else -> "${ff.done} de ${ff.found}+ archivos"
            }
            val sizePart = when {
                ff.listed && state.totalBytes > 0L ->
                    " · ${ByteSizeFormatter.format(state.bytesTransferred)} / ${ByteSizeFormatter.format(state.totalBytes)}"
                state.bytesTransferred > 0L -> " · ${ByteSizeFormatter.format(state.bytesTransferred)}"
                else -> ""
            }
            "$filesPart$sizePart"
        }
        is TransferState.Retrying -> {
            val reason = when (state.reason) {
                RetryReason.WAITING_FOR_NETWORK -> "Sin red · se reanudará al volver la conexión"
                RetryReason.SERVER_UNREACHABLE -> "Servidor inaccesible · reintento ${state.attempt}/${state.maxAttempts}"
                RetryReason.CONNECTION_LOST -> "Conexión perdida · reintento ${state.attempt}/${state.maxAttempts}"
            }
            if (ff.found > 0) "$reason · ${ff.done}/${ff.found}${if (ff.listed) "" else "+"}" else reason
        }
        is TransferState.Paused -> when {
            ff.listed && ff.found > 0 -> "En pausa · ${ff.done} de ${countLabel(ff.found, "archivo", "archivos")}"
            ff.done > 0 -> "En pausa · ${countLabel(ff.done, "archivo", "archivos")}"
            else -> "En pausa"
        }
        is TransferState.Completed -> {
            val uploaded = state.outcome as? TransferOutcome.Uploaded
            val size = uploaded?.sizeBytes ?: 0L
            val target = uploaded?.remotePath?.value ?: remotePath.value
            if (ff.done == 0) {
                "Carpeta vacía · $hostName:$target"
            } else {
                "${countLabel(ff.done, "archivo", "archivos")} · ${ByteSizeFormatter.format(size)} · $hostName:$target"
            }
        }
        is TransferState.Failed -> if (ff.failed > 0 && ff.done > 0) {
            "${ff.done} de ${ff.found} archivos · ${countLabel(ff.failed, "falló", "fallaron")} · ${state.error.toShortSpanish()}"
        } else {
            state.error.toShortSpanish()
        }
        TransferState.Cancelled -> when {
            ff.done == 0 -> "Cancelado"
            isCopy -> "Cancelado · ${countLabel(ff.done, "archivo copiado", "archivos copiados")}"
            else -> "Cancelado · ${countLabel(ff.done, "archivo subido", "archivos subidos")}"
        }
    }

    /** Under a finished archive that had to leave unreadable files or folders out. */
    private fun TransferTask.skippedNote(): String? {
        val outcome = (state as? TransferState.Completed)?.outcome as? TransferOutcome.SavedLocally ?: return null
        val skipped = outcome.skippedEntries.takeIf { it > 0 } ?: return null
        return if (skipped == 1) {
            "1 elemento omitido: sin permiso o ya no está"
        } else {
            "$skipped elementos omitidos: sin permiso o ya no están"
        }
    }

    /** «Preparando .zip · 1240 archivos · 3,1 GB» while a folder is being listed. */
    private fun preparingText(state: TransferState.Preparing): String =
        if (state.itemsFound == 0) {
            "Preparando .zip…"
        } else {
            "Preparando .zip · ${countLabel(state.itemsFound, "archivo", "archivos")} · " +
                ByteSizeFormatter.format(state.bytesFound)
        }

    private fun progressText(done: Long, total: Long, speed: Long): String {
        val speedText = if (speed > 0L) " · ${formatSpeed(speed)}" else ""
        return when {
            total > 0L -> {
                val eta = formatEta(total - done, speed)?.let { " · $it" } ?: ""
                "${ByteSizeFormatter.format(done)} / ${ByteSizeFormatter.format(total)} (${percentOf(done, total)}%)$speedText$eta"
            }
            done > 0L -> "${ByteSizeFormatter.format(done)}$speedText"
            else -> "Conectando…"
        }
    }

    private fun percentOf(done: Long, total: Long): Int =
        if (total <= 0L) 0 else ((done * 100L) / total).toInt().coerceIn(0, 100)

    private suspend fun emit(message: UiMessage) {
        _effects.emit(TransfersEffect.ShowMessage(message))
    }

    private companion object {
        const val CANCEL_ALL_CONFIRM_BYTES = 5L * 1024L * 1024L
    }
}
