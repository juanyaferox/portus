package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import sh.portus.domain.model.RemotePath
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** The server showed no sign of life for as long as the operation could wait. */
internal class BrowseTimeoutException(cause: Throwable? = null) : IOException("El servidor tardó demasiado en responder", cause)

/** One browse or file-management operation: its own [channel], and the signs of life that keep it going. */
internal class BrowseOp(private val session: Session, private val openTimeoutMs: Int) {
    lateinit var channel: ChannelSftp

    /** Every channel opened for it: all of them are closed to cut it short. */
    private val channels = CopyOnWriteArrayList<Channel>()

    /** A second channel, for asking many things at once. Null when the server has no room for it: [channel] does it all then. */
    private val batch: SftpBatch? by lazy {
        val opening = SftpBatch(session, onProgress = ::touch)
        track(opening.channel)
        orNull { opening.also { it.open(openTimeoutMs) } }
    }

    @Volatile
    private var lastSign = System.nanoTime()

    /** Waiting for another operation to leave its channel: that is not the server keeping silent. */
    @Volatile
    private var queued = false

    /** Cancelled, or given up for silent: its channels are closed and what it reads can not be trusted. */
    @Volatile
    var isAborted = false
        private set

    /** Records that the server just answered or made progress. */
    fun touch() {
        lastSign = System.nanoTime()
    }

    /**
     * Lists [path] streamingly so each entry from the server resets the silence timer. The server hands
     * out a folder in pages of a hundred names or so: past the first few, the rest are asked for together.
     */
    fun lsEntries(path: RemotePath): List<SftpEntry> {
        val start = lsUpTo(LONG_FOLDER, path)
        if (start.size < LONG_FOLDER) return start
        return orNull { batch?.let { listAtOnce(it, path) } } ?: lsUpTo(Int.MAX_VALUE, path)
    }

    private fun lsUpTo(limit: Int, path: RemotePath): List<SftpEntry> {
        val entries = ArrayList<SftpEntry>()
        channel.ls(path.value) { entry ->
            if (isAborted) return@ls ChannelSftp.LsEntrySelector.BREAK
            touch()
            val attrs = entry.attrs
            entries.add(SftpEntry(entry.filename, entry.longname, SftpAttrs(attrs.size, attrs.uId, attrs.gId, attrs.permissions, attrs.mTime)))
            if (entries.size < limit) ChannelSftp.LsEntrySelector.CONTINUE else ChannelSftp.LsEntrySelector.BREAK
        }
        if (isAborted) throw IOException("Operación cancelada")
        return entries
    }

    /** All of [path], or null if the server says anything but names until the end. */
    private fun listAtOnce(batch: SftpBatch, path: RemotePath): List<SftpEntry>? {
        val handle = batch.ask(listOf(SftpRequest.openFolder(path))).single().handle() ?: return null
        val entries = ArrayList<SftpEntry>()
        while (true) {
            for (page in batch.ask(List(PAGES_AT_ONCE) { SftpRequest.readFolder(handle) })) {
                if (page.isEnd) {
                    batch.ask(listOf(SftpRequest.close(handle)))
                    return entries
                }
                entries += page.entries() ?: return null
            }
        }
    }

    /**
     * The answers to [requests], a hundred to a round trip; none from where the server stopped answering
     * them, or for all of them if it has no room for the channel.
     */
    fun askAtOnce(requests: List<SftpRequest>): List<SftpReply?> {
        val answers = ArrayList<SftpReply?>(requests.size)
        // A channel costs three round trips to open: not for a couple of requests.
        val asking = if (requests.size < WORTH_A_CHANNEL) null else batch
        orNull { asking?.let { requests.chunked(REQUESTS_AT_ONCE).forEach { some -> answers += it.ask(some) } } }
        return answers + arrayOfNulls(requests.size - answers.size)
    }

    /** What [fast] says, or null when it fails: whoever called then goes one by one, and finds out why. */
    private fun <T> orNull(fast: () -> T?): T? = try {
        fast()
    } catch (e: Exception) {
        if (isAborted) throw e
        null
    }

    /** Has [extra] closed as well when the operation is cut short. */
    fun track(extra: Channel) {
        channels.add(extra)
    }

    fun untrack(extra: Channel) {
        channels.remove(extra)
    }

    fun isSilentFor(millis: Long): Boolean = !queued && (System.nanoTime() - lastSign) / 1_000_000L >= millis

    suspend fun <T> whileQueued(wait: suspend () -> T): T {
        queued = true
        try {
            return wait()
        } finally {
            touch()
            queued = false
        }
    }

    fun abort() {
        isAborted = true
        // One still opening is left for the next try: JSch would forget it here and the server keep it open.
        channels.forEach { if (it.isConnected) runCatching { it.disconnect() } }
    }

    /** Closes what was opened and never got to be [kept]. */
    fun closeAllBut(kept: ChannelSftp?) = channels.forEach { if (it !== kept) it.disconnect() }

    private companion object {
        /** Names from which a folder is worth listing anew with several pages on their way. */
        const val LONG_FOLDER = 500
        const val PAGES_AT_ONCE = 32
        const val REQUESTS_AT_ONCE = 100
        const val WORTH_A_CHANNEL = 5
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
 * - Gives an operation up after a silence, or as soon as it is cancelled, by closing only its own
 *   channel, leaving the SSH session alive for other folders.
 */
internal class BrowseChannels(
    private val session: Session,
    private val openTimeoutMs: Int,
    private val isReusableFailure: (Throwable) -> Boolean,
) {
    private class Waiter {
        val ready = CompletableDeferred<ChannelSftp?>()
        var delivered: ChannelSftp? = null
    }

    private val lock = Any()
    private var idle: ChannelSftp? = null
    private val active = LinkedHashSet<ChannelSftp>()
    private val waiters = ArrayDeque<Waiter>()

    @Volatile
    private var closed = false

    val isClosed: Boolean get() = closed

    /** Runs [block] on a channel of its own, giving it up once the server is silent for [silenceMillis]. */
    suspend fun <T> run(silenceMillis: Long, block: BrowseOp.() -> T): T {
        val op = BrowseOp(session, openTimeoutMs)
        var channel: ChannelSftp? = null
        var reusable = false
        try {
            val value = cuttable(givesUp = { op.isSilentFor(silenceMillis) }, cut = op::abort) {
                op.channel = acquire(op).also { channel = it }
                op.touch()
                withContext(Dispatchers.IO) { op.block() }
            }
            if (op.isAborted) throw BrowseTimeoutException()
            reusable = true
            return value
        } catch (t: Throwable) {
            // A cancelled operation fails with whatever closing its channel broke.
            currentCoroutineContext().ensureActive()
            if (op.isAborted && t !is BrowseTimeoutException) throw BrowseTimeoutException(t)
            reusable = !op.isAborted && isReusableFailure(t)
            throw t
        } finally {
            op.closeAllBut(channel)
            channel?.let { release(it, reusable) }
        }
    }

    private suspend fun acquire(op: BrowseOp): ChannelSftp {
        var refusals = 0
        while (true) {
            takeIdle()?.let {
                op.track(it)
                return it
            }
            val opened = withContext(Dispatchers.IO) { open(op) }
            if (opened != null) {
                synchronized(lock) {
                    if (closed) throw IOException("Sesión SFTP desconectada")
                    active.add(opened)
                }
                return opened
            }
            if (isAlone()) {
                // One closed a moment ago still counts for the server until what ran on it ends.
                if (++refusals > MAX_REFUSALS) throw JSchException("channel is not opened.")
                delay(REFUSAL_PAUSE_MILLIS)
                continue
            }
            op.whileQueued { awaitOther() }?.let {
                op.track(it)
                return it
            }
        }
    }

    private fun isAlone(): Boolean = synchronized(lock) { active.isEmpty() && idle == null }

    private fun takeIdle(): ChannelSftp? = synchronized(lock) {
        if (closed) throw IOException("Sesión SFTP desconectada")
        val candidate = idle ?: return null
        idle = null
        if (!candidate.isConnected) return null
        active.add(candidate)
        candidate
    }

    /** The channel another operation leaves; null when it closed it instead, so there may be room for a new one. */
    private suspend fun awaitOther(): ChannelSftp? {
        val waiter = synchronized(lock) {
            if (closed) throw IOException("Sesión SFTP desconectada")
            if (idle != null || active.isEmpty()) return null
            Waiter().also { waiters.addLast(it) }
        }
        try {
            return waiter.ready.await()
        } catch (ce: CancellationException) {
            val toClose = synchronized(lock) {
                waiters.remove(waiter)
                waiter.delivered?.let(::releaseLocked)
            }
            toClose?.disconnect()
            throw ce
        }
    }

    /** A new channel, or null when the server refuses it. */
    private fun open(op: BrowseOp): ChannelSftp? {
        val channel = session.openChannel("sftp") as ChannelSftp
        op.track(channel)
        try {
            channel.setLocalWindowSizeMax(FastSftpDownloader.SSH_WINDOW_SIZE_BYTES)
            channel.connectOrSayWhy(openTimeoutMs)
            return channel
        } catch (e: JSchException) {
            op.untrack(channel)
            if (session.isConnected && isChannelRefusedMessage(e.message.orEmpty())) return null
            throw e
        }
    }

    private fun release(channel: ChannelSftp, reusable: Boolean) {
        // Closed before anyone is told that the server has room for another.
        if (!reusable) channel.disconnect()
        synchronized(lock) { releaseLocked(channel) }?.disconnect()
    }

    /** Hands [channel] over to whoever waits for one, or keeps it; returns it when it has to be closed. */
    private fun releaseLocked(channel: ChannelSftp): ChannelSftp? {
        active.remove(channel)
        if (closed || !channel.isConnected) {
            while (waiters.isNotEmpty()) waiters.removeFirst().ready.complete(null)
            return channel
        }
        val next = waiters.removeFirstOrNull()
        if (next != null) {
            next.delivered = channel
            active.add(channel)
            next.ready.complete(channel)
            return null
        }
        if (idle != null) return channel
        idle = channel
        return null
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
        toClose.forEach { it.disconnect() }
    }

    private companion object {
        const val MAX_REFUSALS = 8
        const val REFUSAL_PAUSE_MILLIS = 250L
    }
}
