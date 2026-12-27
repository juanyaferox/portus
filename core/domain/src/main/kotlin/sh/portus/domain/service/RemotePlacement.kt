package sh.portus.domain.service

import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.isUnanswered
import sh.portus.domain.model.map
import sh.portus.domain.port.outbound.SftpSession

/** Another client could take every free name found, one after the other: at some point it is an error. */
private const val MAX_NAME_ATTEMPTS = 20

/**
 * Renames [from] into its place, [to], and returns where it ended up. Whatever has that name stays and
 * [from] takes the next free «name (1)»; only with [replacing] does it replace it, if it is a file. An
 * upload, which has no permissions of its own, [takesMode] of the file it replaces.
 */
internal suspend fun SftpSession.place(
    from: RemotePath,
    to: RemotePath,
    replacing: Boolean,
    takesMode: Boolean = false,
): DomainResult<RemotePath, SftpError> {
    val existing = if (replacing) stat(to) else null
    // Without an answer nobody knows what is there: replacing it, or taking another name, would be a guess.
    if (existing is DomainResult.Failure && existing.error.isUnanswered) return existing
    if (existing is DomainResult.Success && !existing.value.isNavigableDirectory) {
        // Unless the server does not tell the permissions (0) or refuses to change them.
        val replacedMode = (existing.value as? RemoteNode.File)?.permissions
        if (takesMode && replacedMode != null && replacedMode.mode != 0) chmod(from, replacedMode)
        val replaced = rename(from, to, replace = true)
        if (replaced.errorOrNull() !is SftpError.AlreadyExists) return replaced.map { to }
        // Server without posix-rename: the old file has to go first.
        val removed = delete(to, recursive = false)
        return if (removed is DomainResult.Failure) removed else rename(from, to).map { to }
    }
    var target = to
    repeat(MAX_NAME_ATTEMPTS) {
        val renamed = rename(from, target)
        if (renamed.errorOrNull() !is SftpError.AlreadyExists) return renamed.map { target }
        target = freeNameFor(from, to)
    }
    return DomainResult.err(SftpError.AlreadyExists(to))
}

/** [wanted], numbered as many times as it takes for the server not to have it. */
private suspend fun SftpSession.freeNameFor(item: RemotePath, wanted: RemotePath): RemotePath {
    val isFolder = (stat(item) as? DomainResult.Success)?.value is RemoteNode.Directory
    val name = TransferRemoteFileService.uniqueName(wanted.name, maxAttempts = 500, splitExtension = !isFolder) { candidate ->
        stat(wanted.parent().resolve(candidate)) is DomainResult.Success
    }
    return wanted.parent().resolve(name)
}
