package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.ChannelSubsystem
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import sh.portus.domain.model.RemotePath
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One request: its packet type, and what goes after its id. */
internal class SftpRequest private constructor(val type: Int, val fields: ByteArray) {
    companion object {
        fun openFile(path: RemotePath, flags: Int) = request(3) { string(path.bytes); writeInt(flags); writeInt(0) }
        fun close(handle: ByteArray) = request(4) { string(handle) }
        fun read(handle: ByteArray, offset: Long, length: Int) = request(5) { string(handle); writeLong(offset); writeInt(length) }
        fun write(handle: ByteArray, contents: ByteArray) = request(6) { string(handle); writeLong(0L); string(contents) }
        fun setDates(handle: ByteArray, seconds: Int) = request(10) { string(handle); writeInt(8); writeInt(seconds); writeInt(seconds) }
        fun openFolder(path: RemotePath) = request(11) { string(path.bytes) }
        fun readFolder(handle: ByteArray) = request(12) { string(handle) }
        fun remove(path: RemotePath) = request(13) { string(path.bytes) }
        fun stat(path: RemotePath) = request(17) { string(path.bytes) }
        fun rename(from: RemotePath, to: RemotePath) = request(18) { string(from.bytes); string(to.bytes) }
        fun readLink(path: RemotePath) = request(19) { string(path.bytes) }

        private val RemotePath.bytes get() = value.encodeToByteArray()

        private fun DataOutputStream.string(bytes: ByteArray) {
            writeInt(bytes.size)
            write(bytes)
        }

        private inline fun request(type: Int, fields: DataOutputStream.() -> Unit) =
            SftpRequest(type, ByteArrayOutputStream().also { DataOutputStream(it).fields() }.toByteArray())
    }
}

/** What a listing or a look at a file says of it; whatever the server leaves out is zero. */
internal class SftpAttrs(
    val size: Long,
    val uId: Int,
    val gId: Int,
    val permissions: Int,
    val aTime: Int,
    val mTime: Int,
    val hasPermissions: Boolean,
    val hasDates: Boolean,
) {
    constructor(attrs: SftpATTRS) : this(
        size = attrs.size,
        uId = attrs.uId,
        gId = attrs.gId,
        permissions = attrs.permissions,
        aTime = attrs.aTime,
        mTime = attrs.mTime,
        hasPermissions = attrs.flags and SftpATTRS.SSH_FILEXFER_ATTR_PERMISSIONS != 0,
        hasDates = attrs.flags and SftpATTRS.SSH_FILEXFER_ATTR_ACMODTIME != 0,
    )

    val isDir: Boolean get() = permissions and FILE_TYPE == FOLDER
    val isLink: Boolean get() = permissions and FILE_TYPE == LINK

    /** A pipe, a socket or a device: there is nothing in it to read or copy. */
    val isSpecial: Boolean get() = permissions and FILE_TYPE in SPECIAL

    private companion object {
        const val FILE_TYPE = 0xF000
        const val FOLDER = 0x4000
        const val LINK = 0xA000

        /** Pipe, character device, block device and socket. */
        val SPECIAL = setOf(0x1000, 0x2000, 0x6000, 0xC000)
    }
}

/** One name of a listing. */
internal class SftpEntry(val filename: String, val longname: String?, val attrs: SftpAttrs)

/** One answer: its packet type, and what came after the id. Each reader gives null for an answer of another kind. */
internal class SftpReply(private val type: Int, private val body: ByteBuffer) {
    val isOk: Boolean get() = status == 0
    val isEnd: Boolean get() = status == 1

    fun handle(): ByteArray? = if (type == HANDLE) string() else null
    fun data(): ByteArray? = if (type == DATA) string() else null
    fun attrs(): SftpAttrs? = if (type == ATTRS) readAttrs() else null
    fun entries(): List<SftpEntry>? =
        if (type == NAME) List(body.getInt()) { SftpEntry(string().decodeToString(), string().decodeToString(), readAttrs()) } else null

    private val status: Int? get() = if (type == STATUS) body.getInt(0) else null

    private fun string() = ByteArray(body.getInt()).also { body.get(it) }

    private fun readAttrs(): SftpAttrs {
        val flags = body.getInt()
        val size = if (flags and 1 != 0) body.getLong() else 0L
        val (uId, gId) = if (flags and 2 != 0) body.getInt() to body.getInt() else 0 to 0
        val permissions = if (flags and 4 != 0) body.getInt() else 0
        val (aTime, mTime) = if (flags and 8 != 0) body.getInt() to body.getInt() else 0 to 0
        if (flags < 0) repeat(body.getInt()) { string(); string() }
        return SftpAttrs(size, uId, gId, permissions, aTime, mTime, hasPermissions = flags and 4 != 0, hasDates = flags and 8 != 0)
    }

    private companion object {
        const val STATUS = 101
        const val HANDLE = 102
        const val DATA = 103
        const val NAME = 104
        const val ATTRS = 105
    }
}

/**
 * An SFTP channel that sends many requests in one go and then waits for all their answers, so that a
 * hundred of them take the round trip of one. JSch's own channel waits for each answer before asking again.
 *
 * It has no deadlines: like any other JSch call, [ask] ends early only when somebody [close]s the channel.
 */
internal class SftpBatch(
    session: Session,
    /** Called whenever the server answers or takes something. */
    private val onProgress: () -> Unit,
) {
    val channel = (session.openChannel("subsystem") as ChannelSubsystem).apply {
        setSubsystem("sftp")
        // Room for more than anyone asks for at once: a server that never waits for us keeps reading requests.
        setLocalWindowSizeMax(FastSftpDownloader.SSH_WINDOW_SIZE_BYTES)
        setLocalPacketSize(FastSftpDownloader.SSH_LOCAL_PACKET_SIZE)
        setOutputStream(Incoming())
    }
    private val outgoing = DataOutputStream(BufferedOutputStream(channel.outputStream, 64 * 1024))

    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private val answers = HashMap<Int, SftpReply>()
    private var broken: Throwable? = null
    private var lastId = VERSION_ID

    fun open(timeoutMillis: Int) {
        channel.connectOrSayWhy(timeoutMillis)
        outgoing.writeInt(5)
        outgoing.writeByte(INIT)
        outgoing.writeInt(3)
        outgoing.flush()
        answerTo(VERSION_ID)
    }

    /** The answers to [requests], in their order. */
    fun ask(requests: List<SftpRequest>): List<SftpReply> {
        val firstId = lastId + 1
        for (request in requests) {
            outgoing.writeInt(1 + 4 + request.fields.size)
            outgoing.writeByte(request.type)
            outgoing.writeInt(++lastId)
            outgoing.write(request.fields)
            onProgress()
        }
        outgoing.flush()
        return List(requests.size) { answerTo(firstId + it) }
    }

    /** Ends whatever is waiting for an answer. One still opening is left: JSch would forget it and the server keep it open. */
    fun close() {
        if (channel.isConnected) channel.disconnect()
    }

    private fun answerTo(id: Int): SftpReply = lock.withLock {
        while (true) {
            answers.remove(id)?.let { return it }
            broken?.let { throw IOException("Canal SFTP cerrado", it) }
            arrived.await()
        }
        error("unreachable")
    }

    private fun fail(cause: Throwable) = lock.withLock {
        if (broken == null) broken = cause
        arrived.signalAll()
    }

    /** What the server sends, cut into packets. It runs on JSch's reading thread, so it never waits. */
    private inner class Incoming : OutputStream() {
        private val size = ByteArray(4)
        private var packet: ByteArray? = null
        private var filled = 0

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var from = off
            while (from < off + len) {
                val into = packet ?: size
                val taken = minOf(into.size - filled, off + len - from)
                b.copyInto(into, filled, from, from + taken)
                from += taken
                filled += taken
                if (filled < into.size) return
                filled = 0
                if (packet == null) {
                    val length = ByteBuffer.wrap(size).getInt()
                    if (length !in 5..MAX_PACKET_BYTES) return fail(IOException("Longitud de trama SFTP inválida: $length"))
                    packet = ByteArray(length)
                } else {
                    packet = null
                    deliver(ByteBuffer.wrap(into))
                }
            }
        }

        private fun deliver(packet: ByteBuffer) {
            val type = packet.get().toInt() and 0xFF
            val id = packet.getInt()
            onProgress()
            lock.withLock {
                answers[if (type == VERSION) VERSION_ID else id] = SftpReply(type, packet.slice())
                arrived.signalAll()
            }
        }

        override fun close() = fail(IOException("El servidor cerró el canal"))
    }

    private companion object {
        const val INIT = 1
        const val VERSION = 2

        /** The answer to INIT has no id; the requests take theirs from the next one on. */
        const val VERSION_ID = 0
        const val MAX_PACKET_BYTES = 4 * 1024 * 1024
    }
}
