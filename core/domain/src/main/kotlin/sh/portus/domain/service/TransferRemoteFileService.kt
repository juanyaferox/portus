package sh.portus.domain.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import sh.portus.domain.model.ByteRangeSet
import sh.portus.domain.model.ConflictPolicy
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FileKindClassifier
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.FolderUpload
import sh.portus.domain.model.HostId
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.LocalFolderEntry
import sh.portus.domain.model.LocalFolderFile
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.PlannedUpload
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemoteOrigin
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.RetryReason
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.UploadPlan
import sh.portus.domain.model.isUnanswered
import sh.portus.domain.model.localSaveReason
import sh.portus.domain.model.map
import sh.portus.domain.model.mapError
import sh.portus.domain.port.inbound.OpenReadyEvent
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.domain.port.outbound.AlwaysOnlineNetworkMonitor
import sh.portus.domain.port.outbound.ClockPort
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.IdGenerator
import sh.portus.domain.port.outbound.LocalFileGateway
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.NetworkMonitor
import sh.portus.domain.port.outbound.NoLocalSourceGateway
import sh.portus.domain.port.outbound.NoOpTransferBackgroundBridge
import sh.portus.domain.port.outbound.PreferencesRepository
import sh.portus.domain.port.outbound.RandomAccessSink
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.SftpTransferOps
import sh.portus.domain.port.outbound.SmallFile
import sh.portus.domain.port.outbound.SmallUpload
import sh.portus.domain.port.outbound.TransferBackgroundBridge
import sh.portus.domain.port.outbound.UploadSource
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

object MimeTypeResolver {
    fun resolve(fileName: String): String {
        val ext = FileKindClassifier.extensionOf(fileName)
        return when (ext) {
            "txt", "md", "log", "out", "err", "csv",
            "conf", "cfg", "ini", "properties", "service", "inc", "nginx", "env",
            "yml", "yaml", "toml", "json", "xml",
            "sh", "bash", "zsh", "fish",
            "kt", "kts", "java", "rs", "go", "py", "js", "ts", "tsx", "jsx",
            "c", "h", "cpp", "hpp", "cs", "rb", "php", "swift", "sql", "html", "css",
            "gradle", "pem", "pub", "crt",
            -> "text/plain"

            "pdf" -> "application/pdf"

            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "bmp" -> "image/bmp"
            "avif" -> "image/avif"
            "heic" -> "image/heic"
            "heif" -> "image/heif"

            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            "m4a" -> "audio/mp4"

            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"

            "zip" -> "application/zip"
            "gz", "tgz" -> "application/gzip"
            "tar" -> "application/x-tar"
            "7z" -> "application/x-7z-compressed"
            "rar" -> "application/vnd.rar"
            "apk" -> "application/vnd.android.package-archive"

            else -> "application/octet-stream"
        }
    }
}

/**
 * Application-scoped transfer engine (downloads, previews and uploads).
 *
 * - Survives Activity/ViewModel backgrounding (bridged to an Android ForegroundService).
 * - Runs up to N transfers at once (adjustable at runtime); previews always start immediately.
 * - Automatic retries for transient failures that **resume** instead of restarting:
 *   downloads track every persisted byte span, uploads continue from the remote temp file size.
 * - Pause / resume / retry / cancel per transfer, per host or globally.
 * - Uploads land in a hidden temp file and are renamed atomically when complete, so a half
 *   written file never replaces a good one.
 */
class TransferRemoteFileService(
    private val coordinator: SessionCoordinator,
    private val localFileGateway: LocalFileGateway,
    private val clock: ClockPort,
    private val idGenerator: IdGenerator,
    private val dispatchers: DispatcherProvider,
    private val backgroundBridge: TransferBackgroundBridge = NoOpTransferBackgroundBridge,
    maxConcurrentTransfers: Int = DEFAULT_MAX_CONCURRENT,
    private val managerScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.io),
    private val localSourceGateway: LocalSourceGateway = NoLocalSourceGateway,
    private val networkMonitor: NetworkMonitor = AlwaysOnlineNetworkMonitor,
    preferences: PreferencesRepository? = null,
    private val retryPolicy: RetryPolicy = RetryPolicy(),
) : TransferRemoteFileUseCase {

    private enum class Signal { RUN, PAUSE, CANCEL }

    private class TaskControl {
        val signal = MutableStateFlow(Signal.RUN)
        val isCancelled: Boolean get() = signal.value == Signal.CANCEL
        val isPaused: Boolean get() = signal.value == Signal.PAUSE
        val isInterrupted: Boolean get() = signal.value != Signal.RUN
    }

    private enum class WaitOutcome { READY, PAUSED, CANCELLED, GAVE_UP }

    private val permits = AdjustablePermits(maxConcurrentTransfers)
    private val controls = ConcurrentHashMap<TransferId, TaskControl>()
    private val jobs = ConcurrentHashMap<TransferId, Job>()

    /** Those asked to start over whose new run is not among [jobs] yet. */
    private val retrying = ConcurrentHashMap.newKeySet<TransferId>()
    private val uploadSources = ConcurrentHashMap<TransferId, UploadSource>()
    private val folderMemories = ConcurrentHashMap<TransferId, FolderUploadMemory>()
    private val bridgeLock = Any()

    /** So that the access to a file is not let go while another upload of it is being queued. */
    private val accessLock = Mutex()

    /** The hidden files being written, or deleted, right now. */
    private val tempsInUse = ConcurrentHashMap.newKeySet<Pair<HostId, RemotePath>>()

    /** What a folder upload already put on the server, kept across retries so nothing goes up twice. */
    private class FolderUploadMemory(
        val doneFiles: ConcurrentHashMap<String, Long> = ConcurrentHashMap(),
        val createdDirs: MutableSet<RemotePath> = ConcurrentHashMap.newKeySet(),
    )

    @Volatile
    private var autoRetry: Boolean = true

    private val _tasks = MutableStateFlow<List<TransferTask>>(emptyList())
    override val tasks: StateFlow<List<TransferTask>> = _tasks.asStateFlow()

    private val _openReadyEvents = MutableSharedFlow<OpenReadyEvent>(extraBufferCapacity = 16)
    override val openReadyEvents: SharedFlow<OpenReadyEvent> = _openReadyEvents.asSharedFlow()

    override val downloadsDisplayLabel: String
        get() = localFileGateway.downloadsDisplayLabel

    init {
        managerScope.launch {
            coordinator.explicitDisconnects.collect { hostId -> cancelTransfersForHost(hostId) }
        }
        if (preferences != null) {
            managerScope.launch {
                preferences.observePreferences().collect { prefs ->
                    permits.setLimit(prefs.maxConcurrentTransfers.value)
                    autoRetry = prefs.autoRetryTransfers
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Enqueue
    // ---------------------------------------------------------------------------------------------

    override suspend fun enqueueOpenFile(
        hostId: HostId,
        path: RemotePath,
        sizeHintBytes: Long,
    ): DomainResult<TransferId, SftpError> {
        val id = enqueueTask(
            newTask(
                hostId = hostId,
                remotePath = path,
                purpose = TransferPurpose.OPEN_PREVIEW,
                sizeHintBytes = sizeHintBytes,
            ),
        )
        return DomainResult.ok(id)
    }

    override suspend fun enqueueDownloads(
        hostId: HostId,
        paths: List<RemotePath>,
    ): DomainResult<List<TransferId>, SftpError> {
        if (paths.isEmpty()) return DomainResult.ok(emptyList())

        // One stat per selected item: a folder becomes one archive task, listed when it runs.
        val targets = when (val found = statAll(hostId, paths)) {
            is DomainResult.Failure -> return found
            is DomainResult.Success -> found.value
        }

        val queued = targets.map { node ->
            val isFolder = node.isNavigableDirectory
            enqueueTask(
                newTask(
                    hostId = hostId,
                    remotePath = node.path,
                    purpose = TransferPurpose.DOWNLOAD,
                    sizeHintBytes = if (isFolder) -1L else node.sizeBytes,
                    // Only a file's own date: a link has that of the link, not of what it leads to.
                    remoteModifiedAtEpochMillis = (node as? RemoteNode.File)?.modifiedAtEpochMillis ?: 0L,
                    isArchive = isFolder,
                ),
            )
        }
        return DomainResult.ok(queued)
    }

    private suspend fun statAll(hostId: HostId, paths: List<RemotePath>): DomainResult<List<RemoteNode>, SftpError> =
        coordinator.withActiveSession(hostId) { session ->
            val nodes = ArrayList<RemoteNode>(paths.size)
            for (path in paths) {
                when (val st = session.stat(path)) {
                    is DomainResult.Failure -> return@withActiveSession st
                    is DomainResult.Success -> nodes += st.value
                }
            }
            DomainResult.ok(nodes)
        }

    override suspend fun describeLocalSources(refs: List<String>): List<LocalSourceInfo> =
        if (refs.isEmpty()) emptyList() else localSourceGateway.describe(refs)

    override suspend fun saveSharedText(subject: String?, text: String): DomainResult<LocalSourceInfo, SftpError> =
        localSourceGateway.saveText(sharedTextFileName(subject, text), text)

    override suspend fun planUpload(
        hostId: HostId,
        destinationDir: RemotePath,
        refs: List<String>,
    ): DomainResult<UploadPlan, SftpError> {
        if (refs.isEmpty()) return DomainResult.err(SftpError.InvalidPath("(sin archivos)"))
        val sources = localSourceGateway.describe(refs)
        val unreadable = refs.size - sources.size
        if (sources.isEmpty()) return DomainResult.ok(UploadPlan(hostId, destinationDir, emptyList(), unreadable = unreadable))

        val listing = coordinator.withActiveSession(hostId) { session -> session.listDirectory(destinationDir) }
        val existing = when (listing) {
            is DomainResult.Failure -> return listing
            is DomainResult.Success -> listing.value.associateBy { it.name }
        }

        val usedNames = HashSet<String>()
        val items = sources.map { info ->
            val clean = sanitizeRemoteName(info.displayName)
            val name = uniqueName(clean) { candidate -> candidate in usedNames }
            usedNames += name
            val clash = existing[name]
            PlannedUpload(
                source = info,
                remoteName = name,
                conflictsWithExisting = clash != null,
                conflictsWithDirectory = clash?.isNavigableDirectory == true,
            )
        }
        val freeBytes = coordinator.withConnectedSession(hostId) { DomainResult.ok(it.freeBytes(destinationDir)) }.getOrNull()
        return DomainResult.ok(UploadPlan(hostId, destinationDir, items, freeBytes, unreadable))
    }

    override suspend fun uploadFolder(
        hostId: HostId,
        destinationDir: RemotePath,
        folderRef: String,
    ): DomainResult<FolderUpload, SftpError> {
        val unreadable = DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE))
        val folderName = localSourceGateway.folderName(folderRef) ?: return unreadable
        val root = when (val made = makeNewFolder(hostId, destinationDir, sanitizeRemoteName(folderName))) {
            is DomainResult.Failure -> return made
            is DomainResult.Success -> made.value
        }

        val task = newTask(
            hostId = hostId,
            remotePath = root,
            purpose = TransferPurpose.UPLOAD,
            sizeHintBytes = -1L,
            localSourceRef = folderRef,
            folderFiles = FolderFiles(),
        )
        folderMemories[task.id] = FolderUploadMemory().apply { createdDirs.add(root) }
        val id = enqueueUpload(task, folderRef)
        return DomainResult.ok(FolderUpload(root, transfer = id))
    }

    override suspend fun copyBetweenServers(
        from: HostId,
        sources: List<RemotePath>,
        to: HostId,
        destinationDir: RemotePath,
        replacing: Set<RemotePath>,
    ): DomainResult<List<TransferId>, SftpError> {
        val fromName = coordinator.nameOf(from)
        val nodes = when (val found = statAll(from, sources)) {
            is DomainResult.Failure -> return DomainResult.err(found.error.on(fromName))
            is DomainResult.Success -> found.value
        }
        nodes.firstOrNull { it is RemoteNode.File && it.isSpecial }?.let { special ->
            return DomainResult.err(SftpError.Failed(FailureReason.SPECIAL_FILE, special.name))
        }
        // The folders first: if the server refuses one, nothing has been queued yet.
        val folders = HashMap<RemotePath, RemotePath>()
        for (node in nodes.filter { it.isNavigableDirectory }) {
            when (val made = makeNewFolder(to, destinationDir, node.name)) {
                is DomainResult.Failure -> return DomainResult.err(made.error.on(coordinator.nameOf(to)))
                is DomainResult.Success -> folders[node.path] = made.value
            }
        }
        val queued = nodes.map { node ->
            enqueueTask(
                newTask(
                    hostId = to,
                    remotePath = folders[node.path] ?: destinationDir.resolve(node.name),
                    purpose = TransferPurpose.UPLOAD,
                    sizeHintBytes = (node as? RemoteNode.File)?.sizeBytes ?: -1L,
                    localSourceRef = node.path.value,
                    conflictPolicy = if (node.path in replacing) ConflictPolicy.OVERWRITE else ConflictPolicy.KEEP_BOTH,
                    folderFiles = if (node.path in folders) FolderFiles() else null,
                    origin = RemoteOrigin(from, fromName, node.path),
                ),
            )
        }
        return DomainResult.ok(queued)
    }

    /** Makes [name] in [parent]. A folder already there is never merged into: the new one takes the next free name. */
    private suspend fun makeNewFolder(hostId: HostId, parent: RemotePath, name: String): DomainResult<RemotePath, SftpError> {
        val taken = when (val listing = coordinator.withActiveSession(hostId) { it.listDirectory(parent) }) {
            is DomainResult.Failure -> return listing
            is DomainResult.Success -> listing.value.mapTo(HashSet()) { it.name }
        }
        val folder = parent.resolve(uniqueName(name, splitExtension = false) { it in taken })
        return coordinator.withActiveSession(hostId) { session -> ensureRemoteDir(session, folder) }.map { folder }
    }

    private suspend fun ensureRemoteDir(session: SftpSession, dir: RemotePath): DomainResult<Unit, SftpError> {
        val res = session.mkdir(dir)
        // Already a folder (a retry after a dropped link made it): the same end state.
        if (res is DomainResult.Failure && (session.stat(dir) as? DomainResult.Success)?.value !is RemoteNode.Directory) {
            return res
        }
        return DomainResult.ok(Unit)
    }

    /**
     * Where [relative] («2026/dic/foto.jpg») goes in the folder being uploaded, each part a safe remote
     * name; one that comes from a server already is, and stays exactly as it is there.
     */
    private fun TransferTask.resolveInside(relative: String): RemotePath =
        if (origin != null) {
            remotePath.resolve(relative)
        } else {
            relative.split('/').filter { it.isNotEmpty() }.fold(remotePath) { path, part -> path.resolve(sanitizeRemoteName(part)) }
        }

    override suspend fun enqueueUploads(
        plan: UploadPlan,
        policy: ConflictPolicy,
    ): DomainResult<List<TransferId>, SftpError> {
        val enqueued = ArrayList<TransferId>(plan.items.size)
        for (item in plan.items) {
            if (item.conflictsWithExisting && policy == ConflictPolicy.SKIP) continue
            val itemPolicy = when {
                item.conflictsWithDirectory -> ConflictPolicy.KEEP_BOTH
                item.conflictsWithExisting -> policy
                // If a file with that name appears while uploading, never clobber it.
                else -> ConflictPolicy.KEEP_BOTH
            }
            enqueued += enqueueUpload(
                newTask(
                    hostId = plan.hostId,
                    remotePath = plan.destinationDir.resolve(item.remoteName),
                    purpose = TransferPurpose.UPLOAD,
                    sizeHintBytes = item.source.sizeBytes,
                    localSourceRef = item.source.ref,
                    conflictPolicy = itemPolicy,
                ),
                item.source.ref,
            )
        }
        return DomainResult.ok(enqueued)
    }

    /**
     * Queues [task] so that its phone file or folder, [ref], can still be read when its turn comes,
     * even if the app has been left by then: its access is kept or, when it can not be (a share), it
     * is opened right now. What can not be opened is queued as well: it fails in its row, in sight.
     */
    private suspend fun enqueueUpload(task: TransferTask, ref: String): TransferId = accessLock.withLock {
        val openNow = !localSourceGateway.keepAccess(ref) && !task.isFolderUpload && uploadSources.size < MAX_OPEN_AHEAD
        val source = if (openNow) (localSourceGateway.open(ref) as? DomainResult.Success)?.value else null
        enqueueTask(task, uploadSource = source)
    }

    /** Lets go of the phone files of [uploads] that no other needs: one that failed or was cancelled can be retried. */
    private suspend fun releaseAccess(uploads: List<TransferTask>) = accessLock.withLock {
        val needed = _tasks.value.filter { it.state !is TransferState.Completed }.mapNotNullTo(HashSet()) { it.localSourceRef }
        uploads.mapNotNull { it.localSourceRef }.filterNot { it in needed }.forEach { localSourceGateway.releaseAccess(it) }
    }

    // ---------------------------------------------------------------------------------------------
    // Control
    // ---------------------------------------------------------------------------------------------

    override fun pauseTransfer(transferId: TransferId) {
        controls[transferId]?.signal?.compareAndSet(Signal.RUN, Signal.PAUSE)
    }

    override fun resumeTransfer(transferId: TransferId) {
        controls[transferId]?.signal?.compareAndSet(Signal.PAUSE, Signal.RUN)
    }

    override fun pauseAll() {
        _tasks.value.filter { it.isActive && it.purpose != TransferPurpose.OPEN_PREVIEW }
            .forEach { pauseTransfer(it.id) }
    }

    override fun resumeAll() {
        _tasks.value.filter { it.state is TransferState.Paused }.forEach { resumeTransfer(it.id) }
    }

    override fun retryTransfer(transferId: TransferId) {
        val task = taskById(transferId) ?: return
        if (task.state !is TransferState.Failed && task.state !is TransferState.Cancelled) return
        if (!retrying.add(transferId)) return
        managerScope.launch(dispatchers.io) {
            // The run that failed or was cancelled may still be tidying up on the server.
            jobs[transferId]?.join()
            var source: UploadSource? = null
            if (task.isUpload && !task.isFolderUpload) {
                val ref = task.localSourceRef
                if (ref == null) {
                    val unreadable = SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE, task.fileName)
                    updateTaskState(transferId, TransferState.Failed(unreadable))
                    return@launch
                }
                source = when (val opened = openSource(task, ref)) {
                    is DomainResult.Failure -> {
                        updateTaskState(transferId, TransferState.Failed(opened.error))
                        return@launch
                    }
                    is DomainResult.Success -> opened.value
                }
            }
            val control = TaskControl()
            controls[transferId] = control
            source?.let { uploadSources[transferId] = it }
            updateTaskState(transferId, TransferState.Queued)
            notifyBridgeActive()
            launchJob(transferId, control)
        }.invokeOnCompletion { retrying.remove(transferId) }
    }

    override fun cancelTransfer(transferId: TransferId) {
        controls[transferId]?.signal?.value = Signal.CANCEL
        jobs[transferId]?.cancel()
        updateTaskStateIf(transferId, TransferState.Cancelled) { it.isUnfinished }
        notifyBridgeActive()
    }

    override fun cancelAllActive() {
        _tasks.value.filter { it.isUnfinished }.forEach { cancelTransfer(it.id) }
    }

    override fun cancelTransfersForHost(hostId: HostId) {
        _tasks.value.filter { it.involves(hostId) && it.isUnfinished }.forEach { cancelTransfer(it.id) }
    }

    override fun clearFinished() = removeFinished { true }

    override fun dismissTransfer(transferId: TransferId) = removeFinished { it.id == transferId }

    private fun removeFinished(which: (TransferTask) -> Boolean) {
        val removed = _tasks.getAndUpdate { list -> list.filterNot { it.isFinished && which(it) } }
            .filter { it.isFinished && which(it) }
        removed.forEach { folderMemories.remove(it.id) }
        managerScope.launch(dispatchers.io) { releaseAccess(removed) }
    }

    override fun notifyLocalFileOpened(localFilePath: String) {
        backgroundBridge.onLocalFileOpened(localFilePath)
    }

    // ---------------------------------------------------------------------------------------------
    // Execution
    // ---------------------------------------------------------------------------------------------

    private fun newTask(
        hostId: HostId,
        remotePath: RemotePath,
        purpose: TransferPurpose,
        sizeHintBytes: Long,
        remoteModifiedAtEpochMillis: Long = 0L,
        localSourceRef: String? = null,
        conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
        isArchive: Boolean = false,
        folderFiles: FolderFiles? = null,
        origin: RemoteOrigin? = null,
    ): TransferTask = TransferTask(
        id = TransferId(idGenerator.nextId()),
        hostId = hostId,
        hostName = coordinator.sessions.value[hostId]?.hostName ?: hostId.value,
        remotePath = remotePath,
        fileName = if (isArchive) FolderArchive.fileNameFor(remotePath) else remotePath.name,
        purpose = purpose,
        state = TransferState.Queued,
        createdAtEpochMillis = clock.nowEpochMillis(),
        sizeHintBytes = sizeHintBytes,
        remoteModifiedAtEpochMillis = remoteModifiedAtEpochMillis,
        localSourceRef = localSourceRef,
        conflictPolicy = conflictPolicy,
        isArchive = isArchive,
        folderFiles = folderFiles,
        origin = origin,
    )

    private fun enqueueTask(task: TransferTask, uploadSource: UploadSource? = null): TransferId {
        val control = TaskControl()
        controls[task.id] = control
        uploadSource?.let { uploadSources[task.id] = it }
        _tasks.update { current -> listOf(task) + current }
        notifyBridgeActive()
        launchJob(task.id, control)
        return task.id
    }

    /**
     * The source of an upload: the one opened when it was queued, or, for one queued without (its
     * access is kept), opened now that its turn has come. Either is closed when the run ends.
     */
    private suspend fun sourceFor(task: TransferTask): DomainResult<UploadSource, SftpError> {
        uploadSources[task.id]?.let { return DomainResult.ok(it) }
        val ref = task.localSourceRef
            ?: return DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE, task.fileName))
        return when (val opened = openSource(task, ref)) {
            is DomainResult.Failure -> opened
            is DomainResult.Success -> opened.also { uploadSources[task.id] = it.value }
        }
    }

    /** [ref], a file of the phone or, in a copy between servers, a path of the other one. */
    private suspend fun openSource(task: TransferTask, ref: String): DomainResult<UploadSource, SftpError> =
        if (task.origin != null) {
            DomainResult.ok(ServerUploadSource(coordinator, task.origin.hostId, RemotePath.of(ref)))
        } else {
            localSourceGateway.open(ref)
        }

    /** One attempt to send [source] from [startOffset] on; one that is on another server is read meanwhile. */
    private suspend fun SftpTransferOps.send(
        source: UploadSource,
        destination: RemotePath,
        startOffset: Long,
        control: TaskControl,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
    ): DomainResult<Long, SftpError> {
        val upload = suspend {
            uploadFrom(
                destination = destination,
                source = source,
                startOffset = startOffset,
                truncate = startOffset == 0L,
                onProgress = onProgress,
                isCancelled = { control.isInterrupted },
            )
        }
        return if (source is ServerUploadSource) source.feeding(startOffset, { control.isInterrupted }, upload) else upload()
    }

    private fun launchJob(id: TransferId, control: TaskControl) {
        // LAZY + register-then-start: the job can never finish before it is tracked in [jobs].
        val job = managerScope.launch(dispatchers.io, start = CoroutineStart.LAZY) {
            try {
                runTask(id, control)
            } catch (ce: CancellationException) {
                updateTaskStateIf(id, TransferState.Cancelled) { it.isUnfinished }
                throw ce
            } finally {
                controls.remove(id, control)
                // The source this run read from, opened when queued or when it started: a later
                // retry opens (and owns) its own.
                uploadSources.remove(id)?.let { runCatching { it.close() } }
                val self = currentCoroutineContext()[Job]
                if (self != null) jobs.remove(id, self)
                notifyBridgeActive()
            }
        }
        jobs[id] = job
        job.start()
    }

    private suspend fun runTask(id: TransferId, control: TaskControl) {
        val task = taskById(id) ?: return
        val lease = PermitLease(permits, enabled = task.purpose != TransferPurpose.OPEN_PREVIEW)
        try {
            lease.acquire()
            if (control.isCancelled) {
                updateTaskState(id, TransferState.Cancelled)
                return
            }
            when {
                task.isFolderUpload -> finishFolderUpload(task, control, runFolderUpload(task, control, lease))
                task.isUpload -> finishUpload(task, control, runUpload(task, control, lease))
                task.isArchive -> finishDownload(task, control, runArchiveDownload(task, control, lease))
                else -> finishDownload(
                    task,
                    control,
                    runDownload(task, control, lease).map { TransferOutcome.SavedLocally(it) },
                )
            }
        } finally {
            lease.release()
        }
    }

    /**
     * Shared attempt loop: runs [attempt] until it succeeds, the error is permanent, retries are
     * exhausted or the user cancels. Pauses release the concurrency permit while waiting.
     * Each attempt shows [attemptState], unless the task already shows a state of that kind
     * (the files of an archive go one after another without resetting the speed).
     */
    private suspend fun <T> runAttempts(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
        tracker: TransferProgressTracker,
        attemptState: () -> TransferState = {
            TransferState.Running(tracker.currentBytes(), tracker.currentTotal().coerceAtLeast(0L), 0L)
        },
        attempt: suspend () -> DomainResult<T, SftpError>,
    ): DomainResult<T, SftpError> {
        var retries = 0
        var spuriousCancels = 0
        while (true) {
            when (control.signal.value) {
                Signal.CANCEL -> return DomainResult.err(SftpError.Cancelled)
                Signal.PAUSE -> {
                    if (awaitResume(task, control, lease, tracker) == WaitOutcome.CANCELLED) {
                        return DomainResult.err(SftpError.Cancelled)
                    }
                    continue
                }
                Signal.RUN -> Unit
            }

            val shown = attemptState()
            updateTaskStateIf(task.id, shown) { it.state::class != shown::class }
            notifyBridgeActive()

            val result = attempt()
            if (result is DomainResult.Success) return result
            val error = (result as DomainResult.Failure).error

            when {
                control.isCancelled -> return DomainResult.err(SftpError.Cancelled)
                control.isPaused -> continue
                // Paused and resumed before the engine noticed: just start a new attempt.
                error is SftpError.Cancelled -> if (++spuriousCancels <= 3) continue else return result
                !autoRetry || !retryPolicy.isRetryable(error) || retries >= retryPolicy.maxRetries -> return result
            }

            retries++
            when (awaitRetry(task, control, lease, tracker, retries, error)) {
                WaitOutcome.READY, WaitOutcome.PAUSED -> Unit
                WaitOutcome.CANCELLED -> return DomainResult.err(SftpError.Cancelled)
                WaitOutcome.GAVE_UP -> return DomainResult.err(
                    SftpError.Disconnected("Sin conexión de red durante demasiado tiempo"),
                )
            }
        }
    }

    private suspend fun awaitResume(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
        tracker: TransferProgressTracker,
    ): WaitOutcome {
        lease.release()
        updateTaskState(
            task.id,
            TransferState.Paused(tracker.currentBytes(), tracker.currentTotal().coerceAtLeast(0L)),
        )
        notifyBridgeActive()
        val signal = control.signal.first { it != Signal.PAUSE }
        if (signal == Signal.CANCEL) return WaitOutcome.CANCELLED
        updateTaskState(task.id, TransferState.Queued)
        notifyBridgeActive()
        lease.acquire()
        return if (control.isCancelled) WaitOutcome.CANCELLED else WaitOutcome.READY
    }

    private suspend fun awaitRetry(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
        tracker: TransferProgressTracker,
        retryNumber: Int,
        error: SftpError,
    ): WaitOutcome {
        lease.release()
        val done = tracker.currentBytes()
        val total = tracker.currentTotal().coerceAtLeast(0L)

        fun showRetrying(reason: RetryReason, nextAt: Long) {
            updateTaskState(
                task.id,
                TransferState.Retrying(
                    attempt = retryNumber,
                    maxAttempts = retryPolicy.maxRetries,
                    nextAttemptAtEpochMillis = nextAt,
                    reason = reason,
                    bytesTransferred = done,
                    totalBytes = total,
                ),
            )
            notifyBridgeActive()
        }

        if (!networkMonitor.status.value.isOnline) {
            showRetrying(RetryReason.WAITING_FOR_NETWORK, 0L)
            val outcome = withTimeoutOrNull(retryPolicy.maxOfflineWaitMillis) {
                combine(networkMonitor.status, control.signal) { status, signal -> status.isOnline to signal }
                    .first { (online, signal) -> online || signal != Signal.RUN }
            } ?: return WaitOutcome.GAVE_UP
            when (outcome.second) {
                Signal.CANCEL -> return WaitOutcome.CANCELLED
                Signal.PAUSE -> return WaitOutcome.PAUSED
                Signal.RUN -> Unit
            }
            if (interruptibleDelay(control, retryPolicy.networkSettleMillis)) {
                return if (control.isCancelled) WaitOutcome.CANCELLED else WaitOutcome.PAUSED
            }
        } else {
            val delayMs = retryPolicy.delayForRetry(retryNumber)
            val reason = if (error is SftpError.Unreachable) RetryReason.SERVER_UNREACHABLE else RetryReason.CONNECTION_LOST
            showRetrying(reason, clock.nowEpochMillis() + delayMs)
            if (interruptibleDelay(control, delayMs)) {
                return if (control.isCancelled) WaitOutcome.CANCELLED else WaitOutcome.PAUSED
            }
        }

        updateTaskState(task.id, TransferState.Queued)
        notifyBridgeActive()
        lease.acquire()
        return if (control.isCancelled) WaitOutcome.CANCELLED else WaitOutcome.READY
    }

    /** Waits [millis]; returns true when interrupted early by a pause or cancel request. */
    private suspend fun interruptibleDelay(control: TaskControl, millis: Long): Boolean {
        if (millis <= 0L) return control.isInterrupted
        val interrupted = withTimeoutOrNull(millis) { control.signal.first { it != Signal.RUN } }
        return interrupted != null
    }

    // ---------------------------------------------------------------------------------------------
    // Downloads & previews
    // ---------------------------------------------------------------------------------------------

    private suspend fun runDownload(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
    ): DomainResult<LocalFileRef, SftpError> {
        val mime = MimeTypeResolver.resolve(task.fileName)
        val tracker = progressTrackerFor(task)
        tracker.startAttempt(0L, task.sizeHintBytes)

        return if (localFileGateway.supportsRandomAccessWrite) {
            val persisted = ByteRangeSet()
            var knownTotal = task.sizeHintBytes
            val writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError> = { rawSink ->
                val sink = TrackingRandomAccessSink(rawSink, persisted)
                runAttempts(task, control, lease, tracker) {
                    coordinator.withActiveSession(task.hostId) { session ->
                        val ops = session.transferOps
                            ?: return@withActiveSession DomainResult.err(
                                SftpError.Failed(FailureReason.NOT_SUPPORTED),
                            )
                        val already = persisted.coveredBytes()
                        if (already > 0L && knownTotal > 0L) {
                            // Resuming: the remote file must still be the one we started with.
                            when (val st = session.stat(task.remotePath)) {
                                is DomainResult.Failure -> return@withActiveSession st
                                is DomainResult.Success -> if (st.value.sizeBytes != knownTotal) {
                                    return@withActiveSession DomainResult.err(
                                        SftpError.Failed(FailureReason.REMOTE_FILE_CHANGED),
                                    )
                                }
                            }
                        }
                        tracker.startAttempt(already, knownTotal)
                        ops.downloadToRandomAccess(
                            path = task.remotePath,
                            destination = sink,
                            onProgress = { done, total ->
                                if (total > 0L) knownTotal = total
                                tracker.onProgress(done, total)
                            },
                            isCancelled = { control.isInterrupted },
                            skip = persisted.snapshot(),
                        )
                    }
                }
            }
            when (task.purpose) {
                TransferPurpose.OPEN_PREVIEW -> localFileGateway.writeRandomAccessToCache(task.fileName, mime, writer)
                else -> localFileGateway.writeRandomAccessToDownloads(task.fileName, mime, task.remoteModifiedAtEpochMillis, writer)
            }
        } else {
            val writer: suspend (OutputStream) -> DomainResult<Long, SftpError> = { rawOut ->
                val out = CountingOutputStream(rawOut)
                runAttempts(task, control, lease, tracker) {
                    if (out.count > 0L) {
                        // A plain stream cannot be rewound: resuming would corrupt the file.
                        DomainResult.err(SftpError.Failed(FailureReason.NOT_RESUMABLE))
                    } else {
                        coordinator.withActiveSession(task.hostId) { session ->
                            val ops = session.transferOps
                                ?: return@withActiveSession DomainResult.err(
                                    SftpError.Failed(FailureReason.NOT_SUPPORTED),
                                )
                            ops.downloadTo(
                                path = task.remotePath,
                                destination = out,
                                onProgress = tracker::onProgress,
                                isCancelled = { control.isInterrupted },
                            )
                        }
                    }
                }
            }
            when (task.purpose) {
                TransferPurpose.OPEN_PREVIEW -> localFileGateway.writeStreamToCache(task.fileName, mime, writer)
                else -> localFileGateway.writeStreamToDownloads(task.fileName, mime, task.remoteModifiedAtEpochMillis, writer)
            }
        }
    }

    private suspend fun finishDownload(
        task: TransferTask,
        control: TaskControl,
        result: DomainResult<TransferOutcome.SavedLocally, SftpError>,
    ) {
        when (result) {
            is DomainResult.Success -> {
                val localRef = result.value.localFile
                reportTerminal(task.id, TransferState.Completed(result.value)) {
                    backgroundBridge.onTransferCompleted(it, localRef)
                }
                // Stop/clear the ongoing foreground notification BEFORE opening the file.
                notifyBridgeActive()
                if (task.purpose == TransferPurpose.OPEN_PREVIEW) {
                    _openReadyEvents.emit(OpenReadyEvent(task.id, task.hostId, task.remotePath, localRef))
                }
            }
            is DomainResult.Failure -> markFailure(task, control, result.error)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Folder archives
    // ---------------------------------------------------------------------------------------------

    /** Bytes packed so far and the expected total, which grows or shrinks as real sizes show up. */
    private class ArchiveProgress(var done: Long, var total: Long, var skipped: Int)

    /**
     * Downloads a whole folder as one ZIP in Downloads. First it lists the folder (Preparing), then
     * packs file after file: a dropped connection repeats only the file being packed, and files that
     * can no longer be read are left out and counted.
     */
    private suspend fun runArchiveDownload(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
    ): DomainResult<TransferOutcome.SavedLocally, SftpError> {
        val tracker = progressTrackerFor(task)
        val plan = when (val planned = planArchive(task, control, lease, tracker)) {
            is DomainResult.Failure -> return planned
            is DomainResult.Success -> planned.value
        }
        val progress = ArchiveProgress(done = 0L, total = plan.totalBytes, skipped = plan.skippedFolders)
        tracker.startAttempt(0L, progress.total)
        val saved = localFileGateway.writeRandomAccessToDownloads(task.fileName, FolderArchive.MIME_TYPE) { sink ->
            try {
                writeArchive(task, control, lease, tracker, ZipArchiveWriter(sink), plan, progress)
            } catch (io: IOException) {
                DomainResult.err(SftpError.Unknown(io.message ?: "No se pudo escribir ${task.fileName}"))
            }
        }
        return saved.map { TransferOutcome.SavedLocally(it, skippedEntries = progress.skipped) }
    }

    private suspend fun planArchive(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
        tracker: TransferProgressTracker,
    ): DomainResult<ArchivePlan, SftpError> {
        var lastShownAt = 0L
        val showFound: (Int, Long) -> Unit = { items, bytes ->
            val now = System.nanoTime()
            if (now - lastShownAt >= PROGRESS_THROTTLE_MS * 1_000_000L) {
                lastShownAt = now
                updateTaskStateIf(task.id, TransferState.Preparing(items, bytes)) { it.state is TransferState.Preparing }
                notifyBridgeActive()
            }
        }
        return runAttempts(task, control, lease, tracker, attemptState = { TransferState.Preparing(0, 0L) }) {
            coordinator.withActiveSession(task.hostId) { session ->
                val root = when (val st = session.stat(task.remotePath)) {
                    is DomainResult.Failure -> return@withActiveSession st
                    is DomainResult.Success -> st.value
                }
                if (!root.isNavigableDirectory) {
                    return@withActiveSession DomainResult.err(SftpError.NotADirectory(task.remotePath))
                }
                val rootName = if (task.remotePath.isRoot) "raiz" else task.remotePath.name
                FolderArchiveScanner(session, isInterrupted = { control.isInterrupted }, onProgress = showFound)
                    .scan(root, rootName)
            }
        }
    }

    private suspend fun writeArchive(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
        tracker: TransferProgressTracker,
        zip: ZipArchiveWriter,
        plan: ArchivePlan,
        progress: ArchiveProgress,
    ): DomainResult<Long, SftpError> {
        val ahead = ArchiveReadAhead(plan.items, isInterrupted = { control.isInterrupted })
        for ((index, item) in plan.items.withIndex()) {
            when (item) {
                is ArchiveItem.Folder -> zip.addFolder(item.zipPath, item.modifiedAtEpochMillis, item.mode)
                is ArchiveItem.File -> {
                    val readAhead: suspend (SftpTransferOps) -> ByteArray? = { ops ->
                        ahead.contentsAt(index) { files -> ops.readSmallFiles(files, isCancelled = { control.isInterrupted }) }
                    }
                    when (val packed = packArchiveFile(task, control, lease, tracker, zip, item, progress, readAhead)) {
                        is DomainResult.Success -> {
                            progress.done += packed.value
                            progress.total += packed.value - item.plannedBytes
                        }
                        is DomainResult.Failure -> {
                            if (!packed.error.isSkippable()) return packed
                            progress.skipped++
                            progress.total -= item.plannedBytes
                            if (tracker.currentBytes() > progress.done) tracker.startAttempt(progress.done, progress.total)
                        }
                    }
                }
            }
        }
        return DomainResult.ok(zip.finish())
    }

    private suspend fun packArchiveFile(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
        tracker: TransferProgressTracker,
        zip: ZipArchiveWriter,
        item: ArchiveItem.File,
        progress: ArchiveProgress,
        readAhead: suspend (SftpTransferOps) -> ByteArray?,
    ): DomainResult<Long, SftpError> {
        val mark = zip.position
        val planned = item.plannedBytes
        var attempts = 0
        val packed = runAttempts(task, control, lease, tracker) {
            coordinator.withActiveSession(task.hostId) { session ->
                val ops = session.transferOps
                    ?: return@withActiveSession DomainResult.err(
                        SftpError.Unknown("El motor SFTP no soporta transferencias"),
                    )
                // Every attempt (a reconnection inside withActiveSession too) packs the file anew.
                zip.rewindTo(mark)
                if (attempts++ > 0) tracker.startAttempt(progress.done, progress.total)
                val contents = readAhead(ops)
                val entry = zip.beginFile(
                    zipPath = item.zipPath,
                    modifiedAtEpochMillis = item.modifiedAtEpochMillis,
                    mode = item.mode,
                    compress = !FolderArchive.isAlreadyCompressed(item.zipPath),
                    sizeHint = item.sizeBytes,
                )
                val onProgress = { bytes: Long, fileSize: Long ->
                    val size = if (fileSize > 0L) fileSize else planned
                    tracker.onProgress(progress.done + bytes, progress.total - planned + size)
                }
                val downloaded = if (contents == null) {
                    ops.downloadTo(item.remotePath, destination = entry, onProgress, isCancelled = { control.isInterrupted })
                } else {
                    try {
                        entry.write(contents)
                        onProgress(planned, planned)
                        DomainResult.ok(planned)
                    } catch (io: IOException) {
                        DomainResult.err(SftpError.Failed(io.localSaveReason()))
                    }
                }
                if (downloaded is DomainResult.Success) zip.finishFile()
                downloaded
            }
        }
        // A file that did not make it leaves nothing behind, whether the run goes on or stops.
        if (packed is DomainResult.Failure) zip.rewindTo(mark)
        return packed
    }

    // ---------------------------------------------------------------------------------------------
    // Uploads
    // ---------------------------------------------------------------------------------------------

    private suspend fun runUpload(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
    ): DomainResult<RemotePath, SftpError> {
        val source = when (val opened = sourceFor(task)) {
            is DomainResult.Failure -> return opened
            is DomainResult.Success -> opened.value
        }
        val finalPath = task.remotePath
        val tempPath = takeTemp(task.hostId, finalPath)
        val tracker = progressTrackerFor(task)
        var knownTotal = if (source.sizeBytes >= 0L) source.sizeBytes else task.sizeHintBytes
        tracker.startAttempt(0L, knownTotal)
        var started = false

        val result = runUploadAttempts(task, control, lease, tracker, tempPath) {
            coordinator.withActiveSession(task.hostId) { session ->
                val ops = session.transferOps
                    ?: return@withActiveSession DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
                val startOffset = if (!started) 0L else when (val resumed = resumeOffsetFor(session, tempPath, source, knownTotal)) {
                    is DomainResult.Failure -> return@withActiveSession resumed
                    is DomainResult.Success -> resumed.value
                }
                started = true
                tracker.startAttempt(startOffset, knownTotal)
                val uploaded = ops.send(source, tempPath, startOffset, control) { done, total ->
                    if (total > 0L) knownTotal = total
                    tracker.onProgress(done, total)
                }
                when (uploaded) {
                    is DomainResult.Failure -> uploaded
                    is DomainResult.Success -> {
                        if (knownTotal < 0L) knownTotal = uploaded.value
                        session.place(tempPath, finalPath, replacing = task.conflictPolicy == ConflictPolicy.OVERWRITE, takesMode = true)
                    }
                }
            }
        }

        val folder = finalPath.parent()
        if (result is DomainResult.Failure && result.error is SftpError.NotFound && isGone(task.hostId, folder)) {
            return DomainResult.err(task.told(SftpError.NotFound(folder)))
        }
        return result.mapError { task.told(it, source) }
    }

    /** [error] as the user is told it: in a copy between servers, also which of the two it is about, the one of [source] or the other. */
    private fun TransferTask.told(error: SftpError, source: UploadSource? = null): SftpError = when {
        origin == null || error is SftpError.OnServer -> error
        source is ServerUploadSource && source.failure == error -> error.on(origin.hostName)
        else -> error.on(hostName)
    }

    /**
     * [runAttempts] for a file sent to [tempPath], given back at the end: also when its coroutine is
     * cancelled, which is what cancelling an upload does.
     */
    private suspend fun <T> runUploadAttempts(
        task: TransferTask,
        control: TaskControl,
        lease: PermitLease,
        tracker: TransferProgressTracker,
        tempPath: RemotePath,
        attempt: suspend () -> DomainResult<T, SftpError>,
    ): DomainResult<T, SftpError> {
        var arrived = false
        try {
            return runAttempts(task, control, lease, tracker, attempt = attempt).also { arrived = it is DomainResult.Success }
        } finally {
            giveBackTemp(task.hostId, tempPath, isHalfWritten = !arrived)
        }
    }

    /** The hidden file that [finalPath] goes up to: one that no other upload is writing or has still to delete. */
    private fun takeTemp(hostId: HostId, finalPath: RemotePath): RemotePath =
        generateSequence(1) { it + 1 }.map { uploadTempPathFor(finalPath, it) }.first { tempsInUse.add(hostId to it) }

    /** Another upload may use [temp] from now on or, if it [isHalfWritten], once it is deleted: it must not stay hidden on the server. */
    private fun giveBackTemp(hostId: HostId, temp: RemotePath, isHalfWritten: Boolean) {
        if (!isHalfWritten) {
            tempsInUse -= hostId to temp
            return
        }
        // Apart from the job of the upload, which may be the cancelled one.
        managerScope.launch(dispatchers.io) {
            runCatching {
                withTimeoutOrNull(CLEANUP_TIMEOUT_MS) {
                    coordinator.withConnectedSession(hostId) { session -> session.delete(temp, recursive = false) }
                }
            }
        }.invokeOnCompletion { tempsInUse -= hostId to temp }
    }

    /** Whether [folder], where an upload was going, is no longer on the server. */
    private suspend fun isGone(hostId: HostId, folder: RemotePath): Boolean {
        val found = coordinator.withActiveSession(hostId) { session -> session.stat(folder) }
        return found is DomainResult.Failure && found.error is SftpError.NotFound
    }

    private suspend fun resumeOffsetFor(
        session: SftpSession,
        tempPath: RemotePath,
        source: UploadSource,
        knownTotal: Long,
    ): DomainResult<Long, SftpError> {
        val remoteSize = when (val st = session.stat(tempPath)) {
            is DomainResult.Success -> st.value.sizeBytes
            is DomainResult.Failure -> return if (st.error.isUnanswered) st else DomainResult.ok(0L)
        }
        if (remoteSize <= 0L) return DomainResult.ok(0L)
        if (knownTotal in 0 until remoteSize) return DomainResult.ok(0L) // stale/foreign temp file: start over
        // Rewrite a small tail as insurance against a torn last write before the link dropped.
        val safe = (remoteSize - UPLOAD_RESUME_SAFETY_BYTES).coerceAtLeast(0L)
        return DomainResult.ok(if (source.isSeekable) safe else remoteSize)
    }

    private suspend fun finishUpload(
        task: TransferTask,
        control: TaskControl,
        result: DomainResult<RemotePath, SftpError>,
    ) {
        when (result) {
            is DomainResult.Success -> {
                val finalPath = result.value
                val size = (taskById(task.id)?.bytesTotal ?: -1L).let { if (it >= 0L) it else task.sizeHintBytes }
                reportTerminal(
                    task.id,
                    TransferState.Completed(TransferOutcome.Uploaded(finalPath, size.coerceAtLeast(0L))),
                ) { backgroundBridge.onUploadCompleted(it, finalPath) }
                releaseAccess(listOf(task))
            }
            is DomainResult.Failure -> markFailure(task, control, result.error)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Folder uploads
    // ---------------------------------------------------------------------------------------------

    /**
     * Uploads a whole phone folder as one transfer: walks the phone tree as a stream while workers
     * create subfolders on demand and upload files side by side (up to the concurrency limit).
     */
    private suspend fun runFolderUpload(
        task: TransferTask,
        control: TaskControl,
        outerLease: PermitLease,
    ): DomainResult<TransferOutcome.Uploaded, SftpError> {
        val folderRef = task.localSourceRef
            ?: return DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE))
        val memory = folderMemories.computeIfAbsent(task.id) {
            FolderUploadMemory().apply { createdDirs.add(task.remotePath) }
        }
        val tracker = progressTrackerFor(task)
        val dirMutex = Mutex()
        val stateLock = Any()
        var found = 0
        var done = 0
        var failed = 0
        var listed = false
        var completedBytes = 0L
        var totalBytes = 0L
        val inFlight = HashMap<String, Long>()
        val plannedSizes = HashMap<String, Long>()

        fun publishFolderFiles() {
            val snap = synchronized(stateLock) { FolderFiles(found = found, done = done, failed = failed, listed = listed) }
            updateTaskFolderFiles(task.id, snap)
        }

        fun reportProgress() {
            val (transferred, total) = synchronized(stateLock) {
                (completedBytes + inFlight.values.sum()) to totalBytes
            }
            tracker.onProgress(transferred, total)
        }

        // Release the single task-level permit so workers draw directly from the shared pool.
        outerLease.release()

        val fatalError = AtomicReference<SftpError?>(null)
        val firstFileError = AtomicReference<SftpError?>(null)
        val walkError = AtomicReference<SftpError?>(null)

        // «Not found» is one file's problem, unless the folder all of them go into was deleted.
        suspend fun SftpError.isFileScoped(): Boolean = when (this) {
            is SftpError.NotFound -> !isGone(task.hostId, task.remotePath)
            is SftpError.Failed -> reason == FailureReason.LOCAL_FILE_UNREADABLE || reason == FailureReason.REMOTE_FILE_CHANGED
            else -> isSkippable()
        }

        suspend fun awaitPauseIfNeeded(): Boolean {
            if (!control.isPaused) return !control.isCancelled
            updateTaskStateIf(
                task.id,
                TransferState.Paused(tracker.currentBytes(), tracker.currentTotal().coerceAtLeast(0L)),
            ) { it.isUnfinished && it.state !is TransferState.Paused }
            notifyBridgeActive()
            return control.signal.first { it != Signal.PAUSE } != Signal.CANCEL
        }

        suspend fun ensureDir(dir: RemotePath, workerLease: PermitLease): DomainResult<Unit, SftpError> {
            if (dir in memory.createdDirs) return DomainResult.ok(Unit)
            // Whoever makes the folder may need its place in the queue back: nobody waits for it holding one.
            if (!dirMutex.tryLock()) {
                workerLease.release()
                dirMutex.lock()
            }
            try {
                workerLease.acquire()
                if (dir in memory.createdDirs) return DomainResult.ok(Unit)
                val ancestors = ArrayDeque<RemotePath>()
                var cur = dir
                while (cur != task.remotePath && cur !in memory.createdDirs && cur != RemotePath.ROOT) {
                    ancestors.addFirst(cur)
                    cur = cur.parent()
                }
                for (target in ancestors) {
                    val made = runAttempts(task, control, workerLease, tracker) {
                        coordinator.withActiveSession(task.hostId) { session -> ensureRemoteDir(session, target) }
                    }
                    if (made is DomainResult.Failure) return made
                    memory.createdDirs.add(target)
                }
                return DomainResult.ok(Unit)
            } finally {
                dirMutex.unlock()
            }
        }

        /** All of [file], to go to [destination], if it is as small now as its folder said. */
        suspend fun readWhole(file: LocalFolderFile, destination: RemotePath, temporary: RemotePath): SmallUpload? {
            val source = (localSourceGateway.open(file.ref) as? DomainResult.Success)?.value ?: return null
            try {
                if (source.sizeBytes !in 0L..SmallFilesRoom.MAX_FILE_BYTES) return null
                val contents = ByteArray(source.sizeBytes.toInt())
                var filled = 0
                while (filled < contents.size) {
                    val read = source.readAt(filled.toLong(), contents, filled, contents.size - filled)
                    if (read <= 0) return null
                    filled += read
                }
                return SmallUpload(destination, temporary, contents, source.modifiedAtEpochMillis)
            } catch (_: Exception) {
                return null
            } finally {
                runCatching { source.close() }
            }
        }

        /** The contents of those of [files], on the server [hostId], that are as small now as their folder said. */
        suspend fun readTogether(hostId: HostId, files: List<LocalFolderFile>): Map<RemotePath, ByteArray> {
            val asked = files.map { SmallFile(RemotePath.of(it.ref), it.sizeBytes.toInt()) }
            val read = coordinator.withConnectedSession(hostId) { session ->
                DomainResult.ok(session.transferOps?.readSmallFiles(asked, isCancelled = { control.isInterrupted }).orEmpty())
            }
            return (read as? DomainResult.Success)?.value.orEmpty()
        }

        fun fileArrived(file: LocalFolderFile, finalSize: Long) {
            memory.doneFiles[file.relativePath] = finalSize
            synchronized(stateLock) {
                inFlight.remove(file.relativePath)
                val prev = plannedSizes.remove(file.relativePath) ?: 0L
                totalBytes = (totalBytes - prev + finalSize).coerceAtLeast(0L)
                completedBytes += finalSize
                done++
            }
            publishFolderFiles()
            reportProgress()
        }

        /**
         * Uploads small files together and returns the ones that did not make it, for [uploadOneFile] to
         * retry, wait for or count as failed.
         */
        suspend fun uploadTogether(files: List<LocalFolderFile>, workerLease: PermitLease): List<LocalFolderFile> {
            val temps = ArrayList<RemotePath>()
            val fromServer = task.origin?.let { readTogether(it.hostId, files) }
            try {
                val uploads = LinkedHashMap<LocalFolderFile, SmallUpload>()
                for (file in files) {
                    val finalPath = task.resolveInside(file.relativePath)
                    val parentRes = ensureDir(finalPath.parent(), workerLease)
                    if (parentRes is DomainResult.Failure && !parentRes.error.isFileScoped() && parentRes.error !is SftpError.Cancelled) {
                        fatalError.compareAndSet(null, parentRes.error)
                    }
                    if (control.isCancelled || fatalError.get() != null) return files
                    if (parentRes is DomainResult.Success) {
                        val temp = takeTemp(task.hostId, finalPath).also(temps::add)
                        val upload = if (fromServer == null) readWhole(file, finalPath, temp) else {
                            fromServer[RemotePath.of(file.ref)]?.let { SmallUpload(finalPath, temp, it) }
                        }
                        if (upload != null) uploads[file] = upload
                    }
                }
                // Two phone names can end up as the same one on the server: those go one after the other.
                uploads.values.groupBy { it.destination }.values.filter { it.size > 1 }.flatten().let(uploads.values::removeAll)

                val sent = runAttempts(task, control, workerLease, tracker) {
                    val placed = coordinator.withConnectedSession(task.hostId) { session ->
                        DomainResult.ok(session.transferOps?.writeSmallFiles(uploads.values.toList(), isCancelled = { control.isInterrupted }).orEmpty())
                    }
                    // Never a failure to retry here: that is for each file by itself.
                    DomainResult.ok((placed as? DomainResult.Success)?.value.orEmpty())
                }
                val placed = (sent as? DomainResult.Success)?.value.orEmpty()
                val arrived = uploads.filterValues { it.destination in placed }
                for ((file, upload) in arrived) fileArrived(file, upload.contents.size.toLong())
                return files - arrived.keys
            } finally {
                // The engine has deleted those of what it did not place.
                temps.forEach { giveBackTemp(task.hostId, it, isHalfWritten = false) }
            }
        }

        suspend fun uploadOneFile(file: LocalFolderFile, workerLease: PermitLease) {
            val finalPath = task.resolveInside(file.relativePath)
            val parentRes = ensureDir(finalPath.parent(), workerLease)
            if (parentRes is DomainResult.Failure) {
                if (parentRes.error is SftpError.Cancelled || control.isCancelled) return
                if (parentRes.error.isFileScoped()) {
                    synchronized(stateLock) { failed++ }
                    firstFileError.compareAndSet(null, parentRes.error)
                    publishFolderFiles()
                } else {
                    fatalError.compareAndSet(null, parentRes.error)
                }
                return
            }

            val source = when (val opened = openSource(task, file.ref)) {
                is DomainResult.Failure -> {
                    synchronized(stateLock) {
                        val planned = plannedSizes.remove(file.relativePath) ?: 0L
                        totalBytes = (totalBytes - planned).coerceAtLeast(0L)
                        failed++
                    }
                    firstFileError.compareAndSet(null, opened.error)
                    publishFolderFiles()
                    return
                }
                is DomainResult.Success -> opened.value
            }

            val tempPath = takeTemp(task.hostId, finalPath)
            var fileTotal = if (source.sizeBytes >= 0L) source.sizeBytes else file.sizeBytes
            synchronized(stateLock) {
                val prev = plannedSizes[file.relativePath] ?: 0L
                val actual = fileTotal.coerceAtLeast(0L)
                if (actual != prev) {
                    totalBytes = (totalBytes - prev + actual).coerceAtLeast(0L)
                    plannedSizes[file.relativePath] = actual
                }
            }

            var started = false
            val result = try {
                runUploadAttempts(task, control, workerLease, tracker, tempPath) {
                    coordinator.withActiveSession(task.hostId) { session ->
                        val ops = session.transferOps
                            ?: return@withActiveSession DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
                        val startOffset = if (!started) 0L else when (val resumed = resumeOffsetFor(session, tempPath, source, fileTotal)) {
                            is DomainResult.Failure -> return@withActiveSession resumed
                            is DomainResult.Success -> resumed.value
                        }
                        started = true
                        val uploaded = ops.send(source, tempPath, startOffset, control) { fileDone, reportedTotal ->
                            synchronized(stateLock) {
                                if (reportedTotal > 0L) {
                                    val prev = plannedSizes[file.relativePath] ?: 0L
                                    if (reportedTotal != prev) {
                                        totalBytes = (totalBytes - prev + reportedTotal).coerceAtLeast(0L)
                                        plannedSizes[file.relativePath] = reportedTotal
                                    }
                                    fileTotal = reportedTotal
                                }
                                inFlight[file.relativePath] = fileDone
                            }
                            reportProgress()
                        }
                        when (uploaded) {
                            is DomainResult.Failure -> uploaded
                            is DomainResult.Success -> {
                                val finalSize = uploaded.value.coerceAtLeast(0L)
                                session.place(tempPath, finalPath, replacing = true, takesMode = true).map { finalSize }
                            }
                        }
                    }
                }
            } finally {
                runCatching { source.close() }
            }

            when (result) {
                is DomainResult.Success -> {
                    fileArrived(file, result.value)
                }
                is DomainResult.Failure -> {
                    synchronized(stateLock) {
                        inFlight.remove(file.relativePath)
                    }
                    if (result.error is SftpError.Cancelled || control.isCancelled) return
                    if (result.error.isFileScoped()) {
                        synchronized(stateLock) {
                            val planned = plannedSizes.remove(file.relativePath) ?: 0L
                            totalBytes = (totalBytes - planned).coerceAtLeast(0L)
                            failed++
                        }
                        firstFileError.compareAndSet(null, task.told(result.error, source))
                        publishFolderFiles()
                    } else {
                        fatalError.compareAndSet(null, task.told(result.error, source))
                    }
                }
            }
        }

        val tree = task.origin?.let { origin ->
            walkServerFolder(
                root = origin.path,
                list = { folder ->
                    // Listing takes no place in the queue: the files do.
                    runAttempts(task, control, PermitLease(permits, enabled = false), tracker) {
                        coordinator.withActiveSession(origin.hostId) { session -> session.listDirectory(folder) }
                    }
                },
                onUnreadable = { error -> firstFileError.compareAndSet(null, error.on(origin.hostName)) },
            )
        } ?: localSourceGateway.walkFolder(folderRef)

        publishFolderFiles()

        coroutineScope {
            val entries = Channel<LocalFolderEntry>(capacity = FOLDER_WALK_BUFFER)

            val pauseWatcher = launch {
                control.signal.collect { sig ->
                    if (sig == Signal.PAUSE) {
                        updateTaskStateIf(
                            task.id,
                            TransferState.Paused(tracker.currentBytes(), tracker.currentTotal().coerceAtLeast(0L)),
                        ) { it.isUnfinished && it.state !is TransferState.Paused }
                        notifyBridgeActive()
                    }
                }
            }

            val walker = launch {
                try {
                    tree.collect { entry ->
                        if (control.isCancelled || fatalError.get() != null) return@collect
                        when (entry) {
                            is LocalFolderEntry.Folder -> {
                                val dir = task.resolveInside(entry.relativePath)
                                if (dir !in memory.createdDirs) entries.send(entry)
                            }
                            is LocalFolderEntry.File -> {
                                val alreadyBytes = memory.doneFiles[entry.file.relativePath]
                                if (alreadyBytes != null) {
                                    synchronized(stateLock) {
                                        found++
                                        done++
                                        completedBytes += alreadyBytes
                                        totalBytes += alreadyBytes
                                    }
                                    publishFolderFiles()
                                } else {
                                    val size = entry.file.sizeBytes.coerceAtLeast(0L)
                                    synchronized(stateLock) {
                                        found++
                                        plannedSizes[entry.file.relativePath] = size
                                        totalBytes += size
                                    }
                                    publishFolderFiles()
                                    entries.send(entry)
                                }
                            }
                        }
                    }
                    if (!control.isCancelled && fatalError.get() == null) {
                        synchronized(stateLock) { listed = true }
                        publishFolderFiles()
                    }
                } catch (e: IOException) {
                    walkError.compareAndSet(null, (e as? ServerWalkException)?.error?.on(task.origin!!.hostName) ?: SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE))
                } finally {
                    entries.close()
                }
            }

            val workerCount = permits.limitValue.coerceAtLeast(1)
            val queue = FolderWorkQueue(entries)
            val workers = List(workerCount) {
                launch {
                    while (true) {
                        val batch = queue.next() ?: break
                        if (control.isCancelled || fatalError.get() != null) break
                        if (!awaitPauseIfNeeded()) break
                        val workerLease = PermitLease(permits, enabled = true)
                        try {
                            while (true) {
                                if (control.isCancelled || fatalError.get() != null) return@launch
                                if (!awaitPauseIfNeeded()) return@launch
                                workerLease.acquire()
                                if (control.isCancelled || fatalError.get() != null) return@launch
                                if (!control.isPaused) break
                                workerLease.release()
                            }
                            when (val entry = batch.first()) {
                                is LocalFolderEntry.Folder -> {
                                    val res = ensureDir(task.resolveInside(entry.relativePath), workerLease)
                                    if (res is DomainResult.Failure && !control.isCancelled && res.error !is SftpError.Cancelled) {
                                        if (res.error.isFileScoped()) {
                                            firstFileError.compareAndSet(null, res.error)
                                        } else {
                                            fatalError.compareAndSet(null, res.error)
                                            walker.cancel()
                                        }
                                    }
                                }
                                is LocalFolderEntry.File -> {
                                    if (batch.size == 1) {
                                        uploadOneFile(entry.file, workerLease)
                                    } else {
                                        val files = batch.map { (it as LocalFolderEntry.File).file }
                                        queue.sendAlone(uploadTogether(files, workerLease).map(LocalFolderEntry::File))
                                    }
                                    if (fatalError.get() != null) walker.cancel()
                                }
                            }
                        } finally {
                            workerLease.release()
                        }
                    }
                }
            }

            workers.forEach { it.join() }
            walker.join()
            pauseWatcher.cancel()
        }

        if (control.isCancelled) return DomainResult.err(SftpError.Cancelled)
        fatalError.get()?.let { error ->
            val gone = error is SftpError.NotFound || (error is SftpError.OnServer && error.error is SftpError.NotFound)
            return DomainResult.err(task.told(if (gone) SftpError.NotFound(task.remotePath) else error))
        }
        walkError.get()?.let { return DomainResult.err(it) }
        firstFileError.get()?.let { return DomainResult.err(task.told(it)) }

        val uploadedBytes = synchronized(stateLock) { completedBytes }
        folderMemories.remove(task.id)
        return DomainResult.ok(TransferOutcome.Uploaded(task.remotePath, uploadedBytes))
    }

    private suspend fun finishFolderUpload(
        task: TransferTask,
        control: TaskControl,
        result: DomainResult<TransferOutcome.Uploaded, SftpError>,
    ) {
        when (result) {
            is DomainResult.Success -> {
                reportTerminal(task.id, TransferState.Completed(result.value)) {
                    backgroundBridge.onUploadCompleted(it, result.value.remotePath)
                }
                releaseAccess(listOf(task))
            }
            is DomainResult.Failure -> markFailure(task, control, result.error)
        }
    }

    private fun updateTaskFolderFiles(id: TransferId, files: FolderFiles) {
        _tasks.update { list ->
            list.map { item -> if (item.id == id) item.copy(folderFiles = files) else item }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private fun markFailure(task: TransferTask, control: TaskControl, error: SftpError) {
        if (control.isCancelled || error is SftpError.Cancelled) {
            updateTaskState(task.id, TransferState.Cancelled)
        } else {
            reportTerminal(task.id, TransferState.Failed(error)) {
                backgroundBridge.onTransferFailed(it, error)
            }
        }
    }

    private fun progressTrackerFor(task: TransferTask): TransferProgressTracker =
        TransferProgressTracker(PROGRESS_THROTTLE_MS) { running ->
            // Never overwrite a terminal/paused state with a late progress callback.
            updateTaskStateIf(task.id, running) { it.state is TransferState.Running || it.state is TransferState.Queued }
            notifyBridgeActive()
        }

    private fun taskById(id: TransferId): TransferTask? = _tasks.value.firstOrNull { it.id == id }

    private fun updateTaskState(id: TransferId, newState: TransferState): TransferTask? =
        updateTaskStateIf(id, newState) { true }

    private fun updateTaskStateIf(
        id: TransferId,
        newState: TransferState,
        predicate: (TransferTask) -> Boolean,
    ): TransferTask? {
        var updatedTask: TransferTask? = null
        _tasks.update { list ->
            list.map { item ->
                if (item.id == id && predicate(item)) {
                    item.copy(state = newState).also { updatedTask = it }
                } else {
                    item
                }
            }
        }
        return updatedTask
    }

    /** Records the terminal state and tells the bridge under [bridgeLock] so no empty list can overtake it. */
    private inline fun reportTerminal(
        id: TransferId,
        newState: TransferState,
        tell: (TransferTask) -> Unit,
    ) = synchronized(bridgeLock) {
        updateTaskState(id, newState)?.let(tell)
    }

    /** One at a time, list read inside: whatever thread comes last tells the bridge the latest. */
    private fun notifyBridgeActive() = synchronized(bridgeLock) {
        val (active, paused) = _tasks.value.filter { it.isUnfinished }.partition { it.isActive }
        backgroundBridge.onActiveTransfersChanged(active, paused)
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT = 3
        private const val PROGRESS_THROTTLE_MS = 150L
        private const val UPLOAD_RESUME_SAFETY_BYTES = 256L * 1024
        private const val CLEANUP_TIMEOUT_MS = 15_000L
        private const val FOLDER_WALK_BUFFER = 64

        /** Files held open before their turn; an app may have about a thousand open on Android 8. */
        internal const val MAX_OPEN_AHEAD = 256

        /** Hidden sibling the upload is written to before the atomic rename. */
        fun uploadTempPathFor(finalPath: RemotePath, number: Int = 1): RemotePath =
            finalPath.parent().resolve(if (number == 1) ".${finalPath.name}.portus-part" else ".${finalPath.name}.$number.portus-part")

        /** Remote file names cannot contain '/' or NUL; keep everything else (UTF-8 is fine on Linux). */
        fun sanitizeRemoteName(raw: String): String {
            val leaf = raw.substringAfterLast('/').substringAfterLast('\\')
            val cleaned = leaf.replace('\u0000', '_').replace(Regex("[\\u0001-\\u001F]"), "_").trim()
            return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "archivo" else cleaned
        }

        /** `name.ext` -> `name (1).ext`, `name (2).ext`... until [isTaken] is false. */
        internal suspend fun uniqueName(
            desired: String,
            maxAttempts: Int = 10_000,
            splitExtension: Boolean = true,
            isTaken: suspend (String) -> Boolean,
        ): String {
            if (!isTaken(desired)) return desired
            val lower = desired.lowercase()
            val compoundExt = listOf(".tar.gz", ".tar.xz", ".tar.zst", ".tar.bz2").firstOrNull { lower.endsWith(it) }
            val dot = desired.lastIndexOf('.')
            val (base, ext) = when {
                // A folder's dot is part of its name: «mis.fotos» → «mis.fotos (1)».
                !splitExtension -> desired to ""
                compoundExt != null && desired.length > compoundExt.length ->
                    desired.dropLast(compoundExt.length) to desired.takeLast(compoundExt.length)
                dot > 0 -> desired.substring(0, dot) to desired.substring(dot)
                else -> desired to ""
            }
            for (n in 1..maxAttempts) {
                val candidate = "$base ($n)$ext"
                if (!isTaken(candidate)) return candidate
            }
            return "$base (${System.nanoTime()})$ext"
        }
    }
}
