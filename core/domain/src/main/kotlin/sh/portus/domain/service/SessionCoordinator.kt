package sh.portus.domain.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import sh.portus.domain.model.ActiveSessionInfo
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
import sh.portus.domain.model.after
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.isUnanswered
import sh.portus.domain.port.outbound.ClockPort
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.KnownHostRepository
import sh.portus.domain.port.outbound.LastSessionStore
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
    private val lastSessionStore: LastSessionStore,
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
    private val _connectionLosses = MutableSharedFlow<ActiveSessionInfo>(extraBufferCapacity = 16)

    /**
     * Where a liveness request runs: on a link that died without a word it blocks its thread until
     * the keepalive gives up (over a minute), and [checkSessions] must not wait for that.
     */
    private val probeScope = CoroutineScope(SupervisorJob() + dispatchers.io)

    val sessions: StateFlow<Map<HostId, ActiveSessionInfo>> = _sessions.asStateFlow()

    /** Hosts the user disconnected on purpose (tab closed, host deleted): their transfers must stop. */
    val explicitDisconnects: SharedFlow<HostId> = _explicitDisconnects.asSharedFlow()

    /** Each session that just became [SessionStatus.Lost]; failing again while lost is not news. */
    val connectionLosses: SharedFlow<ActiveSessionInfo> = _connectionLosses.asSharedFlow()

    /** The last server connected to and how its session stands; this coordinator is its only writer. */
    val lastSession: Flow<LastSession?> = lastSessionStore.observe()

    /**
     * Opens (or reuses) the session of [hostId]. When it fails for a session that was open — or,
     * with [restoring], for a host connected before (the launch connect picks it up again) — the
     * session is [SessionStatus.Lost] rather than [SessionStatus.Failed].
     */
    suspend fun connect(
        hostId: HostId,
        targetPath: RemotePath? = null,
        restoring: Boolean = false,
    ): DomainResult<ActiveSessionInfo, SftpError> = withContext(dispatchers.io) {
        connectLocks.getOrPut(hostId) { Mutex() }.withLock {
            val before = _sessions.value[hostId]
            try {
                connectLocked(hostId, targetPath, restoring)
            } catch (cancelled: CancellationException) {
                // Nobody waits for it any more: it is left as it was, not connecting for ever.
                _sessions.update { map ->
                    when {
                        map[hostId]?.status !is SessionStatus.Connecting -> map
                        before == null -> map - hostId
                        else -> map + (hostId to before)
                    }
                }
                throw cancelled
            }
        }
    }

    private suspend fun connectLocked(
        hostId: HostId,
        targetPath: RemotePath?,
        restoring: Boolean,
    ): DomainResult<ActiveSessionInfo, SftpError> {
        val profile = hostRepository.getById(hostId)
        if (profile == null) {
            _sessions.update { it - hostId }
            return DomainResult.err(SftpError.Failed(FailureReason.HOST_MISSING))
        }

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

        val before = _sessions.value[hostId]?.status
        val reconnecting = before is SessionStatus.Connected || before is SessionStatus.Lost ||
            (restoring && profile.lastConnectedAtEpochMillis != null)
        suspend fun fail(path: RemotePath, error: SftpError) =
            failSession(profile, path, error, lost = reconnecting, wasLost = before is SessionStatus.Lost)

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
            ?: return fail(initialPath, SftpError.Failed(FailureReason.NO_SAVED_CREDENTIALS))

        val verifier = object : HostKeyVerifier {
            override suspend fun trustedKey(host: String, port: Int): HostKeyFingerprint? =
                knownHostRepository.find(host, port)?.fingerprint

            override suspend fun verify(host: String, port: Int, fingerprint: HostKeyFingerprint): HostKeyVerificationResult {
                val trusted = trustedKey(host, port)
                return when (trusted) {
                    null -> HostKeyVerificationResult.Unknown(fingerprint)
                    fingerprint -> HostKeyVerificationResult.Trusted
                    else -> HostKeyVerificationResult.Mismatch(expected = trusted, actual = fingerprint)
                }
            }
        }

        val target = ConnectionTarget(
            hostId = profile.id,
            address = profile.address,
            username = profile.username,
        )

        val result = sftpEngine.connect(target, credentials, verifier)
        // Edited or deleted while the link was opening: it leads to what was saved before.
        if (hostRepository.getById(hostId)?.logsInLike(profile) != true) {
            result.getOrNull()?.let { runCatching { it.close() } }
            return connectLocked(hostId, targetPath, restoring)
        }

        return when (result) {
            is DomainResult.Failure -> fail(initialPath, result.error)
            is DomainResult.Success -> {
                val session = result.value
                val defaultPath = resolveInitialPath(session, profile.initialPath)
                val resolvedInitial = if (targetPath != null) {
                    resolveInitialPath(session, targetPath)
                } else {
                    defaultPath
                }
                val now = clock.nowEpochMillis()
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
                val unneeded = mutex.withLock {
                    // The user closed it while it was opening: it does not come back.
                    if (hostId !in _sessions.value) return@withLock session
                    updateSessionInfo(info)
                    liveSessions.put(hostId, session)
                }
                unneeded?.let { runCatching { it.close() } }
                if (unneeded === session) return DomainResult.err(SftpError.Cancelled)
                hostRepository.updateLastConnected(profile.id, now)
                lastSessionStore.update { it.after(profile.id, LastSessionState.OPEN) }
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
            ?: return@withContext DomainResult.err(SftpError.Failed(FailureReason.HOST_MISSING))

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
            // The user disconnected meanwhile: what that cut short must not bring the session back.
            if (hostId !in _sessions.value) return@withContext attempt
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

    /** What the user calls [hostId], connected or not. */
    suspend fun nameOf(hostId: HostId): String =
        sessions.value[hostId]?.hostName ?: hostRepository.getById(hostId)?.name ?: hostId.value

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

    suspend fun lastPathOf(hostId: HostId): RemotePath? = lastSessionStore.lastPathOf(hostId)

    suspend fun disconnect(hostId: HostId): Unit = withContext(dispatchers.io) {
        _explicitDisconnects.tryEmit(hostId)
        lastSessionStore.update { it.after(hostId, LastSessionState.CLOSED_BY_USER) }
        val removed = mutex.withLock {
            _sessions.update { it - hostId }
            liveSessions.remove(hostId)
        }
        removed?.let { runCatching { it.close() } }
    }

    /**
     * Checks that the open sessions still reach their servers, for when one may have gone down
     * unseen (the app was away, or sat idle). With [roundTrip] each session must answer a request
     * within [timeoutMillis]; without it only what its link already knows counts (the keepalive
     * notices a dead server by itself), which costs nothing. A session found dead is reconnected
     * once in place; if that fails it is [SessionStatus.Lost] and [connectionLosses] says so.
     */
    suspend fun checkSessions(roundTrip: Boolean, timeoutMillis: Long = 10_000L) = withContext(dispatchers.io) {
        val open = _sessions.value.values.filter { it.status is SessionStatus.Connected }.map { it.hostId }
        coroutineScope {
            open.forEach { hostId -> launch { checkSession(hostId, roundTrip, timeoutMillis) } }
        }
    }

    private suspend fun checkSession(hostId: HostId, roundTrip: Boolean, timeoutMillis: Long) {
        val live = mutex.withLock { liveSessions[hostId] }
        if (live != null && live.isAlive && (!roundTrip || answers(live, timeoutMillis))) return

        val dead = mutex.withLock { if (liveSessions[hostId] === live) liveSessions.remove(hostId) else null }
        // Closing waits for a request stuck on the dead link, so it goes on in the background.
        dead?.let { probeScope.launch { runCatching { it.close() } } }
        // Closed on purpose, or already being reconnected, meanwhile: nothing to restore here.
        val info = _sessions.value[hostId]?.takeIf { it.status is SessionStatus.Connected } ?: return
        connect(hostId, info.currentPath)
    }

    /** Whether [session] answers a request within [timeoutMillis]; any reply but a dropped link counts. */
    private suspend fun answers(session: SftpSession, timeoutMillis: Long): Boolean {
        val reply = probeScope.async { session.realPath(RemotePath.ROOT) }
        val result = withTimeoutOrNull(timeoutMillis) { reply.await() } ?: run {
            reply.cancel()
            return false
        }
        val unanswered = result is DomainResult.Failure && result.error.isUnanswered
        return !unanswered && session.isAlive
    }

    /** The server that entering the app brings back by itself; see [ManageSessionsUseCase.sessionToResume]. */
    suspend fun sessionToResume(): HostId? {
        val last = lastSession.first()?.takeIf { it.resumes } ?: return null
        val status = _sessions.value[last.hostId]?.status
        if (status is SessionStatus.Connected || status is SessionStatus.Connecting) return null
        return last.hostId.takeIf { hostRepository.getById(it) != null }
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
            AuthMethod.None -> ResolvedCredentials.None
        }
    }

    private suspend fun failSession(
        profile: HostProfile,
        path: RemotePath,
        error: SftpError,
        lost: Boolean,
        wasLost: Boolean,
    ): DomainResult<ActiveSessionInfo, SftpError> {
        val info = ActiveSessionInfo(
            hostId = profile.id,
            hostName = profile.name,
            address = profile.address,
            username = profile.username,
            status = if (lost) SessionStatus.Lost(error) else SessionStatus.Failed(error),
            currentPath = path,
        )
        val shown = _sessions.updateAndGet { if (profile.id in it) it + (profile.id to info) else it }
        // Closed by the user while it was opening: that it failed is no news.
        if (profile.id !in shown) return DomainResult.err(SftpError.Cancelled)
        if (lost) lastSessionStore.update { it.after(profile.id, LastSessionState.DROPPED) }
        if (lost && !wasLost) _connectionLosses.tryEmit(info)
        return DomainResult.err(error)
    }

    private fun updateSessionInfo(info: ActiveSessionInfo) {
        _sessions.update { it + (info.hostId to info) }
    }
}
