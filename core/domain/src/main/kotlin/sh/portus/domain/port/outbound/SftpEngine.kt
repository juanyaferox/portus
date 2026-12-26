package sh.portus.domain.port.outbound

import kotlinx.coroutines.flow.Flow
import sh.portus.domain.model.ByteSpan
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import java.io.OutputStream

sealed interface HostKeyVerificationResult {
    data object Trusted : HostKeyVerificationResult
    data class Unknown(val fingerprint: HostKeyFingerprint) : HostKeyVerificationResult
    data class Mismatch(
        val expected: HostKeyFingerprint,
        val actual: HostKeyFingerprint,
    ) : HostKeyVerificationResult
}

fun interface HostKeyVerifier {
    suspend fun verify(
        host: String,
        port: Int,
        fingerprint: HostKeyFingerprint,
    ): HostKeyVerificationResult

    /**
     * The key already trusted for this server, if any. A server may have one key per algorithm: the
     * engine must ask for this one first, or a known server would look like one whose key changed.
     */
    suspend fun trustedKey(host: String, port: Int): HostKeyFingerprint? = null
}

/**
 * Driven Port for the wire SFTP protocol.
 * Kept intentionally thin so swapping :adapters:sftp-jsch -> :adapters:sftp-rust
 * requires zero changes to session pooling, TOFU policy, or UI.
 */
interface SftpEngine {
    suspend fun connect(
        target: ConnectionTarget,
        credentials: ResolvedCredentials,
        hostKeyVerifier: HostKeyVerifier,
    ): DomainResult<SftpSession, SftpError>
}

interface SftpBrowserOps {
    suspend fun homeDirectory(): DomainResult<RemotePath, SftpError>
    suspend fun realPath(path: RemotePath): DomainResult<RemotePath, SftpError>
    suspend fun listDirectory(path: RemotePath): DomainResult<List<RemoteNode>, SftpError>
    suspend fun stat(path: RemotePath): DomainResult<RemoteNode, SftpError>
    suspend fun mkdir(path: RemotePath): DomainResult<Unit, SftpError>

    /** Creates an empty file at [path]; fails with [SftpError.AlreadyExists] and leaves it if one is there. */
    suspend fun createFile(path: RemotePath): DomainResult<Unit, SftpError>

    /**
     * Renames or moves [from] to [to]; fails with [SftpError.AlreadyExists] and leaves both if [to] is
     * taken. With [replace] a file at [to] is replaced in one step, on the servers that can do it; the
     * others still fail.
     */
    suspend fun rename(from: RemotePath, to: RemotePath, replace: Boolean = false): DomainResult<Unit, SftpError>
    suspend fun delete(path: RemotePath, recursive: Boolean = true): DomainResult<Unit, SftpError>
    suspend fun chmod(path: RemotePath, permissions: PosixPermissions): DomainResult<Unit, SftpError>

    /**
     * Copies [from], a folder whole, to [to]; fails with [SftpError.AlreadyExists] and leaves [to] if it
     * is there. Links are copied as links. Pipes, sockets and devices inside a folder are left out.
     */
    suspend fun copy(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError>

    /** Bytes this account can still write to the disk [path] is on; null when the server does not say. */
    suspend fun freeBytes(path: RemotePath): Long? = null

    /** Whether the server lets the file at [path] be written: opens it to write and closes it, untouched. */
    suspend fun checkWritable(path: RemotePath): DomainResult<Unit, SftpError>

    /** Gives [to] the owner and the group of [from], each one only if the server lets: most users may not. */
    suspend fun copyOwnership(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError>
}

/**
 * Thread-safe positional write sink (typically backed by POSIX pwrite / NIO FileChannel).
 * Enables parallel multi-connection segmented SFTP downloads with O(1) RAM and zero temp copies.
 */
interface RandomAccessSink {
    fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int)
    fun flush() = Unit
}

/**
 * Local content to upload (SAF document, shared file...), read by absolute position so an
 * interrupted upload can resume from any offset without reopening the source.
 */
interface UploadSource {
    /** Size in bytes, or -1 when the provider does not report it. */
    val sizeBytes: Long

    /** When it was last modified on the device; zero when the provider does not say. */
    val modifiedAtEpochMillis: Long get() = 0L

    /** Whether [readAt] accepts any position (false for forward-only streams such as pipes). */
    val isSeekable: Boolean get() = true

    /**
     * Reads up to [length] bytes starting at [position] into [buffer].
     * Returns the number of bytes read, or -1 at end of file.
     */
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int

    fun close() = Unit
}

/** A file that is [sizeBytes] long, as far as its listing says. */
class SmallFile(val path: RemotePath, val sizeBytes: Int)

/** A file to create at [destination] with [contents], written to [temporary] first. Zero for a date nobody knows. */
class SmallUpload(
    val destination: RemotePath,
    val temporary: RemotePath,
    val contents: ByteArray,
    val modifiedAtEpochMillis: Long = 0L,
)

/**
 * Segregated capability interface for streaming & pipelined transfers.
 * Implementations should open independent SFTP channels/sessions per transfer so
 * multiple downloads run concurrently without blocking directory browsing.
 */
interface SftpTransferOps {
    fun readChunks(path: RemotePath, chunkSizeBytes: Int = 64 * 1024): Flow<ByteArray>
    suspend fun writeChunks(path: RemotePath, chunks: Flow<ByteArray>): DomainResult<Long, SftpError>

    /**
     * Writes [path], from [startOffset] to its end, into [destination] in order; a [destination] that
     * blocks holds the download back. Returns the bytes written.
     */
    suspend fun downloadTo(
        path: RemotePath,
        destination: OutputStream,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
        startOffset: Long = 0L,
    ): DomainResult<Long, SftpError>

    /**
     * Downloads [path] with positional writes. Spans listed in [skip] are already persisted
     * locally (resume after a dropped connection) and must not be requested again.
     * [onProgress] reports the bytes of the whole file that are done, skipped spans included.
     */
    suspend fun downloadToRandomAccess(
        path: RemotePath,
        destination: RandomAccessSink,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
        skip: List<ByteSpan> = emptyList(),
    ): DomainResult<Long, SftpError> {
        if (skip.isNotEmpty()) {
            return DomainResult.err(SftpError.Failed(FailureReason.NOT_RESUMABLE))
        }
        return downloadTo(
            path = path,
            destination = object : OutputStream() {
                private var position = 0L
                override fun write(b: Int) {
                    val single = byteArrayOf(b.toByte())
                    destination.writeAt(position, single, 0, 1)
                    position += 1L
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (len <= 0) return
                    destination.writeAt(position, b, off, len)
                    position += len
                }

                override fun flush() {
                    destination.flush()
                }
            },
            onProgress = onProgress,
            isCancelled = isCancelled,
        )
    }

    /**
     * Uploads [source] into [destination] starting at [startOffset] (resume) using pipelined writes.
     * When [truncate] is true the remote file is created/emptied first; otherwise it is opened
     * for in-place writes so already uploaded bytes are kept.
     * The file ends up with the date of [source]; a server that refuses to set it still gets the file.
     * [onProgress] reports acknowledged bytes of the whole file (offset included).
     */
    suspend fun uploadFrom(
        destination: RemotePath,
        source: UploadSource,
        startOffset: Long = 0L,
        truncate: Boolean = true,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): DomainResult<Long, SftpError> =
        DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))

    /**
     * The contents of [files], many of them in the round trips of one. All are held in memory, so the
     * caller keeps them few and small. Any that can not be read, or is not exactly as long as it said,
     * is missing (all of them, for an engine that can not do this): [downloadTo] takes it or says why not.
     */
    suspend fun readSmallFiles(
        files: List<SmallFile>,
        isCancelled: () -> Boolean = { false },
    ): Map<RemotePath, ByteArray> = emptyMap()

    /**
     * Creates [files], many of them in the round trips of one, and returns the destinations of the ones
     * that are whole and in place. Any other leaves nothing behind, if the server can still be asked:
     * [uploadFrom] takes it or says why not. On servers that keep to SFTP, a name that is taken is one of those.
     */
    suspend fun writeSmallFiles(
        files: List<SmallUpload>,
        isCancelled: () -> Boolean = { false },
    ): Set<RemotePath> = emptySet()

    /**
     * Reads at most [maxBytes] bytes of [path] starting at [offset] (text previews, thumbnails).
     * Returns fewer bytes when the end of file is reached.
     */
    suspend fun readRange(
        path: RemotePath,
        offset: Long,
        maxBytes: Int,
    ): DomainResult<ByteArray, SftpError> =
        DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
}

interface SftpSession : SftpBrowserOps {
    val isAlive: Boolean
    val transferOps: SftpTransferOps? get() = null

    /** Commands run on the server over the same SSH connection; null when the engine has none. */
    val serverShell: ServerShellOps? get() = null

    /**
     * Copies [from] to [to] inside the server by SFTP alone (its `copy-data` extension), so no byte
     * passes through the phone and the account needs no permission to run commands.
     * Null when it was not copied but another way may work: the server does not offer it or would not
     * do it, or [to] is taken. An error is one that any other way would meet too. Unless the link
     * dropped, neither leaves anything half copied.
     */
    suspend fun copyData(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError>? = null
    suspend fun close()
}

/**
 * What the server can do by itself, outside SFTP, over the same SSH connection. Accounts limited
 * to SFTP can not run commands, so every call may simply fail.
 */
interface ServerShellOps {
    /** Whether this account may run `cp` on the server (a harmless probe; false on any failure). */
    suspend fun canCopy(): Boolean

    /** Copies [from] to [to] with the server's own `cp`, so no byte passes through the phone. */
    suspend fun copy(from: RemotePath, to: RemotePath): ServerCopyResult
}

sealed interface ServerCopyResult {
    data object Copied : ServerCopyResult

    /** [to] is already there; nothing was touched. */
    data object DestinationExists : ServerCopyResult

    /** The command could not run or `cp` failed; [detail] is only for debugging. */
    data class Failed(val detail: String) : ServerCopyResult
}
