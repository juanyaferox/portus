package sh.portus.domain.model

sealed interface SftpError {
    data class Unreachable(
        val host: String,
        val port: Int,
        val detail: String? = null,
    ) : SftpError

    data class AuthFailed(
        val username: String,
        val detail: String? = null,
    ) : SftpError

    data class HostKeyUnknown(
        val host: String,
        val port: Int,
        val fingerprint: HostKeyFingerprint,
    ) : SftpError

    data class HostKeyChanged(
        val host: String,
        val port: Int,
        val expected: HostKeyFingerprint,
        val actual: HostKeyFingerprint,
    ) : SftpError

    data class PermissionDenied(
        val path: RemotePath? = null,
        val detail: String? = null,
    ) : SftpError

    data class NotFound(
        val path: RemotePath? = null,
    ) : SftpError

    data class AlreadyExists(
        val path: RemotePath,
    ) : SftpError

    /** A folder was expected (to list or to open) and [path] is a file. */
    data class NotADirectory(
        val path: RemotePath,
    ) : SftpError

    data class InvalidPath(
        val raw: String,
    ) : SftpError

    data class Disconnected(
        val detail: String? = null,
    ) : SftpError

    data object Cancelled : SftpError

    /** Refused before touching the server: a transfer still under way is using these [items] of those to change. */
    data class TransferInProgress(
        val items: List<BusyItem>,
    ) : SftpError

    /**
     * A failure whose cause the app knows. The [reason], not a message, travels to the UI, which
     * words it; [subject] is something the user recognises (a file name), never an exception text.
     */
    data class Failed(
        val reason: FailureReason,
        val subject: String? = null,
    ) : SftpError

    /** In a copy between servers, what went wrong and on which of the two: [server], by the name the user gave it. */
    data class OnServer(
        val server: String,
        val error: SftpError,
    ) : SftpError

    /** Something nobody expected: [detail] is for logs only and is never shown to the user. */
    data class Unknown(
        val detail: String,
    ) : SftpError
}

/** An item to change, by its [name], and whether what is using it is an upload or a download; null for a copy between servers. */
data class BusyItem(
    val name: String,
    val isUpload: Boolean?,
)

/**
 * The server never answered: it may have done what it was asked or not, so nothing can be concluded
 * from this (that a file is not there, say), and asking again later makes sense.
 */
val SftpError.isUnanswered: Boolean
    get() = this is SftpError.Disconnected || this is SftpError.Unreachable ||
        (this is SftpError.Failed && reason == FailureReason.SERVER_TIMED_OUT)

enum class FailureReason {
    /** A file on the phone (to upload) could not be opened or read. */
    LOCAL_FILE_UNREADABLE,

    /** A download could not be written to the phone's Downloads. */
    LOCAL_SAVE_FAILED,

    /** The phone has no space left for the download. */
    LOCAL_STORAGE_FULL,

    /** The server has no space left for what it was sent. */
    REMOTE_STORAGE_FULL,

    /** An edited text has a character that its file's encoding does not. */
    CHARACTER_NOT_IN_ENCODING,

    /** A file cannot be saved because its folder, which takes the new version first, lets nothing in. */
    FOLDER_NOT_WRITABLE,

    /** The remote file changed while it was being downloaded. */
    REMOTE_FILE_CHANGED,

    /** A paused download cannot carry on from where it stopped. */
    NOT_RESUMABLE,

    /** The SFTP engine cannot do this operation. */
    NOT_SUPPORTED,

    /** A pipe, a socket or a device: it holds nothing to copy, and opening it could wait forever. */
    SPECIAL_FILE,

    /** A move to another disk of the server, which it cannot do by renaming. */
    OTHER_DISK,

    /** A folder can not be copied or moved into itself or a folder inside it. */
    INTO_ITSELF,

    /** The server profile is no longer saved. */
    HOST_MISSING,

    /** The server has no stored password or key (for instance after a restore). */
    NO_SAVED_CREDENTIALS,

    /** The server was asked to let the user in without a password, and it wants one (or a key). */
    PASSWORD_REQUIRED,

    /** The phone could not encrypt and keep a password or key (its Keystore fails). */
    SECRET_NOT_STORED,

    /** The saved private key cannot be read: cut short, not a private key, or of an unknown kind. */
    PRIVATE_KEY_INVALID,

    /** The private key is encrypted and its passphrase is missing or wrong. */
    KEY_PASSPHRASE_REJECTED,

    /** The server form reached the domain with fields missing or an invalid port. */
    INCOMPLETE_HOST,

    /** The server stopped answering an operation while the session stayed open. */
    SERVER_TIMED_OUT,

    /** Client and server have no SSH cipher, key exchange, or host-key algorithm in common. */
    ENCRYPTION_MISMATCH,
}

/** Why the phone could not write a file: it is full, or anything else. */
fun Throwable.localSaveReason(): FailureReason {
    val outOfSpace = generateSequence(this) { it.cause }.any { cause ->
        val message = cause.message.orEmpty()
        "ENOSPC" in message || "No space left" in message
    }
    return if (outOfSpace) FailureReason.LOCAL_STORAGE_FULL else FailureReason.LOCAL_SAVE_FAILED
}
