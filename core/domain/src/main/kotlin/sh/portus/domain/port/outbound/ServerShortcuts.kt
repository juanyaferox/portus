package sh.portus.domain.port.outbound

import kotlinx.coroutines.flow.first
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile

/** One entry published to the platform launcher's long-press shortcut menu. */
data class ServerShortcutEntry(
    val hostId: HostId,
    val name: String,
    val accentColorKey: String,
)

/**
 * Driven port that keeps the platform's dynamic launcher shortcuts aligned with the most recently
 * used servers and disables pinned shortcuts of servers that were deleted.
 */
interface ServerShortcuts {
    /** Replaces the dynamic shortcuts in display order (most recent first, at most [MAX_SHORTCUTS]). */
    suspend fun publish(shortcuts: List<ServerShortcutEntry>)

    /** Disables any pinned shortcut of a deleted server with a short user-facing reason. */
    suspend fun disableDeleted(hostId: HostId)

    companion object {
        const val MAX_SHORTCUTS: Int = 4
    }
}

object NoOpServerShortcuts : ServerShortcuts {
    override suspend fun publish(shortcuts: List<ServerShortcutEntry>) = Unit
    override suspend fun disableDeleted(hostId: HostId) = Unit
}

/**
 * Selects up to [limit] recently connected servers, ordered from most recently connected to oldest.
 * Servers never connected to are left out until first use.
 */
fun selectServerShortcuts(
    hosts: List<HostProfile>,
    limit: Int = ServerShortcuts.MAX_SHORTCUTS,
): List<ServerShortcutEntry> =
    hosts.asSequence()
        .filter { it.lastConnectedAtEpochMillis != null }
        .sortedWith(
            compareByDescending<HostProfile> { it.lastConnectedAtEpochMillis }
                .thenBy { it.name.lowercase() },
        )
        .take(limit.coerceAtLeast(0))
        .map { ServerShortcutEntry(it.id, it.name, it.accentColorKey) }
        .toList()

/** Reads the saved hosts from [hostRepository] and publishes the resulting shortcuts. */
suspend fun syncServerShortcuts(
    hostRepository: HostRepository,
    serverShortcuts: ServerShortcuts,
) {
    val hosts = hostRepository.observeHostsWithBookmarks().first().map { it.profile }
    serverShortcuts.publish(selectServerShortcuts(hosts))
}
