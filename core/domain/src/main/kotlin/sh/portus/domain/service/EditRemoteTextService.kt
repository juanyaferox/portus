package sh.portus.domain.service

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.EditableText
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemoteFileVersion
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SaveTextResult
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.flatMap
import sh.portus.domain.model.map
import sh.portus.domain.model.mapError
import sh.portus.domain.port.inbound.EditRemoteTextUseCase
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.UploadSource

/**
 * Edits text files where they are. The new version is written beside the file and only then takes its
 * place, so whatever goes wrong on the way the server keeps a whole file: the old one or the new one.
 */
class EditRemoteTextService(
    private val coordinator: SessionCoordinator,
) : EditRemoteTextUseCase {

    override suspend fun checkWritable(hostId: HostId, path: RemotePath): DomainResult<Unit, SftpError> =
        coordinator.withActiveSession(hostId) { session ->
            session.follow(path).flatMap { file ->
                val draft = file.path.beside("edit")
                session.checkWritable(file.path)
                    .flatMap { session.createDraft(draft) }
                    .flatMap { session.delete(draft, recursive = false) }
            }
        }

    override suspend fun saveText(
        hostId: HostId,
        path: RemotePath,
        text: String,
        opened: EditableText,
        replace: Boolean,
    ): DomainResult<SaveTextResult, SftpError> =
        TextPreviewDecoder.encode(text, opened.format).flatMap { bytes ->
            // Leaving the screen does not stop it half way.
            withContext(NonCancellable) {
                coordinator.withActiveSession(hostId) { session ->
                    session.save(path, bytes, expected = opened.version.takeUnless { replace })
                }
            }
        }

    private suspend fun SftpSession.save(
        path: RemotePath,
        bytes: ByteArray,
        expected: RemoteFileVersion?,
    ): DomainResult<SaveTextResult, SftpError> = findOrRecover(path).flatMap { file ->
        val draft = file.path.beside("edit")
        val saved = writeDraft(file, draft, bytes)
            .flatMap { stat(file.path) }
            .flatMap { current ->
                if (expected == null || current.version == expected || holds(current, bytes)) {
                    swap(draft, file.path).map { SaveTextResult.Saved }
                } else {
                    DomainResult.ok(SaveTextResult.Conflict(current.version))
                }
            }
        if (saved.getOrNull() != SaveTextResult.Saved) delete(draft, recursive = false)
        // Told of the file: the names used on the way mean nothing to the user.
        saved.mapError { if (it is SftpError.PermissionDenied) SftpError.PermissionDenied(file.path) else it }
    }

    /** The file at [path], put back in its place first if a link that dropped left it aside (see [swap]). */
    private suspend fun SftpSession.findOrRecover(path: RemotePath): DomainResult<RemoteNode, SftpError> {
        val found = follow(path)
        val missing = (found.errorOrNull() as? SftpError.NotFound)?.path ?: return found
        return if (rename(missing.beside("old"), missing).isSuccess) follow(path) else found
    }

    /** Writes [bytes] in [draft], which is given the permissions and owner of [file] before there is anything in it to read. */
    private suspend fun SftpSession.writeDraft(file: RemoteNode, draft: RemotePath, bytes: ByteArray): DomainResult<Unit, SftpError> {
        val ops = transferOps ?: return DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
        return createDraft(draft)
            .flatMap { copyOwnership(file.path, draft) }
            .flatMap { stat(draft) }
            .flatMap { if (it.permissions == file.permissions) DomainResult.ok(Unit) else chmod(draft, file.permissions) }
            .flatMap { ops.uploadFrom(draft, ByteArraySource(bytes)) }
            .map { }
    }

    private suspend fun SftpSession.createDraft(draft: RemotePath): DomainResult<Unit, SftpError> {
        var created = createFile(draft)
        if (created.errorOrNull() is SftpError.AlreadyExists) { // Left by a link that dropped.
            created = delete(draft, recursive = false).flatMap { createFile(draft) }
        }
        return created.mapError {
            if (it is SftpError.PermissionDenied) SftpError.Failed(FailureReason.FOLDER_NOT_WRITABLE, draft.parent().name) else it
        }
    }

    /** Whether [file] already has the text to save: this very save, when only the answer of the server was lost. */
    private suspend fun SftpSession.holds(file: RemoteNode, bytes: ByteArray): Boolean =
        file.sizeBytes == bytes.size.toLong() &&
            transferOps?.readRange(file.path, 0L, bytes.size + 1)?.getOrNull().contentEquals(bytes)

    /**
     * Puts [draft] in the place of [file]. The servers without posix-rename do not rename over a file:
     * there the old one steps aside first, and comes back if the new one does not get its place.
     */
    private suspend fun SftpSession.swap(draft: RemotePath, file: RemotePath): DomainResult<Unit, SftpError> {
        val swapped = rename(draft, file, replace = true)
        if (swapped.isSuccess) return swapped
        val old = file.beside("old")
        delete(old, recursive = false)
        return rename(file, old).flatMap {
            val placed = rename(draft, file)
            if (placed.isSuccess) delete(old, recursive = false) else rename(old, file)
            placed
        }
    }

    /** A hidden name of ours next to this file: in its folder, so that changing one for the other is just a rename. */
    private fun RemotePath.beside(role: String): RemotePath = parent().resolve(".$name.portus-$role")

    private class ByteArraySource(private val bytes: ByteArray) : UploadSource {
        override val sizeBytes: Long get() = bytes.size.toLong()

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            val count = minOf(length, bytes.size - position.toInt())
            if (count <= 0) return -1
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
    }
}
