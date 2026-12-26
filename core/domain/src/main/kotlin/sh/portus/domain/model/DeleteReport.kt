package sh.portus.domain.model

/** How a delete ended: [deleted] is no longer on the server, and [error] is why the rest, if any, still is. */
data class DeleteReport(
    val deleted: List<RemotePath>,
    val error: SftpError? = null,
)
