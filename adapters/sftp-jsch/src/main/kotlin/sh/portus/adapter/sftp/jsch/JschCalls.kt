package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.Channel
import com.jcraft.jsch.JSchException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

private const val WATCH_MILLIS = 50L

private enum class CallPhase { RUNNING, CUT, OVER }

/**
 * Runs [block], whose JSch calls block their thread and notice neither a cancellation nor an interrupt,
 * only their channel closing: [cut] closes it when the coroutine is cancelled or once [givesUp].
 * It is repeated until [block] ends, since a channel still being opened can not be closed yet; it is
 * never called once [block] has ended, nor after this returns.
 */
internal suspend fun <T> cuttable(givesUp: () -> Boolean, cut: () -> Unit, block: suspend () -> T): T = coroutineScope {
    val phase = AtomicReference(CallPhase.RUNNING)
    // UNDISPATCHED: it is inside its `try` before [block] can block, however soon the cancellation comes.
    val watchdog = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            while (!givesUp()) delay(WATCH_MILLIS)
        } finally {
            if (phase.compareAndSet(CallPhase.RUNNING, CallPhase.CUT)) {
                withContext(NonCancellable) {
                    while (phase.get() == CallPhase.CUT) {
                        cut()
                        delay(WATCH_MILLIS)
                    }
                }
            }
        }
    }
    try {
        block()
    } finally {
        phase.set(CallPhase.OVER)
        watchdog.cancel()
    }
}

/**
 * [Channel.connect], telling a server that does not answer (worth trying again) from one that says no
 * ([isChannelRefusedMessage]): JSch words both the same.
 */
internal fun Channel.connectOrSayWhy(timeoutMillis: Int) {
    try {
        connect(timeoutMillis)
    } catch (e: JSchException) {
        throw if (!isClosed && NOT_OPENED in e.message.orEmpty()) JSchException("channel open: timeout", e) else e
    }
}

/** What JSch says when a channel does not open; only a refused one is closed as well. */
private const val NOT_OPENED = "channel is not opened"

/** The server refused a channel, or the subsystem on it. */
internal fun isChannelRefusedMessage(msg: String): Boolean =
    NOT_OPENED in msg || ("failed to send" in msg && "request" in msg)
