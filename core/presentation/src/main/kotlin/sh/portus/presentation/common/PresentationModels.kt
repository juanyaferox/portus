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
    INVALID_NAME,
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
    CANCELLED,
    LOCAL_FILE_UNREADABLE,
    LOCAL_SAVE_FAILED,
    LOCAL_STORAGE_FULL,
    REMOTE_FILE_CHANGED,
    NOT_RESUMABLE,
    NOT_SUPPORTED,
    HOST_MISSING,
    NO_SAVED_CREDENTIALS,
    INCOMPLETE_HOST,
    UNKNOWN,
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
    data class ChmodApplied(val count: Int, val octal: String) : UiMessage
    data class Copied(val count: Int) : UiMessage
    data class FileCreated(val name: String) : UiMessage

    /** «Copiar en el servidor» can only be checked with an open session to [hostName]. */
    data class ServerCopyNeedsConnection(val hostName: String) : UiMessage

    /** [hostName]'s account can not run `cp`: copies keep going through the phone. */
    data class ServerCopyNotAllowed(val hostName: String) : UiMessage

    /** `cp` failed on [hostName]: it was copied through the phone and the setting turned off. */
    data class ServerCopyTurnedOff(val hostName: String) : UiMessage
    data class Moved(val count: Int) : UiMessage
    data class TransfersQueued(val count: Int, val destination: String) : UiMessage

    /**
     * Folders queued as archives ([archiveNames], e.g. `fotos.zip`) with [otherDownloads] plain
     * files: listing a big folder takes a while before the bytes start to move.
     */
    data class ArchivesQueued(
        val archiveNames: List<String>,
        val otherDownloads: Int,
        val destination: String,
    ) : UiMessage
    data class UploadsQueued(val count: Int, val destination: String) : UiMessage

    /** A phone folder is on its way: [name] made on the server, [files] queued. */
    data class FolderUploadQueued(val name: String, val files: Int) : UiMessage
    data class UploadsSkipped(val count: Int) : UiMessage
    data class SharedFilesReady(val count: Int) : UiMessage
    data class Downloaded(val count: Int, val destination: String) : UiMessage
    data class ClipboardReady(val count: Int, val isMove: Boolean) : UiMessage
    data class KnownHostRevoked(val host: String) : UiMessage
    data class NoViewerApp(val fileName: String) : UiMessage
    data class CopiedToClipboard(val what: String) : UiMessage
    data object NothingSelectedToUpload : UiMessage
    data object DeviceAuthUnavailable : UiMessage
    data class ValidationError(val reason: ValidationReason) : UiMessage
    /**
     * Something failed. The UI words it from [kind] alone; [subject] is only what the user
     * recognises (a server, a file, a path, a user name), never an exception or server message.
     */
    data class ConnectionError(val kind: ErrorKind, val subject: String? = null) : UiMessage
}

data class TofuPromptUi(
    val hostId: String,
    val hostName: String,
    val host: String,
    val port: Int,
    val algorithm: String,
    val sha256: String,
    val expectedSha256: String? = null,
    val isKeyChanged: Boolean = false,
    val pendingTargetPath: String? = null,
    /** Whether trusting it lands on the explorer (as the connect that asked for it would have). */
    val opensExplorer: Boolean = false,
)
