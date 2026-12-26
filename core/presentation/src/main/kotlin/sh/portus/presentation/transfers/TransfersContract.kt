package sh.portus.presentation.transfers

import sh.portus.presentation.common.UiMessage

enum class TransferDirectionUi {
    DOWNLOAD,
    UPLOAD,
    PREVIEW,
}

enum class TransferStatusUi {
    QUEUED,

    /** A folder's archive is still listing what it will hold. */
    PREPARING,
    RUNNING,
    RETRYING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class TransferItemUi(
    val id: String,
    val fileName: String,
    val hostName: String,
    val direction: TransferDirectionUi,
    val status: TransferStatusUi,
    val progressFraction: Float?,
    val detailText: String,
    /** Finished archive that left unreadable items out: «2 elementos omitidos: …». */
    val skippedNote: String? = null,
    val isFolder: Boolean = false,
    val canOpen: Boolean = false,
    val canShare: Boolean = false,
    val canPause: Boolean,
    val canResume: Boolean,
    val canRetry: Boolean,
    val canCancel: Boolean,
) {
    val isActive: Boolean
        get() = status == TransferStatusUi.QUEUED || status == TransferStatusUi.PREPARING ||
            status == TransferStatusUi.RUNNING || status == TransferStatusUi.RETRYING
    val isFinished: Boolean
        get() = status == TransferStatusUi.COMPLETED || status == TransferStatusUi.FAILED || status == TransferStatusUi.CANCELLED
    val isPreview: Boolean get() = direction == TransferDirectionUi.PREVIEW
    val isUpload: Boolean get() = direction == TransferDirectionUi.UPLOAD
}

/** Files received from another app's share sheet, waiting for the user to pick a destination folder. */
data class PendingShareUi(
    val refs: List<String>,
    val fileNames: List<String>,
    val totalSizeLabel: String,
) {
    val count: Int get() = refs.size
}

/** Shown when some of the names uploaded or pasted already exist in the destination directory. */
data class NameConflictUi(
    val destinationPath: String,
    val conflictingNames: List<String>,
    val totalCount: Int,
    /** Names that clash and one of the two is a directory: they can only be kept side by side. */
    val directoryConflicts: Int,
) {
    val canReplace: Boolean get() = directoryConflicts < conflictingNames.size
}

/** Asked before an upload that weighs [size] when its disk has only [free] left. */
data class NoRoomUi(val destinationPath: String, val size: String, val free: String)

enum class ConflictChoice {
    REPLACE,
    KEEP_BOTH,
    SKIP,
}

/** Confirmation before cancelling multiple transfers or losing substantial progress. */
data class CancelAllConfirmUi(
    val count: Int,
    val bytesDoneLabel: String?,
)

data class TransfersState(
    val items: List<TransferItemUi> = emptyList(),
    val activeCount: Int = 0,
    val pausedCount: Int = 0,
    val finishedCount: Int = 0,
    /** One-line live summary for the strip above the browser (null when idle). */
    val summary: String? = null,
    val summaryProgress: Float? = null,
    /** Structured live telemetry for the Option B Instrument transfer readout. */
    val heroTitle: String? = null,
    val speedLabel: String? = null,
    val etaLabel: String? = null,
    val transferredLabel: String? = null,
    val destinationLabel: String? = null,
    val isWaitingForNetwork: Boolean = false,
    val sheetOpen: Boolean = false,
    val maxConcurrent: Int = 3,
    val pendingShare: PendingShareUi? = null,
    val uploadConflict: NameConflictUi? = null,
    /** What was picked does not fit on the server: go on or leave it. */
    val noRoom: NoRoomUi? = null,
    val cancelAllConfirm: CancelAllConfirmUi? = null,
    val isPlanningUpload: Boolean = false,
) {
    val hasAnyTransfer: Boolean get() = items.isNotEmpty()
}

sealed interface TransfersIntent {
    data object OpenSheet : TransfersIntent
    data object DismissSheet : TransfersIntent

    data class Pause(val transferId: String) : TransfersIntent
    data class Resume(val transferId: String) : TransfersIntent
    data class Retry(val transferId: String) : TransfersIntent
    data class Cancel(val transferId: String) : TransfersIntent
    data object PauseAll : TransfersIntent
    data object ResumeAll : TransfersIntent
    /** Asks first when there is something to lose. */
    data object CancelAll : TransfersIntent
    data object ConfirmCancelAll : TransfersIntent
    data object DismissCancelAll : TransfersIntent
    data object ClearFinished : TransfersIntent

    /** Removes one finished (completed / failed / cancelled) row from the queue. */
    data class Dismiss(val transferId: String) : TransfersIntent

    /** Opens a completed download locally or jumps to a completed upload's folder. */
    data class OpenFinished(val transferId: String) : TransfersIntent

    /** Shares a completed local download through Android's share sheet. */
    data class ShareFinished(val transferId: String) : TransfersIntent

    /** Files picked with the system document picker, uploaded to [destinationPath]. */
    data class UploadFiles(val hostId: String, val destinationPath: String, val refs: List<String>) : TransfersIntent

    /** «Subir carpeta»: the phone folder [folderRef] (a SAF tree), whole, into [destinationPath]. */
    data class UploadFolder(val hostId: String, val destinationPath: String, val folderRef: String) : TransfersIntent

    /**
     * Files shared from another app: kept until the user chooses where to upload them. [refused]:
     * how many more came that Portus must not read.
     */
    data class StageSharedFiles(val refs: List<String>, val refused: Int = 0) : TransfersIntent

    /** A text or link shared from another app: it waits like a file, and is uploaded as a `.txt`. */
    data class StageSharedText(val subject: String?, val text: String) : TransfersIntent
    data class UploadStagedHere(val hostId: String, val destinationPath: String) : TransfersIntent
    data object DiscardStagedFiles : TransfersIntent

    data class ResolveConflicts(val choice: ConflictChoice) : TransfersIntent
    data object DismissConflicts : TransfersIntent

    /** The answers to [TransfersState.noRoom]. */
    data object UploadAnyway : TransfersIntent
    data object DismissNoRoom : TransfersIntent
}

sealed interface TransfersEffect {
    data class ShowMessage(val message: UiMessage) : TransfersEffect
    data class OpenLocalFile(val absolutePath: String, val fileName: String, val mimeType: String) : TransfersEffect
    data class ShareLocalFile(val absolutePath: String, val fileName: String, val mimeType: String) : TransfersEffect
    data class OpenRemoteFolder(val hostId: String, val folderPath: String) : TransfersEffect
}
