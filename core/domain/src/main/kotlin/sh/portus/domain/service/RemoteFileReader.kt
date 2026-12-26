package sh.portus.domain.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError

/**
 * A file of a server, [sizeBytes] long, for a reader that asks for a little at a time and anywhere in
 * it, as another app does. Each request to the server costs a wait, so it brings a big block; one read
 * in order gets the next block, twice as big, before it needs it.
 */
class RemoteFileReader(
    val sizeBytes: Long,
    scope: CoroutineScope,
    private val fetch: suspend (offset: Long, length: Int) -> DomainResult<ByteArray, SftpError>,
) {
    private class Block(val start: Long, val length: Int, val bytes: Deferred<DomainResult<ByteArray, SftpError>>) {
        val end: Long get() = start + length
        operator fun contains(position: Long): Boolean = position in start until end
    }

    private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
    private val turn = Mutex()

    /** The last ones used or asked for, the newest at the end. */
    private val blocks = ArrayDeque<Block>()

    /** Fills [buffer] with up to [length] bytes from [position]; hands back how many, fewer only at the end of the file. */
    suspend fun readAt(position: Long, buffer: ByteArray, length: Int): DomainResult<Int, SftpError> = turn.withLock {
        var done = 0
        while (done < length && position + done < sizeBytes) {
            val at = position + done
            val block = blocks.firstOrNull { at in it }?.also(::keep) ?: ask(at, FIRST_BYTES)
            if (at >= block.start + block.length / 2) askAfter(block)
            val bytes = when (val fetched = block.bytes.await()) {
                is DomainResult.Failure -> {
                    blocks.remove(block)
                    return fetched
                }
                is DomainResult.Success -> fetched.value
            }
            val from = (at - block.start).toInt()
            if (from >= bytes.size) return DomainResult.err(SftpError.Failed(FailureReason.REMOTE_FILE_CHANGED))
            val count = minOf(bytes.size - from, length - done)
            bytes.copyInto(buffer, done, from, from + count)
            done += count
        }
        DomainResult.ok(done)
    }

    fun close() = scope.cancel()

    private fun keep(block: Block) {
        blocks.remove(block)
        blocks += block
    }

    private fun askAfter(block: Block) {
        if (block.end < sizeBytes && blocks.none { block.end in it }) ask(block.end, minOf(block.length * 2, MOST_BYTES))
    }

    private fun ask(start: Long, length: Int): Block {
        val wanted = minOf(length.toLong(), sizeBytes - start).toInt()
        val block = Block(start, wanted, scope.async { fetch(start, wanted) })
        blocks += block
        if (blocks.size > MOST_BLOCKS) blocks.removeFirst().bytes.cancel()
        return block
    }

    private companion object {
        const val FIRST_BYTES = 256 * 1024
        const val MOST_BYTES = 2 * 1024 * 1024

        /** What is being read, what follows, and what came before for a reader that goes back a little. */
        const val MOST_BLOCKS = 3
    }
}
