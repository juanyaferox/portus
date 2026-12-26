package sh.portus.domain.port.outbound

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import sh.portus.domain.model.Bookmark
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.LocalFolderEntry
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.TransferTask
import sh.portus.domain.model.UserPreferences
import java.io.OutputStream

interface HostRepository {
    fun observeHostsWithBookmarks(): Flow<List<HostWithBookmarks>>
    suspend fun getById(id: HostId): HostProfile?
    suspend fun upsert(profile: HostProfile)
    suspend fun updateLastConnected(id: HostId, epochMillis: Long)
    suspend fun delete(id: HostId)
}

interface BookmarkRepository {
    fun observeForHost(hostId: HostId): Flow<List<Bookmark>>
    suspend fun upsert(bookmark: Bookmark)
    suspend fun delete(bookmarkId: String)
}

interface KnownHostRepository {
    fun observeAll(): Flow<List<KnownHost>>
    suspend fun find(host: String, port: Int): KnownHost?
    suspend fun trust(knownHost: KnownHost)
    suspend fun revoke(host: String, port: Int)
}

/** Keeps the [LastSession] between launches, absent until a first connection, and the last folder open on each server. */
interface LastSessionStore {
    fun observe(): Flow<LastSession?>

    /** Replaces the record with what [transform] makes of it, in one step. */
    suspend fun update(transform: (LastSession?) -> LastSession?)

    suspend fun lastPathOf(hostId: HostId): RemotePath?

    suspend fun recordPath(hostId: HostId, path: RemotePath)

    /** Forgets the folders of every server that is not in [saved]. */
    suspend fun keepPathsOf(saved: Set<HostId>)
}

/** For connections that leave no trace in what the app opens next. */
object NoLastSessionStore : LastSessionStore {
    override fun observe(): Flow<LastSession?> = flowOf(null)
    override suspend fun update(transform: (LastSession?) -> LastSession?) = Unit
    override suspend fun lastPathOf(hostId: HostId): RemotePath? = null
    override suspend fun recordPath(hostId: HostId, path: RemotePath) = Unit
    override suspend fun keepPathsOf(saved: Set<HostId>) = Unit
}

interface PreferencesRepository {
    fun observePreferences(): Flow<UserPreferences>
    suspend fun update(transform: (UserPreferences) -> UserPreferences)
}

interface SecretVault {
    /** Fails with [FailureReason.SECRET_NOT_STORED] when the phone can not encrypt it; never throws. */
    suspend fun store(secretId: String, secretValue: String): DomainResult<Unit, SftpError>
    suspend fun retrieve(secretId: String): String?
    suspend fun delete(secretId: String)
}

interface LocalFileGateway {
    val downloadsDisplayLabel: String
    val supportsRandomAccessWrite: Boolean get() = false

    suspend fun writeToCache(
        fileName: String,
        mimeType: String,
        chunks: Flow<ByteArray>,
    ): DomainResult<LocalFileRef, SftpError>

    suspend fun writeToDownloads(
        fileName: String,
        mimeType: String,
        chunks: Flow<ByteArray>,
    ): DomainResult<LocalFileRef, SftpError>

    suspend fun writeStreamToCache(
        fileName: String,
        mimeType: String,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError>

    /** The file is saved with the date [modifiedAtEpochMillis], unless there is none (zero or less) or the phone refuses. */
    suspend fun writeStreamToDownloads(
        fileName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long = 0L,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError>

    suspend fun writeRandomAccessToCache(
        fileName: String,
        mimeType: String,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> =
        DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))

    /** As [writeStreamToDownloads], written in any order. */
    suspend fun writeRandomAccessToDownloads(
        fileName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long = 0L,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> =
        DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
}

/**
 * Resolves and opens local device content selected for upload (SAF documents, share-sheet streams).
 * References are opaque strings (e.g. `content://` URIs) so the domain never sees Android types.
 */
interface LocalSourceGateway {
    /** Display name, size and MIME type of each readable reference (unreadable ones are dropped). */
    suspend fun describe(refs: List<String>): List<LocalSourceInfo>

    /**
     * Opens [ref] immediately and keeps it open until [UploadSource.close], so the upload still works
     * after the granting Activity is gone (URI grants are checked only when opening).
     */
    suspend fun open(ref: String): DomainResult<UploadSource, SftpError>

    /**
     * Keeps [ref], a picked file or folder, readable after the app is left, until [releaseAccess].
     * False when it can not be: a shared file, or the phone already keeps as many as it can.
     */
    suspend fun keepAccess(ref: String): Boolean

    /** Lets go of [ref]: no upload needs it any more. */
    suspend fun releaseAccess(ref: String)

    /** Writes [text] to a file of Portus's own called [name], to upload it like any other until [releaseAccess]. */
    suspend fun saveText(name: String, text: String): DomainResult<LocalSourceInfo, SftpError>

    /** A file of Portus's own called [name], with what [writer] puts in it, to change it and upload it like any other until [releaseAccess]. */
    suspend fun newFile(
        name: String,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<OwnFile, SftpError>

    /** The picked folder [folderRef]'s own name; null when it can not be read. */
    suspend fun folderName(folderRef: String): String?

    /**
     * Walks the picked folder [folderRef] breadth first and hands out each subfolder and file as
     * soon as it is found, so a big folder can start going up before the walk ends. Fails with an
     * [java.io.IOException] when the folder, or one inside it, can no longer be read.
     */
    fun walkFolder(folderRef: String): Flow<LocalFolderEntry>
}

/** A file at [absolutePath] in Portus's own storage, uploaded by [ref]. */
data class OwnFile(val ref: String, val absolutePath: String)

object NoLocalSourceGateway : LocalSourceGateway {
    override suspend fun describe(refs: List<String>): List<LocalSourceInfo> = emptyList()
    override suspend fun open(ref: String): DomainResult<UploadSource, SftpError> =
        DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
    override suspend fun keepAccess(ref: String): Boolean = false
    override suspend fun releaseAccess(ref: String) = Unit
    override suspend fun saveText(name: String, text: String): DomainResult<LocalSourceInfo, SftpError> =
        DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
    override suspend fun newFile(
        name: String,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<OwnFile, SftpError> = DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
    override suspend fun folderName(folderRef: String): String? = null
    override fun walkFolder(folderRef: String): Flow<LocalFolderEntry> = flow { throw java.io.IOException("No folders here") }
}

data class NetworkStatus(
    val isOnline: Boolean,
    /** Mobile data / metered Wi-Fi: thumbnails may be skipped to save data. */
    val isMetered: Boolean,
)

/** Platform connectivity observer used to pause retries while offline and to honor data-saving rules. */
interface NetworkMonitor {
    val status: StateFlow<NetworkStatus>
}

object AlwaysOnlineNetworkMonitor : NetworkMonitor {
    override val status: StateFlow<NetworkStatus> =
        MutableStateFlow(NetworkStatus(isOnline = true, isMetered = false)).asStateFlow()
}

/**
 * Local cache of small image and PDF first-page thumbnails keyed by an opaque, content-derived key
 * (host + path + size + mtime), so unchanged remote files are never fetched twice.
 */
interface ThumbnailStore {
    /** Absolute path of the cached thumbnail for [key], or null. */
    fun lookup(key: String): String?

    /**
     * Streams the original file through [writer] into a temporary file, renders a downscaled thumbnail
     * according to [kind], stores it under [key] and returns its absolute path.
     */
    suspend fun store(
        key: String,
        kind: ThumbnailKind = ThumbnailKind.IMAGE,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<String, SftpError>
}

/**
 * Driven port bridging domain TransferManager to platform background execution
 * and notifications (e.g. Android ForegroundService + NotificationManager).
 */
interface TransferBackgroundBridge {
    /** Never called twice at once. How a transfer ended is told before the list without it. */
    fun onActiveTransfersChanged(activeTasks: List<TransferTask>, pausedTasks: List<TransferTask> = emptyList())
    fun onTransferCompleted(task: TransferTask, localFile: LocalFileRef)
    fun onTransferFailed(task: TransferTask, error: SftpError)
    fun onLocalFileOpened(localFilePath: String) = Unit
    fun onUploadCompleted(task: TransferTask, remotePath: RemotePath) = Unit
}

object NoOpTransferBackgroundBridge : TransferBackgroundBridge {
    override fun onActiveTransfersChanged(activeTasks: List<TransferTask>, pausedTasks: List<TransferTask>) = Unit
    override fun onTransferCompleted(task: TransferTask, localFile: LocalFileRef) = Unit
    override fun onTransferFailed(task: TransferTask, error: SftpError) = Unit
}

fun interface ClockPort {
    fun nowEpochMillis(): Long
}

interface IdGenerator {
    fun nextId(): String
}

interface DispatcherProvider {
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
}
