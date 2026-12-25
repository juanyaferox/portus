package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.outbound.ServerCopyResult
import sh.portus.domain.port.outbound.ServerShellOps
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Commands on the server over the same SSH connection (an `exec` channel). Only what the command
 * prints counts as proof: an account forced to SFTP (`ForceCommand internal-sftp`) accepts any
 * command, ignores it and exits 0, so an exit code alone would take a copy that never ran for done.
 */
internal class JschServerShell(private val session: Session) : ServerShellOps {

    override suspend fun canCopy(): Boolean = try {
        // The time limit runs on the I/O thread's clock, whoever calls (a test's clock is virtual).
        val probe = withContext(Dispatchers.IO) {
            withTimeoutOrNull(PROBE_TIMEOUT_MS) { exec("command -v cp >/dev/null 2>&1 && echo $DONE") }
        }
        probe != null && probe.exitStatus == 0 && DONE in probe.output
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    override suspend fun copy(from: RemotePath, to: RemotePath): ServerCopyResult = try {
        val run = exec(copyCommand(from, to))
        when {
            run.exitStatus == 0 && DONE in run.output -> ServerCopyResult.Copied
            run.exitStatus == EXISTS && DONE !in run.output -> ServerCopyResult.DestinationExists
            else -> ServerCopyResult.Failed("exit ${run.exitStatus}: ${run.output.take(200)}")
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        ServerCopyResult.Failed(e.message ?: e.javaClass.simpleName)
    }

    private class Run(val exitStatus: Int, val output: String)

    private suspend fun exec(command: String): Run = withContext(Dispatchers.IO) {
        val channel = session.openChannel("exec") as ChannelExec
        try {
            channel.setCommand(command)
            channel.setErrStream(Discard)
            val stdout = channel.inputStream
            channel.connect(CONNECT_TIMEOUT_MS)
            // EOF on stdin: the command reads nothing, and an SFTP server forced in its place ends.
            channel.outputStream.close()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (true) {
                ensureActive()
                if (stdout.available() > 0) {
                    val read = stdout.read(buffer)
                    if (read < 0) break
                    if (output.size() < MAX_OUTPUT_BYTES) output.write(buffer, 0, read)
                } else if (channel.isClosed) {
                    break
                } else {
                    delay(POLL_MS)
                }
            }
            Run(channel.exitStatus, output.toString(Charsets.UTF_8.name()))
        } finally {
            channel.disconnect()
        }
    }

    private object Discard : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    companion object {
        private const val DONE = "PORTUS_DONE"
        private const val EXISTS = 3
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val PROBE_TIMEOUT_MS = 15_000L
        private const val POLL_MS = 25L
        private const val MAX_OUTPUT_BYTES = 4 * 1024

        /** `cp -a` of [from] to [to], refusing (exit [EXISTS]) when [to] is already there; prints [DONE] once copied. */
        internal fun copyCommand(from: RemotePath, to: RemotePath): String {
            val src = shellQuote(from.value)
            val dst = shellQuote(to.value)
            return "[ -e $dst ] && exit $EXISTS; cp -a -- $src $dst && echo $DONE"
        }

        /** One shell word whatever the path holds: single quotes, each inner quote closed, escaped, reopened. */
        internal fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
    }
}
