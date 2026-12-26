package sh.portus.domain.service

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.SftpSession

/** The kernel's own folders: no real files, and `/proc/kcore` alone claims 128 TB. */
private val KERNEL_FOLDERS = setOf(RemotePath.of("/proc"), RemotePath.of("/sys"))

/**
 * Lists [folders] and every one below them, the nearest first, and hands out what each holds. Links are
 * not followed, so none leads back up, and [KERNEL_FOLDERS] are left out. A folder that can not be listed
 * goes to [onUnreadable] and the walk goes on: only a dropped connection ends it, or [onFolder] saying no.
 * The session is free between one folder and the next, so the user can go on browsing.
 */
internal suspend fun SftpSession.walkFolders(
    folders: List<RemotePath>,
    hiddenToo: Boolean = true,
    onUnreadable: () -> Unit,
    onFolder: (List<RemoteNode>) -> Boolean,
): DomainResult<Unit, SftpError> {
    val pending = ArrayDeque(folders - KERNEL_FOLDERS)
    while (pending.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        when (val listed = listDirectory(pending.removeFirst())) {
            is DomainResult.Success -> {
                if (!onFolder(listed.value)) return DomainResult.ok(Unit)
                for (node in listed.value) {
                    if (node is RemoteNode.Directory && node.path !in KERNEL_FOLDERS && (hiddenToo || !node.isHidden)) pending += node.path
                }
            }
            is DomainResult.Failure -> when (listed.error) {
                is SftpError.Disconnected -> return listed
                is SftpError.NotFound -> Unit
                else -> onUnreadable()
            }
        }
    }
    return DomainResult.ok(Unit)
}
