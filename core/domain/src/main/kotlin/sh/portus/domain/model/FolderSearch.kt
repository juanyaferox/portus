package sh.portus.domain.model

/** What a search by name found in a folder and all inside it, the nearest first: so far, then in total. */
data class FolderSearch(
    val found: List<RemoteNode> = emptyList(),
    /** Folders the server would not list: nobody knows what is in them. */
    val unreadableFolders: Int = 0,
    /** It stopped at [LIMIT] with folders still to look into. */
    val isCut: Boolean = false,
) {
    companion object {
        /** More than anybody reads, and few enough to list at once. */
        const val LIMIT = 1_000
    }
}
