package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.outbound.SmallFile
import sh.portus.domain.port.outbound.SmallUpload
import java.util.concurrent.atomic.AtomicLong

/**
 * Whole small files, many in the round trips of one. It explains nothing: a file it leaves out goes by
 * itself through [FastSftpDownloader] or [FastSftpUploader], which know how to say what is wrong.
 */
internal class SmallFileTransfers(
    private val primarySession: Session,
    private val sessionPool: TransferSessionPool,
) {
    suspend fun read(files: List<SmallFile>, isCancelled: () -> Boolean): Map<RemotePath, ByteArray> =
        atOnce(isCancelled) {
            val opened = files.withHandles(ask(files.map { SftpRequest.openFile(it.path, FastSftpDownloader.SSH_FXF_READ) }))
            val answers = ask(opened.flatMap { (file, handle) -> readsOf(file, handle) + SftpRequest.close(handle) }).iterator()
            buildMap {
                for ((file, _) in opened) {
                    val contents = ByteArray(file.sizeBytes)
                    var isWhole = true
                    for (start in contents.indices step READ_BYTES) {
                        val piece = answers.next().data()
                        if (piece?.size == minOf(READ_BYTES, contents.size - start)) piece.copyInto(contents, start) else isWhole = false
                    }
                    // One that grew, or that says it is empty and is not (/proc), goes on after its size.
                    if (!answers.next().isEnd) isWhole = false
                    answers.next() // Its close.
                    if (isWhole) put(file.path, contents)
                }
            }
        } ?: emptyMap()

    private fun readsOf(file: SmallFile, handle: ByteArray): List<SftpRequest> =
        (0 until file.sizeBytes step READ_BYTES).map { SftpRequest.read(handle, it.toLong(), minOf(READ_BYTES, file.sizeBytes - it)) } +
            SftpRequest.read(handle, file.sizeBytes.toLong(), 1)

    suspend fun write(files: List<SmallUpload>, isCancelled: () -> Boolean): Set<RemotePath> {
        var placed = emptySet<RemotePath>()
        try {
            placed = place(files, isCancelled)
            return placed
        } finally {
            val left = files.filter { it.destination !in placed }
            // Also when its coroutine is cancelled, which is what cancelling an upload does.
            if (left.isNotEmpty()) withContext(NonCancellable) {
                atOnce(isCancelled = { false }, CLEANUP_MILLIS) { ask(left.map { SftpRequest.remove(it.temporary) }) }
            }
        }
    }

    private suspend fun place(files: List<SmallUpload>, isCancelled: () -> Boolean): Set<RemotePath> =
        atOnce(isCancelled) {
            val flags = FastSftpDownloader.SSH_FXF_WRITE or FastSftpDownloader.SSH_FXF_CREAT or FastSftpDownloader.SSH_FXF_TRUNC
            val opened = files.withHandles(ask(files.map { SftpRequest.openFile(it.temporary, flags) }))
            val answers = ask(opened.flatMap { (file, handle) -> file.requestsTo(handle) }).iterator()
            val whole = opened.map { it.first }.filter { file ->
                val isWritten = answers.next().isOk
                // A server that refuses the date still has the whole file.
                if (sftpSecondsOf(file.modifiedAtEpochMillis) != null) answers.next()
                answers.next().isOk && isWritten
            }
            // SFTP's own rename, not OpenSSH's: it refuses a name that is taken.
            val renamed = ask(whole.map { SftpRequest.rename(it.temporary, it.destination) })
            whole.filterIndexed { index, _ -> renamed[index].isOk }.mapTo(HashSet()) { it.destination }
        } ?: emptySet()

    private fun SmallUpload.requestsTo(handle: ByteArray): List<SftpRequest> = listOfNotNull(
        SftpRequest.write(handle, contents),
        sftpSecondsOf(modifiedAtEpochMillis)?.let { SftpRequest.setDates(handle, it) },
        SftpRequest.close(handle),
    )

    private fun <T> List<T>.withHandles(answers: List<SftpReply>): List<Pair<T, ByteArray>> =
        zip(answers).mapNotNull { (file, answer) -> answer.handle()?.let { file to it } }

    /** What [block] gets from a channel of its own; null when it was cancelled, the server kept silent or anything failed. */
    private suspend fun <T> atOnce(
        isCancelled: () -> Boolean,
        silenceMillis: Int = FastSftpDownloader.CHANNEL_CONNECT_TIMEOUT_MS,
        block: SftpBatch.() -> T,
    ): T? = withContext(Dispatchers.IO) {
        val pooled = sessionPool.acquireOrNull()
        var isLinkGood = false
        try {
            val lastSign = AtomicLong(System.nanoTime())
            fun isSilent() = System.nanoTime() - lastSign.get() > silenceMillis * 1_000_000L
            val batch = SftpBatch(pooled?.session ?: primarySession, onProgress = { lastSign.set(System.nanoTime()) })
            try {
                cuttable(givesUp = { isCancelled() || isSilent() }, cut = batch::close) {
                    batch.open(silenceMillis)
                    batch.block()
                }.also { isLinkGood = true }
            } finally {
                if (isCancelled()) isLinkGood = true
                batch.close()
            }
        } catch (_: Exception) {
            // Cutting it short makes it fail with whatever closing its channel broke.
            currentCoroutineContext().ensureActive()
            null
        } finally {
            pooled?.let { if (isLinkGood && it.isConnected) sessionPool.release(it) else sessionPool.discard(it) }
        }
    }

    private companion object {
        /** What every server gives in one answer. */
        const val READ_BYTES = 32 * 1024

        /** Whoever cancelled is waiting: a stuck server keeps its temporary files. */
        const val CLEANUP_MILLIS = 3_000
    }
}
