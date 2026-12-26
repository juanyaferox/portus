package sh.portus.domain.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import sh.portus.domain.model.ByteRangeSet
import sh.portus.domain.model.LocalFolderEntry
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.isUnanswered
import sh.portus.domain.port.outbound.RandomAccessSink
import java.io.OutputStream
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Automatic retry rules for transfers interrupted by transient network failures.
 * Delays grow exponentially (1 s, 2 s, 4 s ... capped) and the wait is extended while the
 * device is offline, so a Wi-Fi -> mobile switch or a VPN reconnect does not lose progress.
 */
data class RetryPolicy(
    val maxRetries: Int = 8,
    val baseDelayMillis: Long = 1_000L,
    val maxDelayMillis: Long = 30_000L,
    val maxOfflineWaitMillis: Long = 10L * 60_000L,
    val networkSettleMillis: Long = 750L,
) {
    /** Delay before retry number [retryNumber] (1-based). */
    fun delayForRetry(retryNumber: Int): Long {
        val shift = (retryNumber - 1).coerceIn(0, 16)
        return (baseDelayMillis shl shift).coerceAtMost(maxDelayMillis)
    }

    fun isRetryable(error: SftpError): Boolean = error.isUnanswered
}

/**
 * Fair (FIFO) counting semaphore whose limit can change at runtime, so the
 * "simultaneous transfers" preference applies immediately to queued work.
 */
internal class AdjustablePermits(initialLimit: Int) {
    private val lock = Any()
    private var limit = initialLimit.coerceAtLeast(1)
    private var used = 0
    private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

    suspend fun acquire() {
        val waiter: CompletableDeferred<Unit>
        synchronized(lock) {
            if (used < limit && waiters.isEmpty()) {
                used++
                return
            }
            waiter = CompletableDeferred()
            waiters.addLast(waiter)
        }
        try {
            waiter.await()
        } catch (ce: CancellationException) {
            synchronized(lock) {
                if (!waiters.remove(waiter)) {
                    // The permit was granted while we were being cancelled: hand it back.
                    used--
                    dispatchLocked()
                }
            }
            throw ce
        }
    }

    fun release() {
        synchronized(lock) {
            used = (used - 1).coerceAtLeast(0)
            dispatchLocked()
        }
    }

    fun setLimit(newLimit: Int) {
        synchronized(lock) {
            limit = newLimit.coerceAtLeast(1)
            dispatchLocked()
        }
    }

    val inUse: Int get() = synchronized(lock) { used }

    val limitValue: Int get() = synchronized(lock) { limit }

    private fun dispatchLocked() {
        while (used < limit && waiters.isNotEmpty()) {
            val next = waiters.removeFirst()
            used++
            next.complete(Unit)
        }
    }
}

/** Bounds how many small files go together, all of them in memory at once. */
internal class SmallFilesRoom {
    private var files = 0
    private var bytes = 0L

    /** Whether a file of [sizeBytes] (negative: unknown) fits in as well; if it does, it is counted. */
    fun takes(sizeBytes: Long): Boolean {
        if (sizeBytes !in 0L..MAX_FILE_BYTES || files == MAX_FILES || bytes + sizeBytes > MAX_TOTAL_BYTES) return false
        files++
        bytes += sizeBytes
        return true
    }

    companion object {
        /** Past this, a file takes longer to arrive than to be asked for by itself. */
        const val MAX_FILE_BYTES = 128L * 1024
        const val MAX_FILES = 64
        const val MAX_TOTAL_BYTES = 1024L * 1024
    }
}

/** What the walk of a phone folder has [found], shared out among the workers that upload it. */
internal class FolderWorkQueue(private val found: ReceiveChannel<LocalFolderEntry>) {
    private val turn = Mutex()
    private var held: LocalFolderEntry? = null
    private val alone = ConcurrentLinkedQueue<LocalFolderEntry>()

    /**
     * The next entry, or several small files together if they are waiting already: it never waits for the
     * walk to fill a batch. Null when nothing is left.
     */
    suspend fun next(): List<LocalFolderEntry>? = nextAlone() ?: nextFound() ?: nextAlone()

    /** Has [entries] taken again, one by one. */
    fun sendAlone(entries: List<LocalFolderEntry>) {
        alone += entries
    }

    private fun nextAlone() = alone.poll()?.let(::listOf)

    private suspend fun nextFound(): List<LocalFolderEntry>? = turn.withLock {
        var entry = held ?: found.receiveCatching().getOrNull() ?: return null
        held = null
        val batch = arrayListOf(entry)
        val room = SmallFilesRoom()
        while (entry is LocalFolderEntry.File && room.takes(entry.file.sizeBytes)) {
            if (entry !== batch.last()) batch += entry
            entry = found.tryReceive().getOrNull() ?: return batch
        }
        if (entry !== batch.last()) held = entry
        return batch
    }
}

/** Tracks whether one transfer currently holds a concurrency permit. */
internal class PermitLease(
    private val permits: AdjustablePermits,
    private val enabled: Boolean,
) {
    @Volatile
    private var held = false

    suspend fun acquire() {
        if (!enabled || held) return
        permits.acquire()
        held = true
    }

    fun release() {
        if (!enabled || !held) return
        held = false
        permits.release()
    }
}

/**
 * Sliding-window (1.5 s) throughput tracker. Each attempt starts a fresh window so the speed
 * shown after a resume is not inflated by bytes persisted in previous attempts.
 */
internal class TransferProgressTracker(
    private val throttleMs: Long,
    private val onEmit: (TransferState.Running) -> Unit,
) {
    private val windowNanos = 1_500_000_000L
    private val sampleTimes = ArrayDeque<Long>()
    private val sampleBytes = ArrayDeque<Long>()
    private var lastEmitAtNanos = 0L
    private var maxBytesSeen = 0L
    private var lastKnownTotal = -1L

    @Synchronized
    fun startAttempt(baseBytes: Long, knownTotal: Long) {
        sampleTimes.clear()
        sampleBytes.clear()
        lastEmitAtNanos = 0L
        maxBytesSeen = baseBytes.coerceAtLeast(0L)
        if (knownTotal > 0L) lastKnownTotal = knownTotal
    }

    @Synchronized
    fun currentBytes(): Long = maxBytesSeen

    @Synchronized
    fun currentTotal(): Long = lastKnownTotal

    @Synchronized
    fun onProgress(transferred: Long, total: Long) {
        val bytes = maxOf(maxBytesSeen, transferred)
        maxBytesSeen = bytes
        if (total > 0L) lastKnownTotal = total
        val effectiveTotal = lastKnownTotal

        val now = System.nanoTime()
        val elapsedSinceLastMs = (now - lastEmitAtNanos) / 1_000_000L
        val isFinal = effectiveTotal > 0L && bytes >= effectiveTotal
        if (lastEmitAtNanos != 0L && elapsedSinceLastMs < throttleMs && !isFinal) return
        lastEmitAtNanos = now

        sampleTimes.addLast(now)
        sampleBytes.addLast(bytes)
        while (sampleTimes.size > 2 && now - sampleTimes.first() > windowNanos) {
            sampleTimes.removeFirst()
            sampleBytes.removeFirst()
        }

        val bps = if (sampleTimes.size >= 2) {
            val dt = (sampleTimes.last() - sampleTimes.first()).coerceAtLeast(1_000_000L)
            val db = (sampleBytes.last() - sampleBytes.first()).coerceAtLeast(0L)
            ((db * 1_000_000_000.0) / dt).toLong()
        } else {
            0L
        }

        onEmit(
            TransferState.Running(
                bytesTransferred = bytes,
                totalBytes = effectiveTotal.coerceAtLeast(0L),
                bytesPerSecond = bps.coerceAtLeast(0L),
            ),
        )
    }
}

/**
 * Records every successfully persisted span so an interrupted parallel download
 * can resume by requesting only the missing bytes.
 */
internal class TrackingRandomAccessSink(
    private val delegate: RandomAccessSink,
    private val persisted: ByteRangeSet,
) : RandomAccessSink {
    override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) {
        delegate.writeAt(fileOffset, data, dataOffset, length)
        persisted.add(fileOffset, length.toLong())
    }

    override fun flush() = delegate.flush()
}

internal class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
    @Volatile
    var count: Long = 0L
        private set

    override fun write(b: Int) {
        delegate.write(b)
        count += 1
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        delegate.write(b, off, len)
        count += len
    }

    override fun flush() = delegate.flush()
}
