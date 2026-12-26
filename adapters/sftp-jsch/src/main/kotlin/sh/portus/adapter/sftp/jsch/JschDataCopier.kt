package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelSubsystem
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Copies inside the server with `copy-data` (OpenSSH 9.0+): the server moves the bytes between two files
 * open on one channel. JSch can not send it, so all that writes goes over a raw channel of its own,
 * [RawSftp]. The [browser] channel only reads what there is to copy, one request at a time under its
 * [lock], so the user can go on browsing meanwhile.
 */
internal class JschDataCopier(
    private val session: Session,
    private val browser: ChannelSftp,
    private val lock: Mutex,
    private val errorMapper: (SftpException, RemotePath?) -> SftpError,
) {
    suspend fun copy(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError>? = withContext(Dispatchers.IO) {
        if (browser.getExtension(COPY_DATA) != COPY_DATA_VERSION) return@withContext null
        val copy = Copy(from, to)
        try {
            val copied = RawSftp(session).use { copy.run { it.copyAll() } }
            if (copied) DomainResult.ok(Unit) else null
        } catch (e: Exception) {
            copy.undo()
            if (e is CancellationException) throw e
            val error = when {
                // JSch closes this channel first when the link drops, before the one that reports it.
                !session.isConnected || !browser.isConnected -> SftpError.Disconnected(e.message)
                e is SftpException -> errorMapper(e, copy.current)
                else -> null
            }
            val isFinal = error is SftpError.Disconnected || error is SftpError.PermissionDenied || error is SftpError.NotFound
            if (error != null && isFinal) DomainResult.err(error) else null
        }
    }

    private class Made(val path: RemotePath, val attrs: SftpATTRS)

    private inner class Copy(private val from: RemotePath, private val target: RemotePath) {
        /** The item being copied. */
        var current: RemotePath = from
            private set

        /** What this copy has created, in order: that, and only that, is deleted if it does not end. */
        private val made = ArrayList<Made>()
        private var targetAbsent = false

        private inline fun <T> trackCreate(
            path: RemotePath,
            attrs: SftpATTRS,
            succeeded: (T) -> Boolean,
            create: () -> T,
        ): T {
            val entry = Made(path, attrs)
            if (path != target || targetAbsent) made += entry
            val reply = create()
            if (succeeded(reply)) {
                if (entry !in made) made += entry
            } else {
                made.remove(entry)
            }
            return reply
        }

        suspend fun RawSftp.copyAll(): Boolean {
            val attrs = lock.withLock { browser.lstat(from.quoted) }
            if (attrs.isSpecial) throw IOException("Not a file, folder or link")
            // Check before creating anything so an existing target is untouched and an interrupted create of a new target can be undone.
            val check = ask(SftpRequest(SSH_FXP_LSTAT) { writePath(target) })
            if (check.isAttrs) return false
            targetAbsent = check.statusCode == ChannelSftp.SSH_FX_NO_SUCH_FILE
            copyItem(from, target, attrs)
            // At the end and from the inside out: a read-only folder takes no more files, nor lets them be deleted.
            made.asReversed().filter { it.attrs.isDir }.chunked(MAX_REQUESTS_AT_ONCE) { folders ->
                ask(folders.map { SftpRequest(SSH_FXP_SETSTAT) { writePath(it.path); writeModeAndDates(it.attrs) } })
            }
            // Cancelled during its last request, it is as unwanted as one cancelled before.
            currentCoroutineContext().ensureActive()
            return true
        }

        /** Over a new channel: the one of the copy may be what failed. */
        fun undo() {
            if (made.isEmpty()) return
            runCatching {
                RawSftp(session).use { sftp ->
                    made.asReversed().chunked(MAX_REQUESTS_AT_ONCE) { items ->
                        sftp.ask(items.map { SftpRequest(if (it.attrs.isDir) SSH_FXP_RMDIR else SSH_FXP_REMOVE) { writePath(it.path) } })
                    }
                }
            }
        }

        private suspend fun RawSftp.copyItem(from: RemotePath, to: RemotePath, attrs: SftpATTRS) {
            currentCoroutineContext().ensureActive()
            current = from
            when {
                attrs.isLink -> copyLink(from, to, attrs)
                attrs.isDir -> copyFolder(from, to, attrs)
                else -> copyFile(from, to, attrs)
            }
        }

        private suspend fun RawSftp.copyFolder(from: RemotePath, to: RemotePath, attrs: SftpATTRS) {
            val reply = trackCreate(to, attrs, { it.isOk }) {
                ask(SftpRequest(SSH_FXP_MKDIR) { writePath(to); writeCreateMode(attrs, OWNER_MAY_ALL) })
            }
            if (!reply.isOk) {
                current = to
                reply.orThrow()
            }
            for (raw in lock.withLock { browser.ls(from.quoted) }) {
                val lsEntry = raw as? ChannelSftp.LsEntry ?: continue
                val child = from.entry(lsEntry.filename) ?: continue
                // Opening a pipe blocks until someone writes to it; and a folder copied into itself never ends.
                if (lsEntry.attrs.isSpecial || child == target) continue
                copyItem(child, to.resolve(child.name), lsEntry.attrs)
            }
        }

        private suspend fun RawSftp.copyLink(from: RemotePath, to: RemotePath, attrs: SftpATTRS) {
            val pointsTo = lock.withLock { browser.readlink(from.quoted) }
            val reply = trackCreate(to, attrs, { it.isOk }) {
                ask(SftpRequest(SSH_FXP_SYMLINK) { writeField(pointsTo.toByteArray()); writePath(to) })
            }
            // A disk without links (FAT, exFAT) gets the rest of the folder.
            if (!reply.isOk && to == target) {
                current = to
                reply.orThrow()
            }
        }

        private suspend fun RawSftp.copyFile(from: RemotePath, to: RemotePath, attrs: SftpATTRS) {
            val (source, copy) = trackCreate(to, attrs, { (_, dst) -> dst.isHandle }) {
                ask(
                    listOf(
                        SftpRequest(SSH_FXP_OPEN) { writePath(from); writeInt(SSH_FXF_READ); writeInt(0) },
                        SftpRequest(SSH_FXP_OPEN) {
                            writePath(to)
                            writeInt(SSH_FXF_WRITE or SSH_FXF_CREAT or SSH_FXF_EXCL)
                            writeCreateMode(attrs, OWNER_MAY_WRITE)
                        },
                    ),
                )
            }
            val read = source.handleOrThrow()
            current = to
            val write = copy.handleOrThrow()
            fun copyData(offset: Long, length: Long) = SftpRequest(SSH_FXP_EXTENDED) {
                writeField(COPY_DATA.toByteArray())
                writeField(read)
                writeLong(offset)
                writeLong(length)
                writeField(write)
                writeLong(offset)
            }

            var offset = 0L
            while (attrs.size - offset > BYTES_PER_REQUEST) {
                ask(copyData(offset, BYTES_PER_REQUEST)).orThrow()
                offset += BYTES_PER_REQUEST
                currentCoroutineContext().ensureActive()
            }
            // Length 0 is «to the end», wherever it is by now: the size comes from a listing made a while ago.
            val replies = ask(
                listOf(
                    copyData(offset, 0L),
                    SftpRequest(SSH_FXP_FSETSTAT) { writeField(write); writeModeAndDates(attrs) },
                    SftpRequest(SSH_FXP_CLOSE) { writeField(read) },
                    SftpRequest(SSH_FXP_CLOSE) { writeField(write) },
                ),
            )
            replies.first().orThrow()
            replies.last().orThrow()
        }
    }

    private val SftpATTRS.isSpecial: Boolean get() = isFifo || isSock || isChr || isBlk

    private fun DataOutputStream.writeCreateMode(attrs: SftpATTRS, ensureOwnerBits: Int) {
        if ((attrs.flags and SftpATTRS.SSH_FILEXFER_ATTR_PERMISSIONS) != 0) {
            writeInt(SftpATTRS.SSH_FILEXFER_ATTR_PERMISSIONS)
            writeInt((attrs.permissions and RWX_FOR_ALL) or ensureOwnerBits)
        } else {
            writeInt(0)
        }
    }

    private fun DataOutputStream.writeModeAndDates(attrs: SftpATTRS) {
        val hasMode = (attrs.flags and SftpATTRS.SSH_FILEXFER_ATTR_PERMISSIONS) != 0
        val hasDates = (attrs.flags and SftpATTRS.SSH_FILEXFER_ATTR_ACMODTIME) != 0
        var flags = 0
        if (hasMode) flags = flags or SftpATTRS.SSH_FILEXFER_ATTR_PERMISSIONS
        if (hasDates) flags = flags or SftpATTRS.SSH_FILEXFER_ATTR_ACMODTIME
        writeInt(flags)
        if (hasMode) writeInt(attrs.permissions and RWX_FOR_ALL)
        if (hasDates) {
            writeInt(attrs.aTime)
            writeInt(attrs.mTime)
        }
    }

    private companion object {
        const val COPY_DATA = "copy-data"
        const val COPY_DATA_VERSION = "1"

        /** Little enough for a slow disk to answer, and for a cancelled copy to stop, in a few seconds. */
        const val BYTES_PER_REQUEST = 64L * 1024 * 1024
        const val MAX_REQUESTS_AT_ONCE = 128

        const val RWX_FOR_ALL = 0x1FF
        const val OWNER_MAY_WRITE = 0x80
        const val OWNER_MAY_ALL = 0x1C0

        const val SSH_FXP_OPEN = 3
        const val SSH_FXP_CLOSE = 4
        const val SSH_FXP_LSTAT = 7
        const val SSH_FXP_SETSTAT = 9
        const val SSH_FXP_FSETSTAT = 10
        const val SSH_FXP_REMOVE = 13
        const val SSH_FXP_MKDIR = 14
        const val SSH_FXP_RMDIR = 15
        const val SSH_FXP_SYMLINK = 20
        const val SSH_FXP_EXTENDED = 200

        const val SSH_FXF_READ = 0x01
        const val SSH_FXF_WRITE = 0x02
        const val SSH_FXF_CREAT = 0x08
        const val SSH_FXF_EXCL = 0x20
    }
}

private class SftpRequest(val type: Int, fields: DataOutputStream.() -> Unit) {
    val body: ByteArray = ByteArrayOutputStream().also { DataOutputStream(it).fields() }.toByteArray()
}

private fun DataOutputStream.writeField(bytes: ByteArray) {
    writeInt(bytes.size)
    write(bytes)
}

private fun DataOutputStream.writePath(path: RemotePath) = writeField(path.value.toByteArray())

private class SftpReply(private val type: Int, private val body: ByteArray) {
    val isHandle: Boolean get() = type == SSH_FXP_HANDLE
    val isAttrs: Boolean get() = type == SSH_FXP_ATTRS
    val statusCode: Int? get() = if (type == SSH_FXP_STATUS && body.size >= 4) intAt(0) else null
    val isOk: Boolean get() = statusCode == ChannelSftp.SSH_FX_OK

    fun handleOrThrow(): ByteArray = if (isHandle) field(0) else throw failure()

    fun orThrow() {
        if (!isOk) throw failure()
    }

    private fun failure(): Exception =
        if (type == SSH_FXP_STATUS && body.size >= 4) {
            val message = if (body.size >= 8) String(field(4)) else ""
            SftpException(intAt(0), message)
        } else {
            IOException("Unexpected SFTP reply $type")
        }

    private fun intAt(at: Int): Int = ByteBuffer.wrap(body).getInt(at)
    private fun field(at: Int): ByteArray = body.copyOfRange(at + 4, at + 4 + intAt(at))

    private companion object {
        const val SSH_FXP_STATUS = 101
        const val SSH_FXP_HANDLE = 102
        const val SSH_FXP_ATTRS = 105
    }
}

/** An SFTP v3 channel for requests [ChannelSftp] does not make. Blocks until the server answers or the link closes. */
private class RawSftp(session: Session) : Closeable {
    private val channel = (session.openChannel("subsystem") as ChannelSubsystem).apply { setSubsystem("sftp") }
    private val input = DataInputStream(channel.inputStream)
    private val output = DataOutputStream(BufferedOutputStream(channel.outputStream))

    // INIT is a request like the others with the protocol version where they have their number.
    private var nextId = SFTP_VERSION

    init {
        try {
            channel.connect(CONNECT_TIMEOUT_MS)
            ask(SftpRequest(SSH_FXP_INIT) {})
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun ask(request: SftpRequest): SftpReply = ask(listOf(request)).single()

    /** Sends [requests] together, so they cost one round trip, and returns their replies in the same order. */
    fun ask(requests: List<SftpRequest>): List<SftpReply> {
        val ids = requests.map { request ->
            output.writeInt(1 + 4 + request.body.size)
            output.writeByte(request.type)
            output.writeInt(nextId)
            output.write(request.body)
            nextId++
        }
        output.flush()
        val replies = ids.associate { readReply() }
        return ids.map { replies[it] ?: throw IOException("The server answered something else") }
    }

    private fun readReply(): Pair<Int, SftpReply> {
        val length = input.readInt()
        if (length !in 5..MAX_REPLY_BYTES) throw IOException("SFTP reply of $length bytes")
        val type = input.readUnsignedByte()
        val id = input.readInt()
        return id to SftpReply(type, ByteArray(length - 5).also(input::readFully))
    }

    override fun close() = channel.disconnect()

    private companion object {
        const val SFTP_VERSION = 3
        const val SSH_FXP_INIT = 1
        const val CONNECT_TIMEOUT_MS = 15_000
        const val MAX_REPLY_BYTES = 256 * 1024
    }
}
