package sh.portus.domain.port.inbound

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import sh.portus.domain.model.AccentColor
import sh.portus.domain.model.ActiveSessionInfo
import sh.portus.domain.model.Bookmark
import sh.portus.domain.model.CellDensity
import sh.portus.domain.model.ChmodReport
import sh.portus.domain.model.ConcurrentTransfers
import sh.portus.domain.model.ConflictPolicy
import sh.portus.domain.model.DeleteReport
import sh.portus.domain.model.DocumentDraft
import sh.portus.domain.model.DocumentFolder
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.EditableText
import sh.portus.domain.model.FolderUpload
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.FolderSearch
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.LockGracePeriod
import sh.portus.domain.model.OfferedKey
import sh.portus.domain.model.PasteConflict
import sh.portus.domain.model.PasteReport
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.PreviewWindow
import sh.portus.domain.model.RemoteDocument
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SaveTextResult
import sh.portus.domain.model.ServerCopyCheck
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import sh.portus.domain.model.TextPreview
import sh.portus.domain.model.ThemeMode
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.TreeSize
import sh.portus.domain.model.UploadPlan
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.thumbnailKeyOf

sealed interface AuthInput {
    data class Password(val password: String?) : AuthInput
    data class SshKey(
        val privateKeyPem: String?,
        val passphrase: String? = null,
    ) : AuthInput

    data object None : AuthInput
}

data class SaveHostRequest(
    val existingId: HostId? = null,
    /** A new server made from this one: a secret left empty in [auth] is taken from it. */
    val copyOf: HostId? = null,
    val name: String,
    val host: String,
    val port: Int = HostAddress.DEFAULT_SSH_PORT,
    val username: String,
    val auth: AuthInput,
    val initialPath: String? = null,
    val accentColorKey: String = "emerald",
    val copyOnServer: Boolean = false,
)

data class DirectoryListing(
    val resolvedPath: RemotePath,
    val nodes: List<RemoteNode>,
)

interface ManageHostsUseCase {
    fun observeHosts(): Flow<List<HostWithBookmarks>>
    suspend fun getHost(hostId: HostId): HostProfile?
    suspend fun saveHost(request: SaveHostRequest): DomainResult<HostProfile, SftpError>
    suspend fun deleteHost(hostId: HostId)

    /** Whether [hostId]'s open session may run `cp` on the server; checked before turning it on. */
    suspend fun checkServerCopy(hostId: HostId): ServerCopyCheck
    suspend fun addBookmark(hostId: HostId, label: String, path: RemotePath): Bookmark
    suspend fun removeBookmark(bookmarkId: String)
}

interface ManageSessionsUseCase {
    fun observeSessions(): StateFlow<Map<HostId, ActiveSessionInfo>>
    suspend fun connect(hostId: HostId, targetPath: RemotePath? = null): DomainResult<ActiveSessionInfo, SftpError>
    suspend fun trustHostKeyAndConnect(
        hostId: HostId,
        fingerprint: HostKeyFingerprint,
        targetPath: RemotePath? = null,
    ): DomainResult<ActiveSessionInfo, SftpError>
    suspend fun disconnect(hostId: HostId)

    /** The last server connected to and how its session stands, kept between launches. */
    fun observeLastSession(): Flow<LastSession?>

    /** The last folder open on [hostId], kept between launches. */
    suspend fun lastPathOf(hostId: HostId): RemotePath?

    /**
     * The server that entering the app (launch or return) brings back by itself: the last
     * session's, if it was left open or dropped, still exists and is not up already.
     */
    suspend fun sessionToResume(): HostId?

    /**
     * Connects [hostId] to pick up where the app left it (bringing back the last session). If it
     * fails for a host that has been connected before, the session is [SessionStatus.Lost]: a
     * reconnection that did not work, not a first connect.
     */
    suspend fun restore(hostId: HostId, targetPath: RemotePath? = null): DomainResult<ActiveSessionInfo, SftpError>

    /**
     * Checks that the open sessions still reach their servers, which may have gone down unseen.
     * With [roundTrip] each one must answer a request; without it only what its link already
     * knows counts (free). One found dead is reconnected once, and is [SessionStatus.Lost] if
     * that fails.
     */
    suspend fun checkSessions(roundTrip: Boolean)

    /** Each session that just became [SessionStatus.Lost], once per loss. */
    fun observeConnectionLosses(): Flow<ActiveSessionInfo>

    /** Records [path] as the folder currently open in [hostId]'s session (for tab switches and reconnects). */
    fun recordCurrentPath(hostId: HostId, path: RemotePath)
}

interface BrowseRemoteUseCase {
    suspend fun listDirectory(hostId: HostId, path: RemotePath): DomainResult<DirectoryListing, SftpError>
    suspend fun stat(hostId: HostId, path: RemotePath): DomainResult<RemoteNode, SftpError>

    /**
     * Counts what [nodes] take, going through every folder; [onProgress] tells how much so far.
     * Cancelling it stops at the folder being listed.
     */
    suspend fun measure(
        hostId: HostId,
        nodes: List<RemoteNode>,
        onProgress: (TreeSize) -> Unit,
    ): DomainResult<TreeSize, SftpError>

    /**
     * Looks in [folder] and all inside it for what the filter of the listing would show for [query] with
     * [preferences]; [onProgress] tells what there is so far. Never reconnects.
     */
    suspend fun find(
        hostId: HostId,
        folder: RemotePath,
        query: String,
        preferences: UserPreferences,
        onProgress: (FolderSearch) -> Unit,
    ): DomainResult<FolderSearch, SftpError>

    /** Bytes left on the disk of [path], or null if the server does not say. Never reconnects. */
    suspend fun freeBytes(hostId: HostId, path: RemotePath): Long?
}

/**
 * Changes on the server. None of them writes over what is already there, unless told to for a file.
 * Deleting, renaming and moving are refused whole, before touching anything
 * ([SftpError.TransferInProgress]), when a transfer still under way is using any of the items.
 */
interface MutateRemoteNodeUseCase {
    suspend fun createDirectory(hostId: HostId, parent: RemotePath, name: String): DomainResult<RemotePath, SftpError>

    /** «Archivo vacío»: an empty file [name] in [parent], never over an existing one. */
    suspend fun createFile(hostId: HostId, parent: RemotePath, name: String): DomainResult<RemotePath, SftpError>
    suspend fun rename(hostId: HostId, from: RemotePath, newName: String): DomainResult<RemotePath, SftpError>

    /**
     * Deletes [paths] one by one, folders whole, until the server refuses one. What was already gone
     * counts as deleted.
     */
    suspend fun deleteAll(hostId: HostId, paths: List<RemotePath>): DeleteReport

    /**
     * Changes the permissions of [paths] one by one until the server refuses one. When [directoryPaths]
     * is non-empty (a mix of files and folders), those folders receive [directoryPermissions] instead of
     * [permissions] so they stay enterable.
     */
    suspend fun chmodAll(
        hostId: HostId,
        paths: List<RemotePath>,
        permissions: PosixPermissions,
        directoryPaths: Set<RemotePath> = emptySet(),
        directoryPermissions: PosixPermissions = permissions,
    ): ChmodReport

    /**
     * Which of [sources] would find their name taken in [destinationDir], to ask before pasting them. A
     * paste that could not even start is refused here already. [from]: the server of [sources].
     */
    suspend fun findPasteConflicts(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
        moving: Boolean,
        from: HostId = hostId,
    ): DomainResult<List<PasteConflict>, SftpError>

    /**
     * Copies [sources] into [destinationDir] one by one, until the server refuses one. What is already
     * there stays and the copy becomes «name (1)», in its own folder too; only the files of [replacing]
     * replace the one there. A server with `copy-data` copies them itself; any other does it with its
     * `cp` if the host's «copiar en el servidor» is on. If `cp` fails the copy goes on through the phone
     * and the setting is turned off ([PasteReport.serverCopyTurnedOff]).
     */
    suspend fun copyAll(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
        replacing: Set<RemotePath> = emptySet(),
    ): PasteReport

    /** Moves [sources] into [destinationDir], under the same rules as [copyAll]. */
    suspend fun moveAll(
        hostId: HostId,
        sources: List<RemotePath>,
        destinationDir: RemotePath,
        replacing: Set<RemotePath> = emptySet(),
    ): PasteReport
}

interface ManagePreferencesUseCase {
    fun observePreferences(): Flow<UserPreferences>
    suspend fun setColumns(columns: GridColumns)
    suspend fun setShowDotfiles(enabled: Boolean)
    suspend fun setShowSize(enabled: Boolean)
    suspend fun setShowPermissions(enabled: Boolean)
    suspend fun setShowExtensionBadge(enabled: Boolean)
    suspend fun setShowItemIndex(enabled: Boolean)
    suspend fun setCellDensity(density: CellDensity)
    suspend fun setThumbnailMode(mode: ThumbnailMode)
    suspend fun setThumbnailKindShown(kind: ThumbnailKind, shown: Boolean)

    /** Removes ([hidden]) or brings back the thumbnails of [paths] on [hostId]. */
    suspend fun setThumbnailsHidden(hostId: HostId, paths: List<RemotePath>, hidden: Boolean)
    suspend fun setFoldersFirst(enabled: Boolean)
    suspend fun setSort(field: SortField, direction: SortDirection)
    suspend fun cycleSort()
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setAccentColor(accent: AccentColor)
    suspend fun setInAppPreview(enabled: Boolean)
    suspend fun setMaxConcurrentTransfers(value: ConcurrentTransfers)
    suspend fun setAutoRetryTransfers(enabled: Boolean)
    suspend fun setAppLockEnabled(enabled: Boolean)
    suspend fun setAppLockGrace(grace: LockGracePeriod)
    fun observeKnownHosts(): Flow<List<KnownHost>>
    suspend fun revokeKnownHost(host: String, port: Int)
}

/** Emitted when an [sh.portus.domain.model.TransferPurpose.OPEN_PREVIEW] transfer has its file ready locally. */
data class OpenReadyEvent(
    val transferId: TransferId,
    val hostId: HostId,
    val remotePath: RemotePath,
    val localFile: LocalFileRef,
)

interface TransferRemoteFileUseCase {
    val tasks: StateFlow<List<TransferTask>>
    val openReadyEvents: SharedFlow<OpenReadyEvent>
    val downloadsDisplayLabel: String

    suspend fun enqueueOpenFile(
        hostId: HostId,
        path: RemotePath,
        sizeHintBytes: Long = -1L,
    ): DomainResult<TransferId, SftpError>

    /** Queues one download per file and one `.zip` per folder; hands back their ids, in [paths]' order. */
    suspend fun enqueueDownloads(hostId: HostId, paths: List<RemotePath>): DomainResult<List<TransferId>, SftpError>

    /** Resolves names/sizes of local content picked by the user (SAF / share sheet). */
    suspend fun describeLocalSources(refs: List<String>): List<LocalSourceInfo>

    /** Turns a text or link shared from another app into a `.txt` to upload, named by its [subject] or first words. */
    suspend fun saveSharedText(subject: String?, text: String): DomainResult<LocalSourceInfo, SftpError>

    /** Checks the destination for name conflicts, and that [refs] can be read, before anything is uploaded. */
    suspend fun planUpload(
        hostId: HostId,
        destinationDir: RemotePath,
        refs: List<String>,
    ): DomainResult<UploadPlan, SftpError>

    /** Queues [plan]'s uploads (skipped ones left out); hands back the ids of those it queued. */
    suspend fun enqueueUploads(plan: UploadPlan, policy: ConflictPolicy): DomainResult<List<TransferId>, SftpError>

    /**
     * «Subir carpeta»: makes the picked phone folder [folderRef] inside [destinationDir] (under the
     * next free name if one is taken; nothing is ever merged or overwritten), with all its
     * subfolders, and queues every file. Files open only when their upload starts.
     */
    suspend fun uploadFolder(hostId: HostId, destinationDir: RemotePath, folderRef: String): DomainResult<FolderUpload, SftpError>

    /**
     * «Pegar» on another server: copies [sources], of the server [from], into [destinationDir] of [to]
     * through the phone, one transfer for each, and hands back their ids; nothing is queued if one of
     * them can not be. What is already there stays and the copy becomes «name (1)»; only the files of
     * [replacing] replace the one there. Pipes, sockets, devices and links to folders are left out of
     * a folder.
     */
    suspend fun copyBetweenServers(
        from: HostId,
        sources: List<RemotePath>,
        to: HostId,
        destinationDir: RemotePath,
        replacing: Set<RemotePath> = emptySet(),
    ): DomainResult<List<TransferId>, SftpError>

    fun pauseTransfer(transferId: TransferId)
    fun resumeTransfer(transferId: TransferId)

    /** Re-queues a failed or cancelled transfer from scratch. */
    fun retryTransfer(transferId: TransferId)
    fun pauseAll()
    fun resumeAll()
    fun cancelTransfer(transferId: TransferId)
    fun cancelAllActive()
    fun cancelTransfersForHost(hostId: HostId)
    fun clearFinished()

    /** Removes one finished transfer from the queue (e.g. a preview already shown in the viewer). */
    fun dismissTransfer(transferId: TransferId)
    fun notifyLocalFileOpened(localFilePath: String) = Unit
}

/** Reads the file the user picks as their private key into memory; it is not kept anywhere. */
fun interface ReadKeyFileUseCase {
    suspend fun readKeyFile(ref: String): OfferedKey
}

interface PreviewRemoteFileUseCase {
    /**
     * Streams at most [maxBytes] of a remote text file (beginning or end) for the integrated viewer,
     * without downloading the whole file.
     */
    suspend fun loadText(
        hostId: HostId,
        path: RemotePath,
        window: PreviewWindow,
        maxBytes: Int = DEFAULT_TEXT_PREVIEW_BYTES,
    ): DomainResult<TextPreview, SftpError>

    companion object {
        const val DEFAULT_TEXT_PREVIEW_BYTES: Int = 1024 * 1024
    }
}

interface EditRemoteTextUseCase {
    /**
     * Whether the file at [path] can be edited and saved: the server is asked to open it for writing and
     * to take one more file in its folder, and nothing of it stays. Fails with what the server refuses.
     */
    suspend fun checkWritable(hostId: HostId, path: RemotePath): DomainResult<Unit, SftpError>

    /**
     * Saves [text] in the file at [path], or in the one it links to, written the way it was when
     * [opened] and with its permissions, and its owner if the server lets. The file is replaced in one
     * step and goes on as it was if anything fails. When someone else changed it since then it is left
     * alone ([SaveTextResult.Conflict]), unless told to [replace] whatever there is.
     */
    suspend fun saveText(
        hostId: HostId,
        path: RemotePath,
        text: String,
        opened: EditableText,
        replace: Boolean = false,
    ): DomainResult<SaveTextResult, SftpError>
}

/** An open file of a server. */
interface DocumentReader {
    val sizeBytes: Long

    /** Fills [buffer] with up to [length] bytes from [position]; hands back how many, fewer only at the end of the file. */
    suspend fun readAt(position: Long, buffer: ByteArray, length: Int): DomainResult<Int, SftpError>
    fun close()
}

/**
 * The saved servers as other apps see them in Android's file picker, next to Drive. Its connections are
 * its own: they open nothing in Portus and close by themselves when nobody uses them.
 */
interface ServeDocumentsUseCase {
    /** The servers on offer: those connected to at least once, whose identity and password are known to be good. */
    suspend fun servers(): List<HostProfile>

    /**
     * What [folder] holds, without making the picker wait for a slow server: past a moment it hands back
     * what it has, still loading, and [sh.portus.domain.port.outbound.DocumentsListener] tells when there is more.
     */
    suspend fun list(folder: RemoteDocument): DocumentFolder

    /** The file or folder at [document], or the one it links to. */
    suspend fun find(document: RemoteDocument): DomainResult<RemoteNode, SftpError>

    /** Absolute path of the thumbnail of [document], if it has one and the user's data-saving rule allows it. */
    suspend fun thumbnailOf(document: RemoteDocument): String?

    /** Makes an empty file, or a folder, called [name] in [folder]; under the next free name if it is taken. */
    suspend fun create(folder: RemoteDocument, name: String, isFolder: Boolean): DomainResult<RemoteDocument, SftpError>

    suspend fun read(document: RemoteDocument): DomainResult<DocumentReader, SftpError>

    /** A phone copy of the file at [document] to write in, with its contents or, without [keepContents], empty. */
    suspend fun startWriting(document: RemoteDocument, keepContents: Boolean): DomainResult<DocumentDraft, SftpError>

    /** Uploads [draft] over its file, as one more transfer of Portus. */
    suspend fun save(draft: DocumentDraft): DomainResult<TransferId, SftpError>
    suspend fun discard(draft: DocumentDraft)

    /** Whether the app lock has to be opened before showing a folder. It stays open while folders are being looked at. */
    suspend fun isLocked(): Boolean
    fun unlock()
}

interface ThumbnailUseCase {
    /** [keyOf] -> absolute path of a ready thumbnail. */
    val thumbnails: StateFlow<Map<String, String>>

    /** Replaces the pending queue with the image nodes of [nodes] (visible directory, in display order). */
    fun request(hostId: HostId, nodes: List<RemoteNode>)

    fun cancelPending()

    companion object {
        fun keyOf(hostId: HostId, path: RemotePath): String = thumbnailKeyOf(hostId, path)
    }
}
