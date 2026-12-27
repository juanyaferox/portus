package sh.portus.domain.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import sh.portus.domain.model.ConflictPolicy
import sh.portus.domain.model.DocumentDraft
import sh.portus.domain.model.DocumentFolder
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.PlannedUpload
import sh.portus.domain.model.RemoteDocument
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.UploadPlan
import sh.portus.domain.model.flatMap
import sh.portus.domain.model.map
import sh.portus.domain.model.onSuccess
import sh.portus.domain.port.inbound.DocumentReader
import sh.portus.domain.port.inbound.ServeDocumentsUseCase
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.domain.port.outbound.ClockPort
import sh.portus.domain.port.outbound.DocumentsListener
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.PreferencesRepository
import sh.portus.domain.service.TransferRemoteFileService.Companion.sanitizeRemoteName
import sh.portus.domain.service.TransferRemoteFileService.Companion.uniqueName

/**
 * [sessions] must be a coordinator of its own, not the one behind the app's tabs: a server looked at
 * from another app is neither opened nor remembered in Portus. What other apps save does go through
 * Portus's [transfers], which retry and are in sight.
 */
class ServeDocumentsService(
    private val sessions: SessionCoordinator,
    private val hostRepository: HostRepository,
    private val preferences: PreferencesRepository,
    private val transfers: TransferRemoteFileUseCase,
    private val localSources: LocalSourceGateway,
    private val thumbnails: ThumbnailService,
    private val listener: DocumentsListener,
    private val clock: ClockPort,
    private val scope: CoroutineScope,
) : ServeDocumentsUseCase {

    private class Listing {
        var folder = DocumentFolder()
        var listedAt = 0L

        /** Under way until it completes; null before the first one. */
        var loading: CompletableDeferred<Unit>? = null

        /** Someone was handed the folder half loaded and has to be told. */
        var isAwaited = false
    }

    /** The last folders looked at. Also the lock of what is in them. */
    private val listings = object : LinkedHashMap<RemoteDocument, Listing>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<RemoteDocument, Listing>): Boolean = size > MOST_LISTINGS
    }

    private val browse = BrowseRemoteService(sessions)

    /** The upload of the last version saved of each file. */
    private val saves = HashMap<RemoteDocument, TransferId>()
    private val savesLock = Mutex()

    /** How many are using each server, and the wait to close the ones that nobody is. */
    private val users = HashMap<HostId, Int>()
    private val closing = HashMap<HostId, Job>()

    @Volatile
    private var openUntil: Long = 0L

    /** Runs until cancelled. */
    suspend fun keepUpToDate() {
        var before = emptyMap<HostId, HostProfile>()
        hostRepository.observeHostsWithBookmarks()
            .map { hosts -> onOffer(hosts.map { it.profile }).associate { it.id to it.copy(lastConnectedAtEpochMillis = null) } }
            .distinctUntilChanged()
            .collect { now ->
                before.values.filter { now[it.id]?.logsInLike(it) != true }.forEach { forget(it.id) }
                before = now
                listener.serversChanged()
            }
    }

    private suspend fun forget(hostId: HostId) {
        synchronized(listings) { listings.keys.removeAll { it.hostId == hostId } }
        sessions.disconnect(hostId)
    }

    private fun onOffer(saved: List<HostProfile>) = saved.filter { it.lastConnectedAtEpochMillis != null }

    override suspend fun servers(): List<HostProfile> =
        onOffer(hostRepository.observeHostsWithBookmarks().first().map { it.profile })

    // ------------------------------------------------------------------------------------ Looking

    override suspend fun list(folder: RemoteDocument): DocumentFolder {
        val listing = synchronized(listings) {
            listings.getOrPut(folder) { Listing() }.also { known ->
                val isFresh = clock.nowEpochMillis() - known.listedAt < FRESH_MILLIS
                if (!isFresh && known.loading?.isActive != true) {
                    known.loading = CompletableDeferred()
                    known.folder = known.folder.copy(isLoading = true, error = null)
                    scope.launch { load(folder, known) }
                }
            }
        }
        withTimeoutOrNull(ANSWER_MILLIS) { listing.loading?.await() }
        return synchronized(listings) {
            if (listing.folder.isLoading) listing.isAwaited = true
            listing.folder
        }
    }

    private suspend fun load(folder: RemoteDocument, listing: Listing) {
        val found = using(folder.hostId) { pathOf(folder).flatMap { browse.listDirectory(folder.hostId, it) } }
        val shown = when (found) {
            is DomainResult.Failure -> DocumentFolder(error = found.error)
            is DomainResult.Success -> {
                val nodes = NodeSorter.filterAndSort(found.value.nodes, preferences.observePreferences().first())
                DocumentFolder(found.value.resolvedPath, nodes.filterNot { it is RemoteNode.File && it.isSpecial })
            }
        }
        val isAwaited = synchronized(listings) {
            listing.folder = shown
            listing.listedAt = clock.nowEpochMillis()
            listing.loading?.complete(Unit)
            listing.isAwaited.also { listing.isAwaited = false }
        }
        if (isAwaited) {
            // The picker only starts to listen a moment after it gets its answer.
            delay(LISTENING_MILLIS)
            listener.folderChanged(folder)
        }
    }

    override suspend fun find(document: RemoteDocument): DomainResult<RemoteNode, SftpError> =
        pathOf(document).flatMap { path -> justListed(document.hostId, path)?.let { DomainResult.ok(it) } ?: follow(document.hostId, path) }

    /** A link is left out: the listing has its own size and not that of what it leads to. */
    private fun justListed(hostId: HostId, path: RemotePath): RemoteNode? = synchronized(listings) {
        listings.entries
            .filter { (folder, listing) -> folder.hostId == hostId && listing.folder.path == path.parent() }
            .filter { (_, listing) -> clock.nowEpochMillis() - listing.listedAt < KNOWN_MILLIS }
            .firstNotNullOfOrNull { (_, listing) -> listing.folder.nodes.firstOrNull { it.path == path && it !is RemoteNode.Symlink } }
    }

    private suspend fun follow(hostId: HostId, path: RemotePath): DomainResult<RemoteNode, SftpError> =
        using(hostId) { sessions.withActiveSession(hostId) { it.follow(path) } }

    override suspend fun thumbnailOf(document: RemoteDocument): String? {
        val node = find(document).getOrNull() ?: return null
        return using(document.hostId) { thumbnails.thumbnailOf(document.hostId, node) }
    }

    override suspend fun read(document: RemoteDocument): DomainResult<DocumentReader, SftpError> {
        val hostId = document.hostId
        val file = when (val found = fileAt(document)) {
            is DomainResult.Failure -> return found
            is DomainResult.Success -> found.value
        }
        return DomainResult.ok(
            RemoteFileReader(file.sizeBytes, scope) { offset, length ->
                using(hostId) {
                    sessions.withActiveSession(hostId) { session ->
                        session.transferOps?.readRange(file.path, offset, length) ?: DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
                    }
                }
            },
        )
    }

    /** The regular file [document] is, or links to. */
    private suspend fun fileAt(document: RemoteDocument): DomainResult<RemoteNode, SftpError> =
        pathOf(document).flatMap { follow(document.hostId, it) }.flatMap { node ->
            when {
                node.isNavigableDirectory -> DomainResult.err(SftpError.InvalidPath(node.path.value))
                node is RemoteNode.File && node.isSpecial -> DomainResult.err(SftpError.Failed(FailureReason.SPECIAL_FILE, node.name))
                else -> DomainResult.ok(node)
            }
        }

    // ------------------------------------------------------------------------------------ Writing

    override suspend fun create(folder: RemoteDocument, name: String, isFolder: Boolean): DomainResult<RemoteDocument, SftpError> =
        using(folder.hostId) {
            pathOf(folder).flatMap { parent ->
                sessions.withActiveSession(folder.hostId) { session ->
                    session.listDirectory(parent).flatMap { nodes ->
                        val taken = nodes.mapTo(HashSet()) { it.name }
                        val path = parent.resolve(uniqueName(sanitizeRemoteName(name), splitExtension = !isFolder) { it in taken })
                        val made = if (isFolder) session.mkdir(path) else session.createFile(path)
                        made.map { RemoteDocument(folder.hostId, path) }
                    }
                }
            }
        }.onSuccess {
            synchronized(listings) { listings.remove(folder) }
            listener.folderChanged(folder)
        }

    override suspend fun startWriting(document: RemoteDocument, keepContents: Boolean): DomainResult<DocumentDraft, SftpError> {
        val file = when (val found = fileAt(document)) {
            is DomainResult.Failure -> return found
            is DomainResult.Success -> found.value
        }
        return localSources.newFile(file.name) { out ->
            if (!keepContents) return@newFile DomainResult.ok(0L)
            using(document.hostId) {
                sessions.withActiveSession(document.hostId) { session ->
                    session.transferOps?.downloadTo(file.path, out) ?: DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
                }
            }
        }.map { DocumentDraft(RemoteDocument(document.hostId, file.path), it.ref, it.absolutePath) }
    }

    override suspend fun save(draft: DocumentDraft): DomainResult<TransferId, SftpError> {
        val path = requireNotNull(draft.document.path)
        val source = localSources.describe(listOf(draft.ref)).singleOrNull()
            ?: return DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE, path.name))
        val plan = UploadPlan(
            hostId = draft.document.hostId,
            destinationDir = path.parent(),
            items = listOf(PlannedUpload(source, path.name, conflictsWithExisting = true)),
        )
        return savesLock.withLock {
            // An app that saves often must not end up with an older version, which could arrive last.
            saves.remove(draft.document)?.let { older ->
                if (transfers.tasks.value.any { it.id == older && it.isUnfinished }) {
                    transfers.cancelTransfer(older)
                    transfers.dismissTransfer(older)
                }
            }
            transfers.enqueueUploads(plan, ConflictPolicy.OVERWRITE).map { it.single() }.onSuccess { saves[draft.document] = it }
        }
    }

    override suspend fun discard(draft: DocumentDraft) = localSources.releaseAccess(draft.ref)

    // --------------------------------------------------------------------------------------- Lock

    override suspend fun isLocked(): Boolean {
        val prefs = preferences.observePreferences().first()
        if (!prefs.appLockEnabled) return false
        val now = clock.nowEpochMillis()
        if (now >= openUntil) return true
        openUntil = now + maxOf(prefs.appLockGrace.seconds * 1000L, LEAST_OPEN_MILLIS)
        return false
    }

    override fun unlock() {
        openUntil = clock.nowEpochMillis() + LEAST_OPEN_MILLIS
    }

    // -------------------------------------------------------------------------------- Connections

    private suspend fun pathOf(document: RemoteDocument): DomainResult<RemotePath, SftpError> =
        document.path?.let { DomainResult.ok(it) }
            ?: using(document.hostId) { sessions.connect(document.hostId).map { it.defaultPath } }

    /** Runs [block] with [hostId] in use: its connection closes only some time after the last one is done with it. */
    private suspend fun <T> using(hostId: HostId, block: suspend () -> T): T {
        synchronized(users) {
            users.merge(hostId, 1, Int::plus)
            closing.remove(hostId)?.cancel()
        }
        try {
            return block()
        } finally {
            synchronized(users) {
                if (users.merge(hostId, -1, Int::plus) == 0) {
                    closing[hostId] = scope.launch {
                        delay(IDLE_MILLIS)
                        sessions.disconnect(hostId)
                    }
                }
            }
        }
    }

    private companion object {
        /** How long the picker waits for a folder before it is shown half loaded; Android kills an app that takes 20 s. */
        const val ANSWER_MILLIS = 1_000L
        const val LISTENING_MILLIS = 100L

        /** A folder listed this recently is not listed again: the picker asks a second time for what it was told about. */
        const val FRESH_MILLIS = 5_000L

        /** What a listing said of a file is good for this long. */
        const val KNOWN_MILLIS = 30_000L
        const val MOST_LISTINGS = 50

        const val IDLE_MILLIS = 2 * 60_000L

        /** Even with the lock set to «al instante»: the picker does not say when it is left. */
        const val LEAST_OPEN_MILLIS = 2 * 60_000L
    }
}
