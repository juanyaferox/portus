package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** Thrown internally when a browse operation sees no progress for [LinkPatience.browseIdleMillis]. */
internal class BrowseTimeoutException(cause: Throwable? = null) : IOException("El servidor tardó demasiado en responder", cause)

/**
 * Context for one browse/file-management operation: gives it its own [ChannelSftp] and lets it
 * report progress ([touch]) so slow-but-alive operations are never mistaken for a hung server.
 */
internal class BrowseOp(
    val channel: ChannelSftp,
    private val onActivity: () -> Unit,
    private val aborted: AtomicBoolean,
    private val extraChannels: CopyOnWriteArrayList<ChannelSftp>,
) {
    val isAborted: Boolean get() = aborted.get()

    /** Records that the server just answered or made progress. */
    fun touch() = onActivity()

    /** Lists [path] streamingly so each entry from the server resets the silence timer. */
    fun lsEntries(path: String): List<ChannelSftp.LsEntry> {
        val entries = ArrayList<ChannelSftp.LsEntry>()
        channel.ls(path) { entry ->
            if (aborted.get()) return@ls ChannelSftp.LsEntrySelector.BREAK
            touch()
            entries.add(entry)
            ChannelSftp.LsEntrySelector.CONTINUE
        }
        return entries
    }

    /** Registers a secondary channel (such as the write side of a copy) so cancel/timeout cuts it too. */
    fun track(extra: ChannelSftp) {
        extraChannels.add(extra)
        if (aborted.get()) runCatching { extra.disconnect() }
    }

    fun untrack(extra: ChannelSftp) {
        extraChannels.remove(extra)
    }
}

/**
 * Manages SFTP channels for browse and file-management operations over one SSH [Session].
 *
 * - Keeps at most one warm idle [ChannelSftp] so sequential browsing pays zero channel-open RTTs.
 * - Opens a second channel when another operation is already running (delete, copy, health probe),
 *   so browsing and health checks never wait behind long operations.
 * - On servers capped at `MaxSessions 1`, falls back to waiting (cancellably) for an active channel
 *   instead of failing when a second channel is refused.
 * - Enforces a silence deadline ([LinkPatience.browseIdleMillis]) and immediate cancellation by
 *   disconnecting only the stuck channel, leaving the SSH session alive for other folders.
 */
internal class BrowseChannels(
    private val session: Session,
    initialChannel: ChannelSftp?,
    private val openTimeoutMs: Int,
    private val patience: LinkPatience,
    private val isReusableFailure: (Throwable) -> Boolean,
) {
    private class Waiter {
        val ready = CompletableDeferred<ChannelSftp?>()
        var delivered: ChannelSftp? = null
    }

    private val lock = Any()
    private var idle: ChannelSftp? = initialChannel
    private val active = LinkedHashSet<ChannelSftp>()
    private val waiters = ArrayDeque<Waiter>()

    @Volatile
    private var closed = false

    val isClosed: Boolean get() = closed

    suspend fun <T> run(block: BrowseOp.() -> T): T = coroutineScope {
        val done = AtomicBoolean(false)
        val aborted = AtomicBoolean(false)
        val timedOut = AtomicBoolean(false)
        val lastActivity = AtomicLong(System.nanoTime())
        val tracked = CopyOnWriteArrayList<ChannelSftp>()

        fun abortAll() {
            aborted.set(true)
            tracked.forEach { runCatching { it.disconnect() } }
        }

        // UNDISPATCHED guarantees the watchdog enters try/finally before any blocking JSch call starts,
        // so cancelling the caller immediately disconnects the active channel.
        val watchdog = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                val limitMs = patience.browseIdleMillis.coerceAtLeast(50L)
                val stepMs = (limitMs / 4).coerceIn(25L, 1_000L)
                while (!done.get()) {
                    delay(stepMs)
                    if (done.get()) break
                    val silentMs = (System.nanoTime() - lastActivity.get()) / 1_000_000L
                    if (silentMs >= limitMs) {
                        if (done.compareAndSet(false, true)) {
                            timedOut.set(true)
                            abortAll()
                        }
                        break
                    }
                }
            } finally {
                if (done.compareAndSet(false, true)) {
                    abortAll()
                }
            }
        }

        var channel: ChannelSftp? = null
        var reusable = false
        try {
            channel = acquire { opening ->
                tracked.add(opening)
                if (aborted.get()) runCatching { opening.disconnect() }
            }
            if (channel !in tracked) {
                tracked.add(channel)
                if (aborted.get()) runCatching { channel.disconnect() }
            }
            lastActivity.set(System.nanoTime())

            val op = BrowseOp(
                channel = channel,
                onActivity = { lastActivity.set(System.nanoTime()) },
                aborted = aborted,
                extraChannels = tracked,
            )

            val value = withContext(Dispatchers.IO) { op.block() }
            val completedCleanly = done.compareAndSet(false, true)
            reusable = completedCleanly && !aborted.get() && channel.isConnected
            if (!completedCleanly && timedOut.get()) {
                throw BrowseTimeoutException()
            }
            coroutineContext.ensureActive()
            value
        } catch (ce: CancellationException) {
            done.set(true)
            reusable = false
            throw ce
        } catch (t: Throwable) {
            done.set(true)
            reusable = !aborted.get() && channel != null && channel.isConnected && isReusableFailure(t)
            if (timedOut.get()) throw BrowseTimeoutException(t)
            coroutineContext.ensureActive()
            throw t
        } finally {
            done.set(true)
            watchdog.cancel()
            channel?.let { release(it, reusable = reusable) }
        }
    }

    private suspend fun acquire(onOpening: (ChannelSftp) -> Unit): ChannelSftp {
        while (true) {
            coroutineContext.ensureActive()
            synchronized(lock) {
                if (closed) throw IOException("Sesión SFTP desconectada")
                val candidate = idle
                if (candidate != null) {
                    idle = null
                    if (candidate.isConnected) {
                        active.add(candidate)
                        return candidate
                    }
                    runCatching { candidate.disconnect() }
                }
            }

            val opened = withContext(Dispatchers.IO) { openFreshChannel(onOpening) }
            if (opened != null) {
                synchronized(lock) {
                    if (closed) {
                        runCatching { opened.disconnect() }
                        throw IOException("Sesión SFTP desconectada")
                    }
                    active.add(opened)
                }
                return opened
            }

            val waiter: Waiter
            synchronized(lock) {
                if (closed) throw IOException("Sesión SFTP desconectada")
                val candidate = idle
                if (candidate != null && candidate.isConnected) {
                    idle = null
                    active.add(candidate)
                    return candidate
                }
                if (active.isEmpty()) {
                    throw JSchException("channel is not opened.")
                }
                waiter = Waiter().also { waiters.addLast(it) }
            }
            val handed = try {
                waiter.ready.await()
            } catch (ce: CancellationException) {
                val lateToClose = synchronized(lock) {
                    if (!waiters.remove(waiter)) {
                        val late = waiter.delivered
                        if (late != null) releaseLocked(late, reusable = true) else null
                    } else {
                        null
                    }
                }
                lateToClose?.let { runCatching { it.disconnect() } }
                throw ce
            }
            if (handed != null) return handed
        }
    }

    private fun openFreshChannel(onOpening: (ChannelSftp) -> Unit): ChannelSftp? {
        if (!session.isConnected) throw IOException("Sesión SSH cerrada")
        val ch = session.openChannel("sftp") as ChannelSftp
        onOpening(ch)
        val connectBudget = minOf(
            openTimeoutMs.toLong(),
            patience.browseIdleMillis.coerceAtLeast(1_000L),
        ).coerceAtLeast(1_000L).toInt()
        return try {
            ch.setLocalWindowSizeMax(FastSftpDownloader.SSH_WINDOW_SIZE_BYTES)
            ch.connect(connectBudget)
            ch
        } catch (e: JSchException) {
            runCatching { ch.disconnect() }
            val refused = session.isConnected && isChannelRefusedMessage(e.message.orEmpty())
            if (refused && synchronized(lock) { active.isNotEmpty() || idle != null }) {
                null
            } else {
                throw e
            }
        } catch (t: Throwable) {
            runCatching { ch.disconnect() }
            throw t
        }
    }

    private fun release(channel: ChannelSftp, reusable: Boolean) {
        val toDisconnect = synchronized(lock) { releaseLocked(channel, reusable) }
        toDisconnect?.let { runCatching { it.disconnect() } }
    }

    private fun releaseLocked(channel: ChannelSftp, reusable: Boolean): ChannelSftp? {
        active.remove(channel)
        if (!closed && reusable && channel.isConnected) {
            while (waiters.isNotEmpty()) {
                val next = waiters.removeFirst()
                if (next.ready.complete(channel)) {
                    next.delivered = channel
                    active.add(channel)
                    return null
                }
            }
            if (idle == null) {
                idle = channel
                return null
            }
            return channel
        }
        if (active.isEmpty() && idle == null) {
            while (waiters.isNotEmpty()) {
                waiters.removeFirst().ready.complete(null)
            }
        }
        return channel
    }

    fun close() {
        val toClose = ArrayList<ChannelSftp>()
        synchronized(lock) {
            if (closed) return
            closed = true
            idle?.let { toClose.add(it); idle = null }
            toClose.addAll(active)
            active.clear()
            while (waiters.isNotEmpty()) {
                waiters.removeFirst().ready.completeExceptionally(IOException("Sesión SFTP desconectada"))
            }
        }
        toClose.forEach { runCatching { it.disconnect() } }
    }
}
