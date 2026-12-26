package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long to wait for a server or a link before taking it for stuck. Tests shorten it. */
internal data class LinkPatience(
    /** For the network to take what is being written while nothing arrives either: the link is dead. */
    val stuckWriteMillis: Long = 45_000L,
    /** For an operation that only reads (a folder, a file's details) to show any progress before being cut off. */
    val browseIdleMillis: Long = 30_000L,
    /** The same for one that changes the server, where a single answer can take minutes. */
    val changeIdleMillis: Long = 5 * 60_000L,
    /** How long unused parallel transfer connections stay open before being closed. */
    val idleTransferMillis: Long = 60_000L,
)

/**
 * An open SSH connection and the socket under it. Closing the socket is what frees whoever is blocked
 * on the connection; JSch's own disconnect says goodbye first, and on a dead link it waits like the rest.
 */
internal class SshLink(
    val session: Session,
    private val sockets: PortusSocketFactory,
    scope: CoroutineScope,
    patience: LinkPatience,
) {
    val isConnected: Boolean get() = session.isConnected

    /**
     * JSch's keepalive finds dead links, but its message queues behind a write the network does not
     * take, and TCP needs some fifteen minutes to give up on that one.
     */
    private val watch = scope.launch {
        while (session.isConnected) {
            delay((patience.stuckWriteMillis / 3).coerceAtLeast(1L))
            if (sockets.stuckMillis() >= patience.stuckWriteMillis) {
                sockets.close()
                break
            }
        }
    }

    /** Ends the connection now, whatever is going on in it. */
    fun cut() {
        watch.cancel()
        sockets.close()
        runCatching { session.disconnect() }
    }
}
