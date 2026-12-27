package sh.portus.domain.model

enum class FileKind {
    FOLDER,
    CODE,
    CONFIG,
    EXECUTABLE,
    SECRET,
    ARCHIVE,
    IMAGE,
    AUDIO,
    VIDEO,
    DOCUMENT,
    LOG,
    BINARY,
}

sealed interface RemoteNode {
    val name: String
    val path: RemotePath
    val sizeBytes: Long
    val permissions: PosixPermissions
    val owner: String
    val group: String

    /**
     * Zero or negative is no date. SFTP writes 1969 and 2105 the same way, and before 1970 wins: whatever is
     * out of 1970..2038 reads as negative.
     */
    val modifiedAtEpochMillis: Long

    val isHidden: Boolean get() = name.startsWith(".")
    val isNavigableDirectory: Boolean
        get() = this is Directory || (this is Symlink && isDirectoryTarget)

    data class Directory(
        override val name: String,
        override val path: RemotePath,
        override val sizeBytes: Long,
        override val permissions: PosixPermissions,
        override val owner: String,
        override val group: String,
        override val modifiedAtEpochMillis: Long,
    ) : RemoteNode

    /** [isSpecial]: a pipe, a socket or a device, which holds nothing to copy and may block whoever opens it. */
    data class File(
        override val name: String,
        override val path: RemotePath,
        override val sizeBytes: Long,
        override val permissions: PosixPermissions,
        override val owner: String,
        override val group: String,
        override val modifiedAtEpochMillis: Long,
        val isSpecial: Boolean = false,
    ) : RemoteNode

    data class Symlink(
        override val name: String,
        override val path: RemotePath,
        val targetPath: String,
        val isDirectoryTarget: Boolean,
        override val sizeBytes: Long,
        override val permissions: PosixPermissions,
        override val owner: String,
        override val group: String,
        override val modifiedAtEpochMillis: Long,
    ) : RemoteNode
}

object FileKindClassifier {
    private val codeExt = setOf(
        "kt", "kts", "java", "rs", "go", "py", "js", "ts", "tsx", "jsx",
        "c", "h", "cpp", "hpp", "cs", "rb", "php", "swift", "sql", "html", "css",
    )
    private val configExt = setOf(
        "yml", "yaml", "json", "toml", "conf", "cfg", "ini", "xml",
        "properties", "gradle", "service", "inc", "nginx",
    )
    private val execExt = setOf("sh", "bash", "zsh", "fish", "bin", "run", "AppImage")
    private val secretExt = setOf("pem", "key", "pub", "crt", "cer", "p12", "jks", "kdbx", "env")
    private val archiveExt = setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "zst", "7z", "rar", "iso", "deb", "rpm")
    private val imageExt = setOf("png", "jpg", "jpeg", "webp", "gif", "svg", "bmp", "ico", "avif")
    private val audioExt = setOf("mp3", "flac", "wav", "ogg", "m4a", "opus")
    private val videoExt = setOf("mp4", "mkv", "webm", "mov", "avi")
    private val docExt = setOf("md", "txt", "pdf", "csv", "rtf", "doc", "docx")
    private val logExt = setOf("log", "out", "err", "journal")

    fun extensionOf(name: String): String {
        val lower = name.lowercase()
        if (lower.endsWith(".tar.gz")) return "tgz"
        if (lower.endsWith(".tar.xz")) return "txz"
        if (lower.endsWith(".tar.zst")) return "zst"
        if (lower == ".env" || lower.startsWith(".env.")) return "env"
        val dot = lower.lastIndexOf('.')
        return if (dot > 0 && dot < lower.lastIndex) lower.substring(dot + 1) else ""
    }

    fun badgeOf(node: RemoteNode): String? {
        if (node.isNavigableDirectory) return null
        val ext = extensionOf(node.name)
        // Only a real short type reads as a label; a longer one cut to 4 letters reads like a broken word.
        if (ext.isEmpty() || ext.length > 4) return null
        return ext.uppercase()
    }

    fun classify(node: RemoteNode): FileKind {
        if (node.isNavigableDirectory) return FileKind.FOLDER
        val ext = extensionOf(node.name)
        return when {
            ext in secretExt -> FileKind.SECRET
            ext in execExt -> FileKind.EXECUTABLE
            ext in configExt -> FileKind.CONFIG
            ext in codeExt -> FileKind.CODE
            ext in archiveExt -> FileKind.ARCHIVE
            ext in imageExt -> FileKind.IMAGE
            ext in audioExt -> FileKind.AUDIO
            ext in videoExt -> FileKind.VIDEO
            ext in logExt -> FileKind.LOG
            ext in docExt -> FileKind.DOCUMENT
            node.permissions.has(PermissionScope.OWNER, PermissionBit.EXECUTE) -> FileKind.EXECUTABLE
            else -> FileKind.BINARY
        }
    }
}
