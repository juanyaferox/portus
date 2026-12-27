package sh.portus.domain.model

/** A file or folder as other apps name it: [path] on [hostId], or the folder the server opens in when null. */
data class RemoteDocument(val hostId: HostId, val path: RemotePath?)

/** What is known of a folder right now. */
data class DocumentFolder(
    /** Where it is; null until it has been listed. */
    val path: RemotePath? = null,
    val nodes: List<RemoteNode> = emptyList(),
    /** It is being listed: what is here may be old, or nothing yet. */
    val isLoading: Boolean = false,
    val error: SftpError? = null,
)

/** The phone copy of [document] that another app is writing; [ref] is what it is uploaded by. */
data class DocumentDraft(
    val document: RemoteDocument,
    val ref: String,
    val absolutePath: String,
)
