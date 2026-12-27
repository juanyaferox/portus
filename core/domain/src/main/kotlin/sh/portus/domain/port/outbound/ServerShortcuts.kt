package sh.portus.domain.port.outbound

import sh.portus.domain.model.HostProfile

/** The servers the app icon offers on a long press. */
fun interface ServerShortcuts {
    /**
     * [servers] are all the saved ones, first the last used; those never connected to are not offered.
     * A shortcut the user pinned for a server that is no longer among them stops working.
     */
    suspend fun publish(servers: List<HostProfile>)
}
