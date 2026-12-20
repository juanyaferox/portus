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

    data class Unknown(
        val detail: String,
    ) : SftpError
}
