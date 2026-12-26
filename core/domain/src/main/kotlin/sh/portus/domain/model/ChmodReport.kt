package sh.portus.domain.model

/** How a chmod ended: [changed] got their new mode on the server, and [error] is why the rest, if any, did not. */
data class ChmodReport(
    val changed: List<RemotePath>,
    val error: SftpError? = null,
)
