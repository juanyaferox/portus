package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.ChannelSubsystem
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.portus.domain.model.ByteRangeSet
import sh.portus.domain.model.ByteSpan
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.localSaveReason
import sh.portus.domain.port.outbound.RandomAccessSink
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.TreeMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/**
 * Tuned SocketFactory for JSch:
 * - Sets SO_RCVBUF/SO_SNDBUF BEFORE socket.connect() so Linux/Android negotiates RFC 7323
 *   TCP Window Scaling properly in the initial SYN packet for high-BDP Wi-Fi/VPN links.
 * - Enforces [connectTimeoutMs] directly on socket.connect().
 * - Disables Nagle (TCP_NODELAY) for low-latency SFTP pipelining.
 * - Wraps socket streams in large buffered streams to slash per-packet JNI recv/send syscalls.
 *   (Safe with JSch because com.jcraft.jsch.IO.put() always flushes every packet.)
 * - Can close the socket, and tell how long a write has been stuck, from any thread (see [SshLink]).
 */
internal class PortusSocketFactory(
    private val connectTimeoutMs: Int,
) : SocketFactory {
    @Volatile
    private var open: Socket? = null

    @Volatile
    private var lastRead = System.nanoTime()

    /** When the write now waiting for the network began; 0 while none does. */
    @Volatile
    private var writingSince = 0L

    override fun createSocket(host: String, port: Int): Socket {
        return Socket().apply {
            open = this
            tcpNoDelay = true
            runCatching { receiveBufferSize = TCP_RECV_BUFFER_BYTES }
            runCatching { sendBufferSize = TCP_SEND_BUFFER_BYTES }
            connect(InetSocketAddress(host, port), connectTimeoutMs.coerceAtLeast(1000))
        }
    }

    override fun getInputStream(socket: Socket): InputStream =
        BufferedInputStream(
            object : FilterInputStream(socket.getInputStream()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) lastRead = System.nanoTime() }
            },
            STREAM_RECV_BUFFER_BYTES,
        )

    override fun getOutputStream(socket: Socket): OutputStream =
        BufferedOutputStream(
            object : FilterOutputStream(socket.getOutputStream()) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    writingSince = System.nanoTime()
                    try {
                        out.write(b, off, len)
                    } finally {
                        writingSince = 0L
                    }
                }
            },
            STREAM_SEND_BUFFER_BYTES,
        )

    /** How long a write has been waiting with nothing arriving meanwhile. */
    fun stuckMillis(): Long {
        val since = writingSince
        if (since == 0L) return 0L
        val now = System.nanoTime()
        return minOf(now - since, now - lastRead) / 1_000_000L
    }

    fun close() {
        runCatching { open?.close() }
    }

    companion object {
        private const val TCP_RECV_BUFFER_BYTES = 4 * 1024 * 1024
        private const val TCP_SEND_BUFFER_BYTES = 1 * 1024 * 1024
        private const val STREAM_RECV_BUFFER_BYTES = 256 * 1024
        private const val STREAM_SEND_BUFFER_BYTES = 64 * 1024
    }
}

/**
 * Bounded pool of warm, host-key-pinned SSH sessions dedicated to bulk SFTP transfers.
 * Keeps directory browsing responsive and eliminates repeated SSH handshakes across downloads.
 *
 * - Limits simultaneous SSH handshakes ([maxConcurrentOpens]) so `MaxStartups` / `ufw limit`
 *   servers do not drop a burst of connections.
 * - Once the server rejects a connection, asks for no more than the most that had worked at the same time.
 * - Closes idle pooled connections after [idleTimeoutMillis] of inactivity.
 */
internal class TransferSessionPool(
    private val maxPooled: Int = DEFAULT_MAX_POOLED,
    private val maxConcurrentOpens: Int = DEFAULT_MAX_CONCURRENT_OPENS,
    private val idleTimeoutMillis: Long = DEFAULT_IDLE_TIMEOUT_MILLIS,
    private val scope: CoroutineScope? = null,
    private val nowNanos: () -> Long = System::nanoTime,
    private val opener: () -> SshLink,
) {
    private class IdleEntry(val link: SshLink, val idleSinceNanos: Long)

    private val lock = Any()
    private val idle = ArrayDeque<IdleEntry>()
    private val inUse = LinkedHashSet<SshLink>()
    private val openPermits = Semaphore(maxConcurrentOpens.coerceAtLeast(1), true)
    private var inFlightOpens = 0

    /** The most connections open at once so far, and how many to ask for: all that is wanted until one is rejected. */
    private var mostOpen = 0
    private var cap = Int.MAX_VALUE
    private var sweeper: Job? = null

    @Volatile
    private var closed = false

    fun acquireOrNull(): SshLink? {
        if (closed) return null
        val stale = ArrayList<SshLink>()
        val fastHit: SshLink?
        var atCap = false
        synchronized(lock) {
            if (closed) return null
            fastHit = popValidIdleLocked(stale)
            if (fastHit == null && inUse.size + idle.size + inFlightOpens >= cap) {
                atCap = true
            }
        }
        stale.forEach { it.cut() }
        if (fastHit != null) return fastHit
        if (atCap) return null

        try {
            openPermits.acquire()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        }

        var reserved = false
        try {
            val staleAfterWait = ArrayList<SshLink>()
            var reused: SshLink? = null
            var skipOpen = false
            synchronized(lock) {
                if (closed) {
                    skipOpen = true
                } else {
                    reused = popValidIdleLocked(staleAfterWait)
                    if (reused == null) {
                        if (inUse.size + idle.size + inFlightOpens >= cap) {
                            skipOpen = true
                        } else {
                            inFlightOpens++
                            reserved = true
                        }
                    }
                }
            }
            staleAfterWait.forEach { it.cut() }
            if (reused != null) return reused
            if (skipOpen) return null

            val opened = runCatching { opener() }.getOrNull()
            if (opened == null) {
                synchronized(lock) {
                    inFlightOpens--
                    reserved = false
                    if (mostOpen > 0) cap = mostOpen
                }
                return null
            }
            var shouldCut = false
            synchronized(lock) {
                inFlightOpens--
                reserved = false
                if (closed) {
                    shouldCut = true
                } else {
                    inUse.add(opened)
                    mostOpen = maxOf(mostOpen, inUse.size + idle.size)
                    cap = maxOf(cap, mostOpen)
                }
            }
            if (shouldCut) {
                opened.cut()
                return null
            }
            return opened
        } finally {
            if (reserved) {
                synchronized(lock) { inFlightOpens-- }
            }
            openPermits.release()
        }
    }

    fun release(link: SshLink) {
        var shouldDisconnect = false
        synchronized(lock) {
            inUse.remove(link)
            if (closed || !link.isConnected || idle.size >= maxPooled || idleTimeoutMillis <= 0L) {
                shouldDisconnect = true
            } else {
                idle.addLast(IdleEntry(link, nowNanos()))
                ensureSweeperLocked()
            }
        }
        if (shouldDisconnect) {
            link.cut()
        }
    }

    fun discard(link: SshLink) {
        synchronized(lock) {
            inUse.remove(link)
        }
        link.cut()
    }

    fun close() {
        val toClose = ArrayList<SshLink>()
        val jobToCancel: Job?
        synchronized(lock) {
            if (closed) return
            closed = true
            jobToCancel = sweeper
            sweeper = null
            idle.forEach { toClose.add(it.link) }
            toClose.addAll(inUse)
            idle.clear()
            inUse.clear()
        }
        jobToCancel?.cancel()
        toClose.forEach { it.cut() }
    }

    private fun popValidIdleLocked(staleOut: MutableList<SshLink>): SshLink? {
        val now = nowNanos()
        while (idle.isNotEmpty()) {
            val entry = idle.removeFirst()
            val expired = idleTimeoutMillis > 0L && (now - entry.idleSinceNanos) >= idleTimeoutMillis * 1_000_000L
            if (!expired && entry.link.isConnected) {
                inUse.add(entry.link)
                return entry.link
            }
            staleOut.add(entry.link)
        }
        return null
    }

    private fun ensureSweeperLocked() {
        val sweepScope = scope ?: return
        if (closed || idleTimeoutMillis <= 0L || sweeper?.isActive == true) return
        sweeper = sweepScope.launch {
            while (true) {
                val waitMs = synchronized(lock) {
                    if (closed || idle.isEmpty()) {
                        sweeper = null
                        return@launch
                    }
                    val elapsedMs = (nowNanos() - idle.first().idleSinceNanos) / 1_000_000L
                    (idleTimeoutMillis - elapsedMs).coerceAtLeast(1L)
                }
                delay(waitMs)
                val expired = ArrayList<SshLink>()
                var done = false
                synchronized(lock) {
                    if (closed) {
                        sweeper = null
                        return@launch
                    }
                    val now = nowNanos()
                    while (idle.isNotEmpty()) {
                        val head = idle.first()
                        val elapsedMs = (now - head.idleSinceNanos) / 1_000_000L
                        if (elapsedMs >= idleTimeoutMillis || !head.link.isConnected) {
                            expired.add(idle.removeFirst().link)
                        } else {
                            break
                        }
                    }
                    if (idle.isEmpty()) {
                        sweeper = null
                        done = true
                    }
                }
                expired.forEach { it.cut() }
                if (done) return@launch
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_POOLED = 6
        const val DEFAULT_MAX_CONCURRENT_OPENS = 2
        const val DEFAULT_IDLE_TIMEOUT_MILLIS = 60_000L
    }
}

/**
 * Zero-pipe, high-throughput SFTP v3 pipelined & parallel work-stealing downloader over JSch [ChannelSubsystem].
 *
 * v2 optimizations:
 * 1. Direct `Channel.setOutputStream` in-place SFTP v3 frame parser: completely eliminates JSch's
 *    `PipedOutputStream`/`MyPipedInputStream`, `BufferedInputStream`, `DataInputStream`, and 4 extra
 *    memory copies + ~3,200 monitor wakeups per 100 MB.
 * 2. 255 KB (`261_120` B) initial SFTP READ chunks (matches OpenSSH `sftp-server` native max reply)
 *    with zero-reset adaptive downscaling for servers capped at 63 KB / 32 KB / 16 KB.
 * 3. Batched `SSH_FXP_READ` replenishment (~12 MB in-flight per worker, flushed in coalesced batches
 *    every ~3 MB instead of per-chunk, cutting upstream Wi-Fi/VPN TX packets by ~48x).
 * 4. Decoupled single-thread [AsyncDiskWriter] with reusable 1 MB pooled blocks (16 MB RAM cap):
 *    prevents Android MediaStore FUSE IPC & multi-thread VFS `inode_lock` contention from stalling SSH RX.
 * 5. Adaptive 1 / 2 / 4 / 6 parallel SSH connections with lock-free 4 MB work-stealing & automatic failover.
 */
internal class FastSftpDownloader(
    private val primarySession: Session,
    private val sessionPool: TransferSessionPool,
    private val errorMapper: (Throwable, RemotePath?, Boolean) -> SftpError,
    private val telemetry: ((String) -> Unit)? = null,
) {
    /**
     * Pipelined in-order download into [destination].
     * [startOffset]/[maxBytes] turn it into a byte-range read (text previews); [usePool] = false keeps small
     * reads on the already-open primary SSH connection instead of opening a dedicated transfer session.
     * Returns the number of bytes written.
     */
    suspend fun downloadSequential(
        path: RemotePath,
        destination: OutputStream,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
        isCancelled: () -> Boolean,
        startOffset: Long = 0L,
        maxBytes: Long = Long.MAX_VALUE,
        usePool: Boolean = true,
    ): DomainResult<Long, SftpError> = withContext(Dispatchers.IO) {
        if (!primarySession.isConnected) {
            return@withContext DomainResult.err(SftpError.Disconnected("Sesión SSH cerrada"))
        }
        if (isCancelled()) return@withContext DomainResult.err(SftpError.Cancelled)

        val pooledSession = if (usePool) sessionPool.acquireOrNull() else null
        val activeSession = pooledSession?.session ?: primarySession
        val output = LocalFileOutput(destination)
        var rawChannel: DirectSftpChannel? = null
        var sessionBroken = false

        try {
            val reorderLock = Any()
            val reorderBuffer = TreeMap<Long, ByteArray>()
            var nextWriteOffset = startOffset.coerceAtLeast(0L)
            // [nextWriteOffset] for the sender, which must not wait for a lock held while [destination] is slow.
            val handedOver = AtomicLong(nextWriteOffset)
            var eofSeen = false
            val knownSizeRef = AtomicLong(-1L)
            val retries = ConcurrentLinkedDeque<ByteRange>()
            val pending = ConcurrentHashMap<Int, ByteRange>()
            val inFlight = AtomicInteger(0)
            val adaptiveChunkSize = AtomicInteger(INITIAL_CHUNK_SIZE)
            val streamError = AtomicReference<Throwable?>(null)
            val senderThread = AtomicReference<Thread?>(null)
            fun wakeSender() {
                senderThread.get()?.let(LockSupport::unpark)
            }

            var currentReq: ByteRange? = null
            var currentAcc: ByteArray? = null
            var currentAccPos = 0

            val sink = DirectSftpFrameSink(
                onDataStart = { respId, dataLen ->
                    val req = pending.remove(respId)
                    currentReq = req
                    if (req != null && dataLen > 0) {
                        val useful = minOf(dataLen.toLong(), req.length).toInt()
                        currentAcc = ByteArray(useful)
                        currentAccPos = 0
                    } else {
                        currentAcc = null
                        currentAccPos = 0
                    }
                },
                onDataBytes = { buf, off, len ->
                    val acc = currentAcc ?: return@DirectSftpFrameSink
                    val copyLen = minOf(len, acc.size - currentAccPos)
                    if (copyLen > 0) {
                        System.arraycopy(buf, off, acc, currentAccPos, copyLen)
                        currentAccPos += copyLen
                    }
                },
                onDataEnd = {
                    val req = currentReq
                    val acc = currentAcc
                    val got = currentAccPos
                    currentReq = null
                    currentAcc = null
                    currentAccPos = 0

                    if (req != null && acc != null && got > 0) {
                        val known = knownSizeRef.get()
                        synchronized(reorderLock) {
                            if (req.offset == nextWriteOffset) {
                                output.write(acc, 0, got)
                                nextWriteOffset += got
                                while (true) {
                                    val next = reorderBuffer.remove(nextWriteOffset) ?: break
                                    output.write(next)
                                    nextWriteOffset += next.size
                                }
                                handedOver.set(nextWriteOffset)
                                onProgress(nextWriteOffset, if (known > 0L) known else -1L)
                            } else if (req.offset > nextWriteOffset) {
                                reorderBuffer[req.offset] = if (got == acc.size) acc else acc.copyOf(got)
                            }
                        }
                        if (known > 0L && got < req.length) {
                            shrinkChunkSize(adaptiveChunkSize, got)
                            retries.addFirst(ByteRange(req.offset + got, req.length - got))
                        }
                    }
                    val remaining = inFlight.decrementAndGet()
                    val target = computeTargetInFlight(adaptiveChunkSize.get())
                    if (remaining <= replenishThreshold(target) || remaining == 0) {
                        wakeSender()
                    }
                },
                onStatus = { respId, code, msg ->
                    pending.remove(respId)
                    if (code == SSH_FX_EOF) {
                        eofSeen = true
                    } else {
                        streamError.compareAndSet(null, SftpProtocolException(code, msg))
                    }
                    inFlight.decrementAndGet()
                    wakeSender()
                },
                onStreamError = { err ->
                    streamError.compareAndSet(null, err)
                    wakeSender()
                },
                onStreamClosed = {
                    wakeSender()
                },
            )

            rawChannel = DirectSftpChannel.open(activeSession, path.value, sink)
            val fileSize = rawChannel.fstatSize()
            knownSizeRef.set(fileSize)
            onProgress(nextWriteOffset, fileSize.coerceAtLeast(0L))

            val hasKnownPositiveSize = fileSize > 0L
            val cap = if (maxBytes <= 0L || maxBytes > Long.MAX_VALUE - nextWriteOffset) Long.MAX_VALUE else nextWriteOffset + maxBytes
            val endOffset = if (hasKnownPositiveSize) minOf(fileSize, cap) else cap
            var nextReqOffset = nextWriteOffset
            senderThread.set(Thread.currentThread())

            while (currentCoroutineContext().isActive && !isCancelled() && streamError.get() == null) {
                val targetPipeline = if (hasKnownPositiveSize) {
                    computeTargetInFlight(adaptiveChunkSize.get())
                } else {
                    1
                }
                val replenishAt = if (hasKnownPositiveSize) replenishThreshold(targetPipeline) else 0

                if (!eofSeen && (inFlight.get() <= replenishAt || retries.isNotEmpty())) {
                    var sentAny = false
                    while (!eofSeen && inFlight.get() < targetPipeline && !isCancelled() && streamError.get() == null) {
                        val reqRange = when {
                            retries.isNotEmpty() -> retries.pollFirst() ?: continue
                            hasKnownPositiveSize -> {
                                if (nextReqOffset >= endOffset) break
                                // Behind a gap (a server that answers short) all that comes is kept in memory.
                                if (nextReqOffset - handedOver.get() >= TARGET_IN_FLIGHT_BYTES) break
                                val len = minOf(adaptiveChunkSize.get().toLong(), endOffset - nextReqOffset)
                                ByteRange(nextReqOffset, len).also { nextReqOffset += len }
                            }
                            else -> {
                                val pos = synchronized(reorderLock) { nextWriteOffset }
                                if (pos >= endOffset) break
                                ByteRange(pos, minOf(adaptiveChunkSize.get().toLong(), endOffset - pos))
                            }
                        }
                        val id = rawChannel.nextReqId()
                        pending[id] = reqRange
                        inFlight.incrementAndGet()
                        rawChannel.writeReadRequest(id, reqRange.offset, reqRange.length.toInt())
                        sentAny = true
                    }
                    if (sentAny) {
                        rawChannel.flushOut()
                    }
                }

                if (inFlight.get() <= 0) {
                    val moreWork = !eofSeen && (retries.isNotEmpty() || (hasKnownPositiveSize && nextReqOffset < endOffset))
                    if (!moreWork) break
                    continue
                }
                if (sink.isClosed && inFlight.get() > 0) {
                    throw IOException("Canal SFTP cerrado antes de completar la descarga")
                }

                LockSupport.parkNanos(25_000_000L)
            }

            streamError.get()?.let { throw it }
            currentCoroutineContext().ensureActive()

            val finalBytes = synchronized(reorderLock) {
                while (true) {
                    val next = reorderBuffer.remove(nextWriteOffset) ?: break
                    output.write(next)
                    nextWriteOffset += next.size
                }
                nextWriteOffset
            }
            output.flush()

            val wantsWholeFile = maxBytes == Long.MAX_VALUE
            if (isCancelled()) {
                DomainResult.err(SftpError.Cancelled)
            } else if (wantsWholeFile && finalBytes < fileSize) {
                // The server ended the file before its size: cut short, or it shrank meanwhile.
                DomainResult.err(SftpError.Disconnected("Fin de archivo en $finalBytes de $fileSize bytes"))
            } else {
                val finalTotal = if (fileSize > 0L) fileSize else finalBytes
                onProgress(finalBytes, finalTotal)
                DomainResult.ok(finalBytes - startOffset.coerceAtLeast(0L))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SftpProtocolException) {
            DomainResult.err(e.toSftpError(path))
        } catch (t: Throwable) {
            if (isConnectionBreak(t, activeSession)) sessionBroken = true
            DomainResult.err(errorMapper(t, path, isCancelled()))
        } finally {
            rawChannel?.closeQuietly(sendClose = !isCancelled() && !sessionBroken)
            if (pooledSession != null) {
                if (sessionBroken || !pooledSession.isConnected) {
                    sessionPool.discard(pooledSession)
                } else {
                    sessionPool.release(pooledSession)
                }
            }
        }
    }

    /**
     * Parallel work-stealing download with positional writes. Spans in [skip] are already persisted
     * locally (resume) and are never requested again; progress always reports whole-file bytes.
     */
    suspend fun downloadRandomAccess(
        path: RemotePath,
        destination: RandomAccessSink,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
        isCancelled: () -> Boolean,
        skip: List<ByteSpan> = emptyList(),
    ): DomainResult<Long, SftpError> = withContext(Dispatchers.IO) {
        if (!primarySession.isConnected) {
            return@withContext DomainResult.err(SftpError.Disconnected("Sesión SSH cerrada"))
        }
        if (isCancelled()) return@withContext DomainResult.err(SftpError.Cancelled)

        val startedNanos = System.nanoTime()
        var firstPooled = sessionPool.acquireOrNull()
        val firstSession = firstPooled?.session ?: primarySession
        var firstChannel: DirectSftpChannel? = null
        var firstSessionBroken = false

        try {
            val firstSink = WorkerDataDispatcher(isCancelled)
            firstChannel = DirectSftpChannel.open(firstSession, path.value, firstSink.frameSink)
            val fileSize = firstChannel.fstatSize()

            val alreadyHave = ByteRangeSet().apply { skip.forEach { add(it.start, it.length) } }
            val progressBase = if (fileSize > 0L) alreadyHave.coveredBytesWithin(fileSize) else 0L
            val missing = if (fileSize > 0L) alreadyHave.missingWithin(fileSize) else emptyList()
            val bytesNeeded = missing.sumOf { it.length }
            onProgress(progressBase, fileSize.coerceAtLeast(0L))

            if (isCancelled()) return@withContext DomainResult.err(SftpError.Cancelled)
            if (fileSize > 0L && bytesNeeded == 0L) {
                onProgress(fileSize, fileSize)
                return@withContext DomainResult.ok(fileSize)
            }

            // Unknown size or virtual 0-byte file: delegate cleanly to sequential reader.
            if (fileSize <= 0L) {
                firstChannel.closeQuietly(sendClose = true)
                firstChannel = null
                firstPooled?.let {
                    sessionPool.release(it)
                    firstPooled = null
                }
                val seqOut = object : OutputStream() {
                    private var pos = 0L
                    override fun write(b: Int) {
                        val one = byteArrayOf(b.toByte())
                        destination.writeAt(pos, one, 0, 1)
                        pos += 1L
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (len <= 0) return
                        destination.writeAt(pos, b, off, len)
                        pos += len
                    }
                }
                return@withContext downloadSequential(path, seqOut, onProgress, isCancelled)
            }

            val desiredWorkers = when {
                bytesNeeded >= SIX_WORKER_THRESHOLD_BYTES -> 6
                bytesNeeded >= FOUR_WORKER_THRESHOLD_BYTES -> 4
                bytesNeeded >= TWO_WORKER_THRESHOLD_BYTES -> 2
                else -> 1
            }

            val blockSizeBytes = minOf(DISK_BLOCK_BYTES, maxOf(64 * 1024, fileSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
            val diskWriter = AsyncDiskWriter(
                sink = destination,
                blockCapacity = blockSizeBytes,
                maxBlocks = MAX_DISK_BLOCKS,
                isCancelled = isCancelled,
            )

            val blockQueue = WorkBlockQueue(missing, WORK_BLOCK_BYTES)
            val retryQueue = ConcurrentLinkedQueue<ByteRange>()
            val totalReceived = AtomicLong(0L)
            val activeWorkers = AtomicInteger(desiredWorkers)
            val connectedWorkers = AtomicInteger(1)
            val observedChunkSize = AtomicInteger(INITIAL_CHUNK_SIZE)
            val fatalError = AtomicReference<SftpError?>(null)

            coroutineScope {
                val diskJob = async(Dispatchers.IO) {
                    diskWriter.runWriterLoop()
                }

                val workerJobs = (0 until desiredWorkers).map { workerIdx ->
                    async(Dispatchers.IO) {
                        if (workerIdx == 0) {
                            try {
                                runDirectRangeWorker(
                                    channel = firstChannel,
                                    dispatcher = firstSink,
                                    diskWriter = diskWriter,
                                    fileSize = fileSize,
                                    bytesNeeded = bytesNeeded,
                                    progressBase = progressBase,
                                    blockQueue = blockQueue,
                                    retryQueue = retryQueue,
                                    totalReceived = totalReceived,
                                    activeWorkers = activeWorkers,
                                    observedChunkSize = observedChunkSize,
                                    fatalError = fatalError,
                                    onProgress = onProgress,
                                    isCancelled = isCancelled,
                                )
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: SftpProtocolException) {
                                fatalError.compareAndSet(null, e.toSftpError(path))
                            } catch (t: Throwable) {
                                if (isConnectionBreak(t, firstSession)) firstSessionBroken = true
                                if (activeWorkers.get() <= 1 || diskWriter.writeError != null) {
                                    fatalError.compareAndSet(null, errorMapper(t, path, isCancelled()))
                                }
                            } finally {
                                activeWorkers.decrementAndGet()
                            }
                        } else {
                            var extraSession: SshLink? = null
                            var extraChannel: DirectSftpChannel? = null
                            var extraBroken = false
                            try {
                                if (isCancelled() || blockQueue.remaining() < 2) {
                                    return@async
                                }
                                extraSession = sessionPool.acquireOrNull() ?: return@async
                                if (isCancelled() || totalReceived.get() >= bytesNeeded) return@async

                                val workerDispatcher = WorkerDataDispatcher(isCancelled)
                                extraChannel = DirectSftpChannel.open(extraSession.session, path.value, workerDispatcher.frameSink)
                                connectedWorkers.incrementAndGet()

                                runDirectRangeWorker(
                                    channel = extraChannel,
                                    dispatcher = workerDispatcher,
                                    diskWriter = diskWriter,
                                    fileSize = fileSize,
                                    bytesNeeded = bytesNeeded,
                                    progressBase = progressBase,
                                    blockQueue = blockQueue,
                                    retryQueue = retryQueue,
                                    totalReceived = totalReceived,
                                    activeWorkers = activeWorkers,
                                    observedChunkSize = observedChunkSize,
                                    fatalError = fatalError,
                                    onProgress = onProgress,
                                    isCancelled = isCancelled,
                                )
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: SftpProtocolException) {
                                fatalError.compareAndSet(null, e.toSftpError(path))
                            } catch (t: Throwable) {
                                if (extraSession != null && isConnectionBreak(t, extraSession.session)) {
                                    extraBroken = true
                                }
                                if (activeWorkers.get() <= 1 || diskWriter.writeError != null) {
                                    fatalError.compareAndSet(null, errorMapper(t, path, isCancelled()))
                                }
                            } finally {
                                extraChannel?.closeQuietly(sendClose = !isCancelled() && !extraBroken)
                                if (extraSession != null) {
                                    if (extraBroken || !extraSession.isConnected) {
                                        sessionPool.discard(extraSession)
                                    } else {
                                        sessionPool.release(extraSession)
                                    }
                                }
                                activeWorkers.decrementAndGet()
                            }
                        }
                    }
                }

                try {
                    workerJobs.awaitAll()
                } finally {
                    // Also when cancelled: the writer ends only when told to, once no worker needs it.
                    withContext(NonCancellable) { workerJobs.joinAll() }
                    diskWriter.signalFinish()
                }
                diskJob.await()
            }

            val diskErr = diskWriter.writeError ?: runCatching { destination.flush() }.exceptionOrNull()
            if (isCancelled()) {
                return@withContext DomainResult.err(SftpError.Cancelled)
            }
            if (diskErr != null) {
                return@withContext DomainResult.err(SftpError.Failed(diskErr.localSaveReason()))
            }

            val got = totalReceived.get()
            if (got >= bytesNeeded) {
                onProgress(fileSize, fileSize)
                val elapsedMs = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(1L)
                val speedMBs = (bytesNeeded / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
                telemetry?.invoke(
                    "cipher=${firstSession.getConfig("cipher.s2c")} " +
                        "workers=${connectedWorkers.get()}/$desiredWorkers " +
                        "chunk=${observedChunkSize.get()} " +
                        "bytes=$bytesNeeded/$fileSize elapsedMs=$elapsedMs " +
                        "speedMBs=${"%.1f".format(speedMBs)} " +
                        "diskStallMs=${diskWriter.stallNanos.get() / 1_000_000L} " +
                        "diskWriteMs=${diskWriter.writeNanos.get() / 1_000_000L}",
                )
                DomainResult.ok(fileSize)
            } else {
                val err = fatalError.get()
                    ?: SftpError.Disconnected("Transferencia SFTP incompleta (${progressBase + got} / $fileSize bytes)")
                DomainResult.err(err)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SftpProtocolException) {
            DomainResult.err(e.toSftpError(path))
        } catch (t: Throwable) {
            if (isConnectionBreak(t, firstSession)) firstSessionBroken = true
            DomainResult.err(errorMapper(t, path, isCancelled()))
        } finally {
            firstChannel?.closeQuietly(sendClose = !isCancelled() && !firstSessionBroken)
            val toReturn = firstPooled
            if (toReturn != null) {
                if (firstSessionBroken || !toReturn.isConnected) {
                    sessionPool.discard(toReturn)
                } else {
                    sessionPool.release(toReturn)
                }
            }
        }
    }

    private suspend fun runDirectRangeWorker(
        channel: DirectSftpChannel,
        dispatcher: WorkerDataDispatcher,
        diskWriter: AsyncDiskWriter,
        fileSize: Long,
        bytesNeeded: Long,
        progressBase: Long,
        blockQueue: WorkBlockQueue,
        retryQueue: ConcurrentLinkedQueue<ByteRange>,
        totalReceived: AtomicLong,
        activeWorkers: AtomicInteger,
        observedChunkSize: AtomicInteger,
        fatalError: AtomicReference<SftpError?>,
        onProgress: (Long, Long) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val pending = ConcurrentHashMap<Int, ByteRange>(256)
        val localRetries = ConcurrentLinkedDeque<ByteRange>()
        val inFlight = AtomicInteger(0)
        val adaptiveChunkSize = AtomicInteger(observedChunkSize.get().coerceAtLeast(MIN_ADAPTIVE_CHUNK_SIZE))
        val workerError = AtomicReference<Throwable?>(null)
        val senderThread = AtomicReference<Thread?>(Thread.currentThread())

        var blockCur = 0L
        var blockEnd = 0L

        fun wakeSender() {
            senderThread.get()?.let(LockSupport::unpark)
        }

        dispatcher.bindWorker(
            diskWriter = diskWriter,
            pending = pending,
            localRetries = localRetries,
            inFlight = inFlight,
            adaptiveChunkSize = adaptiveChunkSize,
            observedChunkSize = observedChunkSize,
            totalReceived = totalReceived,
            fileSize = fileSize,
            bytesNeeded = bytesNeeded,
            progressBase = progressBase,
            workerError = workerError,
            onProgress = onProgress,
            wakeSender = ::wakeSender,
        )

        try {
            while (
                currentCoroutineContext().isActive &&
                !isCancelled() &&
                fatalError.get() == null &&
                diskWriter.writeError == null &&
                workerError.get() == null
            ) {
                val curChunk = adaptiveChunkSize.get()
                val targetPipeline = computeTargetInFlight(curChunk)
                val replenishAt = replenishThreshold(targetPipeline)

                val needReplenish = inFlight.get() <= replenishAt || localRetries.isNotEmpty()
                if (needReplenish) {
                    var sentAny = false
                    while (
                        inFlight.get() < targetPipeline &&
                        !isCancelled() &&
                        fatalError.get() == null &&
                        diskWriter.writeError == null &&
                        workerError.get() == null
                    ) {
                        val reqRange = when {
                            localRetries.isNotEmpty() -> localRetries.pollFirst() ?: continue
                            else -> {
                                val sharedRetry = retryQueue.poll()
                                if (sharedRetry != null) {
                                    val cSize = adaptiveChunkSize.get().toLong()
                                    if (sharedRetry.length > cSize) {
                                        localRetries.addFirst(
                                            ByteRange(
                                                offset = sharedRetry.offset + cSize,
                                                length = sharedRetry.length - cSize,
                                            ),
                                        )
                                        ByteRange(sharedRetry.offset, cSize)
                                    } else {
                                        sharedRetry
                                    }
                                } else {
                                    if (blockCur >= blockEnd) {
                                        val claimed = blockQueue.claim() ?: break
                                        blockCur = claimed.offset
                                        blockEnd = claimed.offset + claimed.length
                                    }
                                    val reqLen = minOf(adaptiveChunkSize.get().toLong(), blockEnd - blockCur)
                                    ByteRange(blockCur, reqLen).also { blockCur += reqLen }
                                }
                            }
                        }

                        val reqId = channel.nextReqId()
                        // Register BEFORE writing to wire so Session.run() always sees it in pending
                        pending[reqId] = reqRange
                        inFlight.incrementAndGet()
                        channel.writeReadRequest(reqId, reqRange.offset, reqRange.length.toInt())
                        sentAny = true
                    }
                    if (sentAny) {
                        channel.flushOut()
                    }
                }

                workerError.get()?.let { throw it }

                if (inFlight.get() <= 0) {
                    dispatcher.flushOpenBlock()
                    if (totalReceived.get() >= bytesNeeded) break
                    // The rest of a short reply is queued before that reply stops counting as in flight,
                    // so a look at the queue made before it arrived says nothing: look again.
                    if (localRetries.isNotEmpty()) continue
                    if (activeWorkers.get() <= 1 && retryQueue.isEmpty() && blockQueue.remaining() == 0) {
                        break
                    }
                    delay(20L)
                    continue
                }

                if (dispatcher.frameSink.isClosed && inFlight.get() > 0) {
                    throw IOException("Canal SFTP cerrado con ${inFlight.get()} peticiones pendientes")
                }

                // Update sender thread ref (coroutines on Dispatchers.IO may resume on another thread after delay)
                senderThread.set(Thread.currentThread())
                if (inFlight.get() > replenishAt && workerError.get() == null && !dispatcher.frameSink.isClosed) {
                    LockSupport.parkNanos(25_000_000L)
                }
            }

            workerError.get()?.let { throw it }
            dispatcher.flushOpenBlock()
        } catch (t: Throwable) {
            // Re-queue EVERY unreceived byte owned by this worker so surviving workers complete seamlessly.
            retryQueue.addAll(dispatcher.surrender())
            runCatching { dispatcher.flushOpenBlock() }
            if (blockCur < blockEnd) {
                retryQueue.add(ByteRange(blockCur, blockEnd - blockCur))
            }
            throw t
        }
    }

    /** Lazy queue of the byte ranges still missing, claimed by parallel workers in O(spans) memory. */
    internal class WorkBlockQueue(
        private val spans: List<ByteSpan>,
        private val blockBytes: Long,
    ) {
        private var spanIdx = 0
        private var cursor = spans.firstOrNull()?.start ?: 0L
        private var remainingBlocks: Long = spans.sumOf { span ->
            if (span.length <= 0L) 0L else (span.length - 1L) / blockBytes + 1L
        }

        @Synchronized
        fun claim(): ByteRange? {
            while (spanIdx < spans.size) {
                val span = spans[spanIdx]
                if (cursor < span.endExclusive) {
                    val len = minOf(blockBytes, span.endExclusive - cursor)
                    val range = ByteRange(cursor, len)
                    cursor += len
                    remainingBlocks = (remainingBlocks - 1L).coerceAtLeast(0L)
                    if (cursor >= span.endExclusive) {
                        spanIdx++
                        cursor = spans.getOrNull(spanIdx)?.start ?: 0L
                    }
                    return range
                }
                spanIdx++
                cursor = spans.getOrNull(spanIdx)?.start ?: 0L
            }
            return null
        }

        @Synchronized
        fun remaining(): Int = remainingBlocks.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun shrinkChunkSize(target: AtomicInteger, observed: Int) {
        if (observed < MIN_ADAPTIVE_CHUNK_SIZE) return
        while (true) {
            val prev = target.get()
            if (observed >= prev) return
            if (target.compareAndSet(prev, observed)) return
        }
    }

    private fun computeTargetInFlight(chunkSize: Int): Int {
        val safeChunk = chunkSize.coerceAtLeast(MIN_ADAPTIVE_CHUNK_SIZE)
        return (TARGET_IN_FLIGHT_BYTES / safeChunk).coerceIn(MIN_IN_FLIGHT, MAX_IN_FLIGHT)
    }

    private fun replenishThreshold(targetInFlight: Int): Int {
        val batch = (targetInFlight / 4).coerceAtLeast(8)
        return (targetInFlight - batch).coerceAtLeast(1)
    }

    private fun isConnectionBreak(t: Throwable, session: Session): Boolean {
        if (!session.isConnected) return true
        return t is SocketException ||
            t is EOFException ||
            t is JSchException ||
            t is IOException
    }

    /** The phone's side of a sequential download: what fails here is the phone, never the link. */
    private class LocalFileOutput(private val file: OutputStream) : OutputStream() {
        override fun write(b: Int) = local { file.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) = local { file.write(b, off, len) }
        override fun flush() = local { file.flush() }

        private inline fun local(write: () -> Unit) = try {
            write()
        } catch (e: IOException) {
            throw KnownFailureException(e.localSaveReason(), e)
        }
    }

    internal data class ByteRange(
        val offset: Long,
        val length: Long,
    )

    /**
     * Reusable contiguous 1 MB write block passed lock-free from SSH receiver threads to [AsyncDiskWriter].
     */
    private class WriteBlock(val data: ByteArray) {
        var fileOffset: Long = 0L
        var length: Int = 0
    }

    /**
     * Single-threaded asynchronous disk writer backed by a bounded pool of reusable 1 MB [WriteBlock]s.
     * Decouples Android MediaStore FUSE IPC from SSH network/decryption threads and eliminates multi-thread
     * kernel VFS `inode_lock` contention on the output file.
     */
    private class AsyncDiskWriter(
        private val sink: RandomAccessSink,
        private val blockCapacity: Int,
        private val maxBlocks: Int,
        private val isCancelled: () -> Boolean,
    ) {
        private val freeBlocks = ArrayBlockingQueue<WriteBlock>(maxBlocks)
        private val readyQueue = ArrayBlockingQueue<WriteBlock>(maxBlocks + 2)
        private val allocatedCount = AtomicInteger(0)

        /** Nobody writes any more: a network thread still handing over late bytes must not wait for it. */
        @Volatile
        private var finished = false
        val stallNanos = AtomicLong(0L)
        val writeNanos = AtomicLong(0L)

        @Volatile
        var writeError: Throwable? = null
            private set

        fun acquireBlock(): WriteBlock? {
            freeBlocks.poll()?.let { return it }

            // Lazily allocate up to maxBlocks so small files keep low memory footprint.
            while (true) {
                val cur = allocatedCount.get()
                if (cur >= maxBlocks) break
                if (allocatedCount.compareAndSet(cur, cur + 1)) {
                    return WriteBlock(ByteArray(blockCapacity))
                }
            }

            val waitStart = System.nanoTime()
            while (!isCancelled() && writeError == null && !finished) {
                val block = try {
                    freeBlocks.poll(100L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
                if (block != null) {
                    stallNanos.addAndGet(System.nanoTime() - waitStart)
                    return block
                }
            }
            return null
        }

        fun submitBlock(block: WriteBlock) {
            if (block.length <= 0) {
                freeBlocks.offer(block)
                return
            }
            if (isCancelled() || writeError != null || finished) {
                block.length = 0
                freeBlocks.offer(block)
                return
            }
            while (!isCancelled() && writeError == null && !finished) {
                val offered = try {
                    readyQueue.offer(block, 100L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
                if (offered) return
            }
            block.length = 0
            freeBlocks.offer(block)
        }

        fun signalFinish() {
            readyQueue.put(POISON_BLOCK)
        }

        fun runWriterLoop() {
            try {
                while (true) {
                    val block = readyQueue.take()
                    if (block === POISON_BLOCK) break
                    if (!isCancelled() && writeError == null && block.length > 0) {
                        val t0 = System.nanoTime()
                        try {
                            sink.writeAt(block.fileOffset, block.data, 0, block.length)
                        } catch (t: Throwable) {
                            writeError = t
                        } finally {
                            writeNanos.addAndGet(System.nanoTime() - t0)
                        }
                    }
                    block.length = 0
                    freeBlocks.offer(block)
                }
            } catch (t: Throwable) {
                if (writeError == null) writeError = t
            } finally {
                finished = true
                // Drain remaining blocks back to freeBlocks so no network thread can block on shutdown
                while (true) {
                    val leftover = readyQueue.poll() ?: break
                    if (leftover !== POISON_BLOCK) {
                        leftover.length = 0
                        freeBlocks.offer(leftover)
                    }
                }
            }
        }

        companion object {
            private val POISON_BLOCK = WriteBlock(ByteArray(0))
        }
    }

    /**
     * Bridges a worker's [DirectSftpFrameSink] (running on JSch `Session.run()`) directly into
     * pooled 1 MB [WriteBlock]s for [AsyncDiskWriter] with ZERO intermediate buffer copies.
     */
    private inner class WorkerDataDispatcher(
        private val isCancelled: () -> Boolean,
    ) {
        private val blockLock = Any()
        private var diskWriter: AsyncDiskWriter? = null
        private var pending: ConcurrentHashMap<Int, ByteRange>? = null
        private var localRetries: ConcurrentLinkedDeque<ByteRange>? = null
        private var inFlight: AtomicInteger? = null
        private var adaptiveChunkSize: AtomicInteger? = null
        private var observedChunkSize: AtomicInteger? = null
        private var totalReceived: AtomicLong? = null
        private var fileSize: Long = 0L
        private var bytesNeeded: Long = 0L
        private var progressBase: Long = 0L
        private var workerError: AtomicReference<Throwable?>? = null
        private var onProgress: ((Long, Long) -> Unit)? = null
        private var wakeSender: (() -> Unit)? = null

        /** The worker gave its unfinished ranges back to the others: what still arrives is no longer its own. */
        @Volatile
        private var surrendered = false

        private var activeBlock: WriteBlock? = null
        private var currentId = 0
        private var currentReq: ByteRange? = null
        private var currentWritePos: Long = 0L
        private var currentUsefulRemaining: Int = 0
        private var currentUsefulWritten: Int = 0

        val frameSink: DirectSftpFrameSink = DirectSftpFrameSink(
            onDataStart = { respId, dataLen ->
                // It stays pending until its last byte: the link may die in the middle.
                val req = pending?.get(respId)
                currentId = respId
                currentReq = req
                if (req != null && dataLen > 0) {
                    currentWritePos = req.offset
                    currentUsefulRemaining = minOf(dataLen.toLong(), req.length).toInt()
                    currentUsefulWritten = 0
                } else {
                    currentUsefulRemaining = 0
                    currentUsefulWritten = 0
                }
            },
            onDataBytes = { buf, off, len ->
                if (currentUsefulRemaining <= 0 || surrendered || isCancelled()) return@DirectSftpFrameSink
                val writer = diskWriter ?: return@DirectSftpFrameSink
                var srcOff = off
                var toCopy = minOf(len, currentUsefulRemaining)
                while (toCopy > 0 && !isCancelled() && writer.writeError == null) {
                    // Handing a block over (it never waits: the queue has room for all of them) is part of
                    // the same step, so that a worker that ends leaves no counted bytes half way to the disk.
                    val copied = synchronized(blockLock) {
                        var blk = activeBlock
                        if (blk != null && (currentWritePos != blk.fileOffset + blk.length || blk.length >= blk.data.size)) {
                            writer.submitBlock(blk)
                            activeBlock = null
                            blk = null
                        }
                        if (blk != null) {
                            val space = blk.data.size - blk.length
                            val n = minOf(toCopy, space)
                            System.arraycopy(buf, srcOff, blk.data, blk.length, n)
                            blk.length += n
                            if (blk.length >= blk.data.size) {
                                writer.submitBlock(blk)
                                activeBlock = null
                            }
                            n
                        } else {
                            0
                        }
                    }
                    if (copied > 0) {
                        srcOff += copied
                        currentWritePos += copied
                        currentUsefulRemaining -= copied
                        currentUsefulWritten += copied
                        toCopy -= copied
                    } else {
                        val fresh = writer.acquireBlock() ?: break
                        fresh.fileOffset = currentWritePos
                        fresh.length = 0
                        synchronized(blockLock) {
                            activeBlock = fresh
                        }
                    }
                }
            },
            onDataEnd = {
                val req = currentReq
                val written = currentUsefulWritten
                currentReq = null
                currentUsefulRemaining = 0
                currentUsefulWritten = 0

                if (req != null && written > 0) {
                    val nowTotal = settle(currentId, req, written)
                    if (nowTotal != null) {
                        // Cap displayed bytes below the total until AsyncDiskWriter finishes flushing all blocks
                        val reported = if (bytesNeeded > 1L) minOf(nowTotal, bytesNeeded - 1L) else nowTotal
                        onProgress?.invoke(progressBase + reported, fileSize)
                    }
                } else if (req != null) {
                    workerError?.compareAndSet(null, SftpProtocolException(SSH_FX_EOF, "Respuesta vacía en offset ${req.offset}"))
                }
                val rem = inFlight?.decrementAndGet() ?: 0
                val curChunk = adaptiveChunkSize?.get() ?: INITIAL_CHUNK_SIZE
                val target = computeTargetInFlight(curChunk)
                if (rem <= replenishThreshold(target) || rem == 0 || localRetries?.isNotEmpty() == true) {
                    wakeSender?.invoke()
                }
            },
            onStatus = { respId, code, msg ->
                val req = pending?.remove(respId)
                if (code == SSH_FX_EOF) {
                    if (req != null) {
                        workerError?.compareAndSet(
                            null,
                            SftpProtocolException(
                                SSH_FX_EOF,
                                "EOF inesperado en offset ${req.offset}".let { base ->
                                    if (msg.isNotBlank()) "$base ($msg)" else base
                                },
                            ),
                        )
                    }
                } else {
                    workerError?.compareAndSet(null, SftpProtocolException(code, msg))
                }
                inFlight?.decrementAndGet()
                wakeSender?.invoke()
            },
            onStreamError = { err ->
                workerError?.compareAndSet(null, err)
                wakeSender?.invoke()
            },
            onStreamClosed = {
                wakeSender?.invoke()
            },
        )

        fun bindWorker(
            diskWriter: AsyncDiskWriter,
            pending: ConcurrentHashMap<Int, ByteRange>,
            localRetries: ConcurrentLinkedDeque<ByteRange>,
            inFlight: AtomicInteger,
            adaptiveChunkSize: AtomicInteger,
            observedChunkSize: AtomicInteger,
            totalReceived: AtomicLong,
            fileSize: Long,
            bytesNeeded: Long,
            progressBase: Long,
            workerError: AtomicReference<Throwable?>,
            onProgress: (Long, Long) -> Unit,
            wakeSender: () -> Unit,
        ) {
            this.diskWriter = diskWriter
            this.pending = pending
            this.localRetries = localRetries
            this.inFlight = inFlight
            this.adaptiveChunkSize = adaptiveChunkSize
            this.observedChunkSize = observedChunkSize
            this.totalReceived = totalReceived
            this.fileSize = fileSize
            this.bytesNeeded = bytesNeeded
            this.progressBase = progressBase
            this.workerError = workerError
            this.onProgress = onProgress
            this.wakeSender = wakeSender
        }

        /**
         * Counts the [written] bytes of request [id] and queues what its reply left out. Null when the
         * request is no longer this worker's: whoever has it now counts it, never both.
         */
        private fun settle(id: Int, req: ByteRange, written: Int): Long? = synchronized(blockLock) {
            if (surrendered || pending?.remove(id) == null) return null
            if (written < req.length) {
                adaptiveChunkSize?.let { shrinkChunkSize(it, written) }
                observedChunkSize?.let { shrinkChunkSize(it, written) }
                localRetries?.addFirst(ByteRange(offset = req.offset + written, length = req.length - written))
            }
            totalReceived?.addAndGet(written.toLong())
        }

        /** Gives up every range asked for and not fully received, for the other workers to fetch. */
        fun surrender(): List<ByteRange> = synchronized(blockLock) {
            surrendered = true
            pending.orEmpty().values + localRetries.orEmpty()
        }

        fun flushOpenBlock() {
            val writer = diskWriter ?: return
            val leftover = synchronized(blockLock) {
                activeBlock.also { activeBlock = null }
            }
            if (leftover != null) {
                writer.submitBlock(leftover)
            }
        }
    }

    /**
     * In-place streaming SFTP v3 frame state machine attached directly to `ChannelSubsystem.setOutputStream`.
     * Runs on JSch's `Session.run()` thread — ZERO PipedInputStream, ZERO BufferedInputStream, ZERO per-packet alloc.
     */
    internal class DirectSftpFrameSink(
        private val onDataStart: (respId: Int, dataLen: Int) -> Unit,
        private val onDataBytes: (buf: ByteArray, off: Int, len: Int) -> Unit,
        private val onDataEnd: () -> Unit,
        private val onStatus: (respId: Int, code: Int, message: String) -> Unit,
        private val onStreamError: (Throwable) -> Unit,
        private val onStreamClosed: () -> Unit,
    ) : OutputStream() {

        // Control packet handoff for INIT / OPEN / FSTAT
        private val controlLock = Any()
        private var pendingControlLatch: CountDownLatch? = null
        private var controlPacketType: Int = -1
        private var controlPacketBody: ByteArray? = null
        private var controlError: Throwable? = null

        @Volatile
        var isClosed: Boolean = false
            private set

        // State machine
        private var state = STATE_PKT_LEN
        private val scratch = ByteArray(16)
        private var scratchPos = 0

        private var pktLen = 0
        private var pktType = 0
        private var respId = 0
        private var dataRemaining = 0
        private var trailingRemaining = 0

        private var controlBuf = ByteArray(0)
        private var controlPos = 0

        private val singleByte = ByteArray(1)

        fun prepareControlWait(): CountDownLatch {
            synchronized(controlLock) {
                controlPacketType = -1
                controlPacketBody = null
                controlError = null
                val latch = CountDownLatch(1)
                pendingControlLatch = latch
                return latch
            }
        }

        fun awaitControlPacket(latch: CountDownLatch, timeoutMs: Long): Pair<Int, ByteArray> {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw IOException("Timeout esperando respuesta SFTP")
            }
            synchronized(controlLock) {
                controlError?.let { throw it }
                val body = controlPacketBody ?: throw EOFException("Canal SFTP cerrado durante negociación")
                return controlPacketType to body
            }
        }

        override fun write(b: Int) {
            singleByte[0] = b.toByte()
            write(singleByte, 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            var pos = off
            var rem = len

            try {
                while (rem > 0) {
                    when (state) {
                        STATE_PKT_LEN -> {
                            val need = 4 - scratchPos
                            val take = minOf(need, rem)
                            System.arraycopy(b, pos, scratch, scratchPos, take)
                            scratchPos += take
                            pos += take
                            rem -= take
                            if (scratchPos == 4) {
                                pktLen = readIntBE(scratch, 0)
                                if (pktLen <= 0 || pktLen > MAX_SFTP_PACKET_BYTES) {
                                    throw IOException("Longitud de trama SFTP inválida: $pktLen")
                                }
                                scratchPos = 0
                                state = STATE_PKT_TYPE
                            }
                        }

                        STATE_PKT_TYPE -> {
                            pktType = b[pos].toInt() and 0xFF
                            pos += 1
                            rem -= 1
                            if (pktType == SSH_FXP_DATA) {
                                if (pktLen < 9) throw IOException("Trama SSH_FXP_DATA truncada: $pktLen")
                                scratchPos = 0
                                state = STATE_DATA_HDR
                            } else {
                                val bodyLen = pktLen - 1
                                if (bodyLen > controlBuf.size) {
                                    controlBuf = ByteArray(maxOf(bodyLen, 256))
                                }
                                controlPos = 0
                                if (bodyLen == 0) {
                                    dispatchNonDataPacket(pktType, ByteArray(0), 0)
                                    state = STATE_PKT_LEN
                                } else {
                                    state = STATE_CONTROL_BODY
                                }
                            }
                        }

                        STATE_DATA_HDR -> {
                            val need = 8 - scratchPos
                            val take = minOf(need, rem)
                            System.arraycopy(b, pos, scratch, scratchPos, take)
                            scratchPos += take
                            pos += take
                            rem -= take
                            if (scratchPos == 8) {
                                respId = readIntBE(scratch, 0)
                                val dataLen = readIntBE(scratch, 4)
                                if (dataLen < 0 || dataLen > pktLen - 9) {
                                    throw IOException("dataLen SFTP inválido: $dataLen (pktLen=$pktLen)")
                                }
                                dataRemaining = dataLen
                                trailingRemaining = pktLen - 9 - dataLen
                                scratchPos = 0
                                onDataStart(respId, dataLen)
                                state = when {
                                    dataRemaining > 0 -> STATE_DATA_BODY
                                    trailingRemaining > 0 -> STATE_SKIP_TRAILING
                                    else -> {
                                        onDataEnd()
                                        STATE_PKT_LEN
                                    }
                                }
                            }
                        }

                        STATE_DATA_BODY -> {
                            val take = minOf(rem, dataRemaining)
                            onDataBytes(b, pos, take)
                            pos += take
                            rem -= take
                            dataRemaining -= take
                            if (dataRemaining == 0) {
                                if (trailingRemaining > 0) {
                                    state = STATE_SKIP_TRAILING
                                } else {
                                    onDataEnd()
                                    state = STATE_PKT_LEN
                                }
                            }
                        }

                        STATE_SKIP_TRAILING -> {
                            val take = minOf(rem, trailingRemaining)
                            pos += take
                            rem -= take
                            trailingRemaining -= take
                            if (trailingRemaining == 0) {
                                onDataEnd()
                                state = STATE_PKT_LEN
                            }
                        }

                        STATE_CONTROL_BODY -> {
                            val bodyLen = pktLen - 1
                            val take = minOf(rem, bodyLen - controlPos)
                            System.arraycopy(b, pos, controlBuf, controlPos, take)
                            controlPos += take
                            pos += take
                            rem -= take
                            if (controlPos == bodyLen) {
                                dispatchNonDataPacket(pktType, controlBuf, bodyLen)
                                state = STATE_PKT_LEN
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                failControlWaiter(t)
                onStreamError(t)
            }
        }

        private fun dispatchNonDataPacket(type: Int, body: ByteArray, length: Int) {
            val deliveredToControl = synchronized(controlLock) {
                val latch = pendingControlLatch
                if (latch != null) {
                    controlPacketType = type
                    controlPacketBody = body.copyOf(length)
                    pendingControlLatch = null
                    latch.countDown()
                    true
                } else {
                    false
                }
            }
            if (deliveredToControl) return

            if (type == SSH_FXP_STATUS && length >= 8) {
                val id = readIntBE(body, 0)
                val code = readIntBE(body, 4)
                val msg = parseOptionalUtf8String(body, 8, length)
                onStatus(id, code, msg)
            }
        }

        private fun failControlWaiter(t: Throwable) {
            synchronized(controlLock) {
                val latch = pendingControlLatch
                if (latch != null) {
                    controlError = t
                    pendingControlLatch = null
                    latch.countDown()
                }
            }
        }

        override fun flush() = Unit

        override fun close() {
            isClosed = true
            failControlWaiter(EOFException("Canal SFTP cerrado"))
            onStreamClosed()
        }

        companion object {
            private const val STATE_PKT_LEN = 0
            private const val STATE_PKT_TYPE = 1
            private const val STATE_DATA_HDR = 2
            private const val STATE_DATA_BODY = 3
            private const val STATE_SKIP_TRAILING = 4
            private const val STATE_CONTROL_BODY = 5

            fun readIntBE(b: ByteArray, off: Int): Int =
                ((b[off].toInt() and 0xFF) shl 24) or
                    ((b[off + 1].toInt() and 0xFF) shl 16) or
                    ((b[off + 2].toInt() and 0xFF) shl 8) or
                    (b[off + 3].toInt() and 0xFF)

            fun readLongBE(b: ByteArray, off: Int): Long =
                ((readIntBE(b, off).toLong() and 0xFFFFFFFFL) shl 32) or
                    (readIntBE(b, off + 4).toLong() and 0xFFFFFFFFL)

            fun parseOptionalUtf8String(b: ByteArray, off: Int, totalLen: Int): String {
                if (off + 4 > totalLen) return ""
                val strLen = readIntBE(b, off)
                if (strLen <= 0 || off + 4 + strLen > totalLen || strLen > 8192) return ""
                return String(b, off + 4, strLen, StandardCharsets.UTF_8)
            }
        }
    }

    internal class DirectSftpChannel private constructor(
        private val channel: ChannelSubsystem,
        private val sink: DirectSftpFrameSink,
        private val output: DataOutputStream,
        private val handle: ByteArray,
    ) {
        private var reqIdCounter = 10

        fun nextReqId(): Int = reqIdCounter++

        fun fstatSize(): Long {
            val reqId = nextReqId()
            val latch = sink.prepareControlWait()
            output.writeInt(1 + 4 + 4 + handle.size)
            output.writeByte(SSH_FXP_FSTAT)
            output.writeInt(reqId)
            output.writeInt(handle.size)
            output.write(handle)
            output.flush()

            val (type, body) = sink.awaitControlPacket(latch, CHANNEL_CONNECT_TIMEOUT_MS.toLong())
            return when (type) {
                SSH_FXP_ATTRS -> {
                    if (body.size < 8) return -1L
                    val flags = DirectSftpFrameSink.readIntBE(body, 4)
                    if ((flags and SSH_FILEXFER_ATTR_SIZE) != 0 && body.size >= 16) {
                        DirectSftpFrameSink.readLongBE(body, 8)
                    } else {
                        -1L
                    }
                }
                SSH_FXP_STATUS -> {
                    if (body.size >= 8) {
                        val code = DirectSftpFrameSink.readIntBE(body, 4)
                        val msg = DirectSftpFrameSink.parseOptionalUtf8String(body, 8, body.size)
                        throw SftpProtocolException(code, msg)
                    }
                    -1L
                }
                else -> -1L
            }
        }

        /** SSH_FXP_WRITE with explicit offset (resume-safe, no APPEND flag). */
        fun writeWriteRequest(reqId: Int, offset: Long, data: ByteArray, dataOffset: Int, length: Int) {
            output.writeInt(1 + 4 + 4 + handle.size + 8 + 4 + length)
            output.writeByte(SSH_FXP_WRITE)
            output.writeInt(reqId)
            output.writeInt(handle.size)
            output.write(handle)
            output.writeLong(offset)
            output.writeInt(length)
            output.write(data, dataOffset, length)
        }

        /**
         * Dates the open file with SSH_FXP_FSETSTAT, in seconds, and waits for the server's status. A
         * refusal is not an error: the file is complete without its date.
         * Must only be called once every other request has been answered.
         */
        fun setModified(seconds: Int) {
            val reqId = nextReqId()
            val latch = sink.prepareControlWait()
            output.writeInt(1 + 4 + 4 + handle.size + 4 + 4 + 4)
            output.writeByte(SSH_FXP_FSETSTAT)
            output.writeInt(reqId)
            output.writeInt(handle.size)
            output.write(handle)
            output.writeInt(SSH_FILEXFER_ATTR_ACMODTIME)
            output.writeInt(seconds) // last access: v3 only takes both dates together
            output.writeInt(seconds)
            output.flush()
            sink.awaitControlPacket(latch, CHANNEL_CONNECT_TIMEOUT_MS.toLong())
        }

        /**
         * Sends SSH_FXP_CLOSE and waits for the server's status (uploads: the file is complete on disk).
         * Must only be called once every other request has been answered.
         */
        fun closeAndAwaitStatus(): Int {
            val reqId = nextReqId()
            val latch = sink.prepareControlWait()
            output.writeInt(1 + 4 + 4 + handle.size)
            output.writeByte(SSH_FXP_CLOSE)
            output.writeInt(reqId)
            output.writeInt(handle.size)
            output.write(handle)
            output.flush()
            val (type, body) = sink.awaitControlPacket(latch, CHANNEL_CONNECT_TIMEOUT_MS.toLong())
            runCatching { channel.disconnect() }
            return if (type == SSH_FXP_STATUS && body.size >= 8) DirectSftpFrameSink.readIntBE(body, 4) else SSH_FX_FAILURE
        }

        fun writeReadRequest(reqId: Int, offset: Long, length: Int) {
            output.writeInt(1 + 4 + 4 + handle.size + 8 + 4)
            output.writeByte(SSH_FXP_READ)
            output.writeInt(reqId)
            output.writeInt(handle.size)
            output.write(handle)
            output.writeLong(offset)
            output.writeInt(length)
        }

        fun flushOut() = output.flush()

        fun closeQuietly(sendClose: Boolean) {
            if (sendClose) {
                runCatching {
                    val reqId = nextReqId()
                    output.writeInt(1 + 4 + 4 + handle.size)
                    output.writeByte(SSH_FXP_CLOSE)
                    output.writeInt(reqId)
                    output.writeInt(handle.size)
                    output.write(handle)
                    output.flush()
                }
            }
            runCatching { channel.disconnect() }
        }

        companion object {
            fun open(
                session: Session,
                remotePath: String,
                sink: DirectSftpFrameSink,
                pflags: Int = SSH_FXF_READ,
            ): DirectSftpChannel {
                val ch = (session.openChannel("subsystem") as ChannelSubsystem).apply {
                    setSubsystem("sftp")
                    setLocalWindowSizeMax(SSH_WINDOW_SIZE_BYTES)
                    setLocalPacketSize(SSH_LOCAL_PACKET_SIZE)
                    // Bypass JSch PipedInputStream completely: deliver SSH_MSG_CHANNEL_DATA directly to sink.
                    setOutputStream(sink)
                }
                val rawOut = ch.outputStream
                ch.connectOrSayWhy(CHANNEL_CONNECT_TIMEOUT_MS)

                try {
                    val output = DataOutputStream(BufferedOutputStream(rawOut, 64 * 1024))

                    // 1. SSH_FXP_INIT (type=1, version=3)
                    val initLatch = sink.prepareControlWait()
                    output.writeInt(5)
                    output.writeByte(SSH_FXP_INIT)
                    output.writeInt(SFTP_VERSION_3)
                    output.flush()

                    val (initType, _) = sink.awaitControlPacket(initLatch, CHANNEL_CONNECT_TIMEOUT_MS.toLong())
                    if (initType != SSH_FXP_VERSION) {
                        throw IOException("Respuesta SFTP INIT inesperada (tipo=$initType)")
                    }

                    // 2. SSH_FXP_OPEN (type=3, reqId=1, filename, pflags, attrs=0)
                    val openLatch = sink.prepareControlWait()
                    val pathBytes = remotePath.toByteArray(StandardCharsets.UTF_8)
                    output.writeInt(1 + 4 + 4 + pathBytes.size + 4 + 4)
                    output.writeByte(SSH_FXP_OPEN)
                    output.writeInt(1)
                    output.writeInt(pathBytes.size)
                    output.write(pathBytes)
                    output.writeInt(pflags)
                    output.writeInt(0)
                    output.flush()

                    val (hType, hBody) = sink.awaitControlPacket(openLatch, CHANNEL_CONNECT_TIMEOUT_MS.toLong())
                    when (hType) {
                        SSH_FXP_HANDLE -> {
                            if (hBody.size < 8) throw IOException("Handle SFTP truncado")
                            val handleLen = DirectSftpFrameSink.readIntBE(hBody, 4)
                            if (handleLen <= 0 || 8 + handleLen > hBody.size || handleLen > 4096) {
                                throw IOException("Handle SFTP inválido (len=$handleLen)")
                            }
                            val handle = hBody.copyOfRange(8, 8 + handleLen)
                            return DirectSftpChannel(ch, sink, output, handle)
                        }
                        SSH_FXP_STATUS -> {
                            val code = if (hBody.size >= 8) DirectSftpFrameSink.readIntBE(hBody, 4) else 4
                            val msg = DirectSftpFrameSink.parseOptionalUtf8String(hBody, 8, hBody.size)
                            throw SftpProtocolException(code, msg)
                        }
                        else -> throw IOException("Respuesta SFTP OPEN inesperada (tipo=$hType)")
                    }
                } catch (t: Throwable) {
                    runCatching { ch.disconnect() }
                    throw t
                }
            }
        }
    }

    internal class SftpProtocolException(
        val statusCode: Int,
        val detail: String,
    ) : Exception(detail.ifBlank { "SFTP status $statusCode" }) {
        fun toSftpError(path: RemotePath?): SftpError = when (statusCode) {
            SSH_FX_EOF -> SftpError.Disconnected(detail.ifBlank { "EOF inesperado en transferencia SFTP" })
            SSH_FX_NO_SUCH_FILE -> SftpError.NotFound(path)
            SSH_FX_PERMISSION_DENIED -> SftpError.PermissionDenied(path, detail)
            SSH_FX_NO_CONNECTION,
            SSH_FX_CONNECTION_LOST,
            -> SftpError.Disconnected(detail.ifBlank { "Conexión SFTP perdida" })
            else -> SftpError.Unknown(detail.ifBlank { "Error SFTP ($statusCode)" })
        }
    }

    companion object {
        const val SSH_WINDOW_SIZE_BYTES = 24 * 1024 * 1024
        const val SSH_LOCAL_PACKET_SIZE = 258_048
        const val MAX_INPUT_BUFFER_SIZE_BYTES = 4 * 1024 * 1024

        internal const val CHANNEL_CONNECT_TIMEOUT_MS = 15_000
        private const val DISK_BLOCK_BYTES = 1024 * 1024
        private const val MAX_DISK_BLOCKS = 16

        // 255 KB matches OpenSSH sftp-server's exact maximum single SSH_FXP_READ reply (261,120 bytes)
        // while adapting downward without pipeline resets on servers capped at 63 KB / 32 KB / 16 KB.
        private const val INITIAL_CHUNK_SIZE = 261_120
        private const val MIN_ADAPTIVE_CHUNK_SIZE = 4_096
        private const val MAX_SFTP_PACKET_BYTES = 4 * 1024 * 1024

        private const val TARGET_IN_FLIGHT_BYTES = 12 * 1024 * 1024
        private const val MIN_IN_FLIGHT = 48
        private const val MAX_IN_FLIGHT = 192

        private const val WORK_BLOCK_BYTES = 4L * 1024 * 1024
        private const val TWO_WORKER_THRESHOLD_BYTES = 2L * 1024 * 1024
        private const val FOUR_WORKER_THRESHOLD_BYTES = 12L * 1024 * 1024
        private const val SIX_WORKER_THRESHOLD_BYTES = 48L * 1024 * 1024

        private const val SFTP_VERSION_3 = 3
        private const val SSH_FXP_INIT = 1
        private const val SSH_FXP_VERSION = 2
        private const val SSH_FXP_OPEN = 3
        private const val SSH_FXP_CLOSE = 4
        private const val SSH_FXP_READ = 5
        private const val SSH_FXP_WRITE = 6
        private const val SSH_FXP_FSTAT = 8
        private const val SSH_FXP_FSETSTAT = 10
        private const val SSH_FXP_STATUS = 101
        private const val SSH_FXP_HANDLE = 102
        private const val SSH_FXP_DATA = 103
        private const val SSH_FXP_ATTRS = 105

        internal const val SSH_FXF_READ = 0x00000001
        internal const val SSH_FXF_WRITE = 0x00000002
        internal const val SSH_FXF_CREAT = 0x00000008
        internal const val SSH_FXF_TRUNC = 0x00000010
        private const val SSH_FILEXFER_ATTR_SIZE = 0x00000001
        private const val SSH_FILEXFER_ATTR_ACMODTIME = 0x00000008

        internal const val SSH_FX_OK = 0
        private const val SSH_FX_EOF = 1
        private const val SSH_FX_FAILURE = 4
        private const val SSH_FX_NO_SUCH_FILE = 2
        private const val SSH_FX_PERMISSION_DENIED = 3
        private const val SSH_FX_NO_CONNECTION = 6
        private const val SSH_FX_CONNECTION_LOST = 7
    }
}
