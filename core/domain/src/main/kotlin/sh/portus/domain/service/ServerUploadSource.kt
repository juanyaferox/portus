package sh.portus.domain.service

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostId
import sh.portus.domain.model.LocalFolderEntry
import sh.portus.domain.model.LocalFolderFile
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.UploadSource
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A file of another server as what an upload sends: while [feeding] runs the upload, the file is read
 * from its server in one go and [readAt] hands it over, in order. The reading waits for the sending,
 * so only a couple of MB are ever on the phone, and only in memory.
 */
internal class ServerUploadSource(
    private val coordinator: SessionCoordinator,
    private val hostId: HostId,
    private val path: RemotePath,
) : UploadSource {
    /** Only reading it to the end tells. */
    override val sizeBytes: Long = -1L

    /** Why the last attempt could not read the file; null if it could, whatever became of the upload. */
    var failure: SftpError? = null
        private set

    /** The file as it was when its first byte was read. */
    private var original: RemoteNode? = null

    @Volatile
    private var ahead: ReadAhead? = null

    /** Runs [upload], one attempt to send the file from [startOffset] on, with the file being read meanwhile. */
    suspend fun feeding(
        startOffset: Long,
        isInterrupted: () -> Boolean,
        upload: suspend () -> DomainResult<Long, SftpError>,
    ): DomainResult<Long, SftpError> = coroutineScope {
        val blocks = ReadAhead(startOffset, isInterrupted).also { ahead = it }
        val reading = launch { blocks.end(read(blocks).errorOrNull()) }
        val uploaded = try {
            upload()
        } finally {
            blocks.close()
        }
        reading.join()
        failure = blocks.failure
        failure?.let { DomainResult.err(it) } ?: uploaded
    }

    /** The coordinator runs the block again if the link drops, so it goes on from what [blocks] already got. */
    private suspend fun read(blocks: ReadAhead): DomainResult<Unit, SftpError> =
        coordinator.withActiveSession(hostId) { session ->
            val ops = session.transferOps
                ?: return@withActiveSession DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
            val changed = DomainResult.err(SftpError.Failed(FailureReason.REMOTE_FILE_CHANGED, path.name))
            val now = when (val st = session.stat(path)) {
                is DomainResult.Failure -> return@withActiveSession st
                is DomainResult.Success -> st.value
            }
            // The two halves have to be of the same file.
            val before = original.takeIf { blocks.position > 0L } ?: now.also { original = it }
            if (now.sizeBytes != before.sizeBytes || now.modifiedAtEpochMillis != before.modifiedAtEpochMillis) {
                return@withActiveSession changed
            }
            when (val done = ops.downloadTo(path, blocks, isCancelled = { blocks.isClosed }, startOffset = blocks.position)) {
                is DomainResult.Failure -> done
                is DomainResult.Success -> if (now is RemoteNode.File && blocks.position < now.sizeBytes) changed else DomainResult.ok(Unit)
            }
        }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(ahead) { "Nothing is being read" }.read(buffer, offset, length)
}

/** What was read and is still to be sent: [write] waits while it is full, [read] while it is empty. */
private class ReadAhead(start: Long, private val isInterrupted: () -> Boolean) : OutputStream() {
    private val blocks = ArrayBlockingQueue<ByteArray>(MAX_BLOCKS)
    private var current = ByteArray(0)
    private var taken = 0

    /** The byte of the file that the next [write] brings. */
    @Volatile
    var position: Long = start
        private set

    /** Nobody will [read] any more: what is still written is thrown away. */
    @Volatile
    var isClosed = false
        private set

    @Volatile
    var failure: SftpError? = null
        private set

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        put(b.copyOfRange(off, off + len))
        position += len
    }

    /** No more is coming: the file ended or, with [error], could not be read. */
    fun end(error: SftpError?) {
        if (isClosed) return
        failure = error
        put(END)
    }

    override fun close() {
        isClosed = true
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        while (taken == current.size) {
            if (current === END) return if (failure == null) -1 else throw IOException("The other server failed")
            if (isInterrupted()) throw IOException("Interrupted")
            current = blocks.poll(WAIT_MS, TimeUnit.MILLISECONDS) ?: continue
            taken = 0
        }
        val count = minOf(length, current.size - taken)
        current.copyInto(buffer, offset, taken, taken + count)
        taken += count
        return count
    }

    private fun put(block: ByteArray) {
        while (!isClosed && !blocks.offer(block, WAIT_MS, TimeUnit.MILLISECONDS)) Unit
    }

    private companion object {
        /** Of up to 255 KB each, what a server answers to one request. */
        const val MAX_BLOCKS = 8
        const val WAIT_MS = 50L
        val END = ByteArray(0)
    }
}

/** This failure, of [server]. */
internal fun SftpError.on(server: String): SftpError = if (this is SftpError.Cancelled) this else SftpError.OnServer(server, this)

/** Why the folder of a server could not be walked. */
internal class ServerWalkException(val error: SftpError) : IOException()

/**
 * Walks [root], a folder of a server, as [sh.portus.domain.port.outbound.LocalSourceGateway.walkFolder]
 * does with one of the phone, asking [list] for each folder. As in a folder's `.zip`, links to folders
 * are not followed. A folder inside that can not be read is told to [onUnreadable] and left out.
 */
internal fun walkServerFolder(
    root: RemotePath,
    list: suspend (RemotePath) -> DomainResult<List<RemoteNode>, SftpError>,
    onUnreadable: (SftpError) -> Unit,
): Flow<LocalFolderEntry> = flow {
    val pending = ArrayDeque(listOf(root))
    while (pending.isNotEmpty()) {
        val folder = pending.removeFirst()
        val nodes = when (val listed = list(folder)) {
            is DomainResult.Success -> listed.value
            is DomainResult.Failure -> {
                if (folder == root || !listed.error.isSkippable()) throw ServerWalkException(listed.error)
                onUnreadable(listed.error)
                continue
            }
        }
        for (node in nodes) {
            val relativePath = node.path.value.removePrefix("${root.value}/")
            when {
                node is RemoteNode.Directory -> {
                    emit(LocalFolderEntry.Folder(relativePath))
                    pending += node.path
                }
                node.isNavigableDirectory || (node is RemoteNode.File && node.isSpecial) -> Unit
                else -> {
                    // A listing gives a link's own size, not its file's.
                    val size = if (node is RemoteNode.File) node.sizeBytes else -1L
                    emit(LocalFolderEntry.File(LocalFolderFile(node.path.value, relativePath, size)))
                }
            }
        }
    }
}
