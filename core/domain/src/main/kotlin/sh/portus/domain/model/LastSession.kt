package sh.portus.domain.model

/**
 * How the last server's session stands. Of its last two states it keeps the step between them,
 * which is all that entering the app needs to know.
 */
enum class LastSessionState {
    /** Disconnected → connected: it was open when the app went away. Entering brings it back. */
    OPEN,

    /** Connected → disconnected by the user. It stays closed, and its card offers to reconnect. */
    CLOSED_BY_USER,

    /** Connected → disconnected without the user (the link or the server went down). Entering retries it. */
    DROPPED,
}

/**
 * The last session: the last server connected to, and how its session stands. Kept between launches,
 * it decides what entering the app does with that server.
 */
data class LastSession(val hostId: HostId, val state: LastSessionState) {

    /** Entering the app brings it back by itself, without asking. */
    val resumes: Boolean get() = state != LastSessionState.CLOSED_BY_USER

    /** Whether it is [hostId]'s and the user closed it: that card offers to reconnect. */
    fun closedByUser(hostId: HostId): Boolean = this.hostId == hostId && state == LastSessionState.CLOSED_BY_USER
}

/**
 * The last session once [hostId]'s session has moved to [state]. A new connection makes it that
 * server's; a close or a drop only counts for the server it is already about.
 */
fun LastSession?.after(hostId: HostId, state: LastSessionState): LastSession? = when {
    state == LastSessionState.OPEN -> LastSession(hostId, LastSessionState.OPEN)
    this?.hostId == hostId -> copy(state = state)
    else -> this
}
