package sh.portus.domain.model

/** What checking a server for «copiar en el servidor» found. */
enum class ServerCopyCheck {
    /** The account may run `cp`: the setting can be turned on. */
    ALLOWED,

    /** There is no open session to that server to check with. */
    NOT_CONNECTED,

    /** The account can not run `cp` (for example, an SFTP-only account). */
    NOT_ALLOWED,
}

/**
 * A finished copy: [count] items copied. [serverCopyTurnedOff] when the server's `cp` failed, the
 * copy went on through the phone and the host's «copiar en el servidor» was turned off.
 */
data class CopyReport(val count: Int, val serverCopyTurnedOff: Boolean = false)
