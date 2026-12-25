package sh.portus.domain.model

/** Pasting [source] finds [existing], an item with its name, already in the folder. */
data class PasteConflict(val source: RemotePath, val existing: RemoteNode)

/**
 * How a copy or a move ended: [pasted] are the items already in the folder, and [error] is why the rest,
 * if any, is not. [serverCopyTurnedOff] when the server's `cp` failed, the copy went on through the
 * phone and the host's «copiar en el servidor» was turned off.
 */
data class PasteReport(
    val pasted: List<RemotePath>,
    val error: SftpError? = null,
    val serverCopyTurnedOff: Boolean = false,
)
