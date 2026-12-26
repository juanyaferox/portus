package sh.portus.domain.service

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import sh.portus.domain.model.AccentColor
import sh.portus.domain.model.ActiveSessionInfo
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.Bookmark
import sh.portus.domain.model.BusyItem
import sh.portus.domain.model.CellDensity
import sh.portus.domain.model.ChmodReport
import sh.portus.domain.model.ConcurrentTransfers
import sh.portus.domain.model.DeleteReport
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.ServerCopyCheck
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.LockGracePeriod
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.model.thumbnailKeyOf
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.FolderSearch
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.PasteConflict
import sh.portus.domain.model.PasteReport
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import sh.portus.domain.model.ThemeMode
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.TreeSize
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.BrowseRemoteUseCase
import sh.portus.domain.port.inbound.DirectoryListing
import sh.portus.domain.port.inbound.ManageHostsUseCase
import sh.portus.domain.port.inbound.ManagePreferencesUseCase
import sh.portus.domain.port.inbound.ManageSessionsUseCase
import sh.portus.domain.port.inbound.MutateRemoteNodeUseCase
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.outbound.BookmarkRepository
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.ServerCopyResult
import sh.portus.domain.model.map
import kotlin.coroutines.cancellation.CancellationException
import sh.portus.domain.port.outbound.IdGenerator
import sh.portus.domain.port.outbound.KnownHostRepository
import sh.portus.domain.port.outbound.LastSessionStore
import sh.portus.domain.port.outbound.PreferencesRepository
import sh.portus.domain.port.outbound.SecretVault

class ManageHostsService(
    private val hostRepository: HostRepository,
    private val bookmarkRepository: BookmarkRepository,
    private val secretVault: SecretVault,
    private val sessionCoordinator: SessionCoordinator,
    private val idGenerator: IdGenerator,
) : ManageHostsUseCase {

    override fun observeHosts(): Flow<List<HostWithBookmarks>> =
        hostRepository.observeHostsWithBookmarks()

    override suspend fun getHost(hostId: HostId): HostProfile? =
        hostRepository.getById(hostId)

    override suspend fun saveHost(request: SaveHostRequest): DomainResult<HostProfile, SftpError> {
        val cleanName = request.name.trim()
        val cleanHost = request.host.trim()
        val cleanUser = request.username.trim()
        if (cleanName.isEmpty() || cleanHost.isEmpty() || cleanUser.isEmpty() || request.port !in 1..65535) {
            return DomainResult.err(SftpError.Failed(FailureReason.INCOMPLETE_HOST))
        }

        val existing = request.existingId?.let { hostRepository.getById(it) }
        val source = existing ?: request.copyOf?.let { hostRepository.getById(it) }
        val hostId = existing?.id ?: HostId(idGenerator.nextId())
        val address = HostAddress(cleanHost, request.port)
        val initialPath = request.initialPath?.trim()?.takeIf { it.isNotEmpty() }?.let { RemotePath.of(it) }

        // A password or passphrase was typed for one machine: at another address it is asked for again.
        val sameMachine = source?.address == address
        // Each new secret gets an id of its own: until the host is saved it keeps the ones it had.
        val newSecrets = LinkedHashMap<String, String>()
        fun newSecret(kind: String, value: String): String =
            "host:${hostId.value}:$kind:${idGenerator.nextId()}".also { newSecrets[it] = value }
        /** The saved secret [id]; a copy gets its own, so it does not depend on the other server. */
        suspend fun keepSecret(kind: String, id: String): String? =
            if (existing != null) id else secretVault.retrieve(id)?.let { newSecret(kind, it) }
        val incomplete = DomainResult.err(SftpError.Failed(FailureReason.INCOMPLETE_HOST))
        val unreadable = DomainResult.err(SftpError.Failed(FailureReason.NO_SAVED_CREDENTIALS))

        val authMethod = when (val auth = request.auth) {
            is AuthInput.Password -> {
                val saved = source?.authMethod as? AuthMethod.Password
                val passwordId = when {
                    !auth.password.isNullOrEmpty() -> newSecret("password", auth.password)
                    saved == null || !sameMachine -> return incomplete
                    else -> keepSecret("password", saved.secretId) ?: return unreadable
                }
                AuthMethod.Password(passwordId)
            }
            is AuthInput.SshKey -> {
                val saved = source?.authMethod as? AuthMethod.SshKey
                val newKey = auth.privateKeyPem?.trim()
                val keyId = when {
                    !newKey.isNullOrEmpty() -> newSecret("ssh_key", newKey)
                    saved == null -> return incomplete
                    else -> keepSecret("ssh_key", saved.privateKeySecretId) ?: return unreadable
                }
                val savedPassphraseId = saved?.passphraseSecretId
                val passphraseId = when {
                    !auth.passphrase.isNullOrEmpty() -> newSecret("ssh_passphrase", auth.passphrase)
                    savedPassphraseId == null -> null
                    sameMachine -> keepSecret("ssh_passphrase", savedPassphraseId) ?: return unreadable
                    // A new key came along: it has no passphrase.
                    !newKey.isNullOrEmpty() -> null
                    else -> return incomplete
                }
                AuthMethod.SshKey(keyId, passphraseId)
            }
            AuthInput.None -> AuthMethod.None
        }
        for ((id, value) in newSecrets) {
            val stored = secretVault.store(id, value)
            if (stored is DomainResult.Failure) {
                newSecrets.keys.forEach { secretVault.delete(it) }
                return stored
            }
        }

        val profile = HostProfile(
            id = hostId,
            name = cleanName,
            address = address,
            username = cleanUser,
            authMethod = authMethod,
            initialPath = initialPath,
            accentColorKey = request.accentColorKey,
            lastConnectedAtEpochMillis = existing?.lastConnectedAtEpochMillis,
            copyOnServer = request.copyOnServer,
        )
        hostRepository.upsert(profile)
        if (existing != null) {
            // Another machine: what is open or under way belongs to the old one, so it ends like a
            // disconnect. The same machine only has to log in again if it is connected now; without
            // a session its waiting transfers go on with the new login.
            val moved = existing.address != profile.address
            if (moved || (!existing.logsInLike(profile) && sessionCoordinator.isConnected(hostId))) {
                sessionCoordinator.disconnect(hostId)
            }
            (existing.authMethod.secretIds() - profile.authMethod.secretIds()).forEach { secretVault.delete(it) }
        }
        return DomainResult.ok(profile)
    }

    override suspend fun checkServerCopy(hostId: HostId): ServerCopyCheck {
        // Only an open session can be asked; the probe never reconnects.
        val probe = sessionCoordinator.withConnectedSession(hostId) { session ->
            DomainResult.ok(session.serverShell?.let { shell -> attempt { shell.canCopy() } } == true)
        }
        return when (probe) {
            is DomainResult.Failure -> ServerCopyCheck.NOT_CONNECTED
            is DomainResult.Success -> if (probe.value) ServerCopyCheck.ALLOWED else ServerCopyCheck.NOT_ALLOWED
        }
    }

    override suspend fun deleteHost(hostId: HostId) {
        val existing = hostRepository.getById(hostId)
        sessionCoordinator.disconnect(hostId)
        existing?.authMethod?.secretIds()?.forEach { secretVault.delete(it) }
        hostRepository.delete(hostId)
    }

    private fun AuthMethod.secretIds(): Set<String> = when (this) {
        is AuthMethod.Password -> setOf(secretId)
        is AuthMethod.SshKey -> setOfNotNull(privateKeySecretId, passphraseSecretId)
        AuthMethod.None -> emptySet()
    }

    override suspend fun addBookmark(hostId: HostId, label: String, path: RemotePath): Bookmark {
        val cleanLabel = label.trim().ifEmpty { path.name }
        val bookmark = Bookmark(
            id = idGenerator.nextId(),
            hostId = hostId,
            label = cleanLabel,
            path = path,
        )
        bookmarkRepository.upsert(bookmark)
        return bookmark
    }

    override suspend fun removeBookmark(bookmarkId: String) {
        bookmarkRepository.delete(bookmarkId)
    }
}

class ManageSessionsService(
    private val coordinator: SessionCoordinator,
) : ManageSessionsUseCase {
    override fun observeSessions(): StateFlow<Map<HostId, ActiveSessionInfo>> = coordinator.sessions

    override suspend fun connect(
        hostId: HostId,
        targetPath: RemotePath?,
    ): DomainResult<ActiveSessionInfo, SftpError> = coordinator.connect(hostId, targetPath)

    override suspend fun trustHostKeyAndConnect(
        hostId: HostId,
        fingerprint: HostKeyFingerprint,
        targetPath: RemotePath?,
    ): DomainResult<ActiveSessionInfo, SftpError> =
        coordinator.trustHostKeyAndConnect(hostId, fingerprint, targetPath)

    override suspend fun disconnect(hostId: HostId) = coordinator.disconnect(hostId)

    override fun observeLastSession(): Flow<LastSession?> = coordinator.lastSession

    override suspend fun lastPathOf(hostId: HostId): RemotePath? = coordinator.lastPathOf(hostId)

    override suspend fun sessionToResume(): HostId? = coordinator.sessionToResume()

    override suspend fun restore(
        hostId: HostId,
        targetPath: RemotePath?,
    ): DomainResult<ActiveSessionInfo, SftpError> = coordinator.connect(hostId, targetPath, restoring = true)

    override suspend fun checkSessions(roundTrip: Boolean) = coordinator.checkSessions(roundTrip)

    override fun observeConnectionLosses(): Flow<ActiveSessionInfo> = coordinator.connectionLosses

    override fun recordCurrentPath(hostId: HostId, path: RemotePath) = coordinator.recordCurrentPath(hostId, path)
}

class BrowseRemoteService(
    private val coordinator: SessionCoordinator,
) : BrowseRemoteUseCase {
    override suspend fun listDirectory(
        hostId: HostId,
        path: RemotePath,
    ): DomainResult<DirectoryListing, SftpError> =
        coordinator.withActiveSession(hostId) { session ->
            val resolved = when (val rp = session.realPath(path)) {
                is DomainResult.Success -> rp.value
                is DomainResult.Failure -> path
            }
            when (val listed = session.listDirectory(resolved)) {
                is DomainResult.Failure -> listed
                is DomainResult.Success -> DomainResult.ok(DirectoryListing(resolved, listed.value))
            }
        }

    override suspend fun stat(
        hostId: HostId,
        path: RemotePath,
    ): DomainResult<RemoteNode, SftpError> =
        coordinator.withActiveSession(hostId) { session ->
            session.stat(path)
        }

    override suspend fun measure(
        hostId: HostId,
        nodes: List<RemoteNode>,
        onProgress: (TreeSize) -> Unit,
    ): DomainResult<TreeSize, SftpError> =
        coordinator.withActiveSession(hostId) { session ->
            var size = TreeSize()
            fun count(found: List<RemoteNode>) {
                val files = found.filterNot { it.isNavigableDirectory }
                size = size.copy(
                    files = size.files + files.size,
                    bytes = size.bytes + files.sumOf { it.sizeBytes.coerceAtLeast(0L) },
                )
                onProgress(size)
            }
            count(nodes)
            // A link to a folder is followed only when it is what was asked for.
            session.walkFolders(
                folders = nodes.filter { it.isNavigableDirectory }.map { it.path },
                onUnreadable = { size = size.copy(unreadableFolders = size.unreadableFolders + 1) },
            ) {
                count(it)
                true
            }.map { size }
        }

    override suspend fun find(
        hostId: HostId,
        folder: RemotePath,
        query: String,
        preferences: UserPreferences,
        onProgress: (FolderSearch) -> Unit,
    ): DomainResult<FolderSearch, SftpError> =
        coordinator.withConnectedSession(hostId) { session ->
            var search = FolderSearch()
            session.walkFolders(
                folders = listOf(folder),
                hiddenToo = preferences.showDotfiles,
                onUnreadable = { search = search.copy(unreadableFolders = search.unreadableFolders + 1) },
            ) { nodes ->
                val found = search.found + NodeSorter.filterAndSort(nodes, preferences, query)
                search = search.copy(found = found.take(FolderSearch.LIMIT), isCut = found.size > FolderSearch.LIMIT)
                onProgress(search)
                !search.isCut
            }.map { search }
        }

    override suspend fun freeBytes(hostId: HostId, path: RemotePath): Long? =
        coordinator.withConnectedSession(hostId) { session -> DomainResult.ok(session.freeBytes(path)) }.getOrNull()
}

class MutateRemoteNodeService(
    private val coordinator: SessionCoordinator,
    private val hostRepository: HostRepository,
    private val transfers: StateFlow<List<TransferTask>>,
) : MutateRemoteNodeUseCase {
    override suspend fun createDirectory(
        hostId: HostId,
        parent: RemotePath,
        name: String,
    ): DomainResult<RemotePath, SftpError> {
        val target = childOf(parent, name) ?: return DomainResult.err(SftpError.InvalidPath(name))
        return coordinator.withActiveSession(hostId) { session -> session.mkdir(target).map { target } }
    }

    override suspend fun createFile(
        hostId: HostId,
        parent: RemotePath,
        name: String,
    ): DomainResult<RemotePath, SftpError> {
        val target = childOf(parent, name) ?: return DomainResult.err(SftpError.InvalidPath(name))
        return coordinator.withActiveSession(hostId) { session -> session.createFile(target).map { target } }
    }

    /** [name] as one entry of [parent], trimmed; null when it is no name (empty, a path, «.» or «..»). */
    private fun childOf(parent: RemotePath, name: String): RemotePath? {
        val clean = name.trim()
        if (clean.isEmpty() || clean.contains('/') || clean == "." || clean == "..") return null
        return parent.resolve(clean)
    }

    override suspend fun rename(
        hostId: HostId,
        from: RemotePath,
        newName: String,
    ): DomainResult<RemotePath, SftpError> {
        // A name left as the server has it was not typed: trimming it would rename the item.
        if (newName == from.name) return DomainResult.ok(from)
        val clean = newName.trim()
        if (clean.isEmpty() || clean.contains('/') || clean == "." || clean == "..") {
            return DomainResult.err(SftpError.InvalidPath(newName))
        }
        val target = from.parent().resolve(clean)
        if (target == from) return DomainResult.ok(target)
        inUse(hostId, listOf(from))?.let { return DomainResult.err(it) }
        return coordinator.withActiveSession(hostId) { session ->
            val renamed = session.rename(from, target)
            when (renamed.errorOrNull()) {
                is SftpError.AlreadyExists if isItself(session, from, target) -> session.rename(from, target, replace = true)
                is SftpError.NotFound -> DomainResult.err(SftpError.NotFound(from))
                else -> renamed
            }.map { target }
        }
    }

    /**
     * Whether what holds the name [taken] is [item] itself, renamed only in upper or lower case on a
     * server that takes both for the same name (macOS, Windows): it lists the old one and not the new.
     */
    private suspend fun isItself(session: SftpSession, item: RemotePath, taken: RemotePath): Boolean {
        if (!item.name.equals(taken.name, ignoreCase = true)) return false
        val names = (session.listDirectory(item.parent()) as? DomainResult.Success)?.value?.map { it.name }.orEmpty()
        return item.name in names && taken.name !in names
    }

    /** The refusal for changing [paths] when a transfer still under way is using any of them; null when none is. */
    private fun inUse(hostId: HostId, paths: List<RemotePath>): SftpError.TransferInProgress? {
        val live = transfers.value.filter {
            it.involves(hostId) && it.isUnfinished && it.purpose != TransferPurpose.OPEN_PREVIEW
        }
        val busy = paths.mapNotNull { path ->
            live.firstOrNull { it.uses(hostId, path) }?.let { BusyItem(path.name, if (it.origin == null) it.isUpload else null) }
        }
        return if (busy.isEmpty()) null else SftpError.TransferInProgress(busy)
    }

    override suspend fun deleteAll(
        hostId: HostId,
        paths: List<RemotePath>,
    ): DeleteReport {
        if (paths.isEmpty()) return DeleteReport(emptyList())
        inUse(hostId, paths)?.let { return DeleteReport(emptyList(), it) }
        // Outside the block, which runs again from the start if the link drops half way.
        val deleted = LinkedHashSet<RemotePath>()
        val outcome = coordinator.withActiveSession(hostId) { session ->
            for (path in paths) {
                if (path in deleted) continue
                val res = session.delete(path, recursive = true)
                if (res is DomainResult.Failure && res.error !is SftpError.NotFound) return@withActiveSession res
                deleted += path
            }
            DomainResult.ok(Unit)
        }
        return DeleteReport(deleted.toList(), outcome.errorOrNull())
    }

    override suspend fun chmodAll(
        hostId: HostId,
        paths: List<RemotePath>,
        permissions: PosixPermissions,
        directoryPaths: Set<RemotePath>,
        directoryPermissions: PosixPermissions,
    ): ChmodReport {
        if (paths.isEmpty()) return ChmodReport(emptyList())
        // Outside the block, which runs again from the start if the link drops half way.
        val changed = LinkedHashSet<RemotePath>()
        val outcome = coordinator.withActiveSession(hostId) { session ->
            for (path in paths) {
                if (path in changed) continue
                val mode = if (path in directoryPaths) directoryPermissions else permissions
                when (val res = session.chmod(path, mode)) {
                    is DomainResult.Failure -> return@withActiveSession res
                    is DomainResult.Success -> changed += path
                }
            }
            DomainResult.ok(Unit)
        }
        return ChmodReport(changed.toList(), outcome.errorOrNull())
    }

    override suspend fun findPasteConflicts(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
        moving: Boolean,
        from: HostId,
    ): DomainResult<List<PasteConflict>, SftpError> {
        if (from == hostId) refusal(hostId, sources, destinationDir, moving)?.let { return DomainResult.err(it) }
        // In its own folder a copy always takes another name and a move has nothing to do: no question.
        val arriving = sources.filter { from != hostId || it.parent() != destinationDir }
        if (arriving.isEmpty()) return DomainResult.ok(emptyList())
        return coordinator.withActiveSession(hostId) { session -> session.listDirectory(destinationDir) }.map { listed ->
            val existing = listed.associateBy { it.name }
            arriving.mapNotNull { source -> existing[source.name]?.let { PasteConflict(source, it) } }
        }
    }

    /** Why [sources] can not be pasted at all in [destinationDir], known without asking the server; null when they can. */
    private fun refusal(hostId: HostId, sources: List<RemotePath>, destinationDir: RemotePath, moving: Boolean): SftpError? {
        if (moving) inUse(hostId, sources)?.let { return it }
        return sources.firstOrNull { destinationDir in it }?.let { SftpError.Failed(FailureReason.INTO_ITSELF, it.name) }
    }

    override suspend fun copyAll(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
        replacing: Set<RemotePath>,
    ): PasteReport {
        refusal(hostId, sources, destinationDir, moving = false)?.let { return PasteReport(emptyList(), it) }
        var onServer = hostRepository.getById(hostId)?.copyOnServer == true
        var turnedOff = false
        // Copied whole under a hidden name first: half a copy never passes for the item.
        val copied = HashSet<RemotePath>()
        val report = pasteAll(hostId, sources, destinationDir, replacing) { session, source ->
            val temp = copyTempPathFor(source, destinationDir)
            if (source in copied) return@pasteAll DomainResult.ok(temp)
            session.delete(temp, recursive = true) // What an interrupted copy left.
            var result = session.copyData(source, temp)
            if (result == null && onServer) {
                if (copyOnServer(session, source, temp) == ServerCopyResult.Copied) {
                    result = DomainResult.ok(Unit)
                } else {
                    // A link that dropped says nothing about the server's `cp`: this runs again once it is back.
                    if (!session.isAlive) return@pasteAll DomainResult.err(SftpError.Disconnected())
                    onServer = false
                    turnedOff = true
                    session.delete(temp, recursive = true)
                }
            }
            val done = result ?: session.copy(source, temp)
            if (done is DomainResult.Success) copied += source
            done.map { temp }
        }
        if (report.error != null) {
            val unfinished = copyTempPathFor(sources.first { it !in report.pasted }, destinationDir)
            coordinator.withConnectedSession(hostId) { session -> session.delete(unfinished, recursive = true) }
        }
        if (turnedOff) {
            hostRepository.getById(hostId)?.let { hostRepository.upsert(it.copy(copyOnServer = false)) }
        }
        return report.copy(serverCopyTurnedOff = turnedOff)
    }

    /** Hidden sibling of its own for the copy of [source] into [destinationDir], short whatever its name is. */
    private fun copyTempPathFor(source: RemotePath, destinationDir: RemotePath): RemotePath =
        destinationDir.resolve(".portus-copy-${source.value.hashCode().toUInt().toString(16)}")

    /** The server's own `cp`; anything that goes wrong, a crash included, is a failure to fall back from. */
    private suspend fun copyOnServer(session: SftpSession, from: RemotePath, to: RemotePath): ServerCopyResult {
        val shell = session.serverShell ?: return ServerCopyResult.Failed("no server shell")
        return attempt { shell.copy(from, to) } ?: ServerCopyResult.Failed("server copy crashed")
    }

    override suspend fun moveAll(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
        replacing: Set<RemotePath>,
    ): PasteReport {
        refusal(hostId, sources, destinationDir, moving = true)?.let { return PasteReport(emptyList(), it) }
        return pasteAll(hostId, sources, destinationDir, replacing) { _, source -> DomainResult.ok(source) }
    }

    /** Renames into [destinationDir], one by one, what [ready] has ready to be there for each of [sources]. */
    private suspend fun pasteAll(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
        replacing: Set<RemotePath>,
        ready: suspend (session: SftpSession, source: RemotePath) -> DomainResult<RemotePath, SftpError>,
    ): PasteReport {
        if (sources.isEmpty()) return PasteReport(emptyList())
        // Outside the block, which runs again from the start if the link drops half way.
        val pasted = LinkedHashSet<RemotePath>()
        var placing: RemotePath? = null
        val outcome = coordinator.withActiveSession(hostId) { session ->
            for (source in sources) {
                if (source in pasted) continue
                val target = destinationDir.resolve(source.name)
                val from = when (val prepared = ready(session, source)) {
                    is DomainResult.Failure -> return@withActiveSession prepared
                    is DomainResult.Success -> prepared.value
                }
                if (from != target) {
                    val again = placing == source
                    placing = source
                    val placed = session.place(from, target, replacing = source in replacing)
                    // The link dropped after the server had renamed it: it is no longer where it was.
                    val alreadyPlaced = again && placed.errorOrNull() is SftpError.NotFound
                    if (placed is DomainResult.Failure && !alreadyPlaced) return@withActiveSession placed
                }
                pasted += source
            }
            DomainResult.ok(Unit)
        }
        return PasteReport(pasted.toList(), outcome.errorOrNull())
    }
}

class ManagePreferencesService(
    private val preferencesRepository: PreferencesRepository,
    private val knownHostRepository: KnownHostRepository,
) : ManagePreferencesUseCase {
    override fun observePreferences(): Flow<UserPreferences> =
        preferencesRepository.observePreferences()

    override suspend fun setColumns(columns: GridColumns) {
        preferencesRepository.update { it.copy(columns = columns) }
    }

    override suspend fun setShowDotfiles(enabled: Boolean) {
        preferencesRepository.update { it.copy(showDotfiles = enabled) }
    }

    override suspend fun setShowSize(enabled: Boolean) {
        preferencesRepository.update { it.copy(showSize = enabled) }
    }

    override suspend fun setShowPermissions(enabled: Boolean) {
        preferencesRepository.update { it.copy(showPermissions = enabled) }
    }

    override suspend fun setShowExtensionBadge(enabled: Boolean) {
        preferencesRepository.update { it.copy(showExtensionBadge = enabled) }
    }

    override suspend fun setShowItemIndex(enabled: Boolean) {
        preferencesRepository.update { it.copy(showItemIndex = enabled) }
    }

    override suspend fun setCellDensity(density: CellDensity) {
        preferencesRepository.update { it.copy(cellDensity = density) }
    }

    override suspend fun setThumbnailMode(mode: ThumbnailMode) {
        preferencesRepository.update { it.copy(thumbnailMode = mode) }
    }

    override suspend fun setThumbnailKindShown(kind: ThumbnailKind, shown: Boolean) {
        preferencesRepository.update { it.copy(thumbnailKinds = if (shown) it.thumbnailKinds + kind else it.thumbnailKinds - kind) }
    }

    override suspend fun setThumbnailsHidden(hostId: HostId, paths: List<RemotePath>, hidden: Boolean) {
        val keys = paths.map { thumbnailKeyOf(hostId, it) }
        preferencesRepository.update { it.copy(hiddenThumbnails = if (hidden) it.hiddenThumbnails + keys else it.hiddenThumbnails - keys.toSet()) }
    }

    override suspend fun setAccentColor(accent: AccentColor) {
        preferencesRepository.update { it.copy(accentColor = accent) }
    }

    override suspend fun setInAppPreview(enabled: Boolean) {
        preferencesRepository.update { it.copy(inAppPreview = enabled) }
    }

    override suspend fun setMaxConcurrentTransfers(value: ConcurrentTransfers) {
        preferencesRepository.update { it.copy(maxConcurrentTransfers = value) }
    }

    override suspend fun setAutoRetryTransfers(enabled: Boolean) {
        preferencesRepository.update { it.copy(autoRetryTransfers = enabled) }
    }

    override suspend fun setAppLockEnabled(enabled: Boolean) {
        preferencesRepository.update { it.copy(appLockEnabled = enabled) }
    }

    override suspend fun setAppLockGrace(grace: LockGracePeriod) {
        preferencesRepository.update { it.copy(appLockGrace = grace) }
    }

    override suspend fun setFoldersFirst(enabled: Boolean) {
        preferencesRepository.update { it.copy(foldersFirst = enabled) }
    }

    override suspend fun setSort(field: SortField, direction: SortDirection) {
        preferencesRepository.update { it.copy(sortField = field, sortDirection = direction) }
    }

    override suspend fun cycleSort() {
        preferencesRepository.update { current ->
            when (current.sortField) {
                SortField.NAME -> current.copy(sortField = SortField.SIZE, sortDirection = SortDirection.DESCENDING)
                SortField.SIZE -> current.copy(sortField = SortField.MODIFIED, sortDirection = SortDirection.DESCENDING)
                SortField.MODIFIED -> current.copy(sortField = SortField.TYPE, sortDirection = SortDirection.ASCENDING)
                SortField.TYPE -> current.copy(sortField = SortField.NAME, sortDirection = SortDirection.ASCENDING)
            }
        }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        preferencesRepository.update { it.copy(themeMode = mode) }
    }

    override fun observeKnownHosts(): Flow<List<KnownHost>> = knownHostRepository.observeAll()

    override suspend fun revokeKnownHost(host: String, port: Int) {
        knownHostRepository.revoke(host, port)
    }
}

/**
 * Runs [block], turning any failure into null: for calls to the server outside SFTP, which may break
 * in any way at any time. Cancellation is not a failure and goes on.
 */
private suspend inline fun <T> attempt(block: () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
