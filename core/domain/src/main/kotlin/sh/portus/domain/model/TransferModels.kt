package sh.portus.domain.model

@JvmInline
value class TransferId(val value: String)

enum class TransferPurpose {
    /** Remote -> public `Descargas/Portus`. */
    DOWNLOAD,

    /** Remote -> private temporary cache, opened right away (in-app viewer or external app). */
    OPEN_PREVIEW,

    /** Local device content (SAF picker / share sheet) -> remote directory. */
    UPLOAD,
}

/** What happens when an uploaded file name already exists in the destination directory. */
enum class ConflictPolicy {
    /** Atomically replace the existing remote file. */
    OVERWRITE,

    /** Keep the existing file and store the new one as `name (1).ext`. */
    KEEP_BOTH,

    /** Do not upload conflicting files at all (resolved while planning). */
    SKIP,
}

/** Why a transfer is waiting before its next automatic attempt. */
enum class RetryReason {
    CONNECTION_LOST,
    SERVER_UNREACHABLE,
    WAITING_FOR_NETWORK,
}

sealed interface TransferOutcome {
    /** [skippedEntries]: files or folders left out of a folder's archive (no permission, gone). */
    data class SavedLocally(val localFile: LocalFileRef, val skippedEntries: Int = 0) : TransferOutcome
    data class Uploaded(val remotePath: RemotePath, val sizeBytes: Long) : TransferOutcome
}

sealed interface TransferState {
    data object Queued : TransferState

    /** A folder's archive is listing what it will hold: so far [itemsFound] files in [bytesFound]. */
    data class Preparing(
        val itemsFound: Int,
        val bytesFound: Long,
    ) : TransferState

    data class Running(
        val bytesTransferred: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long,
    ) : TransferState

    /** Interrupted by a transient failure; resumes automatically from the persisted bytes. */
    data class Retrying(
        val attempt: Int,
        val maxAttempts: Int,
        val nextAttemptAtEpochMillis: Long,
        val reason: RetryReason,
        val bytesTransferred: Long,
        val totalBytes: Long,
    ) : TransferState

    /** Stopped on user request; keeps partial data so it can resume where it left off. */
    data class Paused(
        val bytesTransferred: Long,
        val totalBytes: Long,
    ) : TransferState

    data class Completed(
        val outcome: TransferOutcome,
    ) : TransferState {
        constructor(localFile: LocalFileRef) : this(TransferOutcome.SavedLocally(localFile))

        val localFile: LocalFileRef? get() = (outcome as? TransferOutcome.SavedLocally)?.localFile
    }

    data class Failed(
        val error: SftpError,
    ) : TransferState

    data object Cancelled : TransferState
}

/** Where a copy between servers reads: [path] on [hostId], which the user knows as [hostName]. */
data class RemoteOrigin(
    val hostId: HostId,
    val hostName: String,
    val path: RemotePath,
)

data class TransferTask(
    val id: TransferId,
    val hostId: HostId,
    val hostName: String,
    /** Source path for downloads/previews, final destination path for uploads. */
    val remotePath: RemotePath,
    val fileName: String,
    val purpose: TransferPurpose,
    val state: TransferState,
    val createdAtEpochMillis: Long,
    /** Size known when the task was created (remote listing or local source); -1 when unknown. */
    val sizeHintBytes: Long = -1L,
    /** Download-only: the date the file has on the server, for the one saved here; zero when there is none. */
    val remoteModifiedAtEpochMillis: Long = 0L,
    /** Upload-only: opaque reference to the local source (e.g. a `content://` URI), or its path in [origin]. */
    val localSourceRef: String? = null,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    /** Download of a whole folder ([remotePath]) packed as one archive named [fileName]. */
    val isArchive: Boolean = false,
    /**
     * «Subir carpeta»: a phone folder ([localSourceRef]) going up whole into [remotePath], as one
     * transfer; how many of its files were found, went up and failed so far.
     */
    val folderFiles: FolderFiles? = null,
    /** Upload-only: what goes up is read from another server, passing through the phone. */
    val origin: RemoteOrigin? = null,
) {
    val isUpload: Boolean get() = purpose == TransferPurpose.UPLOAD
    val isFolderUpload: Boolean get() = isUpload && folderFiles != null

    /** Queued, preparing, running or waiting to retry: keeps the background service alive. */
    val isActive: Boolean
        get() = state is TransferState.Queued || state is TransferState.Preparing ||
            state is TransferState.Running || state is TransferState.Retrying

    /** Active or paused: still has work left to do. */
    val isUnfinished: Boolean get() = isActive || state is TransferState.Paused

    /** Whether it reads from or writes to [host]; a copy between servers does each on one. */
    fun involves(host: HostId): Boolean = host == hostId || host == origin?.hostId

    /** Whether [path] of [host] is what this transfer reads or writes, holds it or, for a whole folder, is inside it. */
    fun uses(host: HostId, path: RemotePath): Boolean =
        listOfNotNull(remotePath.takeIf { host == hostId }, origin?.path.takeIf { host == origin?.hostId })
            .any { used -> used in path || ((isArchive || isFolderUpload) && path in used) }

    val isFinished: Boolean
        get() = state is TransferState.Completed || state is TransferState.Failed || state is TransferState.Cancelled

    val bytesDone: Long
        get() = when (val s = state) {
            is TransferState.Running -> s.bytesTransferred
            is TransferState.Retrying -> s.bytesTransferred
            is TransferState.Paused -> s.bytesTransferred
            else -> 0L
        }

    val bytesTotal: Long
        get() = when (val s = state) {
            is TransferState.Running -> s.totalBytes
            is TransferState.Retrying -> s.totalBytes
            is TransferState.Paused -> s.totalBytes
            else -> sizeHintBytes
        }

    val hasKnownTotal: Boolean get() = bytesTotal > 0L && folderFiles?.listed != false

    val progressFraction: Float?
        get() = when (state) {
            is TransferState.Running, is TransferState.Retrying, is TransferState.Paused -> {
                if (hasKnownTotal) {
                    (bytesDone.toDouble() / bytesTotal.toDouble()).toFloat().coerceIn(0f, 1f)
                } else {
                    null
                }
            }
            is TransferState.Completed -> 1f
            else -> null
        }
}

/** A local file the user picked or shared, already resolved to a display name and size. */
data class LocalSourceInfo(
    val ref: String,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String? = null,
)

data class PlannedUpload(
    val source: LocalSourceInfo,
    /** Sanitized remote file name (unique inside the batch). */
    val remoteName: String,
    val conflictsWithExisting: Boolean,
    /** True when the existing remote entry is a directory: it can never be overwritten by a file. */
    val conflictsWithDirectory: Boolean = false,
)

data class UploadPlan(
    val hostId: HostId,
    val destinationDir: RemotePath,
    val items: List<PlannedUpload>,
    /** What is left on the destination's disk; null when the server does not say. */
    val freeBytes: Long? = null,
    /** Picked or shared files left out because they can not be read. */
    val unreadable: Int = 0,
) {
    val conflicts: List<PlannedUpload> get() = items.filter { it.conflictsWithExisting }
    val hasConflicts: Boolean get() = items.any { it.conflictsWithExisting }
    val totalBytes: Long get() = items.sumOf { it.source.sizeBytes.coerceAtLeast(0L) }
    val fits: Boolean get() = freeBytes == null || totalBytes <= freeBytes
}

/**
 * What walking a folder picked on the phone hands out, as it is found: every subfolder (empty ones
 * too) and every file, each with its path inside the picked folder, a folder before what it holds.
 */
sealed interface LocalFolderEntry {
    val relativePath: String

    data class Folder(override val relativePath: String) : LocalFolderEntry

    data class File(val file: LocalFolderFile) : LocalFolderEntry {
        override val relativePath: String get() = file.relativePath
    }
}

/** A file of a picked folder: its reference, its path inside the folder («2026/foto.jpg») and size. */
data class LocalFolderFile(
    val ref: String,
    val relativePath: String,
    val sizeBytes: Long,
    val mimeType: String? = null,
)

/** A folder upload under way: the folder made on the server, and the one [transfer] that fills it. */
data class FolderUpload(
    val remoteFolder: RemotePath,
    val transfer: TransferId,
)

/**
 * The files of a folder upload: [found] so far by the walk of the phone folder ([listed] once it is
 * over), [done] up on the server and [failed] (left out: unreadable, refused...).
 */
data class FolderFiles(
    val found: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val listed: Boolean = false,
) {
    /** The walk is over and every file it found was tried. */
    val allTried: Boolean get() = listed && done + failed >= found
}
