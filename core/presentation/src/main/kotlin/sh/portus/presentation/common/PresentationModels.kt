package sh.portus.presentation.common

enum class ThemeVariant {
    CARBON,
    SLATE,
    OLED,
    LIGHT,
    SYSTEM,
}

enum class AccentVariant {
    EMERALD,
    CYAN,
    INDIGO,
    VIOLET,
    AMBER,
    ROSE,
}

enum class DensityVariant {
    COMPACT,
    COMFORTABLE,
    SPACIOUS,
}

enum class ThumbnailPolicy {
    ALWAYS,
    WIFI_ONLY,
    NEVER,
}

enum class FileVisualKind {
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

enum class SortLabel {
    NAME_ASC,
    NAME_DESC,
    SIZE_DESC,
    SIZE_ASC,
    MODIFIED_DESC,
    MODIFIED_ASC,
    TYPE_ASC,
    TYPE_DESC,
}

enum class ValidationReason {
    EMPTY_NAME,
    EMPTY_HOST,
    INVALID_PORT,
    EMPTY_USERNAME,
    MISSING_PASSWORD,
    MISSING_SSH_KEY,
    KEY_IS_PUBLIC,
    NOT_A_PRIVATE_KEY,
    KEY_FILE_UNREADABLE,

    /** The address changed: what was saved for the old machine is not sent to the new one. */
    RETYPE_PASSWORD,
    RETYPE_PASSPHRASE,
    INVALID_NAME,
    NAME_TAKEN,
}

enum class ErrorKind {
    UNREACHABLE,
    AUTH_FAILED,
    HOST_KEY_UNKNOWN,
    HOST_KEY_CHANGED,
    PERMISSION_DENIED,
    NOT_FOUND,
    ALREADY_EXISTS,

    /** A folder was expected and the path is a file (e.g. a file path typed in «Ir a ruta»). */
    NOT_A_DIRECTORY,
    INVALID_PATH,
    DISCONNECTED,

    /** A transfer still under way is using what was going to change. */
    TRANSFER_IN_PROGRESS,
    CANCELLED,
    LOCAL_FILE_UNREADABLE,
    LOCAL_SAVE_FAILED,
    LOCAL_STORAGE_FULL,
    REMOTE_STORAGE_FULL,
    CHARACTER_NOT_IN_ENCODING,
    FOLDER_NOT_WRITABLE,
    REMOTE_FILE_CHANGED,
    NOT_RESUMABLE,
    NOT_SUPPORTED,
    SPECIAL_FILE,
    OTHER_DISK,
    INTO_ITSELF,
    HOST_MISSING,
    NO_SAVED_CREDENTIALS,
    PASSWORD_REQUIRED,
    SECRET_NOT_STORED,
    PRIVATE_KEY_INVALID,
    KEY_PASSPHRASE_REJECTED,
    INCOMPLETE_HOST,
    SERVER_TIMED_OUT,
    ENCRYPTION_MISMATCH,
    UNKNOWN,
}

/** What a transfer under way does not let the user do with an item it is using. */
enum class BlockedChange {
    DELETE,
    RENAME,
    MOVE,
}

sealed interface UiMessage {
    data class HostSaved(val name: String) : UiMessage
    data class HostDeleted(val name: String) : UiMessage
    data class BookmarkAdded(val label: String) : UiMessage
    data class BookmarkRemoved(val label: String) : UiMessage
    data class Disconnected(val hostName: String) : UiMessage

    /** A session that was open dropped and could not be reconnected (the server went down, the VPN...). */
    data class ConnectionLost(val hostName: String) : UiMessage
    data class FolderCreated(val name: String) : UiMessage
    data class Renamed(val oldName: String, val newName: String) : UiMessage
    data class Deleted(val count: Int) : UiMessage
    data class ChmodApplied(val count: Int, val octal: String, val directoryOctal: String? = null) : UiMessage
    data class Copied(val count: Int) : UiMessage
    data class FileCreated(val name: String) : UiMessage
    data class FileSaved(val fileName: String) : UiMessage

    /** «Copiar en el servidor» can only be checked with an open session to [hostName]. */
    data class ServerCopyNeedsConnection(val hostName: String) : UiMessage

    /** [hostName]'s account can not run `cp`: copies keep going through the phone. */
    data class ServerCopyNotAllowed(val hostName: String) : UiMessage

    /** `cp` failed on [hostName]: it was copied through the phone and the setting turned off. */
    data class ServerCopyTurnedOff(val hostName: String) : UiMessage
    data class Moved(val count: Int) : UiMessage
    data class UploadsSkipped(val count: Int) : UiMessage

    /** Nothing was pasted: the [count] items were already in the folder and the user chose to skip them. */
    data class PasteSkipped(val count: Int) : UiMessage

    /** Picked or shared files left out of an upload because the phone does not let them be read. */
    data class FilesUnreadable(val count: Int) : UiMessage

    /**
     * Every transfer one action queued has ended: [done] arrived and [failed] did not (what the user
     * cancelled counts in neither). [name] is the one item when there was just one, or the phone
     * folder of «Subir carpeta» ([isFolder]); [destination] is where they went. [skipped]: uploads
     * left out because the name was taken and the user chose to skip them. [isCopy]: the uploads were
     * copies from another server.
     */
    data class TransfersFinished(
        val isUpload: Boolean,
        val done: Int,
        val failed: Int,
        val destination: String,
        val name: String? = null,
        val isFolder: Boolean = false,
        val skipped: Int = 0,
        val isCopy: Boolean = false,
    ) : UiMessage

    /**
     * A big download is under way (light ones are only told when done): [name] when it is one item,
     * a file or a folder going into `.zip` ([isFolder]); otherwise [files] files and [folders] folders.
     */
    data class DownloadUnderway(
        val name: String?,
        val isFolder: Boolean,
        val files: Int,
        val folders: Int,
        val destination: String,
    ) : UiMessage
    data class SharedFilesReady(val count: Int) : UiMessage
    data class ClipboardReady(val count: Int, val isMove: Boolean) : UiMessage
    data class KnownHostRevoked(val host: String) : UiMessage
    data class NoViewerApp(val fileName: String) : UiMessage
    data class LocalFileMissing(val fileName: String) : UiMessage
    data class CopiedToClipboard(val what: String) : UiMessage
    data object PathCopied : UiMessage

    /**
     * [change] was refused: a transfer is using [name], and [others] more of the items it was for.
     * [isUpload] tells what to cancel; null when some are going up and some down.
     */
    data class BlockedByTransfer(
        val change: BlockedChange,
        val name: String,
        val others: Int,
        val isUpload: Boolean?,
    ) : UiMessage

    /** A text too big for the clipboard: only its beginning, or its end ([isEnd]), was copied. */
    data class CopiedPartly(val isEnd: Boolean) : UiMessage
    data object CopyRefused : UiMessage
    data object NothingSelectedToUpload : UiMessage
    data object DeviceAuthUnavailable : UiMessage
    data class ValidationError(val reason: ValidationReason) : UiMessage
    /**
     * Something failed. The UI words it from [kind] alone; [subject] is only what the user
     * recognises (a server, a file, a path, a user name), never an exception or server message.
     * [server]: in a copy between two, the name of the one it is about.
     */
    data class ConnectionError(val kind: ErrorKind, val subject: String? = null, val server: String? = null) : UiMessage
}

data class TofuPromptUi(
    val hostId: String,
    val hostName: String,
    val host: String,
    val port: Int,
    val algorithm: String,
    val sha256: String,
    /** The key that was trusted before, when it [isKeyChanged]. */
    val expectedAlgorithm: String? = null,
    val expectedSha256: String? = null,
    val isKeyChanged: Boolean = false,
    val pendingTargetPath: String? = null,
    /** Whether trusting it lands on the explorer (as the connect that asked for it would have). */
    val opensExplorer: Boolean = false,
) {
    /** Run on the server, it prints the fingerprint to compare with. Null for a kind of key nobody uses. */
    val checkCommand: String?
        get() = when {
            algorithm == "ssh-ed25519" -> "ed25519"
            algorithm == "ssh-rsa" -> "rsa"
            algorithm.startsWith("ecdsa-sha2-") -> "ecdsa"
            else -> null
        }?.let { "ssh-keygen -lf /etc/ssh/ssh_host_${it}_key.pub" }
}
