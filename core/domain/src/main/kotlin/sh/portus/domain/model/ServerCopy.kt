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
