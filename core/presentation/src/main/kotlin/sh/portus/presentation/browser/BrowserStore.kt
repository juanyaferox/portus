package sh.portus.presentation.browser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import sh.portus.domain.model.ActiveSessionInfo
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FileKindClassifier
import sh.portus.domain.model.FolderSearch
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.PasteConflict
import sh.portus.domain.model.PermissionBit
import sh.portus.domain.model.PermissionScope
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.PreviewClassifier
import sh.portus.domain.model.PreviewKind
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferOutcome
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.TreeSize
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.hidesThumbnailOf
import sh.portus.domain.model.showsThumbnailsOf
import sh.portus.domain.port.inbound.BrowseRemoteUseCase
import sh.portus.domain.port.inbound.ManageHostsUseCase
import sh.portus.domain.port.inbound.ManagePreferencesUseCase
import sh.portus.domain.port.inbound.ManageSessionsUseCase
import sh.portus.domain.port.inbound.MutateRemoteNodeUseCase
import sh.portus.domain.port.inbound.ThumbnailUseCase
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.domain.service.ByteSizeFormatter
import sh.portus.domain.service.FolderArchive
import sh.portus.presentation.transfers.ConflictChoice
import sh.portus.presentation.transfers.NameConflictUi
import sh.portus.presentation.transfers.TransferBatches
import sh.portus.domain.service.NameTruncator
import sh.portus.domain.service.NodeSorter
import sh.portus.presentation.common.BlockedChange
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.toDomain
import sh.portus.presentation.common.toNameError
import sh.portus.presentation.common.toSortLabel
import sh.portus.presentation.common.toUi
import sh.portus.presentation.common.toUiMessage
import sh.portus.presentation.viewer.ViewerPhoto
import java.util.concurrent.ConcurrentHashMap

fun interface BrowserStoreFactory {
    fun create(scope: CoroutineScope): BrowserStore
}

class BrowserStore(
    private val manageSessions: ManageSessionsUseCase,
    private val manageHosts: ManageHostsUseCase,
    private val browseRemote: BrowseRemoteUseCase,
    private val mutateRemote: MutateRemoteNodeUseCase,
    private val transferRemoteFile: TransferRemoteFileUseCase,
    private val managePreferences: ManagePreferencesUseCase,
    private val scope: CoroutineScope,
    private val thumbnails: ThumbnailUseCase? = null,
) {
    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<BrowserEffect>(extraBufferCapacity = 16)

    /** Downloads are told when they are saved; a big one also while it runs. */
    private val batches = TransferBatches(transferRemoteFile.tasks, scope)
    val effects: SharedFlow<BrowserEffect> = _effects.asSharedFlow()

    private var rawNodes: List<RemoteNode> = emptyList()

    /** What the search in the subfolders has found; null when there is none and the list is the open folder's. */
    private var found: List<RemoteNode>? = null
    private var subfolderSearch: Job? = null
    private val shownNodes: List<RemoteNode> get() = found ?: rawNodes
    private var currentPrefs: UserPreferences = UserPreferences()
    private var hostsById: Map<String, HostWithBookmarks> = emptyMap()
    private var thumbnailPaths: Map<String, String> = emptyMap()
    private var loadJob: Job? = null
    private var loadingPath: RemotePath? = null

    /** Whether the folder on screen was ever listed: one that never opened is no step to go back to. */
    private var folderOpened = false

    /** What the user confirmed deleting and the server is still at: already out of the listing. */
    private val deleting = HashSet<Pair<HostId, RemotePath>>()
    private var lastLoadedSessionKey: Pair<String, Boolean>? = null

    /** The name dialog the server's answer is for: it may have been closed, and another opened, meanwhile. */
    private var nameBeingSent: BrowserDialogUi.Naming? = null

    /** The paste waiting for the user to say what to do with the names already taken. */
    private var pendingPaste: PendingPaste? = null

    /** Per host, the folders opened before the current one, oldest first: what system back retraces. */
    private val historyByHost = mutableMapOf<String, ArrayDeque<RemotePath>>()

    /** OPEN_PREVIEW transfers this store started for an external app (the viewer tracks its own). */
    private val externalOpenRequests = ConcurrentHashMap.newKeySet<TransferId>()
    private val seenUploadCompletions = HashSet<TransferId>()

    /** Folders inside the visible one that uploads were seen heading into (refreshed for once). */
    private val seenNewFolders = HashSet<String>()

    // Re-projection caches (main thread only, like the rest of the store's mutable state).
    private var sortedSource: List<RemoteNode>? = null
    private var sortedKey: SortKey? = null
    private var sortedNodes: List<RemoteNode> = emptyList()
    private var projectedSource: List<RemoteNode>? = null
    private var projectedBaseKey: BaseKey? = null
    private var projectedThumbPolicyKey: ThumbPolicyKey? = null
    private var projectedNodes: List<RemoteNode> = emptyList()
    private var projectedItems: List<FileItemUi> = emptyList()
    private var projectedIndexByPath: Map<String, Int> = emptyMap()
    private var projectedThumbKinds: Array<ThumbnailKind?> = emptyArray()
    private var projectedIndexByThumbKey: Map<String, Int> = emptyMap()
    private var projectedSelected: Set<String> = emptySet()
    private var projectedThumbnails: Map<String, String> = emptyMap()
    private var projectedHiddenTotal: Int = 0
    private val operations = mutableListOf<String>()

    init {
        scope.launch {
            managePreferences.observePreferences().collect { prefs ->
                // Cached thumbnails come back at once; others are fetched.
                val thumbnailsTurnedOn =
                    (currentPrefs.thumbnailMode == ThumbnailMode.NEVER && prefs.thumbnailMode != ThumbnailMode.NEVER) ||
                        (prefs.thumbnailKinds - currentPrefs.thumbnailKinds).isNotEmpty() ||
                        (currentPrefs.hiddenThumbnails - prefs.hiddenThumbnails).isNotEmpty()
                currentPrefs = prefs
                reprojectState()
                if (thumbnailsTurnedOn) requestThumbnails()
            }
        }
        scope.launch {
            transferRemoteFile.tasks.collect { tasks -> onTransfersChanged(tasks) }
        }
        scope.launch {
            transferRemoteFile.openReadyEvents.collect { event ->
                if (!externalOpenRequests.remove(event.transferId)) return@collect
                _effects.emit(
                    BrowserEffect.OpenLocalFile(
                        absolutePath = event.localFile.absolutePath,
                        fileName = event.localFile.fileName,
                        mimeType = event.localFile.mimeType,
                    ),
                )
            }
        }
        scope.launch {
            manageHosts.observeHosts().collect { hosts ->
                hostsById = hosts.associateBy { it.profile.id.value }
                _state.update { current ->
                    current.copy(
                        tabs = current.tabs.map { tab ->
                            tab.copy(accentKey = hostsById[tab.hostId]?.profile?.accentColorKey ?: tab.accentKey)
                        },
                        hostPicker = current.hostPicker?.let { buildHostPicker() },
                        bookmarksSheet = current.bookmarksSheet?.let {
                            buildBookmarksSheet(current.activeHostId, current.currentPath)
                        },
                    )
                }
            }
        }
        thumbnails?.let { thumbs ->
            scope.launch {
                thumbs.thumbnails.collect { map ->
                    thumbnailPaths = map
                    reprojectState()
                    // StateFlow keeps only the newest map while we wait, so a burst of finished
                    // thumbnails lands in one re-projection instead of one grid update per image.
                    delay(THUMBNAIL_BATCH_MS)
                }
            }
        }
        scope.launch {
            manageSessions.observeSessions().collect { sessions ->
                val connectedIds = liveSessionIds(sessions)

                val previousActive = _state.value.activeHostId
                val nextActive = when {
                    previousActive != null && sessions.containsKey(HostId(previousActive)) -> previousActive
                    connectedIds.isNotEmpty() -> connectedIds.first()
                    sessions.isNotEmpty() -> sessions.keys.first().value
                    else -> null
                }

                val tabs = sessions.values.map { info ->
                    SessionTabUi(
                        hostId = info.hostId.value,
                        hostName = info.hostName,
                        isConnected = info.status is SessionStatus.Connected,
                        isActive = info.hostId.value == nextActive,
                        accentKey = hostsById[info.hostId.value]?.profile?.accentColorKey ?: "emerald",
                    )
                }

                val activeInfo = nextActive?.let { sessions[HostId(it)] }
                val link = linkOf(activeInfo)
                val isNowConnected = activeInfo?.status is SessionStatus.Connected
                val currentKey = nextActive?.let { it to isNowConnected }
                val shouldLoad = nextActive != null && isNowConnected && currentKey != lastLoadedSessionKey

                if (nextActive != previousActive) showHost(activeInfo)
                historyByHost.keys.retainAll { HostId(it) in sessions }
                _state.update {
                    it.copy(
                        tabs = tabs,
                        defaultPath = activeInfo?.defaultPath?.value ?: it.defaultPath,
                        canNavigateBack = computeCanNavigateBack(nextActive),
                        // What was copied can only be pasted on its server.
                        clipboard = it.clipboard?.takeIf { clip -> clip.hostId in sessions },
                        hostPicker = it.hostPicker?.let { buildHostPicker(connectedIds) },
                        link = link,
                    )
                }

                lastLoadedSessionKey = currentKey
                // The explorer hears of a drop too: what it listed before is gone, not shown as current.
                if (nextActive == previousActive && (link != SessionLinkUi.Connected || shouldLoad)) dropListing(activeInfo)
                if (shouldLoad) loadDirectory(HostId(nextActive), activeInfo.currentPath, LoadMode.OPEN)
            }
        }
    }

    fun dispatch(intent: BrowserIntent) {
        when (intent) {
            is BrowserIntent.ActivateHost -> activateHost(intent.hostId)
            is BrowserIntent.CloseSessionTab -> closeSessionTab(intent.hostId)
            is BrowserIntent.NavigateToPath -> navigateTo(RemotePath.of(intent.path), pushHistory = true)
            BrowserIntent.NavigateBack -> navigateBack()
            BrowserIntent.NavigateUp -> navigateUp()
            BrowserIntent.NavigateToDefaultPath -> navigateToDefaultPath()
            BrowserIntent.Refresh -> {
                refresh(isPullRefresh = true)
                if (found != null) searchSubfolders(keepShown = true)
            }
            BrowserIntent.Reconnect -> _state.value.activeHostId?.let { hostId ->
                scope.launch { _effects.emit(BrowserEffect.ConnectHost(hostId)) }
            }

            is BrowserIntent.ClickItem -> onClickItem(intent.path)
            is BrowserIntent.LongPressItem -> onLongPressItem(intent.path)
            is BrowserIntent.DownloadPaths -> downloadPaths(intent.paths)
            is BrowserIntent.OpenWithExternalApp -> shownNodes.find { it.path.value == intent.path }?.let { node ->
                clearSelectionState()
                openExternally(node)
            }
            is BrowserIntent.SetThumbnailsHidden -> _state.value.activeHostId?.let { hostId ->
                clearSelectionState()
                scope.launch {
                    managePreferences.setThumbnailsHidden(HostId(hostId), intent.paths.map { RemotePath.of(it) }, intent.hidden)
                }
            }

            BrowserIntent.ToggleSearch -> {
                val willOpen = !_state.value.searchOpen
                _state.update {
                    it.copy(
                        searchOpen = willOpen,
                        searchQuery = if (willOpen) it.searchQuery else "",
                    )
                }
                endSubfolderSearch()
                reprojectState()
            }
            is BrowserIntent.UpdateSearchQuery -> {
                if (intent.query.trim() != _state.value.searchQuery.trim()) endSubfolderSearch()
                _state.update { it.copy(searchQuery = intent.query) }
                reprojectState()
            }
            BrowserIntent.ClearSearch -> {
                _state.update { it.copy(searchOpen = false, searchQuery = "") }
                endSubfolderSearch()
                reprojectState()
            }
            BrowserIntent.SearchSubfolders -> searchSubfolders()
            BrowserIntent.StopSubfolderSearch -> stopSubfolderSearch()

            BrowserIntent.ToggleDotfiles -> scope.launch {
                managePreferences.setShowDotfiles(!currentPrefs.showDotfiles)
            }
            BrowserIntent.CycleSort -> scope.launch {
                managePreferences.cycleSort()
            }
            is BrowserIntent.SelectSort -> scope.launch {
                val (field, direction) = intent.sort.toDomain()
                managePreferences.setSort(field, direction)
            }
            is BrowserIntent.SetGridColumns -> scope.launch {
                managePreferences.setColumns(GridColumns.of(intent.columns))
            }
            BrowserIntent.CycleGridColumns -> scope.launch {
                val next = if (currentPrefs.columns.value >= GridColumns.MAX) {
                    GridColumns.MIN
                } else {
                    currentPrefs.columns.value + 1
                }
                managePreferences.setColumns(GridColumns.of(next))
            }
            BrowserIntent.PinchZoomIn -> scope.launch {
                managePreferences.setColumns(currentPrefs.columns.stepIn())
            }
            BrowserIntent.PinchZoomOut -> scope.launch {
                managePreferences.setColumns(currentPrefs.columns.stepOut())
            }

            BrowserIntent.ToggleSelectionMode -> {
                if (_state.value.selectionMode) {
                    _state.update { it.copy(selectionMode = false, selectedPaths = emptySet()) }
                } else {
                    enterSelection(_state.value.selectedPaths)
                }
                reprojectState()
            }
            BrowserIntent.SelectAll -> {
                enterSelection(_state.value.items.map { it.path }.toSet())
                reprojectState()
            }
            BrowserIntent.OpenAddBar -> _state.update { it.copy(addBarOpen = it.canBrowse && !it.selectionMode) }
            BrowserIntent.CloseAddBar -> _state.update { it.copy(addBarOpen = false) }
            BrowserIntent.OpenPasteSheet -> _state.update {
                if (it.canPasteHere) it.copy(pasteSheetOpen = true, addBarOpen = false) else it
            }
            BrowserIntent.DismissPasteSheet -> _state.update { it.copy(pasteSheetOpen = false) }
            BrowserIntent.ClearSelection -> clearSelectionState()

            BrowserIntent.OpenCreateFile -> _state.update { it.copy(dialog = BrowserDialogUi.CreateFile(), addBarOpen = false) }
            BrowserIntent.OpenCreateFolder -> _state.update {
                it.copy(dialog = BrowserDialogUi.CreateFolder(), addBarOpen = false)
            }
            BrowserIntent.OpenEditPath -> _state.update {
                it.copy(dialog = BrowserDialogUi.EditPath(it.currentPath))
            }
            BrowserIntent.OpenAddBookmark -> {
                val path = RemotePath.of(_state.value.currentPath)
                _state.update {
                    it.copy(
                        bookmarksSheet = null,
                        dialog = BrowserDialogUi.AddBookmark(path.value, path.name),
                    )
                }
            }
            is BrowserIntent.OpenRename -> {
                val item = shownNodes.find { it.path.value == intent.path } ?: return
                _state.update {
                    it.copy(
                        inspector = null,
                        dialog = BrowserDialogUi.Rename(item.path.value, item.name, item.name, isDirectory = item.isNavigableDirectory),
                    )
                }
            }
            is BrowserIntent.OpenDeleteConfirm -> {
                if (intent.paths.isEmpty()) return
                val names = intent.paths.map { p -> RemotePath.of(p).name }
                val hasFolders = shownNodes.any { it is RemoteNode.Directory && it.path.value in intent.paths }
                _state.update {
                    it.copy(
                        inspector = null,
                        dialog = BrowserDialogUi.DeleteConfirm(intent.paths, names, hasFolders),
                    )
                }
            }
            is BrowserIntent.OpenChmodBatch -> openChmodForPaths(intent.paths)
            is BrowserIntent.UpdateDialogInput -> updateDialogInput(intent.value)
            BrowserIntent.ConfirmDialog -> confirmDialog()
            BrowserIntent.DismissDialog -> _state.update { it.copy(dialog = null) }

            is BrowserIntent.ToggleChmodBit -> toggleChmodBit(intent.scopeRow, intent.permCol)
            BrowserIntent.ApplyChmod -> applyChmod()
            BrowserIntent.DismissInspector -> _state.update { it.copy(inspector = null) }
            BrowserIntent.MeasureInspected -> measureInspected()
            is BrowserIntent.CopyPath -> scope.launch {
                _effects.emit(BrowserEffect.CopyToClipboard("Ruta", intent.path))
                _effects.emit(BrowserEffect.ShowMessage(UiMessage.PathCopied))
            }

            is BrowserIntent.StageClipboard -> stageClipboard(intent.paths, intent.mode)
            BrowserIntent.PasteClipboard -> pasteClipboard()
            is BrowserIntent.ResolvePasteConflict -> resolvePasteConflict(intent.choice)
            BrowserIntent.DismissPasteConflict -> {
                pendingPaste = null
                _state.update { it.copy(pasteConflict = null) }
            }
            BrowserIntent.CancelClipboard -> _state.update { it.copy(clipboard = null, pasteSheetOpen = false) }

            BrowserIntent.OpenHostPicker -> _state.update { it.copy(hostPicker = buildHostPicker()) }
            BrowserIntent.DismissHostPicker -> _state.update { it.copy(hostPicker = null) }
            is BrowserIntent.PickHost -> pickHost(intent.hostId)

            BrowserIntent.OpenBookmarks -> _state.update {
                it.copy(bookmarksSheet = buildBookmarksSheet(it.activeHostId, it.currentPath))
            }
            BrowserIntent.DismissBookmarks -> _state.update { it.copy(bookmarksSheet = null) }
            is BrowserIntent.OpenBookmark -> {
                _state.update { it.copy(bookmarksSheet = null) }
                navigateTo(RemotePath.of(intent.path), pushHistory = true)
            }
            is BrowserIntent.RemoveBookmark -> scope.launch {
                val label = hostsById.values.flatMap { it.bookmarks }.firstOrNull { it.id == intent.bookmarkId }?.label
                manageHosts.removeBookmark(intent.bookmarkId)
                if (label != null) _effects.emit(BrowserEffect.ShowMessage(UiMessage.BookmarkRemoved(label)))
            }

            is BrowserIntent.LocalFileOpened -> transferRemoteFile.notifyLocalFileOpened(intent.absolutePath)
        }
    }

    private fun activateHost(hostId: String) {
        val sessions = manageSessions.observeSessions().value
        val target = sessions[HostId(hostId)] ?: return
        if (hostId == _state.value.activeHostId) {
            if (target.currentPath != RemotePath.of(_state.value.currentPath) || !folderOpened) {
                navigateTo(target.currentPath, pushHistory = true)
            }
            return
        }
        showHost(target)
        _state.update { current ->
            current.copy(
                tabs = current.tabs.map { it.copy(isActive = it.hostId == hostId) },
                canNavigateBack = computeCanNavigateBack(hostId),
            )
        }
        // A tab without a connection shows that (and offers to reconnect) instead of trying by itself.
        val connected = target.status is SessionStatus.Connected
        lastLoadedSessionKey = hostId to connected
        if (connected) loadDirectory(HostId(hostId), target.currentPath, LoadMode.OPEN)
    }

    /** Puts [info]'s server on screen, or none. Nothing of the one there until now stays: listing, search or questions. */
    private fun showHost(info: ActiveSessionInfo?) {
        loadJob?.cancel()
        dropListing(info)
        pendingPaste = null
        _state.update {
            it.copy(
                activeHostId = info?.hostId?.value,
                defaultPath = info?.defaultPath?.value ?: "/",
                link = linkOf(info),
                searchOpen = false,
                searchQuery = "",
                addBarOpen = false,
                pasteSheetOpen = false,
                pasteConflict = null,
                dialog = null,
                hostPicker = null,
            )
        }
    }

    private fun linkOf(info: ActiveSessionInfo?): SessionLinkUi = when (val status = info?.status) {
        is SessionStatus.Lost -> SessionLinkUi.Lost(status.error.toUiMessage())
        is SessionStatus.Failed -> SessionLinkUi.Failed(status.error.toUiMessage())
        SessionStatus.Connecting -> SessionLinkUi.Connecting
        SessionStatus.Connected, null -> SessionLinkUi.Connected
    }

    /** Forgets the folder on screen: the explorer is where [info]'s session is, with nothing listed there yet. */
    private fun dropListing(info: ActiveSessionInfo?) {
        endSubfolderSearch()
        rawNodes = emptyList()
        clearProjectionCache()
        folderOpened = false
        thumbnails?.cancelPending()
        val connected = info?.status is SessionStatus.Connected
        _state.update {
            it.copy(
                currentPath = info?.currentPath?.value ?: "/",
                breadcrumbs = if (connected) breadcrumbsOf(info.currentPath) else emptyList(),
                items = emptyList(),
                totalCount = 0,
                hiddenCount = 0,
                selectionMode = false,
                selectedPaths = emptySet(),
                selectionThumbnails = null,
                inspector = null,
                // Confirming to close the tab still makes sense; acting on its files does not.
                dialog = it.dialog as? BrowserDialogUi.ConfirmDisconnect,
                bookmarksSheet = null,
                isLoading = false,
                isRefreshing = false,
                openingPath = null,
                errorMessage = null,
            )
        }
    }

    private fun closeSessionTab(hostId: String) {
        val running = transferRemoteFile.tasks.value.count { it.involves(HostId(hostId)) && it.isUnfinished }
        if (running > 0) {
            val hostName = _state.value.tabs.find { it.hostId == hostId }?.hostName ?: hostId
            _state.update { it.copy(dialog = BrowserDialogUi.ConfirmDisconnect(hostId, hostName, running)) }
            return
        }
        disconnectNow(hostId)
    }

    private fun disconnectNow(hostId: String) {
        scope.launch {
            val hostName = _state.value.tabs.find { it.hostId == hostId }?.hostName ?: hostId
            manageSessions.disconnect(HostId(hostId))
            _effects.emit(BrowserEffect.ShowMessage(UiMessage.Disconnected(hostName)))
            if (manageSessions.observeSessions().value.isEmpty()) {
                _effects.emit(BrowserEffect.NavigateToHosts)
            }
        }
    }

    private fun pickHost(hostId: String) {
        _state.update { it.copy(hostPicker = null) }
        val connected = manageSessions.observeSessions().value[HostId(hostId)]?.status is SessionStatus.Connected
        if (connected) {
            activateHost(hostId)
        } else {
            scope.launch { _effects.emit(BrowserEffect.ConnectHost(hostId)) }
        }
    }

    /** Hosts whose session is alive: only those are open, and offered as such (a lost or failed one is not). */
    private fun liveSessionIds(sessions: Map<HostId, ActiveSessionInfo>): Set<String> =
        sessions.values
            .filter { it.status is SessionStatus.Connected }
            .mapTo(linkedSetOf()) { it.hostId.value }

    private fun buildHostPicker(
        openSessionIds: Set<String> = liveSessionIds(manageSessions.observeSessions().value),
    ): List<HostPickUi> = hostsById.values.map { item ->
        val profile = item.profile
        HostPickUi(
            hostId = profile.id.value,
            name = profile.name,
            addressDisplay = "${profile.username}@${profile.address.display()}",
            accentKey = profile.accentColorKey,
            isConnected = profile.id.value in openSessionIds,
        )
    }.sortedWith(compareBy<HostPickUi> { it.isConnected }.thenBy { it.name.lowercase() })

    private fun buildBookmarksSheet(hostId: String?, currentPath: String): BookmarksSheetUi? {
        val host = hostId?.let { hostsById[it] } ?: return null
        val bookmarks = host.bookmarks.sortedBy { it.label.lowercase() }.map { bm ->
            BookmarkItemUi(id = bm.id, label = bm.label, path = bm.path.value, isCurrent = bm.path.value == currentPath)
        }
        return BookmarksSheetUi(
            hostName = host.profile.name,
            bookmarks = bookmarks,
            currentPath = currentPath,
            currentIsBookmarked = bookmarks.any { it.isCurrent },
        )
    }

    /**
     * Opens [path]. With [pushHistory] the folder shown now becomes a step back, and with [popHistory]
     * the top step is popped, in both cases only once [path] has opened: a folder that fails, or that
     * a newer navigation overtakes, never changes the history.
     */
    private fun navigateTo(path: RemotePath, pushHistory: Boolean, popHistory: Boolean = false) {
        if (!_state.value.canBrowse) return
        val hostId = _state.value.activeHostId ?: return
        // Tapped again while it opens: it is on its way, and starting over would only take longer.
        if (_state.value.openingPath == path.value) return
        val cameFrom = RemotePath.of(_state.value.currentPath).takeIf { pushHistory && folderOpened }
        val hadSelection = _state.value.selectionMode || _state.value.selectedPaths.isNotEmpty()
        _state.update {
            it.copy(
                selectionMode = false,
                selectedPaths = emptySet(),
                inspector = null,
            )
        }
        if (hadSelection) reprojectState()
        loadDirectory(HostId(hostId), path, LoadMode.OPEN, cameFrom = cameFrom, popHistory = popHistory)
    }

    /** System back: the folder opened before this one. With none left (the session's first folder) it stays. */
    private fun navigateBack() {
        if (!_state.value.canBrowse) return
        val hostId = _state.value.activeHostId ?: return
        val previous = historyByHost[hostId]?.lastOrNull() ?: return
        navigateTo(previous, pushHistory = false, popHistory = true)
    }

    private fun recordVisit(hostId: String, from: RemotePath) {
        val stack = historyByHost.getOrPut(hostId) { ArrayDeque() }
        stack.addLast(from)
        if (stack.size > MAX_HISTORY) stack.removeFirst()
    }

    private fun navigateUp() {
        val current = RemotePath.of(_state.value.currentPath)
        if (!current.isRoot) {
            navigateTo(current.parent(), pushHistory = true)
        }
    }

    private fun navigateToDefaultPath() {
        val defPath = RemotePath.of(_state.value.defaultPath)
        if (RemotePath.of(_state.value.currentPath) != defPath) {
            navigateTo(defPath, pushHistory = true)
        }
    }

    private fun computeCanNavigateBack(hostId: String?): Boolean =
        hostId != null && historyByHost[hostId]?.isNotEmpty() == true

    private fun refresh(isPullRefresh: Boolean) {
        // Without a connection there is nothing to refresh, and reloading would reconnect behind the user's back.
        if (!_state.value.canBrowse) return
        val hostId = _state.value.activeHostId ?: return
        val path = RemotePath.of(_state.value.currentPath)
        // Another folder is opening: it replaces this one, and reloading this one would undo that.
        if (loadJob?.isActive == true && loadingPath != path) return
        val mode = when {
            isPullRefresh -> LoadMode.PULL_REFRESH
            // Nothing listed yet: this takes over from the opening it cuts short, and is told as one.
            !folderOpened -> LoadMode.OPEN
            else -> LoadMode.SILENT_REFRESH
        }
        loadDirectory(HostId(hostId), path, mode)
    }

    private fun isViewing(hostId: HostId, folder: RemotePath): Boolean =
        _state.value.activeHostId == hostId.value && RemotePath.of(_state.value.currentPath) == folder

    /** Refreshes only while the explorer is still showing [folder] on [hostId]. */
    private fun refreshIfViewing(hostId: HostId, folder: RemotePath) {
        if (!isViewing(hostId, folder)) return
        refresh(isPullRefresh = false)
        if (found != null) searchSubfolders(keepShown = true)
    }

    /** With [keepShown] (looking again after a change) what was found stays until this search ends. */
    private fun searchSubfolders(keepShown: Boolean = false) {
        val state = _state.value
        val hostId = state.activeHostId ?: return
        val query = state.searchQuery.trim()
        if (!state.canBrowse || query.isEmpty()) return
        subfolderSearch?.cancel()
        fun show(search: FolderSearch, isRunning: Boolean) {
            found = search.found
            _state.update { it.copy(subfolderSearch = SubfolderSearchUi(isRunning, search.unreadableFolders, search.isCut)) }
            reprojectState()
        }
        subfolderSearch = scope.launch {
            val progress = MutableStateFlow(FolderSearch())
            val showing = launch { if (!keepShown) progress.collect { show(it, isRunning = true) } }
            val folder = RemotePath.of(state.currentPath)
            val res = browseRemote.find(HostId(hostId), folder, query, currentPrefs) { progress.value = it }
            showing.cancel()
            show(res.getOrNull() ?: progress.value, isRunning = false)
            requestThumbnails()
            res.errorOrNull()?.let { _effects.emit(BrowserEffect.ShowMessage(it.toUiMessage())) }
        }
    }

    private fun stopSubfolderSearch() {
        subfolderSearch?.cancel()
        _state.update { it.copy(subfolderSearch = it.subfolderSearch?.copy(isRunning = false)) }
        requestThumbnails()
    }

    /** Back to the open folder's own listing. */
    private fun endSubfolderSearch() {
        if (found == null) return
        subfolderSearch?.cancel()
        found = null
        _state.update { it.copy(subfolderSearch = null) }
        requestThumbnails()
    }

    private fun loadDirectory(
        hostId: HostId,
        path: RemotePath,
        mode: LoadMode,
        cameFrom: RemotePath? = null,
        popHistory: Boolean = false,
    ) {
        loadJob?.cancel()
        loadingPath = path
        _state.update {
            it.copy(
                isLoading = mode == LoadMode.OPEN,
                isRefreshing = mode == LoadMode.PULL_REFRESH,
                openingPath = path.value.takeIf { mode == LoadMode.OPEN },
            )
        }
        loadJob = scope.launch {
            val res = browseRemote.listDirectory(hostId, path)
            when (res) {
                is DomainResult.Success -> {
                    rawNodes = res.value.nodes
                    folderOpened = true
                    val resolved = res.value.resolvedPath
                    if (resolved.value != _state.value.currentPath) endSubfolderSearch()
                    if (popHistory) {
                        historyByHost[hostId.value]?.removeLastOrNull()
                    } else if (cameFrom != null && cameFrom != resolved) {
                        recordVisit(hostId.value, cameFrom)
                    }
                    manageSessions.recordCurrentPath(hostId, resolved)
                    _state.update {
                        val moved = it.currentPath != resolved.value
                        it.copy(
                            currentPath = resolved.value,
                            canNavigateBack = computeCanNavigateBack(hostId.value),
                            breadcrumbs = breadcrumbsOf(resolved),
                            searchOpen = if (moved) false else it.searchOpen,
                            searchQuery = if (moved) "" else it.searchQuery,
                            // What was selected while it opened belongs to the folder left behind.
                            selectionMode = it.selectionMode && !moved,
                            isLoading = false,
                            isRefreshing = false,
                            openingPath = null,
                            errorMessage = null,
                            freeBytes = null,
                        )
                    }
                    reprojectState()
                    requestThumbnails()
                    val free = browseRemote.freeBytes(hostId, resolved)
                    _state.update { it.copy(freeBytes = free) }
                }
                is DomainResult.Failure -> {
                    // The connection dropped: the explorer already shows that (see SessionLinkUi).
                    if (manageSessions.observeSessions().value[hostId]?.status !is SessionStatus.Connected) {
                        _state.update { it.copy(isLoading = false, isRefreshing = false, openingPath = null) }
                        return@launch
                    }
                    // If we stayed in an already-open folder (e.g. a missing bookmark), keep the session pointing here.
                    if (folderOpened && _state.value.activeHostId == hostId.value) {
                        val stayed = RemotePath.of(_state.value.currentPath)
                        if (manageSessions.observeSessions().value[hostId]?.currentPath != stayed) {
                            manageSessions.recordCurrentPath(hostId, stayed)
                        }
                    }
                    val msg = res.error.toUiMessage()
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            openingPath = null,
                            // Of the folder on screen: another one that did not open leaves it as it was.
                            errorMessage = if (folderOpened && path.value != it.currentPath) it.errorMessage else msg,
                        )
                    }
                    _effects.emit(BrowserEffect.ShowMessage(msg))
                }
            }
        }
    }

    private fun requestThumbnails() {
        val thumbs = thumbnails ?: return
        val hostId = _state.value.activeHostId ?: return
        if (currentPrefs.thumbnailMode == ThumbnailMode.NEVER) {
            thumbs.cancelPending()
            return
        }
        thumbs.request(HostId(hostId), if (found != null) shownNodes else NodeSorter.filterAndSort(rawNodes, currentPrefs))
    }

    private fun onClickItem(path: String) {
        if (_state.value.selectionMode) {
            toggleSelectedPath(path)
            return
        }
        val node = shownNodes.find { it.path.value == path } ?: return
        if (node.isNavigableDirectory) {
            navigateTo(node.path, pushHistory = true)
            return
        }
        val hostId = _state.value.activeHostId ?: return
        val kind = if (currentPrefs.inAppPreview) PreviewClassifier.previewKindOf(node) else PreviewKind.EXTERNAL
        when (kind) {
            PreviewKind.TEXT -> scope.launch {
                _effects.emit(BrowserEffect.OpenViewer(ViewerRequest.Text(hostId, node.path.value, node.name, node.sizeBytes)))
            }
            PreviewKind.IMAGE -> scope.launch {
                _effects.emit(BrowserEffect.OpenViewer(ViewerRequest.Image(hostId, node.path.value, node.name, node.sizeBytes, photosInView())))
            }
            PreviewKind.PDF -> scope.launch {
                _effects.emit(BrowserEffect.OpenViewer(ViewerRequest.Pdf(hostId, node.path.value, node.name, node.sizeBytes)))
            }
            PreviewKind.EXTERNAL -> openExternally(node)
        }
    }

    /** The images on screen in the order they are listed, for the viewer to swipe through. */
    private fun photosInView(): List<ViewerPhoto> {
        val nodes = shownNodes.associateBy { it.path.value }
        return _state.value.items
            .filter { row -> nodes[row.path]?.let(PreviewClassifier::previewKindOf) == PreviewKind.IMAGE }
            .map { ViewerPhoto(it.path, it.fullName, it.sizeBytes, it.thumbnailPath) }
    }

    private fun openExternally(node: RemoteNode) {
        val hostId = _state.value.activeHostId ?: return
        scope.launch {
            when (val res = transferRemoteFile.enqueueOpenFile(HostId(hostId), node.path, node.sizeBytes)) {
                is DomainResult.Success -> externalOpenRequests += res.value
                is DomainResult.Failure -> _effects.emit(BrowserEffect.ShowMessage(res.error.toUiMessage()))
            }
        }
    }

    /** Files download as they are; each folder becomes one `.zip` (see [FolderArchive]). */
    private fun downloadPaths(paths: List<String>) {
        val hostId = _state.value.activeHostId ?: return
        if (paths.isEmpty()) return
        clearSelectionState()
        scope.launch {
            val remotePaths = paths.map { RemotePath.of(it) }
            when (val res = transferRemoteFile.enqueueDownloads(HostId(hostId), remotePaths)) {
                is DomainResult.Success -> batches.followDownloads(res.value, transferRemoteFile.downloadsDisplayLabel) {
                    _effects.emit(BrowserEffect.ShowMessage(it))
                }
                is DomainResult.Failure -> _effects.emit(BrowserEffect.ShowMessage(res.error.toUiMessage()))
            }
        }
    }

    /**
     * Refreshes the listing when an upload into the visible directory finishes, and once when uploads
     * head into a folder inside it that the listing does not show yet (a phone folder being uploaded).
     */
    private fun onTransfersChanged(tasks: List<TransferTask>) {
        val state = _state.value
        var refreshNeeded = false
        for (task in tasks) {
            if (task.purpose != TransferPurpose.UPLOAD) continue
            if (task.hostId.value == state.activeHostId) {
                val folder = folderInside(task.remotePath, state.currentPath)
                if (folder != null && state.items.none { it.fullName == folder } && seenNewFolders.add("${state.activeHostId}:${state.currentPath}/$folder")) {
                    refreshNeeded = true
                }
            }
            val completed = task.state as? TransferState.Completed ?: continue
            if (!seenUploadCompletions.add(task.id)) continue
            val uploaded = (completed.outcome as? TransferOutcome.Uploaded)?.remotePath ?: continue
            if (task.hostId.value == state.activeHostId && uploaded.parent().value == state.currentPath) {
                refreshNeeded = true
            }
        }
        if (refreshNeeded) refresh(isPullRefresh = false)
    }

    /** Selecting takes the dock: the «+» bar closes. The one way into selection. */
    private fun enterSelection(paths: Set<String>) {
        _state.update { it.copy(selectionMode = true, selectedPaths = paths, addBarOpen = false) }
    }

    private fun onLongPressItem(path: String) {
        if (!_state.value.selectionMode) {
            enterSelection(setOf(path))
            reprojectState()
        } else {
            toggleSelectedPath(path)
        }
    }

    private fun clearSelectionState() {
        _state.update { it.copy(selectionMode = false, selectedPaths = emptySet()) }
        reprojectState()
    }

    private fun toggleSelectedPath(path: String) {
        _state.update { current ->
            val updated = if (path in current.selectedPaths) {
                current.selectedPaths - path
            } else {
                current.selectedPaths + path
            }
            current.copy(
                selectedPaths = updated,
                selectionMode = updated.isNotEmpty() || current.selectionMode,
            )
        }
        reprojectState()
    }

    private fun openSingleInspector(node: RemoteNode) {
        val perms = node.permissions
        _state.update {
            it.copy(
                inspector = ChmodEditorUi(
                    targetPaths = listOf(node.path.value),
                    title = node.name,
                    pathSubtitle = node.path.value,
                    sizeFormatted = if (node.isNavigableDirectory) "DIR" else ByteSizeFormatter.format(node.sizeBytes),
                    ownerDisplay = "${node.owner}:${node.group}",
                    modifiedAtEpochMillis = node.modifiedAtEpochMillis,
                    modeBits = perms.mode,
                    octalDisplay = perms.toOctalString(),
                    rwxDisplay = perms.toRwxString(),
                    isSingleItem = true,
                    symlinkTarget = (node as? RemoteNode.Symlink)?.targetPath,
                    hasFolders = node.isNavigableDirectory,
                ),
            )
        }
    }

    private fun openChmodForPaths(paths: List<String>) {
        if (paths.isEmpty()) return
        val nodesByPath = shownNodes.associateBy { it.path.value }
        val firstNode = nodesByPath[paths.first()]
        if (paths.size == 1 && firstNode != null) {
            openSingleInspector(firstNode)
            return
        }
        val dirPaths = paths.filterTo(LinkedHashSet()) { nodesByPath[it]?.isNavigableDirectory == true }
        val isMixed = dirPaths.isNotEmpty() && dirPaths.size < paths.size
        // When a batch mixes files and folders, seed from a file so files don't inherit a folder's +x.
        val seedNode = if (isMixed) paths.firstNotNullOfOrNull { p -> nodesByPath[p]?.takeUnless { it.isNavigableDirectory } } else firstNode
        val basePerms = seedNode?.permissions ?: PosixPermissions.DEFAULT_FILE
        val mixedDirs = if (isMixed) dirPaths else emptySet()
        val nodes = paths.mapNotNull(nodesByPath::get)
        val hasFolders = dirPaths.isNotEmpty()
        _state.update {
            it.copy(
                inspector = ChmodEditorUi(
                    targetPaths = paths,
                    title = "${paths.size} elementos",
                    pathSubtitle = it.currentPath,
                    sizeFormatted = if (hasFolders) null else ByteSizeFormatter.format(nodes.sumOf { it.sizeBytes.coerceAtLeast(0L) }),
                    ownerDisplay = null,
                    modifiedAtEpochMillis = null,
                    modeBits = basePerms.mode,
                    octalDisplay = basePerms.toOctalString(),
                    rwxDisplay = basePerms.toRwxString(),
                    isSingleItem = false,
                    directoryPaths = mixedDirs,
                    directoryOctalDisplay = directoryOctalFor(basePerms, mixedDirs),
                    hasFolders = hasFolders,
                ),
            )
        }
    }

    private fun nodesAt(paths: Collection<String>): List<RemoteNode> {
        val wanted = paths.toSet()
        return shownNodes.filter { it.path.value in wanted }
    }

    private fun measureInspected() {
        val hostId = _state.value.activeHostId ?: return
        val paths = _state.value.inspector?.targetPaths ?: return
        fun show(size: FolderSizeUi?) = _state.update {
            if (it.inspector?.targetPaths == paths) it.copy(inspector = it.inspector.copy(folderSize = size)) else it
        }
        val counting = scope.launch {
            show(TreeSize().toUi(isCounting = true))
            when (val counted = browseRemote.measure(HostId(hostId), nodesAt(paths)) { show(it.toUi(isCounting = true)) }) {
                is DomainResult.Success -> show(counted.value.toUi(isCounting = false))
                is DomainResult.Failure -> {
                    show(null)
                    _effects.emit(BrowserEffect.ShowMessage(counted.error.toUiMessage()))
                }
            }
        }
        // Whatever closes the sheet ends the count.
        scope.launch {
            _state.first { it.inspector?.targetPaths != paths }
            counting.cancel()
        }
    }

    private fun TreeSize.toUi(isCounting: Boolean) =
        FolderSizeUi(ByteSizeFormatter.format(bytes), files, unreadableFolders, isCounting)

    private fun toggleChmodBit(scopeRow: Int, permCol: Int) {
        val scopeEnum = PermissionScope.entries.getOrNull(scopeRow) ?: return
        val bitEnum = PermissionBit.entries.getOrNull(permCol) ?: return
        _state.update { current ->
            // While it applies, what the sheet shows is what the server is getting.
            val insp = current.inspector?.takeUnless { it.isApplying } ?: return@update current
            val updated = PosixPermissions(insp.modeBits).toggle(scopeEnum, bitEnum)
            current.copy(
                inspector = insp.copy(
                    modeBits = updated.mode,
                    octalDisplay = updated.toOctalString(),
                    rwxDisplay = updated.toRwxString(),
                    directoryOctalDisplay = directoryOctalFor(updated, insp.directoryPaths),
                ),
            )
        }
    }

    private fun directoryOctalFor(perms: PosixPermissions, mixedDirs: Set<String>): String? {
        if (mixedDirs.isEmpty()) return null
        val dirPerms = perms.withExecuteWhereRead()
        return dirPerms.toOctalString().takeIf { dirPerms != perms }
    }

    private fun applyChmod() {
        val hostId = _state.value.activeHostId ?: return
        val insp = _state.value.inspector ?: return
        if (insp.isApplying) return
        val targetHost = HostId(hostId)
        val originFolder = RemotePath.of(_state.value.currentPath)
        val perms = PosixPermissions(insp.modeBits)
        val dirPaths = insp.directoryPaths.mapTo(HashSet()) { RemotePath.of(it) }
        val dirPerms = if (dirPaths.isNotEmpty()) perms.withExecuteWhereRead() else perms
        val applying = insp.copy(isApplying = true)
        _state.update { it.copy(inspector = applying) }
        scope.launch {
            val remotePaths = insp.targetPaths.map { RemotePath.of(it) }
            val label = if (remotePaths.size == 1) "Cambiando permisos…" else "Cambiando permisos a ${remotePaths.size}…"
            val report = working(label) { mutateRemote.chmodAll(targetHost, remotePaths, perms, dirPaths, dirPerms) }
            val error = report.error
            if (error == null) {
                var clearedSelection = false
                _state.update { current ->
                    if (current.inspector == applying) {
                        clearedSelection = current.selectionMode || current.selectedPaths.isNotEmpty()
                        current.copy(
                            inspector = null,
                            selectionMode = false,
                            selectedPaths = emptySet(),
                        )
                    } else {
                        current
                    }
                }
                if (clearedSelection) reprojectState()
                val dirCompact = dirPerms.toCompactOctal().takeIf { dirPaths.isNotEmpty() && dirPerms != perms }
                _effects.emit(BrowserEffect.ShowMessage(UiMessage.ChmodApplied(report.changed.size, perms.toCompactOctal(), dirCompact)))
                refreshIfViewing(targetHost, originFolder)
            } else {
                // Never bring back a sheet the user already dismissed (or overwrite a different one).
                _state.update { current ->
                    if (current.inspector == applying) current.copy(inspector = applying.copy(isApplying = false)) else current
                }
                _effects.emit(BrowserEffect.ShowMessage(error.toUiMessage()))
                if (report.changed.isNotEmpty()) refreshIfViewing(targetHost, originFolder)
            }
        }
    }

    private fun updateDialogInput(value: String) {
        _state.update { current ->
            val updated = when (val d = current.dialog) {
                is BrowserDialogUi.CreateFolder -> d.copy(name = value, error = null)
                is BrowserDialogUi.CreateFile -> d.copy(name = value, error = null)
                is BrowserDialogUi.Rename -> d.copy(newName = value, error = null)
                is BrowserDialogUi.EditPath -> d.copy(rawPath = value)
                is BrowserDialogUi.AddBookmark -> d.copy(label = value)
                else -> d
            }
            current.copy(dialog = updated)
        }
    }

    private fun confirmDialog() {
        val dialog = _state.value.dialog ?: return
        if (dialog is BrowserDialogUi.ConfirmDisconnect) {
            _state.update { it.copy(dialog = null) }
            // The explicit disconnect also cancels that host's transfers in the domain.
            disconnectNow(dialog.hostId)
            return
        }
        val hostId = _state.value.activeHostId ?: return
        if (dialog !is BrowserDialogUi.Naming) _state.update { it.copy(dialog = null) }

        when (dialog) {
            is BrowserDialogUi.CreateFile -> sendName(dialog, { UiMessage.FileCreated(it) }) {
                mutateRemote.createFile(HostId(hostId), RemotePath.of(_state.value.currentPath), dialog.name)
            }
            is BrowserDialogUi.CreateFolder -> sendName(dialog, { UiMessage.FolderCreated(it) }) {
                mutateRemote.createDirectory(HostId(hostId), RemotePath.of(_state.value.currentPath), dialog.name)
            }
            is BrowserDialogUi.Rename -> sendName(dialog, { UiMessage.Renamed(dialog.currentName, it) }) {
                working("Renombrando…") {
                    mutateRemote.rename(HostId(hostId), RemotePath.of(dialog.targetPath), dialog.newName)
                }.also { renamed ->
                    val now = _state.value
                    if (renamed is DomainResult.Success && now.activeHostId == hostId && dialog.targetPath in now.selectedPaths) clearSelectionState()
                }
            }
            is BrowserDialogUi.DeleteConfirm -> delete(HostId(hostId), dialog.paths.map { RemotePath.of(it) })
            is BrowserDialogUi.EditPath -> {
                when (val parsed = RemotePath.parseOrError(dialog.rawPath)) {
                    is DomainResult.Success -> navigateTo(parsed.value, pushHistory = true)
                    is DomainResult.Failure -> scope.launch {
                        _effects.emit(BrowserEffect.ShowMessage(parsed.error.toUiMessage()))
                    }
                }
            }
            is BrowserDialogUi.AddBookmark -> scope.launch {
                val bm = manageHosts.addBookmark(HostId(hostId), dialog.label, RemotePath.of(dialog.path))
                _effects.emit(BrowserEffect.ShowMessage(UiMessage.BookmarkAdded(bm.label)))
            }
            is BrowserDialogUi.ConfirmDisconnect -> Unit
        }
    }

    /** Sends what [dialog] asks for. It closes when the server has done it; if not, it says why and keeps the text. */
    private fun sendName(
        dialog: BrowserDialogUi.Naming,
        done: (name: String) -> UiMessage,
        send: suspend () -> DomainResult<RemotePath, SftpError>,
    ) {
        if (dialog.isSending) return
        val originHost = _state.value.activeHostId?.let(::HostId) ?: return
        val originFolder = RemotePath.of(_state.value.currentPath)
        nameBeingSent = dialog
        _state.update { it.copy(dialog = dialog.with(isSending = true, error = null)) }
        scope.launch {
            val result = send()
            val refusal = result.errorOrNull()?.toNameError()
            val open = (_state.value.dialog as? BrowserDialogUi.Naming)?.takeIf { it.isSending && nameBeingSent === dialog }
            if (open != null) _state.update { it.copy(dialog = refusal?.let { why -> open.with(isSending = false, error = why) }) }
            if (result is DomainResult.Success) {
                _effects.emit(BrowserEffect.ShowMessage(done(result.value.name)))
                refreshIfViewing(originHost, originFolder)
            } else if (open == null && refusal != null) {
                _effects.emit(BrowserEffect.ShowMessage(refusal))
            }
        }
    }

    /** The rows leave the listing at once; whatever the server then does not delete comes back. */
    private fun delete(hostId: HostId, targets: List<RemotePath>) {
        val originFolder = RemotePath.of(_state.value.currentPath)
        scope.launch {
            val before = _state.value
            val leaving = targets.mapTo(HashSet()) { hostId to it }
            deleting += leaving
            clearSelectionState()
            val label = if (targets.size == 1) "Borrando…" else "Borrando ${targets.size}…"
            val report = working(label) { mutateRemote.deleteAll(hostId, targets) }
            deleting -= leaving
            if (_state.value.activeHostId == hostId.value) {
                val gone = report.deleted.toSet()
                rawNodes = rawNodes.filterNot { it.path in gone }
                found = found?.filterNot { it.path in gone }
            }
            val refused = report.error is SftpError.TransferInProgress
            // Refused before starting: the selection stays, to take out of it what is being transferred.
            if (refused) _state.update { it.copy(selectionMode = before.selectionMode, selectedPaths = before.selectedPaths) }
            reprojectState()
            val message = report.error?.toUiMessage(BlockedChange.DELETE) ?: UiMessage.Deleted(report.deleted.size)
            _effects.emit(BrowserEffect.ShowMessage(message))
            if (!refused) refreshIfViewing(hostId, originFolder)
        }
    }

    private fun stageClipboard(selected: List<String>, mode: ClipboardMode) {
        val hostId = _state.value.activeHostId ?: return
        if (selected.isEmpty()) return
        // A search can select a folder and something in it: that goes with its folder.
        val paths = selected.filterNot { path -> selected.any { path.startsWith("$it/") } }
        // What the listing shows of each, now: the paste sheet tells names and sizes later.
        val shown = _state.value.items.associateBy { it.path }
        val items = paths.map { path ->
            shown[path]?.let { ClipItemUi(it.fullName, it.sizeBytes, it.isDirectory) }
                ?: ClipItemUi(path.substringAfterLast('/'), -1L, isDirectory = false)
        }
        _state.update {
            it.copy(
                clipboard = ClipboardUi(hostId, paths, mode, items, sourceHostName = it.activeHostName ?: hostId),
                selectionMode = false,
                selectedPaths = emptySet(),
                inspector = null,
            )
        }
        reprojectState()
        scope.launch {
            _effects.emit(BrowserEffect.ShowMessage(UiMessage.ClipboardReady(paths.size, mode == ClipboardMode.MOVE)))
        }
    }

    /** Names already in the folder are asked about once, before anything is pasted. */
    private fun pasteClipboard() {
        val clip = _state.value.clipboard ?: return
        if (!_state.value.canPasteHere || _state.value.isMutating) return
        val to = HostId(_state.value.activeHostId ?: return)
        val destDir = RemotePath.of(_state.value.currentPath)

        _state.update { it.copy(isMutating = true, pasteSheetOpen = false) }
        scope.launch {
            val found = mutateRemote.findPasteConflicts(to, clip.sources, destDir, moving = clip.mode == ClipboardMode.MOVE, from = clip.hostId)
            when (found) {
                is DomainResult.Success -> when {
                    found.value.isEmpty() -> paste(clip, to, destDir)
                    // Asked on another server it would be taken for a question about that one. It stays copied.
                    _state.value.activeHostId != to.value -> _state.update { it.copy(isMutating = false) }
                    else -> ask(PendingPaste(clip, to, destDir, found.value))
                }
                is DomainResult.Failure -> {
                    _state.update { it.copy(isMutating = false) }
                    _effects.emit(BrowserEffect.ShowMessage(found.error.toUiMessage(BlockedChange.MOVE)))
                }
            }
        }
    }

    /** Says [label] in the explorer while [change] runs on the server; with several at once, the last to start. */
    private suspend fun <T> working(label: String, change: suspend () -> T): T {
        operations += label
        _state.update { it.copy(activeOperation = operations.last()) }
        try {
            return change()
        } finally {
            operations -= label
            _state.update { it.copy(activeOperation = operations.lastOrNull()) }
        }
    }

    private fun ask(paste: PendingPaste) {
        pendingPaste = paste
        val conflict = NameConflictUi(
            destinationPath = paste.destDir.value,
            conflictingNames = paste.taken.map { it.name },
            totalCount = paste.clip.paths.size,
            directoryConflicts = paste.taken.size - paste.replaceable.size,
        )
        _state.update { it.copy(isMutating = false, pasteConflict = conflict) }
    }

    private fun resolvePasteConflict(choice: ConflictChoice) {
        val asked = pendingPaste ?: return
        pendingPaste = null
        val clip = if (choice == ConflictChoice.SKIP) asked.clip.without(asked.taken.mapTo(HashSet()) { it.value }) else asked.clip
        _state.update {
            it.copy(
                pasteConflict = null,
                isMutating = clip != null,
                clipboard = if (it.clipboard === asked.clip) clip else it.clipboard,
            )
        }
        scope.launch {
            if (clip == null) {
                _effects.emit(BrowserEffect.ShowMessage(UiMessage.PasteSkipped(asked.taken.size)))
            } else {
                paste(clip, asked.to, asked.destDir, replacing = if (choice == ConflictChoice.REPLACE) asked.replaceable else emptySet())
            }
        }
    }

    private suspend fun paste(clip: ClipboardUi, to: HostId, destDir: RemotePath, replacing: Set<RemotePath> = emptySet()) {
        if (clip.hostId != to) return pasteFromOtherServer(clip, to, destDir, replacing)
        val label = when (clip.mode) {
            ClipboardMode.COPY -> if (clip.paths.size == 1) "Copiando…" else "Copiando ${clip.paths.size}…"
            ClipboardMode.MOVE -> if (clip.paths.size == 1) "Moviendo…" else "Moviendo ${clip.paths.size}…"
        }
        val report = working(label) {
            when (clip.mode) {
                ClipboardMode.COPY -> mutateRemote.copyAll(clip.hostId, clip.sources, destDir, replacing)
                ClipboardMode.MOVE -> mutateRemote.moveAll(clip.hostId, clip.sources, destDir, replacing)
            }
        }
        val pasted = report.pasted.mapTo(HashSet()) { it.value }
        _state.update {
            // Only what is left to paste stays, unless the user has copied something else meanwhile.
            it.copy(isMutating = false, clipboard = if (it.clipboard === clip) clip.without(pasted) else it.clipboard)
        }
        val message = report.error?.toUiMessage(BlockedChange.MOVE) ?: when {
            // A copy that had to go through the phone says that, which also tells it was copied.
            report.serverCopyTurnedOff -> UiMessage.ServerCopyTurnedOff(_state.value.activeHostName ?: clip.sourceHostId)
            clip.mode == ClipboardMode.MOVE -> UiMessage.Moved(pasted.size)
            else -> UiMessage.Copied(pasted.size)
        }
        _effects.emit(BrowserEffect.ShowMessage(message))
        if (pasted.isEmpty()) return
        refreshIfViewing(clip.hostId, destDir)
        // Back where it was cut from, the listing still shows what has just left.
        if (clip.mode == ClipboardMode.MOVE) clip.sources.map { it.parent() }.distinct().forEach { refreshIfViewing(clip.hostId, it) }
    }

    /** Always a copy, cut or not. It goes on as transfers and, as with uploads, is told when they end. */
    private suspend fun pasteFromOtherServer(clip: ClipboardUi, to: HostId, destDir: RemotePath, replacing: Set<RemotePath>) {
        val queued = transferRemoteFile.copyBetweenServers(clip.hostId, clip.sources, to, destDir, replacing)
        _state.update {
            it.copy(isMutating = false, clipboard = if (queued.isSuccess && it.clipboard === clip) null else it.clipboard)
        }
        when (queued) {
            is DomainResult.Failure -> _effects.emit(BrowserEffect.ShowMessage(queued.error.toUiMessage()))
            is DomainResult.Success -> batches.followUploads(queued.value, destination = destDir.value) {
                _effects.emit(BrowserEffect.ShowMessage(it))
            }
        }
    }

    private fun clearProjectionCache() {
        sortedSource = null
        sortedKey = null
        sortedNodes = emptyList()
        projectedSource = null
        projectedBaseKey = null
        projectedThumbPolicyKey = null
        projectedNodes = emptyList()
        projectedItems = emptyList()
        projectedIndexByPath = emptyMap()
        projectedThumbKinds = emptyArray()
        projectedIndexByThumbKey = emptyMap()
        projectedSelected = emptySet()
        projectedThumbnails = emptyMap()
        projectedHiddenTotal = 0
    }

    /** Sorting is the expensive part of a re-projection; thumbnails, columns and selection don't change it. */
    private fun sortedView(key: SortKey): List<RemoteNode> {
        // What a search finds stays in the order it was found: the rows do not move while more arrive.
        found?.let { return it }
        if (sortedSource !== rawNodes || sortedKey != key) {
            sortedNodes = NodeSorter.filterAndSort(rawNodes, currentPrefs, key.query)
            sortedSource = rawNodes
            sortedKey = key
        }
        return sortedNodes
    }

    private fun reprojectState() {
        val current = _state.value
        val activeHost = current.activeHostId?.let(::HostId)
        val leaving = if (deleting.isEmpty() || activeHost == null) {
            emptySet()
        } else {
            deleting.mapNotNullTo(HashSet()) { (host, path) -> path.takeIf { host == activeHost } }
        }
        val cols = currentPrefs.columns
        val thumbsOn = thumbnails != null && currentPrefs.thumbnailMode != ThumbnailMode.NEVER
        val sortKey = SortKey(
            showDotfiles = currentPrefs.showDotfiles,
            foldersFirst = currentPrefs.foldersFirst,
            sortField = currentPrefs.sortField,
            sortDirection = currentPrefs.sortDirection,
            query = current.searchQuery,
        )
        val baseKey = BaseKey(activeHost, leaving, sortKey, cols)
        val thumbPolicyKey = ThumbPolicyKey(thumbsOn, currentPrefs.thumbnailKinds, currentPrefs.hiddenThumbnails)

        fun showsThumbnail(idx: Int): Boolean {
            if (!thumbsOn || activeHost == null) return false
            val kind = projectedThumbKinds[idx] ?: return false
            return currentPrefs.showsThumbnailsOf(kind) && !currentPrefs.hidesThumbnailOf(activeHost, projectedNodes[idx].path)
        }

        if (projectedSource !== shownNodes || projectedBaseKey != baseKey) {
            val sorted = sortedView(sortKey)
            val visibleNodes = if (leaving.isEmpty()) sorted else sorted.filterNot { it.path in leaving }
            val previousByPath = if (projectedItems.isEmpty()) emptyMap() else projectedItems.associateBy { it.path }
            val indexByPath = HashMap<String, Int>(visibleNodes.size)
            val thumbKinds = arrayOfNulls<ThumbnailKind>(visibleNodes.size)
            val indexByThumbKey = HashMap<String, Int>()
            val uiItems = ArrayList<FileItemUi>(visibleNodes.size)
            val visibleSelected = if (current.selectedPaths.isEmpty()) emptySet() else LinkedHashSet<String>()

            for (idx in visibleNodes.indices) {
                val node = visibleNodes[idx]
                val pathStr = node.path.value
                indexByPath[pathStr] = idx
                val selected = pathStr in current.selectedPaths
                if (selected && visibleSelected is MutableSet<String>) visibleSelected += pathStr
                val thumbKind = PreviewClassifier.thumbnailKindOf(node)
                thumbKinds[idx] = thumbKind
                val thumbKey = if (activeHost != null && thumbKind != null) ThumbnailUseCase.keyOf(activeHost, node.path) else null
                if (thumbKey != null) indexByThumbKey[thumbKey] = idx
                val showThumb = thumbKey != null && thumbsOn && currentPrefs.showsThumbnailsOf(thumbKind!!) &&
                    !currentPrefs.hidesThumbnailOf(activeHost!!, node.path)
                val symlinkTarget = (node as? RemoteNode.Symlink)?.targetPath
                val item = FileItemUi(
                    path = pathStr,
                    fullName = node.name,
                    displayName = NameTruncator.truncate(node.name, cols),
                    kind = FileKindClassifier.classify(node).toUi(),
                    extensionBadge = FileKindClassifier.badgeOf(node),
                    isDirectory = node.isNavigableDirectory,
                    isSymlink = node is RemoteNode.Symlink,
                    symlinkTarget = symlinkTarget,
                    isHidden = node.isHidden,
                    sizeFormatted = when {
                        symlinkTarget != null -> "→ $symlinkTarget"
                        node.isNavigableDirectory -> "DIR"
                        else -> ByteSizeFormatter.format(node.sizeBytes)
                    },
                    sizeBytes = node.sizeBytes,
                    octalPermissions = node.permissions.toCompactOctal(),
                    rwxPermissions = node.permissions.toRwxString(),
                    modeBits = node.permissions.mode,
                    owner = node.owner,
                    group = node.group,
                    modifiedAtEpochMillis = node.modifiedAtEpochMillis,
                    isSelected = selected,
                    thumbnailPath = if (showThumb) thumbnailPaths[thumbKey] else null,
                    subfolder = if (found != null) subfolderOf(node.path, current.currentPath) else null,
                )
                // Same instance for an unchanged file: Compose then skips its tile entirely.
                uiItems += previousByPath[pathStr]?.takeIf { it == item } ?: item
            }

            projectedSource = shownNodes
            projectedBaseKey = baseKey
            projectedThumbPolicyKey = thumbPolicyKey
            projectedNodes = visibleNodes
            projectedItems = uiItems
            projectedIndexByPath = indexByPath
            projectedThumbKinds = thumbKinds
            projectedIndexByThumbKey = indexByThumbKey
            projectedSelected = visibleSelected
            projectedThumbnails = thumbnailPaths
            projectedHiddenTotal = if (currentPrefs.showDotfiles) 0 else rawNodes.count { it.isHidden && it.path !in leaving }
        } else {
            // Fast path: base rows did not change; patch only the items whose selection or thumbnail changed.
            val visibleSelected = if (current.selectedPaths.isEmpty()) {
                emptySet()
            } else {
                current.selectedPaths.filterTo(LinkedHashSet()) { it in projectedIndexByPath }
            }
            var mutable: ArrayList<FileItemUi>? = null
            fun ensureMutable(): ArrayList<FileItemUi> = mutable ?: ArrayList(projectedItems).also { mutable = it }

            if (visibleSelected != projectedSelected) {
                for (path in projectedSelected) {
                    if (path !in visibleSelected) {
                        val idx = projectedIndexByPath[path] ?: continue
                        val list = ensureMutable()
                        list[idx] = list[idx].copy(isSelected = false)
                    }
                }
                for (path in visibleSelected) {
                    if (path !in projectedSelected) {
                        val idx = projectedIndexByPath[path] ?: continue
                        val list = ensureMutable()
                        list[idx] = list[idx].copy(isSelected = true)
                    }
                }
                projectedSelected = visibleSelected
            }

            if (thumbPolicyKey != projectedThumbPolicyKey) {
                for ((key, idx) in projectedIndexByThumbKey) {
                    val nextThumb = if (showsThumbnail(idx)) thumbnailPaths[key] else null
                    val currentItem = (mutable ?: projectedItems)[idx]
                    if (currentItem.thumbnailPath != nextThumb) {
                        ensureMutable()[idx] = currentItem.copy(thumbnailPath = nextThumb)
                    }
                }
                projectedThumbPolicyKey = thumbPolicyKey
                projectedThumbnails = thumbnailPaths
            } else if (thumbnailPaths !== projectedThumbnails) {
                val previous = projectedThumbnails
                for ((key, value) in thumbnailPaths) {
                    if (previous[key] != value) {
                        val idx = projectedIndexByThumbKey[key] ?: continue
                        val nextThumb = if (showsThumbnail(idx)) value else null
                        val currentItem = (mutable ?: projectedItems)[idx]
                        if (currentItem.thumbnailPath != nextThumb) {
                            ensureMutable()[idx] = currentItem.copy(thumbnailPath = nextThumb)
                        }
                    }
                }
                if (previous.isNotEmpty()) {
                    for ((key, _) in previous) {
                        if (key !in thumbnailPaths) {
                            val idx = projectedIndexByThumbKey[key] ?: continue
                            val currentItem = (mutable ?: projectedItems)[idx]
                            if (currentItem.thumbnailPath != null) {
                                ensureMutable()[idx] = currentItem.copy(thumbnailPath = null)
                            }
                        }
                    }
                }
                projectedThumbnails = thumbnailPaths
            }

            if (mutable != null) projectedItems = mutable
        }

        val selectionThumbnails = if (thumbsOn && activeHost != null && current.selectionMode && projectedSelected.isNotEmpty()) {
            var anyWithThumb = false
            var anyShown = false
            for (path in projectedSelected) {
                val idx = projectedIndexByPath[path] ?: continue
                val kind = projectedThumbKinds[idx] ?: continue
                if (!currentPrefs.showsThumbnailsOf(kind)) continue
                anyWithThumb = true
                if (!currentPrefs.hidesThumbnailOf(activeHost, projectedNodes[idx].path)) {
                    anyShown = true
                    break
                }
            }
            when {
                anyShown -> SelectionThumbnails.REMOVE
                anyWithThumb -> SelectionThumbnails.RESTORE
                else -> null
            }
        } else {
            null
        }
        _state.update {
            it.copy(
                items = projectedItems,
                selectedPaths = projectedSelected,
                totalCount = projectedItems.size,
                hiddenCount = if (currentPrefs.showDotfiles) 0 else projectedHiddenTotal,
                gridColumns = cols.value,
                showDotfiles = currentPrefs.showDotfiles,
                showSize = currentPrefs.showSize,
                showPermissions = currentPrefs.showPermissions,
                showExtensionBadge = currentPrefs.showExtensionBadge,
                showItemIndex = currentPrefs.showItemIndex,
                density = currentPrefs.cellDensity.toUi(),
                thumbnailsEnabled = thumbsOn,
                selectionThumbnails = selectionThumbnails,
                sortLabel = currentPrefs.toSortLabel(),
            )
        }
    }

    private data class SortKey(
        val showDotfiles: Boolean,
        val foldersFirst: Boolean,
        val sortField: SortField,
        val sortDirection: SortDirection,
        val query: String,
    )

    private data class BaseKey(
        val hostId: HostId?,
        val leaving: Set<RemotePath>,
        val sortKey: SortKey,
        val columns: GridColumns,
    )

    private data class ThumbPolicyKey(
        val thumbsOn: Boolean,
        val thumbnailKinds: Set<ThumbnailKind>,
        val hiddenThumbnails: Set<String>,
    )

    private enum class LoadMode { OPEN, PULL_REFRESH, SILENT_REFRESH }

    private companion object {
        const val THUMBNAIL_BATCH_MS = 120L
        const val MAX_HISTORY = 50
    }
}

/** A paste of [clip] in [destDir] of [to] that found [conflicts] there. */
private class PendingPaste(val clip: ClipboardUi, val to: HostId, val destDir: RemotePath, conflicts: List<PasteConflict>) {
    val taken: List<RemotePath> = conflicts.map { it.source }

    /** A file in the place of a file. A folder neither replaces nor is replaced: that would lose what it holds. */
    val replaceable: Set<RemotePath> = run {
        val folders = clip.sources.filterIndexedTo(HashSet()) { i, _ -> clip.items[i].isDirectory }
        conflicts.filterNot { it.existing.isNavigableDirectory || it.source in folders }.mapTo(HashSet()) { it.source }
    }
}

private fun breadcrumbsOf(path: RemotePath): List<BreadcrumbSegmentUi> {
    val segments = path.segments()
    return segments.mapIndexed { idx, seg ->
        BreadcrumbSegmentUi(label = seg.label, fullPath = seg.fullPath.value, isCurrent = idx == segments.lastIndex)
    }
}

private val ClipboardUi.hostId: HostId get() = HostId(sourceHostId)
private val ClipboardUi.sources: List<RemotePath> get() = paths.map { RemotePath.of(it) }

/**
 * The folder directly inside [visible] that [target] lies in, when [target] is deeper than that
 * folder («/srv» and «/srv/fotos/2026/a.jpg» → «fotos»); null otherwise.
 */
internal fun folderInside(target: RemotePath, visible: String): String? {
    val prefix = if (visible == "/") "/" else "$visible/"
    if (!target.value.startsWith(prefix)) return null
    val rest = target.value.removePrefix(prefix).split('/')
    return rest.first().takeIf { rest.size >= 2 && it.isNotEmpty() }
}

/** The folder [path] is in, seen from [visible] («/srv», «/srv/fotos/2024/a.jpg» → «fotos/2024»); null when it is that one. */
internal fun subfolderOf(path: RemotePath, visible: String): String? =
    path.parent().value.removePrefix(visible).trim('/').ifEmpty { null }
