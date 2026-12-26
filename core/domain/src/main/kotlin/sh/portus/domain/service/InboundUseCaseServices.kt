package sh.portus.domain.service

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import sh.portus.domain.model.AccentColor
import sh.portus.domain.model.ActiveSessionInfo
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.Bookmark
import sh.portus.domain.model.CellDensity
import sh.portus.domain.model.ConcurrentTransfers
import sh.portus.domain.model.CopyReport
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.ServerCopyCheck
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.LockGracePeriod
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.model.thumbnailKeyOf
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import sh.portus.domain.model.ThemeMode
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
        val hostId = existing?.id ?: HostId(idGenerator.nextId())
        val initialPath = request.initialPath?.trim()?.takeIf { it.isNotEmpty() }?.let { RemotePath.of(it) }

        val authMethod = when (val auth = request.auth) {
            is AuthInput.Password -> {
                val secretId = (existing?.authMethod as? AuthMethod.Password)?.secretId
                    ?: "host:${hostId.value}:password"
                val rawPassword = auth.password
                if (rawPassword != null && rawPassword.isNotEmpty()) {
                    secretVault.store(secretId, rawPassword)
                } else if (existing == null || existing.authMethod !is AuthMethod.Password) {
                    return DomainResult.err(SftpError.Failed(FailureReason.INCOMPLETE_HOST))
                }
                AuthMethod.Password(secretId)
            }
            is AuthInput.SshKey -> {
                val keyId = (existing?.authMethod as? AuthMethod.SshKey)?.privateKeySecretId
                    ?: "host:${hostId.value}:ssh_key"
                val passId = "host:${hostId.value}:ssh_passphrase"
                val rawKey = auth.privateKeyPem?.trim()
                if (!rawKey.isNullOrEmpty()) {
                    secretVault.store(keyId, rawKey)
                } else if (existing == null || existing.authMethod !is AuthMethod.SshKey) {
                    return DomainResult.err(SftpError.Failed(FailureReason.INCOMPLETE_HOST))
                }
                val finalPassId = if (!auth.passphrase.isNullOrEmpty()) {
                    secretVault.store(passId, auth.passphrase)
                    passId
                } else {
                    (existing?.authMethod as? AuthMethod.SshKey)?.passphraseSecretId
                }
                AuthMethod.SshKey(keyId, finalPassId)
            }
        }

        val profile = HostProfile(
            id = hostId,
            name = cleanName,
            address = HostAddress(cleanHost, request.port),
            username = cleanUser,
            authMethod = authMethod,
            initialPath = initialPath,
            accentColorKey = request.accentColorKey,
            lastConnectedAtEpochMillis = existing?.lastConnectedAtEpochMillis,
            copyOnServer = request.copyOnServer,
        )
        hostRepository.upsert(profile)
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
        if (existing != null) {
            when (val auth = existing.authMethod) {
                is AuthMethod.Password -> secretVault.delete(auth.secretId)
                is AuthMethod.SshKey -> {
                    secretVault.delete(auth.privateKeySecretId)
                    auth.passphraseSecretId?.let { secretVault.delete(it) }
                }
            }
        }
        hostRepository.delete(hostId)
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

    override suspend fun sessionToResume(): HostId? = coordinator.sessionToResume()

    override suspend fun restore(
        hostId: HostId,
        targetPath: RemotePath?,
    ): DomainResult<ActiveSessionInfo, SftpError> = coordinator.connect(hostId, targetPath, restoring = true)

    override suspend fun checkSessions(roundTrip: Boolean) = coordinator.checkSessions(roundTrip)

    override fun observeConnectionLosses(): Flow<ActiveSessionInfo> = coordinator.connectionLosses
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
                is DomainResult.Success -> {
                    coordinator.recordCurrentPath(hostId, resolved)
                    DomainResult.ok(DirectoryListing(resolved, listed.value))
                }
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
                onFolder = ::count,
            ).map { size }
        }

    override suspend fun freeBytes(hostId: HostId, path: RemotePath): Long? =
        coordinator.withConnectedSession(hostId) { session -> DomainResult.ok(session.freeBytes(path)) }.getOrNull()
}

class MutateRemoteNodeService(
    private val coordinator: SessionCoordinator,
    private val hostRepository: HostRepository,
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
        val clean = newName.trim()
        if (clean.isEmpty() || clean.contains('/') || clean == "." || clean == "..") {
            return DomainResult.err(SftpError.InvalidPath(newName))
        }
        val target = from.parent().resolve(clean)
        if (target == from) return DomainResult.ok(target)
        return coordinator.withActiveSession(hostId) { session ->
            when (val res = session.rename(from, target)) {
                is DomainResult.Success -> DomainResult.ok(target)
                is DomainResult.Failure -> res
            }
        }
    }

    override suspend fun deleteAll(
        hostId: HostId,
        paths: List<RemotePath>,
    ): DomainResult<Int, SftpError> {
        if (paths.isEmpty()) return DomainResult.ok(0)
        return coordinator.withActiveSession(hostId) { session ->
            var count = 0
            for (path in paths) {
                when (val res = session.delete(path, recursive = true)) {
                    is DomainResult.Failure -> return@withActiveSession res
                    is DomainResult.Success -> count++
                }
            }
            DomainResult.ok(count)
        }
    }

    override suspend fun chmodAll(
        hostId: HostId,
        paths: List<RemotePath>,
        permissions: PosixPermissions,
    ): DomainResult<Int, SftpError> {
        if (paths.isEmpty()) return DomainResult.ok(0)
        return coordinator.withActiveSession(hostId) { session ->
            var count = 0
            for (path in paths) {
                when (val res = session.chmod(path, permissions)) {
                    is DomainResult.Failure -> return@withActiveSession res
                    is DomainResult.Success -> count++
                }
            }
            DomainResult.ok(count)
        }
    }

    override suspend fun copyAll(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
    ): DomainResult<CopyReport, SftpError> {
        if (sources.isEmpty()) return DomainResult.ok(CopyReport(0))
        var onServer = hostRepository.getById(hostId)?.copyOnServer == true
        var turnedOff = false
        val copied = coordinator.withActiveSession(hostId) { session ->
            var count = 0
            for (src in sources) {
                val dest = copyDestination(src, destinationDir)
                if (onServer) {
                    when (copyOnServer(session, src, dest)) {
                        ServerCopyResult.Copied -> {
                            count++
                            continue
                        }
                        // Left to the copy through the phone, which handles it as it always has.
                        ServerCopyResult.DestinationExists -> Unit
                        is ServerCopyResult.Failed -> {
                            onServer = false
                            turnedOff = true
                        }
                    }
                }
                when (val res = session.copy(src, dest)) {
                    is DomainResult.Failure -> return@withActiveSession res
                    is DomainResult.Success -> count++
                }
            }
            DomainResult.ok(count)
        }
        if (turnedOff) {
            hostRepository.getById(hostId)?.let { hostRepository.upsert(it.copy(copyOnServer = false)) }
        }
        return copied.map { CopyReport(it, serverCopyTurnedOff = turnedOff) }
    }

    /** A copy into its own folder gets a «.copy» name; anywhere else it keeps its name. */
    private fun copyDestination(src: RemotePath, destinationDir: RemotePath): RemotePath {
        val dest = destinationDir.resolve(src.name)
        return if (dest == src) destinationDir.resolve("${src.name}.copy") else dest
    }

    /** The server's own `cp`; anything that goes wrong, a crash included, is a failure to fall back from. */
    private suspend fun copyOnServer(session: SftpSession, from: RemotePath, to: RemotePath): ServerCopyResult {
        val shell = session.serverShell ?: return ServerCopyResult.Failed("no server shell")
        return attempt { shell.copy(from, to) } ?: ServerCopyResult.Failed("server copy crashed")
    }

    override suspend fun moveAll(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
    ): DomainResult<Int, SftpError> {
        if (sources.isEmpty()) return DomainResult.ok(0)
        return coordinator.withActiveSession(hostId) { session ->
            var count = 0
            for (src in sources) {
                val dest = destinationDir.resolve(src.name)
                if (dest == src) continue
                when (val res = session.rename(src, dest)) {
                    is DomainResult.Failure -> return@withActiveSession res
                    is DomainResult.Success -> count++
                }
            }
            DomainResult.ok(count)
        }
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
