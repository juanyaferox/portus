package sh.portus.presentation.transfers

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import sh.portus.domain.model.FolderFiles
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.toUiMessage

/** A download at least this big says it is under way; lighter ones only say when they are done. */
const val BIG_DOWNLOAD_BYTES: Long = 50L * 1024 * 1024

/** A folder's `.zip` that turns up this many files says so too, however little they weigh. */
const val BIG_DOWNLOAD_FILES: Int = 1_000

/**
 * Follows the transfers one action queued (a batch) and speaks once, when the last of them ends,
 * about how it went. Nothing is said when they are queued. A big download also says, while it
 * runs, that it will take a while: a file by its size, a folder's `.zip` as soon as its listing
 * turns out big.
 */
class TransferBatches(private val tasks: StateFlow<List<TransferTask>>, private val scope: CoroutineScope) {

    /** [folderName]: the phone folder of «Subir carpeta», told as one thing. */
    fun followUploads(
        ids: List<TransferId>,
        destination: String,
        folderName: String? = null,
        skipped: Int = 0,
        say: suspend (UiMessage) -> Unit,
    ) = follow(ids, underway = null, say = say) { batch ->
        finished(batch, isUpload = true, destination = destination, folderName = folderName, skipped = skipped)
    }

    fun followDownloads(ids: List<TransferId>, destination: String, say: suspend (UiMessage) -> Unit) =
        follow(ids, underway = { batch -> underway(batch, destination) }, say = say) { batch ->
            finished(batch, isUpload = false, destination = destination, folderName = null, skipped = 0)
        }

    private fun follow(
        ids: List<TransferId>,
        underway: ((List<TransferTask>) -> UiMessage?)?,
        say: suspend (UiMessage) -> Unit,
        finished: (List<TransferTask>) -> UiMessage?,
    ) {
        if (ids.isEmpty()) return
        val wanted = ids.toSet()
        scope.launch {
            var toldUnderway = false
            // Transfers that leave the list (cleared) are no longer waited for.
            val last = tasks.map { all -> all.filter { it.id in wanted } }.first { batch ->
                val over = batch.all { it.isFinished }
                if (!over && !toldUnderway && underway != null) {
                    underway(batch)?.let {
                        toldUnderway = true
                        say(it)
                    }
                }
                over
            }
            finished(last)?.let { say(it) }
        }
    }

    private fun underway(batch: List<TransferTask>, destination: String): UiMessage? {
        var bytes = 0L
        var listed = 0
        for (task in batch) {
            when (val state = task.state) {
                is TransferState.Preparing -> {
                    bytes += state.bytesFound
                    listed += state.itemsFound
                }
                else -> bytes += task.bytesTotal.coerceAtLeast(0L)
            }
        }
        if (bytes < BIG_DOWNLOAD_BYTES && listed < BIG_DOWNLOAD_FILES) return null
        val single = batch.singleOrNull()
        return UiMessage.DownloadUnderway(
            name = single?.let { if (it.isArchive) it.remotePath.name else it.fileName },
            isFolder = single?.isArchive == true,
            files = batch.count { !it.isArchive },
            folders = batch.count { it.isArchive },
            destination = destination,
        )
    }

    private fun finished(
        batch: List<TransferTask>,
        isUpload: Boolean,
        destination: String,
        folderName: String?,
        skipped: Int,
    ): UiMessage? {
        val counted = batch.filter { it.state !is TransferState.Cancelled }
        val isCopy = batch.any { it.origin != null }
        val folderTask = counted.singleOrNull()?.takeIf { it.isFolderUpload }
        if (folderTask != null) {
            val ff = folderTask.folderFiles ?: FolderFiles()
            val name = folderName ?: folderTask.fileName
            return when (val s = folderTask.state) {
                is TransferState.Completed -> if (ff.done == 0) {
                    UiMessage.FolderCreated(name)
                } else {
                    UiMessage.TransfersFinished(
                        isUpload = true,
                        done = ff.done,
                        failed = 0,
                        destination = destination,
                        name = name,
                        isFolder = true,
                        isCopy = isCopy,
                    )
                }
                is TransferState.Failed -> if (ff.done == 0 && ff.failed == 0) {
                    s.error.toUiMessage()
                } else {
                    UiMessage.TransfersFinished(
                        isUpload = true,
                        done = ff.done,
                        failed = ff.failed.coerceAtLeast(1),
                        destination = destination,
                        name = name,
                        isFolder = true,
                        isCopy = isCopy,
                    )
                }
                else -> null
            }
        }
        val done = counted.count { it.state is TransferState.Completed }
        val failures = counted.mapNotNull { (it.state as? TransferState.Failed)?.error }
        if (done == 0 && failures.isEmpty()) return null
        // One thing that failed: its own words say why.
        if (folderName == null && done == 0 && failures.size == 1) return failures.single().toUiMessage()
        return UiMessage.TransfersFinished(
            isUpload = isUpload,
            done = done,
            failed = failures.size,
            destination = destination,
            name = folderName ?: counted.singleOrNull()?.fileName,
            isFolder = folderName != null,
            skipped = skipped,
            isCopy = isCopy,
        )
    }
}
