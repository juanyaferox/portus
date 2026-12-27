package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.UploadSource
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/**
 * Pipelined SFTP v3 uploader over a raw `subsystem sftp` channel (same zero-copy frame parser as the
 * downloader).
 *
 * - Writes ~252 KB `SSH_FXP_WRITE` requests with explicit offsets (never `APPEND`), keeping up to
 *   [MAX_IN_FLIGHT_WRITES] unacknowledged so the link stays full on high-latency VPNs; JSch blocks on
 *   the remote SSH window, which gives natural flow control.
 * - Resumes at any offset of an existing remote file (`truncate = false`).
 * - Waits for the server's `CLOSE` status, so success means the data is on the server's disk.
 * - Runs on a pooled transfer connection when available so browsing stays responsive.
 */
internal class FastSftpUploader(
    private val primarySession: Session,
    private val sessionPool: TransferSessionPool,
    private val errorMapper: (Throwable, RemotePath?, Boolean) -> SftpError,
    private val telemetry: ((String) -> Unit)? = null,
) {
    suspend fun upload(
        destination: RemotePath,
        source: UploadSource,
        startOffset: Long,
        truncate: Boolean,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
        isCancelled: () -> Boolean,
    ): DomainResult<Long, SftpError> = withContext(Dispatchers.IO) {
        if (!primarySession.isConnected) {
            return@withContext DomainResult.err(SftpError.Disconnected("Sesión SSH cerrada"))
        }
        if (isCancelled()) return@withContext DomainResult.err(SftpError.Cancelled)

        val pooledSession = sessionPool.acquireOrNull()
        val activeSession = pooledSession?.session ?: primarySession
        var channel: FastSftpDownloader.DirectSftpChannel? = null
        var sessionBroken = false
        val startedNanos = System.nanoTime()
        val firstOffset = startOffset.coerceAtLeast(0L)

        try {
            val pending = ConcurrentHashMap<Int, Int>(256)
            val inFlight = AtomicInteger(0)
            val acknowledged = AtomicLong(firstOffset)
            val streamError = AtomicReference<Throwable?>(null)
            val senderThread = AtomicReference<Thread?>(Thread.currentThread())
            val totalSize = source.sizeBytes

            fun wakeSender() {
                senderThread.get()?.let(LockSupport::unpark)
            }

            val sink = FastSftpDownloader.DirectSftpFrameSink(
                onDataStart = { _, _ -> },
                onDataBytes = { _, _, _ -> },
                onDataEnd = {},
                onStatus = { respId, code, message ->
                    val length = pending.remove(respId)
                    if (code == FastSftpDownloader.SSH_FX_OK) {
                        if (length != null) onProgress(acknowledged.addAndGet(length.toLong()), totalSize)
                    } else {
                        streamError.compareAndSet(null, FastSftpDownloader.SftpProtocolException(code, message))
                    }
                    inFlight.decrementAndGet()
                    wakeSender()
                },
                onStreamError = { error ->
                    streamError.compareAndSet(null, error)
                    wakeSender()
                },
                onStreamClosed = { wakeSender() },
            )

            val flags = FastSftpDownloader.SSH_FXF_WRITE or FastSftpDownloader.SSH_FXF_CREAT or
                (if (truncate) FastSftpDownloader.SSH_FXF_TRUNC else 0)
            channel = FastSftpDownloader.DirectSftpChannel.open(activeSession, destination.value, sink, flags)
            onProgress(firstOffset, totalSize)

            val buffer = ByteArray(UPLOAD_CHUNK_BYTES)
            var position = firstOffset
            var sourceExhausted = false

            // A server that takes nothing more blocks the writer in JSch, where only closing the channel reaches it.
            val writing = channel
            cuttable(givesUp = isCancelled, cut = { writing.closeQuietly(sendClose = false) }) {
                while (currentCoroutineContext().isActive && !isCancelled() && streamError.get() == null) {
                    var sentAny = false
                    while (
                        !sourceExhausted &&
                        inFlight.get() < MAX_IN_FLIGHT_WRITES &&
                        !isCancelled() &&
                        streamError.get() == null
                    ) {
                        val read = readFully(source, position, buffer)
                        if (read <= 0) {
                            sourceExhausted = true
                            break
                        }
                        val reqId = writing.nextReqId()
                        pending[reqId] = read
                        inFlight.incrementAndGet()
                        // Blocks while the server's SSH window is full: natural back-pressure.
                        writing.writeWriteRequest(reqId, position, buffer, 0, read)
                        position += read
                        sentAny = true
                        if (totalSize >= 0L && position >= totalSize) {
                            sourceExhausted = true
                        }
                    }
                    if (sentAny) writing.flushOut()

                    if (sourceExhausted && inFlight.get() <= 0) break
                    if (sink.isClosed && inFlight.get() > 0) {
                        throw IOException("Canal SFTP cerrado con ${inFlight.get()} escrituras pendientes")
                    }
                    senderThread.set(Thread.currentThread())
                    if (inFlight.get() >= MAX_IN_FLIGHT_WRITES || sourceExhausted) {
                        LockSupport.parkNanos(25_000_000L)
                    }
                }
            }

            streamError.get()?.let { throw it }
            if (isCancelled()) return@withContext DomainResult.err(SftpError.Cancelled)

            sftpSecondsOf(source.modifiedAtEpochMillis)?.let(channel::setModified)

            val closing = channel
            channel = null
            val closeStatus = closing.closeAndAwaitStatus()
            if (closeStatus != FastSftpDownloader.SSH_FX_OK) {
                throw FastSftpDownloader.SftpProtocolException(closeStatus, "El servidor no pudo cerrar el archivo subido")
            }

            onProgress(position, if (totalSize >= 0L) totalSize else position)
            val uploaded = position - firstOffset
            val elapsedMs = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(1L)
            telemetry?.invoke(
                "upload bytes=$uploaded from=$firstOffset elapsedMs=$elapsedMs " +
                    "speedMBs=${"%.1f".format((uploaded / (1024.0 * 1024.0)) / (elapsedMs / 1000.0))} " +
                    "pooled=${pooledSession != null}",
            )
            DomainResult.ok(position)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: FastSftpDownloader.SftpProtocolException) {
            DomainResult.err(e.toSftpError(destination))
        } catch (t: Throwable) {
            if (isConnectionBreak(t, activeSession)) sessionBroken = true
            DomainResult.err(errorMapper(t, destination, isCancelled()))
        } finally {
            channel?.closeQuietly(sendClose = !isCancelled() && !sessionBroken)
            if (pooledSession != null) {
                if (sessionBroken || !pooledSession.isConnected) {
                    sessionPool.discard(pooledSession)
                } else {
                    sessionPool.release(pooledSession)
                }
            }
        }
    }

    /** Fills [buffer] from [source] at [position]; returns bytes read or -1 at end of file. */
    private fun readFully(source: UploadSource, position: Long, buffer: ByteArray): Int {
        var filled = 0
        var emptyReads = 0
        while (filled < buffer.size) {
            val n = try {
                source.readAt(position + filled, buffer, filled, buffer.size - filled)
            } catch (e: Exception) {
                throw KnownFailureException(FailureReason.LOCAL_FILE_UNREADABLE, e)
            }
            if (n < 0) break
            if (n == 0) {
                // A well-behaved source never returns 0 for a non-empty request; do not spin forever.
                if (filled > 0 || ++emptyReads >= 3) break
                continue
            }
            filled += n
        }
        return if (filled == 0) -1 else filled
    }

    private fun isConnectionBreak(t: Throwable, session: Session): Boolean {
        if (!session.isConnected) return true
        return t is SocketException || t is EOFException || t is JSchException
    }

    companion object {
        /** Stays below OpenSSH sftp-server's 256 KiB message limit once headers are added. */
        const val UPLOAD_CHUNK_BYTES: Int = 252 * 1024
        const val MAX_IN_FLIGHT_WRITES: Int = 48
    }
}

/** The date SFTP v3 can hold, in seconds from 1970 to 2106; with none, a file keeps that of its upload. */
internal fun sftpSecondsOf(epochMillis: Long): Int? = (epochMillis / 1000L).takeIf { it in 1L..0xFFFF_FFFFL }?.toInt()
