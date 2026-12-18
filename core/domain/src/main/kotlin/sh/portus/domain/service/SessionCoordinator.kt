package sh.portus.domain.service

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sh.portus.domain.model.ActiveSessionInfo
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.ClockPort
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.HostReachabilityProbe
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.KnownHostRepository
import sh.portus.domain.port.outbound.SecretVault
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.SftpSession
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure domain coordinator owning multi-tab SFTP sessions, TOFU host-key policy,
 * credential resolution, and reconnect handling.
 * Lives in :core:domain so swapping :adapters:sftp-jsch -> :adapters:sftp-rust
 * never duplicates session pooling or security policy.
 */
class SessionCoordinator(
    private val sftpEngine: SftpEngine,
    private val hostRepository: HostRepository,
    private val knownHostRepository: KnownHostRepository,
    private val secretVault: SecretVault,
    private val clock: ClockPort,
    private val dispatchers: DispatcherProvider,
    private val reachabilityProbe: HostReachabilityProbe = HostReachabilityProbe { _, _ -> true },
) {
    private val mutex = Mutex()
    private val liveSessions = LinkedHashMap<HostId, SftpSession>()
    private val _sessions = MutableStateFlow<Map<HostId, ActiveSessionInfo>>(emptyMap())

    /**
     * One lock per host makes (re)connection single-flight: when a dropped link makes several
     * transfers and the browser reconnect at once, only the first opens a new SSH session and the
     * rest reuse it, instead of opening N sessions that close each other.
     */
    private val connectLocks = ConcurrentHashMap<HostId, Mutex>()
    private val _explicitDisconnects = MutableSharedFlow<HostId>(extraBufferCapacity = 32)

    val sessions: StateFlow<Map<HostId, ActiveSessionInfo>> = _sessions.asStateFlow()

    /** Hosts the user disconnected on purpose (tab closed, host deleted): their transfers must stop. */
    val explicitDisconnects: SharedFlow<HostId> = _explicitDisconnects.asSharedFlow()

    suspend fun connect(
        hostId: HostId,
        targetPath: RemotePath? = null,
    ): DomainResult<ActiveSessionInfo, SftpError> = withContext(dispatchers.io) {
        connectLocks.getOrPut(hostId) { Mutex() }.withLock {
            connectLocked(hostId, targetPath)
        }
    }

    private suspend fun connectLocked(
        hostId: HostId,
        targetPath: RemotePath?,
    ): DomainResult<ActiveSessionInfo, SftpError> {
        val profile = hostRepository.getById(hostId)
            ?: return DomainResult.err(SftpError.Unknown("Host no encontrado: ${hostId.value}"))

        mutex.withLock {
            val existing = liveSessions[hostId]
            if (existing != null && existing.isAlive) {
                val info = _sessions.value[hostId]?.let { current ->
                    if (targetPath != null) current.copy(currentPath = targetPath) else current
                }
                if (info != null) {
                    _sessions.update { it + (hostId to info) }
                    return DomainResult.ok(info)
                }
            }
        }

        val initialPath = targetPath ?: profile.initialPath ?: RemotePath.ROOT
        updateSessionInfo(
            ActiveSessionInfo(
                hostId = profile.id,
                hostName = profile.name,
                address = profile.address,
                username = profile.username,
                status = SessionStatus.Connecting,
                currentPath = initialPath,
            ),
        )

        val credentials = resolveCredentials(profile)
            ?: return failSession(
                profile,
                initialPath,
                SftpError.AuthFailed(profile.username, "No hay credenciales guardadas para este host"),
            )

        val verifier = HostKeyVerifier { host, port, actualFingerprint ->
            val known = knownHostRepository.find(host, port)
            when {
                known == null -> HostKeyVerificationResult.Unknown(actualFingerprint)
                known.fingerprint == actualFingerprint -> HostKeyVerificationResult.Trusted
                else -> HostKeyVerificationResult.Mismatch(
                    expected = known.fingerprint,
                    actual = actualFingerprint,
                )
            }
        }

        val target = ConnectionTarget(
            hostId = profile.id,
            address = profile.address,
            username = profile.username,
        )

        return when (val result = sftpEngine.connect(target, credentials, verifier)) {
            is DomainResult.Failure -> failSession(profile, initialPath, result.error)
            is DomainResult.Success -> {
                val session = result.value
                val defaultPath = resolveInitialPath(session, profile.initialPath)
                val resolvedInitial = if (targetPath != null) {
                    resolveInitialPath(session, targetPath)
                } else {
                    defaultPath
                }
                val now = clock.nowEpochMillis()
                hostRepository.updateLastConnected(profile.id, now)
                val info = ActiveSessionInfo(
                    hostId = profile.id,
                    hostName = profile.name,
                    address = profile.address,
                    username = profile.username,
                    status = SessionStatus.Connected,
                    currentPath = resolvedInitial,
                    defaultPath = defaultPath,
                    connectedAtEpochMillis = now,
                )
                val replaced = mutex.withLock {
                    val previous = liveSessions.remove(hostId)
                    liveSessions[hostId] = session
                    previous
                }
                replaced?.let { runCatching { it.close() } }
                updateSessionInfo(info)
                DomainResult.ok(info)
            }
        }
    }

    suspend fun trustHostKeyAndConnect(
        hostId: HostId,
        fingerprint: HostKeyFingerprint,
        targetPath: RemotePath? = null,
    ): DomainResult<ActiveSessionInfo, SftpError> = withContext(dispatchers.io) {
        val profile = hostRepository.getById(hostId)
            ?: return@withContext DomainResult.err(SftpError.Unknown("Host no encontrado: ${hostId.value}"))

        knownHostRepository.trust(
            KnownHost(
                host = profile.address.normalizedHost,
                port = profile.address.port,
                fingerprint = fingerprint,
                trustedAtEpochMillis = clock.nowEpochMillis(),
            ),
        )
        connect(hostId, targetPath)
    }

    suspend fun <T> withActiveSession(
        hostId: HostId,
        block: suspend (SftpSession) -> DomainResult<T, SftpError>,
    ): DomainResult<T, SftpError> = withContext(dispatchers.io) {
        val session = getOrReconnect(hostId)
        val live = when (session) {
            is DomainResult.Success -> session.value
            is DomainResult.Failure -> return@withContext session
        }

        val attempt = block(live)
        if (attempt is DomainResult.Failure && attempt.error is SftpError.Disconnected) {
            // Only drop the shared session when it is really dead: a Disconnected error can also come
            // from an auxiliary transfer connection while browsing (and other transfers) still work.
            if (!live.isAlive) {
                val removed = mutex.withLock {
                    if (liveSessions[hostId] === live) liveSessions.remove(hostId) else null
                }
                removed?.let { runCatching { it.close() } }
            }
            val reconnected = getOrReconnect(hostId)
            return@withContext when (reconnected) {
                is DomainResult.Success -> block(reconnected.value)
                is DomainResult.Failure -> reconnected
            }
        }
        attempt
    }

    /** True when [hostId] has a live session right now (no reconnection attempted). */
    suspend fun isConnected(hostId: HostId): Boolean =
        mutex.withLock { liveSessions[hostId]?.isAlive == true }

    /**
     * Runs [block] only if [hostId] is connected right now. Unlike [withActiveSession] it never
     * reconnects, so background housekeeping (thumbnails, temp-file cleanup) can not resurrect a
     * session the user just closed.
     */
    suspend fun <T> withConnectedSession(
        hostId: HostId,
        block: suspend (SftpSession) -> DomainResult<T, SftpError>,
    ): DomainResult<T, SftpError> = withContext(dispatchers.io) {
        val live = mutex.withLock { liveSessions[hostId]?.takeIf { it.isAlive } }
            ?: return@withContext DomainResult.err(SftpError.Disconnected("Sesión cerrada"))
        block(live)
    }

    fun recordCurrentPath(hostId: HostId, path: RemotePath) {
        _sessions.update { map ->
            val current = map[hostId] ?: return@update map
            map + (hostId to current.copy(currentPath = path))
        }
    }

    suspend fun disconnect(hostId: HostId) = withContext(dispatchers.io) {
        _explicitDisconnects.tryEmit(hostId)
        val removed = mutex.withLock { liveSessions.remove(hostId) }
        removed?.let { runCatching { it.close() } }
        _sessions.update { it - hostId }
    }

    suspend fun disconnectAll() = withContext(dispatchers.io) {
        val toClose = mutex.withLock {
            val copy = liveSessions.toMap()
            liveSessions.clear()
            copy
        }
        toClose.keys.forEach { _explicitDisconnects.tryEmit(it) }
        toClose.values.forEach { runCatching { it.close() } }
        _sessions.value = emptyMap()
    }

    /**
     * Resolves whether the app should auto-connect on startup:
     * - If any session is already connected or connecting, returns null.
     * - If there is exactly 1 configured SSH host, returns it directly.
     * - If there are multiple configured hosts, probes them concurrently and returns the
     *   single reachable host (or null if 0 or 2+ hosts are reachable).
     */
    suspend fun findAutoConnectHost(probeTimeoutMillis: Long = 1_500L): HostProfile? = withContext(dispatchers.io) {
        val hasActive = _sessions.value.values.any {
            it.status is SessionStatus.Connected || it.status is SessionStatus.Connecting
        }
        if (hasActive) return@withContext null

        val hosts = hostRepository.observeHostsWithBookmarks().first().map { it.profile }
        if (hosts.isEmpty()) return@withContext null
        if (hosts.size == 1) return@withContext hosts.single()

        val reachable = coroutineScope {
            hosts.map { profile ->
                async(dispatchers.io) {
                    val ok = runCatching {
                        reachabilityProbe.isReachable(profile.address, probeTimeoutMillis)
                    }.getOrDefault(false)
                    profile to ok
                }
            }.awaitAll()
        }.filter { it.second }.map { it.first }

        reachable.singleOrNull()
    }

    private suspend fun getOrReconnect(hostId: HostId): DomainResult<SftpSession, SftpError> {
        val existing = mutex.withLock { liveSessions[hostId] }
        if (existing != null && existing.isAlive) {
            return DomainResult.ok(existing)
        }
        val currentPath = _sessions.value[hostId]?.currentPath
        return when (val connected = connect(hostId, currentPath)) {
            is DomainResult.Failure -> connected
            is DomainResult.Success -> {
                val fresh = mutex.withLock { liveSessions[hostId] }
                if (fresh != null) {
                    DomainResult.ok(fresh)
                } else {
                    DomainResult.err(SftpError.Disconnected("La sesión se cerró inesperadamente"))
                }
            }
        }
    }

    private suspend fun resolveInitialPath(session: SftpSession, requested: RemotePath?): RemotePath {
        if (requested != null) {
            val resolved = session.realPath(requested)
            if (resolved is DomainResult.Success) return resolved.value
            return requested
        }
        return when (val home = session.homeDirectory()) {
            is DomainResult.Success -> home.value
            is DomainResult.Failure -> RemotePath.ROOT
        }
    }

    private suspend fun resolveCredentials(profile: HostProfile): ResolvedCredentials? {
        return when (val auth = profile.authMethod) {
            is AuthMethod.Password -> {
                val pass = secretVault.retrieve(auth.secretId) ?: return null
                ResolvedCredentials.Password(pass)
            }
            is AuthMethod.SshKey -> {
                val pem = secretVault.retrieve(auth.privateKeySecretId) ?: return null
                val passphrase = auth.passphraseSecretId?.let { secretVault.retrieve(it) }
                ResolvedCredentials.SshKey(pem, passphrase)
            }
        }
    }

    private fun failSession(
        profile: HostProfile,
        path: RemotePath,
        error: SftpError,
    ): DomainResult<ActiveSessionInfo, SftpError> {
        updateSessionInfo(
            ActiveSessionInfo(
                hostId = profile.id,
                hostName = profile.name,
                address = profile.address,
                username = profile.username,
                status = SessionStatus.Failed(error),
                currentPath = path,
            ),
        )
        return DomainResult.err(error)
    }

    private fun updateSessionInfo(info: ActiveSessionInfo) {
        _sessions.update { it + (info.hostId to info) }
    }
}
