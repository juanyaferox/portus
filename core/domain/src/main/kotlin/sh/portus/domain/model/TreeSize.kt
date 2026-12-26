package sh.portus.domain.model

/** What some items take, folders with all there is inside them: so far while it is counted, then in total. */
data class TreeSize(
    val files: Int = 0,
    val bytes: Long = 0L,
    /** Folders the server would not list: what they hold is not counted. */
    val unreadableFolders: Int = 0,
)
