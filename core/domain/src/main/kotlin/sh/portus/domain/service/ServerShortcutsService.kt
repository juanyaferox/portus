package sh.portus.domain.service

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.LastSessionStore
import sh.portus.domain.port.outbound.ServerShortcuts

/**
 * Keeps the shortcuts of the app icon and the folder each one opens. It watches from the side:
 * neither connecting nor opening a folder waits for it.
 */
class ServerShortcutsService(
    private val hostRepository: HostRepository,
    private val sessionCoordinator: SessionCoordinator,
    private val lastSessionStore: LastSessionStore,
    private val shortcuts: ServerShortcuts,
) {
    private val servers = hostRepository.observeHostsWithBookmarks().map { hosts -> hosts.map { it.profile } }.distinctUntilChanged()

    /** Runs until cancelled. */
    suspend fun keepUpToDate() = coroutineScope {
        launch {
            servers.collect { saved ->
                publish(saved)
                lastSessionStore.keepPathsOf(saved.mapTo(HashSet()) { it.id })
            }
        }
        launch {
            val recorded = HashMap<HostId, RemotePath>()
            sessionCoordinator.sessions.collect { sessions ->
                for ((hostId, session) in sessions) {
                    if (session.status is SessionStatus.Connected && recorded[hostId] != session.currentPath) {
                        lastSessionStore.recordPath(hostId, session.currentPath)
                        recorded[hostId] = session.currentPath
                    }
                }
            }
        }
    }

    /** The launcher forgets the shortcuts when the app changes its icon. */
    suspend fun publishAgain() = publish(servers.first())

    private suspend fun publish(saved: List<HostProfile>) =
        shortcuts.publish(saved.sortedByDescending { it.lastConnectedAtEpochMillis ?: 0L })
}
